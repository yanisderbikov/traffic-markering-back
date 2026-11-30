package ru.trafficmarkering.service.notify;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.trafficmarkering.dto.notify.BroadcastPayload;
import ru.trafficmarkering.dto.notify.NotificationPayload;
import ru.trafficmarkering.model.task.Task;
import ru.trafficmarkering.model.task.TaskType;
import ru.trafficmarkering.repository.BroadcastRepository;
import ru.trafficmarkering.service.email.EmailSendException;
import ru.trafficmarkering.service.studio.telegram.TelegramClient;
import ru.trafficmarkering.service.task.TaskQueue;

import java.time.Duration;
import java.util.Optional;

/**
 * Фоновая отправка уведомлений и рассылок. Чаще и крупнее, чем общие таски:
 * «вашу заявку одобрили» должно прийти за секунды, а рассылка на тысячи человек — за минуты.
 * Telegram пускает ~30 сообщений в секунду — пачка по умолчанию 25 раз в 2 секунды с запасом укладывается.
 * Сбой сети или 5xx у Telegram и почты — сообщение уйдёт повторно через паузу; счётчики рассылки
 * меняются только на окончательном исходе.
 */
@Slf4j
@Component
public class NotificationTaskRunner {

    /** Упёрлись в лимит Telegram: сколько ждать, прежде чем снова отправлять это сообщение */
    static final Duration RATE_LIMIT_PAUSE = Duration.ofSeconds(5);

    private final TaskQueue queue;
    private final ObjectMapper json;
    private final NotificationSender sender;
    private final BroadcastService broadcastService;
    private final BroadcastRepository broadcasts;
    private final int batchSize;

    public NotificationTaskRunner(TaskQueue queue, ObjectMapper json,
                                  NotificationSender sender, BroadcastService broadcastService,
                                  BroadcastRepository broadcasts,
                                  @Value("${notifications.batch-size:25}") int batchSize) {
        this.queue = queue;
        this.json = json;
        this.sender = sender;
        this.broadcastService = broadcastService;
        this.broadcasts = broadcasts;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${notifications.delay-ms:2000}", initialDelayString = "${notifications.initial-delay-ms:15000}")
    public void run() {
        try {
            queue.releaseAbandoned(TaskType.BROADCAST);
            queue.releaseAbandoned(TaskType.NOTIFICATION);
            queue.claim(TaskType.BROADCAST).ifPresent(this::expand);
            // По одной: каждая закреплена за этим экземпляром только на время своей отправки
            for (int i = 0; i < batchSize; i++) {
                Optional<Task> task = queue.claim(TaskType.NOTIFICATION);
                if (task.isEmpty() || !send(task.get())) {
                    break;
                }
            }
        } catch (RuntimeException e) {
            log.error("Уведомления: сбой очереди", e);
        }
    }

    private void expand(Task task) {
        try {
            BroadcastPayload payload = json.readValue(task.getPayload(), BroadcastPayload.class);
            broadcastService.expand(payload.getBroadcastId());
            queue.done(task);
        } catch (Exception e) {
            log.error("Рассылка: не удалось разложить таску {}", task.getId(), e);
            queue.fail(task, e.getMessage());
        }
    }

    /** false — упёрлись в лимит Telegram, остаток пачки подождёт следующего прохода */
    boolean send(Task task) {
        NotificationPayload payload;
        try {
            payload = json.readValue(task.getPayload(), NotificationPayload.class);
        } catch (Exception e) {
            queue.fail(task, "Некорректная таска: " + e.getMessage());
            return true;
        }
        try {
            sender.send(payload);
        } catch (TelegramClient.TelegramException e) {
            if (e.getCode() == 429) {
                queue.postpone(task, RATE_LIMIT_PAUSE);
                return false;
            }
            // 403 — человек заблокировал бота: повторять бессмысленно
            undelivered(task, payload, e.getCode() == 403 ? "Бот заблокирован пользователем" : e.getMessage(), temporary(e));
            return true;
        } catch (Exception e) {
            undelivered(task, payload, e.getMessage(), temporary(e));
            return true;
        }
        queue.done(task);
        count(payload, true);
        return true;
    }

    /** Сбой сети, таймаут или 5xx у Telegram и почты — стоит повторить; 400, 403 и прочее — окончательно */
    static boolean temporary(Exception e) {
        if (e instanceof TelegramClient.TelegramException telegram) {
            // 0 — Telegram не ответил: обрыв, таймаут или не-JSON от прокси
            return telegram.getCode() == 0 || telegram.getCode() >= 500;
        }
        return EmailSendException.temporary(e);
    }

    private void undelivered(Task task, NotificationPayload payload, String error, boolean temporary) {
        if (temporary && queue.retryLater(task, error)) {
            log.info("Уведомление {} не доставлено, повторим позже (попытка {}): {}", task.getId(), task.getAttempts(), error);
            return;
        }
        if (!temporary) {
            queue.fail(task, error);
        }
        log.info("Уведомление {} не доставлено: {}", task.getId(), error);
        count(payload, false);
    }

    private void count(NotificationPayload payload, boolean delivered) {
        if (payload.getBroadcastId() != null) {
            broadcasts.addResults(payload.getBroadcastId(), delivered ? 1 : 0, delivered ? 0 : 1);
            broadcasts.finishIfComplete(payload.getBroadcastId());
        }
    }
}

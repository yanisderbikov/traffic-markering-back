package ru.trafficmarkering.service.notify;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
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
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Фоновая отправка уведомлений и рассылок. Чаще и крупнее, чем общие таски:
 * «вашу заявку одобрили» должно прийти за секунды, а рассылка на тысячи человек — за минуты.
 * Telegram пускает ~30 сообщений в секунду — пачка по умолчанию 25 раз в 2 секунды с запасом укладывается.
 * Сбой сети или 5xx у Telegram и почты — сообщение уйдёт повторно через паузу; счётчики рассылки
 * меняются только на окончательном исходе.
 * <p>
 * Работает в собственном потоке, а не в общем пуле {@code @Scheduled} (в нём два потока): при лежащей почте
 * или Telegram отправка ждёт таймаутов по десятку секунд и не должна задерживать диспетчер модерации,
 * истечение переводов и другие задачи по расписанию.
 */
@Slf4j
@Component
public class NotificationTaskRunner {

    /** Упёрлись в лимит Telegram: сколько ждать, прежде чем снова отправлять это сообщение */
    static final Duration RATE_LIMIT_PAUSE = Duration.ofSeconds(5);
    /**
     * Канал (почта или Telegram) в этом проходе отказал временной ошибкой: остальные его сообщения пачки
     * откладываем на столько, не тратя попыток, — иначе каждое ждало бы те же таймауты
     */
    static final Duration CHANNEL_DOWN_PAUSE = Duration.ofMinutes(1);
    /** Остановка сервера: столько ждём, пока доотправится текущее сообщение; не успело — вернётся в очередь по сроку */
    private static final long SHUTDOWN_WAIT_SECONDS = 30;

    /** Канал доставки — так же его выбирает {@link NotificationSender} */
    enum Channel { TELEGRAM, EMAIL }

    private final TaskQueue queue;
    private final ObjectMapper json;
    private final NotificationSender sender;
    private final BroadcastService broadcastService;
    private final BroadcastRepository broadcasts;
    private final int batchSize;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "notifications");
        thread.setDaemon(true);
        return thread;
    });

    @Value("${notifications.delay-ms:2000}")
    private long delayMs;
    @Value("${notifications.initial-delay-ms:15000}")
    private long initialDelayMs;

    private volatile boolean stopping;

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

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        worker.scheduleWithFixedDelay(this::tick, initialDelayMs, Math.max(1, delayMs), TimeUnit.MILLISECONDS);
    }

    /** Вылетевшее из прохода исключение навсегда остановило бы расписание исполнителя — следующий проход всё равно нужен */
    private void tick() {
        try {
            run();
        } catch (Throwable e) {
            log.error("Уведомления: сбой прохода", e);
        }
    }

    /** Остановка (деплой): новых сообщений не берём, текущее даём доотправить */
    @PreDestroy
    public void stop() {
        stopping = true;
        worker.shutdown();
        try {
            if (!worker.awaitTermination(SHUTDOWN_WAIT_SECONDS, TimeUnit.SECONDS)) {
                worker.shutdownNow();
            }
        } catch (InterruptedException e) {
            worker.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    public void run() {
        try {
            queue.releaseAbandoned(TaskType.BROADCAST);
            queue.releaseAbandoned(TaskType.NOTIFICATION);
            queue.claim(TaskType.BROADCAST).ifPresent(this::expand);
            Set<Channel> down = EnumSet.noneOf(Channel.class);
            // По одной: каждая закреплена за этим экземпляром только на время своей отправки
            for (int i = 0; i < batchSize && !stopping; i++) {
                Optional<Task> task = queue.claim(TaskType.NOTIFICATION);
                if (task.isEmpty() || !send(task.get(), down)) {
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

    /** Одно сообщение вне прохода: ни один канал ещё не отказывал */
    boolean send(Task task) {
        return send(task, EnumSet.noneOf(Channel.class));
    }

    /**
     * false — упёрлись в лимит Telegram, остаток пачки подождёт следующего прохода.
     * down — каналы, уже отказавшие в этом проходе временной ошибкой: в проходе не больше одного медленного
     * отказа на канал, а Telegram не стоит в очереди за письмами, пока лежит почта (и наоборот).
     */
    boolean send(Task task, Set<Channel> down) {
        NotificationPayload payload;
        try {
            payload = json.readValue(task.getPayload(), NotificationPayload.class);
        } catch (Exception e) {
            queue.fail(task, "Некорректная таска: " + e.getMessage());
            return true;
        }
        Channel channel = payload.getChatId() != null ? Channel.TELEGRAM : payload.getEmail() != null ? Channel.EMAIL : null;
        if (channel != null && down.contains(channel)) {
            queue.postpone(task, CHANNEL_DOWN_PAUSE);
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
            undelivered(task, payload, channel, e.getCode() == 403 ? "Бот заблокирован пользователем" : e.getMessage(),
                    temporary(e), down);
            return true;
        } catch (Exception e) {
            undelivered(task, payload, channel, e.getMessage(), temporary(e), down);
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

    private void undelivered(Task task, NotificationPayload payload, Channel channel, String error, boolean temporary,
                             Set<Channel> down) {
        if (temporary && channel != null) {
            down.add(channel);
        }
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

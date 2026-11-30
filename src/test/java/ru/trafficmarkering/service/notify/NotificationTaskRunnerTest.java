package ru.trafficmarkering.service.notify;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;
import ru.trafficmarkering.dto.notify.NotificationPayload;
import ru.trafficmarkering.model.task.Task;
import ru.trafficmarkering.model.task.TaskStatus;
import ru.trafficmarkering.model.task.TaskType;
import ru.trafficmarkering.repository.BroadcastRepository;
import ru.trafficmarkering.repository.SaverTask;
import ru.trafficmarkering.repository.TaskClaimer;
import ru.trafficmarkering.service.email.EmailSendException;
import ru.trafficmarkering.service.studio.telegram.TelegramClient.TelegramException;
import ru.trafficmarkering.service.task.TaskQueue;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NotificationTaskRunnerTest {

    private final ObjectMapper json = new ObjectMapper();
    private final TaskClaimer claimer = mock(TaskClaimer.class);
    private final SaverTask saver = mock(SaverTask.class);
    private final NotificationSender sender = mock(NotificationSender.class);
    private final BroadcastRepository broadcasts = mock(BroadcastRepository.class);
    private final NotificationTaskRunner runner = new NotificationTaskRunner(new TaskQueue(claimer, saver), json, sender,
            mock(BroadcastService.class), broadcasts, 3);

    private Task task(Long broadcastId) throws Exception {
        return Task.builder().type(TaskType.NOTIFICATION).status(TaskStatus.RUNNING)
                .payload(json.writeValueAsString(NotificationPayload.builder().chatId(1L).title("t").text("x")
                        .broadcastId(broadcastId).build()))
                .build();
    }

    @Test
    void telegramUnavailableIsRetriedLaterWithoutCountingBroadcast() throws Exception {
        doThrow(new TelegramException(0, "Telegram недоступен: timeout")).when(sender).send(any());
        Task task = task(9L);

        runner.send(task);

        assertThat(task.getStatus()).isEqualTo(TaskStatus.NEW);
        assertThat(task.getAttempts()).isEqualTo(1);
        assertThat(task.getNextRunAt()).isAfter(Instant.now().plusSeconds(30));
        assertThat(task.getComment()).contains("недоступен");
        verify(saver).save(task);
        verify(broadcasts, never()).addResults(anyLong(), anyInt(), anyInt());
    }

    @Test
    void pauseBeforeRetryGrows() throws Exception {
        doThrow(new TelegramException(502, "Bad Gateway")).when(sender).send(any());
        Task task = task(null);
        task.setAttempts(2);

        runner.send(task);

        assertThat(task.getStatus()).isEqualTo(TaskStatus.NEW);
        assertThat(task.getAttempts()).isEqualTo(3);
        // третья неудача — пауза 4 минуты
        assertThat(task.getNextRunAt()).isAfter(Instant.now().plusSeconds(230)).isBefore(Instant.now().plusSeconds(250));
    }

    @Test
    void lastAttemptFailsAndCountsBroadcast() throws Exception {
        doThrow(new TelegramException(0, "Telegram недоступен")).when(sender).send(any());
        Task task = task(9L);
        task.setAttempts(TaskQueue.MAX_ATTEMPTS - 1);

        runner.send(task);

        assertThat(task.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(task.getAttempts()).isEqualTo(TaskQueue.MAX_ATTEMPTS);
        assertThat(task.getNextRunAt()).isNull();
        verify(broadcasts).addResults(9L, 0, 1);
        verify(broadcasts).finishIfComplete(9L);
    }

    @Test
    void blockedBotAndBadRequestFailAtOnce() throws Exception {
        doThrow(new TelegramException(403, "Forbidden: bot was blocked by the user")).when(sender).send(any());
        Task blocked = task(9L);
        runner.send(blocked);
        assertThat(blocked.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(blocked.getAttempts()).isZero();
        assertThat(blocked.getComment()).contains("заблокирован");

        doThrow(new TelegramException(400, "Bad Request: chat not found")).when(sender).send(any());
        Task bad = task(null);
        runner.send(bad);
        assertThat(bad.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(bad.getAttempts()).isZero();
    }

    @Test
    void emailOutageIsRetriedButRejectedAddressIsNot() throws Exception {
        doThrow(new ResourceAccessException("Read timed out")).when(sender).send(any());
        Task timeout = task(null);
        runner.send(timeout);
        assertThat(timeout.getStatus()).isEqualTo(TaskStatus.NEW);

        doThrow(new EmailSendException(503, "Email-сервис вернул HTTP 503")).when(sender).send(any());
        Task unavailable = task(null);
        runner.send(unavailable);
        assertThat(unavailable.getStatus()).isEqualTo(TaskStatus.NEW);

        doThrow(new EmailSendException(422, "NotiSend вернул HTTP 422")).when(sender).send(any());
        Task rejected = task(null);
        runner.send(rejected);
        assertThat(rejected.getStatus()).isEqualTo(TaskStatus.FAILED);
    }

    @Test
    void rateLimitPostponesWithoutSpendingAttemptAndStopsBatch() throws Exception {
        doThrow(new TelegramException(429, "Too Many Requests")).when(sender).send(any());
        Task limited = task(10L);
        when(claimer.claimNext(eq(TaskType.NOTIFICATION), any())).thenReturn(Optional.of(limited), Optional.of(task(11L)));

        runner.run();

        assertThat(limited.getStatus()).isEqualTo(TaskStatus.NEW);
        assertThat(limited.getAttempts()).isZero();
        assertThat(limited.getNextRunAt()).isAfter(Instant.now());
        verify(sender, times(1)).send(any());
        verify(broadcasts, never()).addResults(anyLong(), anyInt(), anyInt());
    }

    @Test
    void runSendsOnlyClaimedTasksUpToBatchSize() throws Exception {
        Task first = task(9L);
        when(claimer.claimNext(eq(TaskType.NOTIFICATION), any()))
                .thenReturn(Optional.of(first), Optional.of(task(9L)), Optional.of(task(9L)), Optional.of(task(9L)));
        when(claimer.claimNext(eq(TaskType.BROADCAST), any())).thenReturn(Optional.empty());

        runner.run();

        verify(claimer).releaseAbandoned(TaskType.NOTIFICATION);
        verify(claimer).releaseAbandoned(TaskType.BROADCAST);
        // пачка — 3: четвёртую задачу не забираем
        verify(claimer, times(3)).claimNext(eq(TaskType.NOTIFICATION), any());
        verify(sender, times(3)).send(any());
        assertThat(first.getStatus()).isEqualTo(TaskStatus.DONE);
        verify(broadcasts, times(3)).addResults(9L, 1, 0);
    }

    @Test
    void nothingClaimedNothingSent() {
        when(claimer.claimNext(any(), any())).thenReturn(Optional.empty());

        runner.run();

        verify(sender, never()).send(any());
        verify(saver, never()).save(any());
    }
}

package ru.trafficmarkering.service.task.runner;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.ResourceAccessException;
import ru.trafficmarkering.dto.email.EmailTaskPayload;
import ru.trafficmarkering.model.task.Task;
import ru.trafficmarkering.model.task.TaskStatus;
import ru.trafficmarkering.model.task.TaskType;
import ru.trafficmarkering.repository.SaverTask;
import ru.trafficmarkering.repository.TaskClaimer;
import ru.trafficmarkering.service.email.EmailSendException;
import ru.trafficmarkering.service.email.EmailService;
import ru.trafficmarkering.service.task.TaskQueue;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EmailTaskRunnerTest {

    private final ObjectMapper json = new ObjectMapper();
    private final TaskClaimer claimer = mock(TaskClaimer.class);
    private final SaverTask saver = mock(SaverTask.class);
    private final EmailService email = mock(EmailService.class);
    private final EmailTaskRunner runner = new EmailTaskRunner(new TaskQueue(claimer, saver), email, json);

    private Task task() throws Exception {
        EmailTaskPayload payload = new EmailTaskPayload();
        payload.setTo("a@x.ru");
        payload.setSubject("Тема");
        payload.setHtml("<p>Привет</p>");
        return Task.builder().type(TaskType.EMAIL).status(TaskStatus.RUNNING).payload(json.writeValueAsString(payload)).build();
    }

    @Test
    void processesOnlyClaimedTasksOneByOne() throws Exception {
        ReflectionTestUtils.setField(runner, "batchSize", 5);
        Task first = task();
        Task second = task();
        when(claimer.claimNext(eq(TaskType.EMAIL), any())).thenReturn(Optional.of(first), Optional.of(second), Optional.empty());

        runner.runBatch();

        verify(claimer).releaseAbandoned(TaskType.EMAIL);
        verify(claimer, times(3)).claimNext(eq(TaskType.EMAIL), any());
        verify(email, times(2)).sendEmail("a@x.ru", "Тема", "<p>Привет</p>");
        assertThat(first.getStatus()).isEqualTo(TaskStatus.DONE);
        assertThat(second.getStatus()).isEqualTo(TaskStatus.DONE);
    }

    @Test
    void mailServiceOutageStopsBatch() throws Exception {
        ReflectionTestUtils.setField(runner, "batchSize", 5);
        Task first = task();
        when(claimer.claimNext(eq(TaskType.EMAIL), any())).thenReturn(Optional.of(first), Optional.of(task()));
        doThrow(new ResourceAccessException("Read timed out")).when(email).sendEmail(anyString(), anyString(), anyString());

        runner.runBatch();

        // остальные письма пачки не ждут тех же таймаутов — следующий проход
        verify(claimer, times(1)).claimNext(eq(TaskType.EMAIL), any());
        verify(email, times(1)).sendEmail(anyString(), anyString(), anyString());
        assertThat(first.getStatus()).isEqualTo(TaskStatus.NEW);
        assertThat(first.getAttempts()).isEqualTo(1);
    }

    @Test
    void rejectedLetterDoesNotStopBatch() throws Exception {
        ReflectionTestUtils.setField(runner, "batchSize", 5);
        Task rejected = task();
        Task next = task();
        when(claimer.claimNext(eq(TaskType.EMAIL), any())).thenReturn(Optional.of(rejected), Optional.of(next), Optional.empty());
        doThrow(new EmailSendException(400, "HTTP 400")).doNothing().when(email).sendEmail(anyString(), anyString(), anyString());

        runner.runBatch();

        assertThat(rejected.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(next.getStatus()).isEqualTo(TaskStatus.DONE);
    }

    @Test
    void mailServiceOutageIsRetriedRejectionIsNot() throws Exception {
        ReflectionTestUtils.setField(runner, "batchSize", 1);
        Task outage = task();
        when(claimer.claimNext(eq(TaskType.EMAIL), any())).thenReturn(Optional.of(outage));
        doThrow(new EmailSendException(502, "HTTP 502")).when(email).sendEmail(anyString(), anyString(), anyString());

        runner.runBatch();

        assertThat(outage.getStatus()).isEqualTo(TaskStatus.NEW);
        assertThat(outage.getAttempts()).isEqualTo(1);
        assertThat(outage.getNextRunAt()).isNotNull();

        Task rejected = task();
        when(claimer.claimNext(eq(TaskType.EMAIL), any())).thenReturn(Optional.of(rejected));
        doThrow(new EmailSendException(400, "HTTP 400")).when(email).sendEmail(anyString(), anyString(), anyString());

        runner.runBatch();

        assertThat(rejected.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(rejected.getAttempts()).isZero();
    }
}

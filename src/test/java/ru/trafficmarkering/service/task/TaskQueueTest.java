package ru.trafficmarkering.service.task;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.trafficmarkering.model.task.Task;
import ru.trafficmarkering.model.task.TaskStatus;
import ru.trafficmarkering.model.task.TaskType;
import ru.trafficmarkering.repository.SaverTask;
import ru.trafficmarkering.repository.TaskClaimer;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class TaskQueueTest {

    private final TaskClaimer claimer = mock(TaskClaimer.class);
    private final SaverTask saver = mock(SaverTask.class);
    private final TaskQueue queue = new TaskQueue(claimer, saver);

    @Test
    void claimHoldsTaskForLease() {
        Instant before = Instant.now();
        queue.claim(TaskType.NOTIFICATION);

        ArgumentCaptor<Instant> lease = ArgumentCaptor.forClass(Instant.class);
        verify(claimer).claimNext(eq(TaskType.NOTIFICATION), lease.capture());
        assertThat(lease.getValue()).isAfterOrEqualTo(before.plus(TaskQueue.LEASE));
    }

    @Test
    void retriesWithDoublingPauseThenFails() {
        Task task = Task.builder().status(TaskStatus.RUNNING).build();
        List<Duration> pauses = new ArrayList<>();
        for (int i = 1; i < TaskQueue.MAX_ATTEMPTS; i++) {
            Instant now = Instant.now();
            assertThat(queue.retryLater(task, "timeout")).isTrue();
            assertThat(task.getStatus()).isEqualTo(TaskStatus.NEW);
            pauses.add(Duration.between(now, task.getNextRunAt()));
        }
        assertThat(pauses).extracting(Duration::toMinutes).containsExactly(1L, 2L, 4L, 8L);

        assertThat(queue.retryLater(task, "timeout")).isFalse();
        assertThat(task.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(task.getNextRunAt()).isNull();
        assertThat(task.getAttempts()).isEqualTo(TaskQueue.MAX_ATTEMPTS);
    }

    @Test
    void postponeDoesNotSpendAttempt() {
        Task task = Task.builder().status(TaskStatus.RUNNING).attempts(2).build();
        queue.postpone(task, Duration.ofSeconds(5));
        assertThat(task.getStatus()).isEqualTo(TaskStatus.NEW);
        assertThat(task.getAttempts()).isEqualTo(2);
        assertThat(task.getNextRunAt()).isAfter(Instant.now());
    }

    @Test
    void doneClearsLeaseAndLongErrorIsCropped() {
        Task task = Task.builder().status(TaskStatus.RUNNING).nextRunAt(Instant.now().plusSeconds(600)).build();
        queue.done(task);
        assertThat(task.getStatus()).isEqualTo(TaskStatus.DONE);
        assertThat(task.getNextRunAt()).isNull();

        Task failed = Task.builder().status(TaskStatus.RUNNING).build();
        queue.fail(failed, "x".repeat(5000));
        assertThat(failed.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(failed.getComment()).hasSize(1000);
        verify(saver).save(failed);
    }
}

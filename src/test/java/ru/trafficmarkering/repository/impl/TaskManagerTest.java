package ru.trafficmarkering.repository.impl;

import org.junit.jupiter.api.Test;
import ru.trafficmarkering.model.task.Task;
import ru.trafficmarkering.model.task.TaskStatus;
import ru.trafficmarkering.model.task.TaskType;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TaskManagerTest {

    private final TaskRepo repo = mock(TaskRepo.class);
    private final TaskManager manager = new TaskManager(repo);

    @Test
    void claimLocksRowAndMarksItRunningUntilLease() {
        Task task = Task.builder().type(TaskType.NOTIFICATION).status(TaskStatus.NEW).build();
        when(repo.lockNextDue("NOTIFICATION")).thenReturn(Optional.of(task));
        Instant lease = Instant.now().plusSeconds(600);

        Optional<Task> claimed = manager.claimNext(TaskType.NOTIFICATION, lease);

        assertThat(claimed).containsSame(task);
        assertThat(task.getStatus()).isEqualTo(TaskStatus.RUNNING);
        assertThat(task.getNextRunAt()).isEqualTo(lease);
        var order = inOrder(repo);
        order.verify(repo).lockNextDue("NOTIFICATION");
        order.verify(repo).save(task);
    }

    @Test
    void nothingDueNothingSaved() {
        when(repo.lockNextDue("EMAIL")).thenReturn(Optional.empty());

        assertThat(manager.claimNext(TaskType.EMAIL, Instant.now())).isEmpty();
        verify(repo, never()).save(any());
    }

    @Test
    void releaseReturnsAbandonedOfType() {
        when(repo.releaseExpired("BROADCAST")).thenReturn(2);
        assertThat(manager.releaseAbandoned(TaskType.BROADCAST)).isEqualTo(2);
    }
}

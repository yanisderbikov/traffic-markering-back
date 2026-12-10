package ru.trafficmarkering.service.task.runner;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import ru.trafficmarkering.model.task.Task;
import ru.trafficmarkering.model.task.TaskStatus;
import ru.trafficmarkering.model.task.TaskType;
import ru.trafficmarkering.repository.SaverTask;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** Общий цикл исполнения тасок: статусы, сбой одной таски и сбой выборки пачки */
class AbstractRunnableTaskTest {

    private final SaverTask saverTask = mock(SaverTask.class);

    private AbstractRunnableTask runner(List<Task> batch, Consumer<Task> work) {
        AbstractRunnableTask runner = new AbstractRunnableTask(saverTask) {
            @Override
            protected List<Task> fetchBatch(int batchSize) {
                assertThat(batchSize).isEqualTo(3);
                return batch;
            }

            @Override
            protected void process(Task task) {
                work.accept(task);
            }
        };
        ReflectionTestUtils.setField(runner, "batchSize", 3);
        return runner;
    }

    private static Task task() {
        return Task.builder().type(TaskType.EMAIL).payload("{}").status(TaskStatus.NEW).build();
    }

    @Test
    void failedTaskIsMarkedWithCroppedReasonAndOthersStillRun() {
        Task broken = task();
        Task fine = task();
        List<Task> processed = new ArrayList<>();

        runner(List.of(broken, fine), task -> {
            if (task == broken) {
                throw new IllegalStateException("x".repeat(1500));
            }
            processed.add(task);
        }).runBatch();

        assertThat(broken.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(broken.getComment()).hasSize(1000);
        assertThat(fine.getStatus()).isEqualTo(TaskStatus.DONE);
        assertThat(fine.getComment()).isNull();
        assertThat(processed).containsExactly(fine);
    }

    @Test
    void failureWithoutMessageLeavesEmptyComment() {
        Task broken = task();
        runner(List.of(broken), task -> {
            throw new IllegalStateException();
        }).runBatch();

        assertThat(broken.getStatus()).isEqualTo(TaskStatus.FAILED);
        assertThat(broken.getComment()).isNull();
    }

    @Test
    void failedFetchSkipsTheRound() {
        AbstractRunnableTask runner = new AbstractRunnableTask(saverTask) {
            @Override
            protected List<Task> fetchBatch(int batchSize) {
                throw new IllegalStateException("база недоступна");
            }

            @Override
            protected void process(Task task) {
                throw new AssertionError("нечего исполнять");
            }
        };

        assertThatCode(runner::runBatch).doesNotThrowAnyException();
        verify(saverTask, never()).save(any());
    }
}

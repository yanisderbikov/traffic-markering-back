package ru.trafficmarkering.repository.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ru.trafficmarkering.model.task.Task;
import ru.trafficmarkering.model.task.TaskStatus;
import ru.trafficmarkering.model.task.TaskType;
import ru.trafficmarkering.repository.SaverTask;
import ru.trafficmarkering.repository.TaskClaimer;

import java.time.Instant;
import java.util.Optional;

@Component
@RequiredArgsConstructor
@Log4j2
class TaskManager implements TaskClaimer, SaverTask {

    private final TaskRepo taskRepo;

    /** Блокировка строки и перевод в RUNNING — в одной транзакции: между ними задачу никто не перехватит */
    @Override
    @Transactional
    public Optional<Task> claimNext(TaskType type, Instant leaseUntil) {
        try {
            Optional<Task> next = taskRepo.lockNextDue(type.name());
            next.ifPresent(task -> {
                task.setStatus(TaskStatus.RUNNING);
                task.setNextRunAt(leaseUntil);
                taskRepo.save(task);
            });
            return next;
        } catch (Exception e) {
            log.error("claimNext failed", e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    @Transactional
    public int releaseAbandoned(TaskType type) {
        try {
            return taskRepo.releaseExpired(type.name());
        } catch (Exception e) {
            log.error("releaseAbandoned failed", e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public Task save(Task task) {
        try {
            return taskRepo.save(task);
        } catch (Exception e) {
            log.error("save task failed", e);
            throw new RuntimeException("Database exception", e);
        }
    }
}

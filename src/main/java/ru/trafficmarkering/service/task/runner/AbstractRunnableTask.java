package ru.trafficmarkering.service.task.runner;

import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import ru.trafficmarkering.model.task.Task;
import ru.trafficmarkering.model.task.TaskType;
import ru.trafficmarkering.service.task.TaskQueue;

import java.util.Optional;

@Log4j2
public abstract class AbstractRunnableTask {

    private final TaskQueue queue;

    @Value("${tasks.batch-size}")
    private int batchSize;

    protected AbstractRunnableTask(TaskQueue queue) {
        this.queue = queue;
    }

    protected abstract TaskType type();

    protected abstract void process(Task task) throws Exception;

    /** Сбой временный — задачу повторим позже. По умолчанию любой сбой окончательный */
    protected boolean temporary(Exception e) {
        return false;
    }

    @Scheduled(fixedRateString = "${tasks.fixed-rate-ms}", initialDelayString = "${tasks.initial-delay-ms}")
    public void runBatch() {
        try {
            queue.releaseAbandoned(type());
            // По одной: каждая закреплена за этим экземпляром только на время своей обработки
            for (int i = 0; i < batchSize; i++) {
                Optional<Task> task = queue.claim(type());
                if (task.isEmpty()) {
                    return;
                }
                runOne(task.get());
            }
        } catch (Exception e) {
            log.error("Сбой очереди тасок {}", type(), e);
        }
    }

    private void runOne(Task task) {
        try {
            process(task);
        } catch (Exception e) {
            if (!temporary(e)) {
                log.error("Ошибка во время исполнения таски {}", task.getId(), e);
                queue.fail(task, e.getMessage());
            } else if (queue.retryLater(task, e.getMessage())) {
                log.warn("Таска {} не выполнена, повторим позже (попытка {}): {}", task.getId(), task.getAttempts(), e.getMessage());
            } else {
                log.error("Таска {} не выполнена за {} попыток", task.getId(), task.getAttempts(), e);
            }
            return;
        }
        queue.done(task);
    }
}

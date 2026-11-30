package ru.trafficmarkering.service.task;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import ru.trafficmarkering.model.task.Task;
import ru.trafficmarkering.model.task.TaskStatus;
import ru.trafficmarkering.model.task.TaskType;
import ru.trafficmarkering.repository.SaverTask;
import ru.trafficmarkering.repository.TaskClaimer;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Очередь фоновых задач (таблица task). Задачу берёт ровно один экземпляр бэка: захват атомарный, и пока её
 * выполняют, она в RUNNING со сроком — упал экземпляр, по сроку задача вернётся в очередь. Временный сбой —
 * повтор с растущей паузой, постоянный или {@link #MAX_ATTEMPTS}-й подряд — FAILED.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskQueue {

    /** Сколько раз пробуем при временных сбоях: паузы 1, 2, 4 и 8 минут — Telegram или почте около четверти часа на подъём */
    public static final int MAX_ATTEMPTS = 5;
    /** Сколько задача занята экземпляром: с большим запасом длиннее одной отправки (Telegram и почта — до пары минут) */
    static final Duration LEASE = Duration.ofMinutes(10);
    static final Duration FIRST_RETRY = Duration.ofMinutes(1);
    private static final int MAX_COMMENT = 1000;

    private final TaskClaimer claimer;
    private final SaverTask saver;

    /** Следующая задача типа, уже закреплённая за этим экземпляром */
    public Optional<Task> claim(TaskType type) {
        return claimer.claimNext(type, Instant.now().plus(LEASE));
    }

    public void releaseAbandoned(TaskType type) {
        int released = claimer.releaseAbandoned(type);
        if (released > 0) {
            log.warn("Очередь {}: задач, брошенных упавшим экземпляром, — {}; снова в очереди", type, released);
        }
    }

    public void done(Task task) {
        finish(task, TaskStatus.DONE, null, null);
    }

    /** Постоянный сбой: повторять бессмысленно */
    public void fail(Task task, String error) {
        finish(task, TaskStatus.FAILED, error, null);
    }

    /** Временный сбой. true — задача вернулась в очередь и будет повторена; false — попытки кончились, она FAILED */
    public boolean retryLater(Task task, String error) {
        int attempts = task.getAttempts() + 1;
        task.setAttempts(attempts);
        if (attempts >= MAX_ATTEMPTS) {
            finish(task, TaskStatus.FAILED, error, null);
            return false;
        }
        finish(task, TaskStatus.NEW, error, Instant.now().plus(FIRST_RETRY.multipliedBy(1L << (attempts - 1))));
        return true;
    }

    /** Отложить, не считая попытку: сбоя не было, просто рано (например, лимит Telegram) */
    public void postpone(Task task, Duration delay) {
        finish(task, TaskStatus.NEW, null, Instant.now().plus(delay));
    }

    private void finish(Task task, TaskStatus status, String comment, Instant nextRunAt) {
        task.setStatus(status);
        task.setNextRunAt(nextRunAt);
        if (comment != null) {
            task.setComment(comment.length() > MAX_COMMENT ? comment.substring(0, MAX_COMMENT) : comment);
        }
        saver.save(task);
    }
}

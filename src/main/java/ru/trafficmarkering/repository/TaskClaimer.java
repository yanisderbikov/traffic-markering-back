package ru.trafficmarkering.repository;

import ru.trafficmarkering.model.task.Task;
import ru.trafficmarkering.model.task.TaskType;

import java.time.Instant;
import java.util.Optional;

/** Захват задач очереди: каждую берёт ровно один экземпляр бэка */
public interface TaskClaimer {

    /** Следующая задача типа, которую пора выполнять, — уже в RUNNING до leaseUntil. Пусто — брать нечего */
    Optional<Task> claimNext(TaskType type, Instant leaseUntil);

    /** Возвращает в очередь задачи типа, брошенные упавшим экземпляром (RUNNING с истёкшим сроком); сколько вернули */
    int releaseAbandoned(TaskType type);
}

package ru.trafficmarkering.repository.impl;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import ru.trafficmarkering.model.task.Task;

import java.util.Optional;
import java.util.UUID;

@Repository
interface TaskRepo extends JpaRepository<Task, UUID> {

    /**
     * Следующая задача типа, которую пора выполнять. SKIP LOCKED — два экземпляра бэка (например, во время деплоя)
     * не возьмут одну задачу: строка заблокирована до конца транзакции захвата, в которой она уходит в RUNNING.
     */
    @Query(value = "SELECT * FROM task WHERE type = :type AND status = 'NEW' "
            + "AND (next_run_at IS NULL OR next_run_at <= now()) "
            + "ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED", nativeQuery = true)
    Optional<Task> lockNextDue(@Param("type") String type);

    /** RUNNING с истёкшим сроком — экземпляр упал посреди обработки: задача снова в очереди */
    @Modifying
    @Query(value = "UPDATE task SET status = 'NEW', next_run_at = NULL "
            + "WHERE type = :type AND status = 'RUNNING' AND next_run_at < now()", nativeQuery = true)
    int releaseExpired(@Param("type") String type);
}

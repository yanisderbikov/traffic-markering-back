package ru.trafficmarkering.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.trafficmarkering.model.moderation.ModerationAssignment;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ModerationAssignmentRepository extends JpaRepository<ModerationAssignment, Long> {

    List<ModerationAssignment> findByStatus(ModerationAssignment.Status status);

    /**
     * Заявка под блокировкой строки: решение менеджера, истечение срока диспетчером и снятие идут по очереди,
     * и второй видит уже закрытую заявку, а не перетирает чужой итог.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM ModerationAssignment m WHERE m.id = :id")
    Optional<ModerationAssignment> lockById(@Param("id") Long id);

    /** Ролик заявки, не загружая саму заявку: её потом берут под блокировкой со свежим состоянием */
    @Query("SELECT m.applicationId FROM ModerationAssignment m WHERE m.id = :id")
    Optional<UUID> findApplicationId(@Param("id") Long id);

    /** Заявка менеджера в статусе под блокировкой строки — см. {@link #lockById}; активная у менеджера одна */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM ModerationAssignment m WHERE m.moderator.id = :moderatorId AND m.status = :status")
    Optional<ModerationAssignment> lockByModeratorAndStatus(@Param("moderatorId") Long moderatorId,
                                                            @Param("status") ModerationAssignment.Status status);

    /** Журнал решений, свежие сверху — для выборочной перепроверки */
    @Query("SELECT m FROM ModerationAssignment m JOIN FETCH m.moderator WHERE m.status = :status ORDER BY m.closedAt DESC")
    List<ModerationAssignment> findClosed(@Param("status") ModerationAssignment.Status status,
                                          org.springframework.data.domain.Pageable pageable);

    @Query("SELECT m FROM ModerationAssignment m JOIN FETCH m.moderator WHERE m.status = :status "
            + "AND m.moderator.username = :username ORDER BY m.closedAt DESC")
    List<ModerationAssignment> findClosedBy(@Param("status") ModerationAssignment.Status status,
                                            @Param("username") String username,
                                            org.springframework.data.domain.Pageable pageable);

    /** Ролики для журнала решений одним запросом — только поля, которые журнал показывает */
    @Query("SELECT a.id AS id, c.title AS campaignTitle, u.name AS creatorName, a.videoUrl AS videoUrl, "
            + "a.status AS status FROM Application a JOIN a.campaign c JOIN a.creator u WHERE a.id IN :ids")
    List<DecidedApplication> findDecidedApplications(@Param("ids") Collection<UUID> ids);

    interface DecidedApplication {
        UUID getId();

        String getCampaignTitle();

        String getCreatorName();

        String getVideoUrl();

        ru.trafficmarkering.model.application.ApplicationStatus getStatus();
    }

    Optional<ModerationAssignment> findFirstByModeratorIdAndStatus(Long moderatorId, ModerationAssignment.Status status);

    boolean existsByModeratorIdAndStatus(Long moderatorId, ModerationAssignment.Status status);

    /** Последний file_id ролика: повторная раздача уходит без скачивания */
    Optional<ModerationAssignment> findFirstByApplicationIdAndVideoFileIdNotNullOrderByIdDesc(UUID applicationId);

    /**
     * Следующий ролик для менеджера: на модерации и ни у кого сейчас не висит. Первыми — те, что этот
     * менеджер ещё не видел (пропущенное уходит другим), дальше — по времени подачи.
     * Свой ролик менеджеру не выдаём: креатор — тот же человек в Telegram (учётка заведена через бота,
     * логин «tg:&lt;id&gt;», или к ней привязан этот Telegram), иначе он одобрил бы себя сам без независимой проверки.
     * SKIP LOCKED — два диспетчера (например, во время деплоя) не возьмут один ролик.
     */
    @Query(value = """
            SELECT a.id FROM application a
            WHERE a.status = 'PENDING'
              AND NOT EXISTS (SELECT 1 FROM moderation_assignment m
                              WHERE m.application_id = a.id AND m.status = 'ACTIVE')
              AND NOT EXISTS (SELECT 1 FROM studio_profile sp
                              WHERE sp.user_id = a.creator_id AND sp.telegram_id = :telegramId)
              AND NOT EXISTS (SELECT 1 FROM users u
                              WHERE u.id = a.creator_id AND u.username = 'tg:' || CAST(:telegramId AS TEXT))
            ORDER BY (SELECT count(*) FROM moderation_assignment m
                      WHERE m.application_id = a.id AND m.moderator_id = :moderatorId) ASC,
                     COALESCE(a.submitted_at, a.created_at) ASC
            LIMIT 1
            FOR UPDATE OF a SKIP LOCKED
            """, nativeQuery = true)
    Optional<UUID> lockNextApplication(@Param("moderatorId") Long moderatorId, @Param("telegramId") long telegramId);

    @Query(value = "SELECT count(*) FROM application a WHERE a.status = 'PENDING' AND NOT EXISTS "
            + "(SELECT 1 FROM moderation_assignment m WHERE m.application_id = a.id AND m.status = 'ACTIVE')",
            nativeQuery = true)
    long countWaiting();

    @Query("SELECT m.moderator.id AS moderatorId, m.status AS status, m.decision AS decision, count(m) AS total "
            + "FROM ModerationAssignment m WHERE m.closedAt >= :since GROUP BY m.moderator.id, m.status, m.decision")
    List<ModeratorTally> tallySince(@Param("since") Instant since);

    long countByModeratorIdAndStatusInAndClosedAtGreaterThanEqual(Long moderatorId,
                                                                    Collection<ModerationAssignment.Status> statuses,
                                                                    Instant since);

    interface ModeratorTally {
        Long getModeratorId();

        ModerationAssignment.Status getStatus();

        ru.trafficmarkering.model.application.ApplicationStatus getDecision();

        long getTotal();
    }
}

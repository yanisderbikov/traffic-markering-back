package ru.trafficmarkering.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import ru.trafficmarkering.model.studio.StudioChatDraft;

import java.time.Instant;
import java.util.UUID;

public interface StudioChatDraftRepository extends JpaRepository<StudioChatDraft, UUID> {

    @Modifying
    @Query("DELETE FROM StudioChatDraft d WHERE d.createdAt < :before")
    int deleteOlderThan(@Param("before") Instant before);

    /**
     * Забирает черновик ровно один раз: 1 — забрали, 0 — его уже взял другой поток (двойное нажатие) или он устарел.
     * Бот вызывает вне транзакции, поэтому своя.
     */
    @Transactional
    @Modifying
    @Query("DELETE FROM StudioChatDraft d WHERE d.id = :id AND d.userId = :userId AND d.createdAt > :after")
    int consume(@Param("id") UUID id, @Param("userId") Long userId, @Param("after") Instant after);
}

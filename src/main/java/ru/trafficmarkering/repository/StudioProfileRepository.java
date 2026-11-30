package ru.trafficmarkering.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ru.trafficmarkering.model.studio.StudioProfile;

import java.util.Optional;

public interface StudioProfileRepository extends JpaRepository<StudioProfile, Long> {

    Optional<StudioProfile> findByTelegramId(Long telegramId);

    Optional<StudioProfile> findByLinkCode(String linkCode);

    /** Строка профиля для блокировки: первые параллельные постановки не падают на дубликате ключа */
    @Modifying
    @Query(value = "insert into studio_profile (user_id) values (:userId) on conflict (user_id) do nothing",
            nativeQuery = true)
    int insertIfAbsent(@Param("userId") Long userId);

    /** Профиль под блокировкой строки: постановки одного пользователя в очередь идут по одной */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM StudioProfile p WHERE p.userId = :userId")
    Optional<StudioProfile> lockByUserId(@Param("userId") Long userId);
}

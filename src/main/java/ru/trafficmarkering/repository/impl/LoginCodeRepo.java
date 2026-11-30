package ru.trafficmarkering.repository.impl;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import ru.trafficmarkering.model.LoginCode;

import java.time.Instant;
import java.util.Optional;

@Repository
interface LoginCodeRepo extends JpaRepository<LoginCode, Long> {

    Optional<LoginCode> findTopByEmailAndUsedFalseOrderByCreatedAtDesc(String email);

    @Modifying
    @Query("UPDATE LoginCode c SET c.used = true WHERE c.email = :email AND c.used = false")
    void invalidateAllByEmail(String email);

    /** Условный инкремент: блокировка строки сериализует параллельные попытки, лишние получат 0 строк */
    @Modifying
    @Query("UPDATE LoginCode c SET c.attempts = c.attempts + 1 "
            + "WHERE c.id = :id AND c.used = false AND c.attempts < :max")
    int reserveAttempt(@Param("id") Long id, @Param("max") int max);

    @Modifying
    @Query("UPDATE LoginCode c SET c.used = true WHERE c.id = :id AND c.used = false")
    int markUsed(@Param("id") Long id);

    long countByEmailAndCreatedAtAfter(String email, Instant since);

    /**
     * Транзакционная advisory-блокировка на почту, не ждёт: занята — false.
     * Ключ из двух int — пространство namespace не пересекается с блокировками по одному bigint
     */
    @Query(value = "SELECT pg_try_advisory_xact_lock(:namespace, hashtext(:email))", nativeQuery = true)
    boolean tryAdvisoryXactLock(@Param("namespace") int namespace, @Param("email") String email);
}

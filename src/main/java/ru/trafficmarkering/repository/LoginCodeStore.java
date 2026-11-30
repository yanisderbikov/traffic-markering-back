package ru.trafficmarkering.repository;

import ru.trafficmarkering.model.LoginCode;

import java.time.Instant;
import java.util.Optional;

public interface LoginCodeStore {

    Optional<LoginCode> getLatestActive(String email);

    LoginCode save(LoginCode code);

    void invalidateAll(String email);

    /**
     * Списывает одну попытку ввода в собственной транзакции: ответ «неверный код» откатывает
     * транзакцию вызывающего, а списанная попытка должна остаться.
     * false — попытки кончились или код уже погашен.
     */
    boolean reserveAttempt(Long id);

    /** Гасит код; false — его уже погасил параллельный запрос с тем же кодом */
    boolean markUsed(Long id);

    /** Сколько кодов выпущено на почту начиная с since — для лимита писем */
    long countIssuedSince(String email, Instant since);
}

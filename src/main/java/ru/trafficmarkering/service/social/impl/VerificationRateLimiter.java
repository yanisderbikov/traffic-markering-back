package ru.trafficmarkering.service.social.impl;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Лимит проверок профиля на креатора. Каждая проверка — платный запрос к ScrapeCreators длиной
 * до 45 секунд: без лимита один скрипт выжигает кредиты, и на 402 встаёт проверка роликов у всех.
 * Счётчик живёт в памяти экземпляра — для одного инстанса этого достаточно.
 */
@Component
class VerificationRateLimiter {

    static final int PER_MINUTE = 10;
    static final int PER_DAY = 60;

    private static final Duration MINUTE = Duration.ofMinutes(1);
    private static final Duration DAY = Duration.ofDays(1);

    private final Clock clock;
    private final Map<Long, Deque<Instant>> calls = new ConcurrentHashMap<>();

    VerificationRateLimiter() {
        this(Clock.systemUTC());
    }

    VerificationRateLimiter(Clock clock) {
        this.clock = clock;
    }

    void acquire(Long userId) {
        Instant now = clock.instant();
        boolean[] allowed = {false};
        calls.compute(userId, (id, history) -> {
            Deque<Instant> recent = history != null ? history : new ArrayDeque<>();
            while (!recent.isEmpty() && !recent.peekFirst().isAfter(now.minus(DAY))) {
                recent.pollFirst();
            }
            long lastMinute = recent.stream().filter(at -> at.isAfter(now.minus(MINUTE))).count();
            if (lastMinute < PER_MINUTE && recent.size() < PER_DAY) {
                recent.addLast(now);
                allowed[0] = true;
            }
            return recent;
        });
        if (!allowed[0]) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Слишком много проверок профиля подряд, попробуйте позже");
        }
    }
}

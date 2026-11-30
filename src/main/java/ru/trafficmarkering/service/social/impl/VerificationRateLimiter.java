package ru.trafficmarkering.service.social.impl;

import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Лимит платных проверок через ScrapeCreators, которые запускает сам креатор: проверка профиля
 * при привязке и проверка владельца ролика при расчёте работы и подаче. Без лимита один скрипт
 * выжигает кредиты, и на 402 встают проверки у всех.
 * <p>
 * У каждого вида проверки свой лимит на креатора, а сверху — общий суточный потолок на все
 * проверки всех креаторов: регистрация бесплатная, и лимит на одного умножается на число аккаунтов.
 * Счётчики живут в памяти экземпляра — для одного инстанса этого достаточно.
 */
@Component
@Log4j2
class VerificationRateLimiter {

    enum Kind {
        PROFILE(10, 60, "Слишком много проверок профиля подряд, попробуйте позже"),
        VIDEO(10, 100, "Слишком много проверок роликов подряд, попробуйте позже");

        final int perMinute;
        final int perDay;
        final String message;

        Kind(int perMinute, int perDay, String message) {
            this.perMinute = perMinute;
            this.perDay = perDay;
            this.message = message;
        }
    }

    static final int DEFAULT_DAILY_TOTAL = 3000;

    private static final Duration MINUTE = Duration.ofMinutes(1);
    private static final Duration DAY = Duration.ofDays(1);

    private record Key(Kind kind, Long userId) {
    }

    private final Clock clock;
    private final int dailyTotal;
    private final Map<Key, Deque<Instant>> calls = new HashMap<>();
    private final Deque<Instant> allCalls = new ArrayDeque<>();
    private boolean dailyTotalReported;

    @Autowired
    VerificationRateLimiter(@Value("${social.scrape.daily-check-limit:" + DEFAULT_DAILY_TOTAL + "}") int dailyTotal) {
        this(Clock.systemUTC(), dailyTotal);
    }

    VerificationRateLimiter(Clock clock, int dailyTotal) {
        this.clock = clock;
        this.dailyTotal = dailyTotal;
    }

    /** Проверка профиля при привязке по коду. */
    void acquireProfileCheck(Long userId) {
        acquire(Kind.PROFILE, userId);
    }

    /** Проверка владельца ролика: расчёт работы «по снимку» и подача ролика к отклику. */
    void acquireVideoCheck(Long userId) {
        acquire(Kind.VIDEO, userId);
    }

    /**
     * Все проверки — платные запросы длиной в секунды, поэтому один общий замок не тормозит:
     * так лимит креатора и общий потолок списываются вместе или не списываются вовсе.
     */
    private synchronized void acquire(Kind kind, Long userId) {
        Instant now = clock.instant();
        Instant dayAgo = now.minus(DAY);
        Key key = new Key(kind, userId);
        Deque<Instant> recent = calls.getOrDefault(key, new ArrayDeque<>());
        dropUpTo(recent, dayAgo);
        dropUpTo(allCalls, dayAgo);

        Instant minuteAgo = now.minus(MINUTE);
        long lastMinute = recent.stream().filter(at -> at.isAfter(minuteAgo)).count();
        if (lastMinute >= kind.perMinute || recent.size() >= kind.perDay) {
            keep(key, recent);
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, kind.message);
        }
        if (allCalls.size() >= dailyTotal) {
            keep(key, recent);
            if (!dailyTotalReported) {
                dailyTotalReported = true;
                log.error("Исчерпан общий суточный лимит платных проверок ({}): проверки приостановлены у всех; "
                                + "поднять — SCRAPE_DAILY_CHECK_LIMIT (social.scrape.daily-check-limit)",
                        dailyTotal);
            }
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Сейчас слишком много проверок, попробуйте через пару часов");
        }
        dailyTotalReported = false;
        recent.addLast(now);
        allCalls.addLast(now);
        calls.put(key, recent);
    }

    /** Креаторы без проверок за сутки из памяти уходят: иначе карта растёт с каждым новым аккаунтом. */
    @Scheduled(fixedDelay = 1, initialDelay = 1, timeUnit = TimeUnit.HOURS)
    synchronized void purgeIdle() {
        Instant dayAgo = clock.instant().minus(DAY);
        calls.values().removeIf(history -> {
            dropUpTo(history, dayAgo);
            return history.isEmpty();
        });
        dropUpTo(allCalls, dayAgo);
    }

    synchronized int trackedKeys() {
        return calls.size();
    }

    private void keep(Key key, Deque<Instant> recent) {
        if (recent.isEmpty()) {
            calls.remove(key);
        } else {
            calls.put(key, recent);
        }
    }

    private static void dropUpTo(Deque<Instant> history, Instant bound) {
        while (!history.isEmpty() && !history.peekFirst().isAfter(bound)) {
            history.pollFirst();
        }
    }
}

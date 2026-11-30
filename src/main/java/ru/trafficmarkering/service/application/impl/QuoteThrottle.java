package ru.trafficmarkering.service.application.impl;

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
 * Сколько настоящих расчётов работы креатор может запустить. Каждый такой расчёт — 2–3 платных запроса
 * ScrapeCreators: проверка владения роликом, снимок просмотров, проверка ссылки в профиле. Повтор того же ролика
 * в пределах минуты отдаёт прежний снимок и сюда не попадает. Чередование роликов (A, B, A…) или чужие ссылки
 * (владение проверяется уже за кредит и только потом 403) упираются в этот лимит.
 * <p>
 * Счёт ведётся в памяти процесса, а не в БД: попытка, упавшая на проверке владения, откатила бы запись вместе
 * с транзакцией расчёта, и такие попытки остались бы бесплатными для скрипта. После перезапуска счёт начинается
 * заново — для защиты баланса API от цикла этого достаточно.
 */
@Component
class QuoteThrottle {

    /** Расчёт и одна поправка ролика подряд — нормально, третий за минуту уже похож на цикл */
    static final int PER_MINUTE = 2;
    static final int PER_HOUR = 20;

    private static final Duration MINUTE = Duration.ofMinutes(1);
    private static final Duration HOUR = Duration.ofHours(1);
    /** Креаторы, давно не считавшие работы, держат в памяти свои отметки; чистим их, когда таких много */
    private static final int SWEEP_ABOVE = 10_000;

    private final Map<Long, Deque<Instant>> attempts = new ConcurrentHashMap<>();
    private final Clock clock;

    QuoteThrottle() {
        this(Clock.systemUTC());
    }

    QuoteThrottle(Clock clock) {
        this.clock = clock;
    }

    /** Засчитывает расчёт со скрейпом или отвечает 429, если креатор исчерпал лимит. */
    void acquire(Long userId) {
        Instant now = clock.instant();
        if (attempts.size() > SWEEP_ABOVE) {
            // Под той же блокировкой записи, что и compute ниже: очередь отметок не потокобезопасна
            for (Long id : attempts.keySet()) {
                attempts.computeIfPresent(id, (key, times) -> stale(times, now) ? null : times);
            }
        }
        String[] refusal = new String[1];
        attempts.compute(userId, (id, times) -> {
            Deque<Instant> recent = times != null ? times : new ArrayDeque<>();
            while (!recent.isEmpty() && !recent.peekFirst().isAfter(now.minus(HOUR))) {
                recent.pollFirst();
            }
            long lastMinute = recent.stream().filter(at -> at.isAfter(now.minus(MINUTE))).count();
            if (lastMinute >= PER_MINUTE) {
                refusal[0] = "Слишком много расчётов подряд: подождите минуту и рассчитайте работу снова";
            } else if (recent.size() >= PER_HOUR) {
                refusal[0] = "За час сделано " + PER_HOUR + " расчётов — это предел, попробуйте позже";
            } else {
                recent.addLast(now);
            }
            return recent.isEmpty() ? null : recent;
        });
        if (refusal[0] != null) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, refusal[0]);
        }
    }

    private static boolean stale(Deque<Instant> times, Instant now) {
        Instant last = times.peekLast();
        return last == null || !last.isAfter(now.minus(HOUR));
    }
}

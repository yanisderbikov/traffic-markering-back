package ru.trafficmarkering.service.auth.impl;

import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongFunction;
import java.util.function.Supplier;

/**
 * Лимиты входа по адресу клиента. Лимиты по самой почте (кулдаун, писем в час, попыток на код) общие для всех,
 * и посторонний, зная только адрес почты, выбирал их за хозяина: запрашивал коды до часового лимита и сжигал
 * попытки последнего. Здесь каждый адрес клиента тратит свою квоту — на эту почту и на все почты вместе,
 * поэтому чужие запросы не отнимают у хозяина ни писем, ни попыток.
 * Счётчики в памяти инстанса: рестарт их обнуляет, при нескольких репликах у каждой свои.
 */
@Component
@Log4j2
class AuthRateLimiter {

    static final Duration WINDOW = Duration.ofHours(1);
    /** Писем с кодом на одну почту с одного адреса за окно */
    static final int CODES_PER_EMAIL_AND_IP = 5;
    /** Писем с кодом с одного адреса на любые почты за окно */
    static final int CODES_PER_IP = 20;
    /** Неудачных вводов кода для одной почты с одного адреса: хватает сжечь код опечатками и ввести следующий */
    static final int FAILURES_PER_EMAIL_AND_IP = 10;
    /** Неудачных вводов кода с одного адреса по всем почтам */
    static final int FAILURES_PER_IP = 30;

    private final Supplier<String> clientIp;
    private final Clock clock;
    private final SlidingWindow codesPerIp = new SlidingWindow(CODES_PER_IP, WINDOW);
    private final SlidingWindow codesPerEmailAndIp = new SlidingWindow(CODES_PER_EMAIL_AND_IP, WINDOW);
    private final SlidingWindow failuresPerIp = new SlidingWindow(FAILURES_PER_IP, WINDOW);
    private final SlidingWindow failuresPerEmailAndIp = new SlidingWindow(FAILURES_PER_EMAIL_AND_IP, WINDOW);

    @Autowired
    AuthRateLimiter() {
        this(ClientIp::current, Clock.systemUTC());
    }

    AuthRateLimiter(Supplier<String> clientIp, Clock clock) {
        this.clientIp = clientIp;
        this.clock = clock;
    }

    /** Слот на отправку письма с кодом; 429, если адрес выбрал квоту. Письмо не ушло — release */
    Permit acquireCode(String email) {
        return acquire(email, codesPerIp, codesPerEmailAndIp,
                wait -> "С вашего адреса слишком часто запрашивают коды. Попробуйте через " + wait + " мин.",
                wait -> "Код на эту почту уже запрашивали с вашего адреса " + CODES_PER_EMAIL_AND_IP
                        + " раз за час. Проверьте папку «Спам» или попробуйте через " + wait + " мин.");
    }

    /**
     * Слот на неудачный ввод кода: занимается до проверки, чтобы залп с одного адреса не проскочил лимит
     * и чтобы заблокированный адрес не сжигал попытки кода. Код подошёл — release.
     */
    Permit acquireVerifyFailure(String email) {
        LongFunction<String> message =
                wait -> "Слишком много неудачных попыток ввода кода. Попробуйте через " + wait + " мин.";
        return acquire(email, failuresPerIp, failuresPerEmailAndIp, message, message);
    }

    private Permit acquire(String email, SlidingWindow perIp, SlidingWindow perEmailAndIp,
                           LongFunction<String> ipMessage, LongFunction<String> emailMessage) {
        String ip = clientIp.get();
        if (ip == null) {
            return Permit.NONE;
        }
        Instant now = clock.instant();
        Duration ipWait = perIp.tryAcquire(ip, now);
        if (ipWait != null) {
            // Видно в логе, если «адрес клиента» на деле общий: например, BACKEND_URL гейтвея смотрит на публичный
            // адрес бэка, и все запросы приходят с egress-IP прокси — тогда лимит по адресу отказывает всем
            log.warn("Вход по почте: лимит по адресу {} выбран", ip);
            throw tooMany(ipMessage.apply(minutes(ipWait)));
        }
        String pair = ip + ' ' + email;
        Duration pairWait = perEmailAndIp.tryAcquire(pair, now);
        if (pairWait != null) {
            perIp.release(ip, now);
            throw tooMany(emailMessage.apply(minutes(pairWait)));
        }
        AtomicBoolean released = new AtomicBoolean();
        return () -> {
            if (released.compareAndSet(false, true)) {
                perIp.release(ip, now);
                perEmailAndIp.release(pair, now);
            }
        };
    }

    private static long minutes(Duration wait) {
        return Math.max(1, (wait.toSeconds() + 59) / 60);
    }

    private static ResponseStatusException tooMany(String message) {
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, message);
    }

    /** Выбрасывает истёкшие счётчики: иначе карта копила бы каждый адрес и почту, что когда-либо приходили */
    @Scheduled(fixedDelay = 10, initialDelay = 10, timeUnit = TimeUnit.MINUTES)
    void sweep() {
        Instant now = clock.instant();
        codesPerIp.sweep(now);
        codesPerEmailAndIp.sweep(now);
        failuresPerIp.sweep(now);
        failuresPerEmailAndIp.sweep(now);
    }

    int trackedKeys() {
        return codesPerIp.size() + codesPerEmailAndIp.size() + failuresPerIp.size() + failuresPerEmailAndIp.size();
    }

    @FunctionalInterface
    interface Permit {
        Permit NONE = () -> {
        };

        /** Вернуть слот: действие не состоялось и в лимит не идёт. Повторный вызов ничего не делает */
        void release();
    }

    /** Скользящее окно: не больше limit отметок за window на ключ. Очередь ключа меняется только внутри compute */
    static final class SlidingWindow {

        private final int limit;
        private final Duration window;
        private final ConcurrentHashMap<String, ArrayDeque<Instant>> hits = new ConcurrentHashMap<>();

        SlidingWindow(int limit, Duration window) {
            this.limit = limit;
            this.window = window;
        }

        /** null — слот занят; иначе сколько ждать до освобождения старейшего */
        Duration tryAcquire(String key, Instant now) {
            Duration[] wait = new Duration[1];
            hits.compute(key, (k, queue) -> {
                ArrayDeque<Instant> q = queue == null ? new ArrayDeque<>() : queue;
                prune(q, now);
                if (q.size() < limit) {
                    q.addLast(now);
                } else {
                    wait[0] = Duration.between(now, q.peekFirst().plus(window));
                }
                return q.isEmpty() ? null : q;
            });
            return wait[0];
        }

        void release(String key, Instant at) {
            hits.computeIfPresent(key, (k, q) -> {
                q.removeLastOccurrence(at);
                return q.isEmpty() ? null : q;
            });
        }

        void sweep(Instant now) {
            for (String key : hits.keySet()) {
                hits.computeIfPresent(key, (k, q) -> {
                    prune(q, now);
                    return q.isEmpty() ? null : q;
                });
            }
        }

        int size() {
            return hits.size();
        }

        private void prune(ArrayDeque<Instant> q, Instant now) {
            Instant from = now.minus(window);
            while (!q.isEmpty() && !q.peekFirst().isAfter(from)) {
                q.pollFirst();
            }
        }
    }
}

package ru.trafficmarkering.service.auth.impl;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthRateLimiterTest {

    private static final String VICTIM = "victim@traffic.ru";
    private static final String ATTACKER_IP = "203.0.113.7";
    private static final String VICTIM_IP = "198.51.100.4";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-01T10:00:00Z"));
    private String ip = ATTACKER_IP;
    private final AuthRateLimiter limiter = new AuthRateLimiter(() -> ip, clock);

    @Test
    void strangerSpendsOwnQuotaForEmailNotOwners() {
        for (int i = 0; i < AuthRateLimiter.CODES_PER_EMAIL_AND_IP; i++) {
            limiter.acquireCode(VICTIM);
        }

        assertThatThrownBy(() -> limiter.acquireCode(VICTIM))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("с вашего адреса")
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        // Хозяин почты со своего адреса квоту не потерял
        ip = VICTIM_IP;
        for (int i = 0; i < AuthRateLimiter.CODES_PER_EMAIL_AND_IP; i++) {
            limiter.acquireCode(VICTIM);
        }
    }

    @Test
    void oneAddressCannotMailTooManyMailboxes() {
        for (int i = 0; i < AuthRateLimiter.CODES_PER_IP; i++) {
            limiter.acquireCode("user" + i + "@traffic.ru");
        }

        assertThatThrownBy(() -> limiter.acquireCode("one-more@traffic.ru"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("слишком часто");

        ip = VICTIM_IP;
        limiter.acquireCode("one-more@traffic.ru");
    }

    @Test
    void verifyFailuresAreLimitedPerEmailAndPerAddress() {
        for (int i = 0; i < AuthRateLimiter.FAILURES_PER_EMAIL_AND_IP; i++) {
            limiter.acquireVerifyFailure(VICTIM);
        }
        assertThatThrownBy(() -> limiter.acquireVerifyFailure(VICTIM))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("неудачных попыток");

        // По другим почтам с того же адреса — до общего лимита адреса
        int left = AuthRateLimiter.FAILURES_PER_IP - AuthRateLimiter.FAILURES_PER_EMAIL_AND_IP;
        for (int i = 0; i < left; i++) {
            limiter.acquireVerifyFailure("user" + i + "@traffic.ru");
        }
        assertThatThrownBy(() -> limiter.acquireVerifyFailure("fresh@traffic.ru"))
                .isInstanceOf(ResponseStatusException.class);

        ip = VICTIM_IP;
        limiter.acquireVerifyFailure(VICTIM);
    }

    @Test
    void windowSlidesAndMessageSaysHowLongToWait() {
        for (int i = 0; i < AuthRateLimiter.CODES_PER_EMAIL_AND_IP; i++) {
            limiter.acquireCode(VICTIM);
        }
        assertThatThrownBy(() -> limiter.acquireCode(VICTIM)).hasMessageContaining("через 60 мин.");

        clock.advance(Duration.ofMinutes(45));
        assertThatThrownBy(() -> limiter.acquireCode(VICTIM)).hasMessageContaining("через 15 мин.");

        clock.advance(Duration.ofMinutes(15).plusSeconds(1));
        limiter.acquireCode(VICTIM);
    }

    @Test
    void releasedSlotDoesNotCountAndDoubleReleaseFreesNothingExtra() {
        for (int i = 0; i < 10; i++) {
            limiter.acquireCode(VICTIM).release();
        }
        AuthRateLimiter.Permit permit = limiter.acquireCode(VICTIM);
        permit.release();
        permit.release();
        for (int i = 0; i < AuthRateLimiter.CODES_PER_EMAIL_AND_IP; i++) {
            limiter.acquireCode(VICTIM);
        }

        assertThatThrownBy(() -> limiter.acquireCode(VICTIM)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void rejectedPairDoesNotSpendAddressQuota() {
        for (int i = 0; i < AuthRateLimiter.CODES_PER_EMAIL_AND_IP; i++) {
            limiter.acquireCode(VICTIM);
        }
        for (int i = 0; i < 50; i++) {
            assertThatThrownBy(() -> limiter.acquireCode(VICTIM)).isInstanceOf(ResponseStatusException.class);
        }

        int left = AuthRateLimiter.CODES_PER_IP - AuthRateLimiter.CODES_PER_EMAIL_AND_IP;
        for (int i = 0; i < left; i++) {
            limiter.acquireCode("user" + i + "@traffic.ru");
        }
    }

    @Test
    void parallelBurstFromOneAddressCannotPassLimit() throws Exception {
        int threads = 32;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger passed = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        limiter.acquireCode(VICTIM);
                        passed.incrementAndGet();
                    } catch (ResponseStatusException ignored) {
                        // лимит
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(passed.get()).isEqualTo(AuthRateLimiter.CODES_PER_EMAIL_AND_IP);
    }

    @Test
    void unknownAddressIsNotLimitedHere() {
        // Адрес не определён — не сваливаем всех клиентов в одну квоту, остаются лимиты по почте в базе
        ip = null;
        for (int i = 0; i < AuthRateLimiter.CODES_PER_IP + 5; i++) {
            limiter.acquireCode(VICTIM);
            limiter.acquireVerifyFailure(VICTIM);
        }
        assertThat(limiter.trackedKeys()).isZero();
    }

    @Test
    void sweepForgetsExpiredCounters() {
        limiter.acquireCode(VICTIM);
        limiter.acquireVerifyFailure(VICTIM);
        assertThat(limiter.trackedKeys()).isEqualTo(4);

        clock.advance(AuthRateLimiter.WINDOW.plusSeconds(1));
        limiter.sweep();

        assertThat(limiter.trackedKeys()).isZero();
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        synchronized void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public synchronized Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }
    }
}

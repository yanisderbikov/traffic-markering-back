package ru.trafficmarkering.service.social.impl;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VerificationRateLimiterTest {

    private final MovingClock clock = new MovingClock(Instant.parse("2026-11-01T10:00:00Z"));
    private final VerificationRateLimiter limiter = new VerificationRateLimiter(clock);

    @Test
    void minuteLimitResetsAfterMinute() {
        for (int i = 0; i < VerificationRateLimiter.PER_MINUTE; i++) {
            limiter.acquire(1L);
        }
        assertTooMany(1L);
        assertThatCode(() -> limiter.acquire(2L)).doesNotThrowAnyException();

        clock.advance(Duration.ofMinutes(1).plusSeconds(1));
        assertThatCode(() -> limiter.acquire(1L)).doesNotThrowAnyException();
    }

    @Test
    void dailyLimitHoldsUntilDayPasses() {
        for (int i = 0; i < VerificationRateLimiter.PER_DAY; i++) {
            limiter.acquire(1L);
            clock.advance(Duration.ofMinutes(2));
        }
        assertTooMany(1L);

        clock.advance(Duration.ofDays(1));
        assertThatCode(() -> limiter.acquire(1L)).doesNotThrowAnyException();
    }

    private void assertTooMany(Long userId) {
        assertThatThrownBy(() -> limiter.acquire(userId))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS));
    }

    private static final class MovingClock extends Clock {

        private Instant now;

        MovingClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}

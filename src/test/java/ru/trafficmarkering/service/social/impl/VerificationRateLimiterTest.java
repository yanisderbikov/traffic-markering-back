package ru.trafficmarkering.service.social.impl;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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

    private static final int DAILY_TOTAL = 25;
    private static final int PROFILE_PER_MINUTE = VerificationRateLimiter.Kind.PROFILE.perMinute;
    private static final int PROFILE_PER_DAY = VerificationRateLimiter.Kind.PROFILE.perDay;

    private final MovingClock clock = new MovingClock(Instant.parse("2026-11-01T10:00:00Z"));
    private final VerificationRateLimiter limiter = new VerificationRateLimiter(clock, 1_000);

    @Test
    void minuteLimitResetsAfterMinute() {
        for (int i = 0; i < PROFILE_PER_MINUTE; i++) {
            limiter.acquireProfileCheck(1L);
        }
        assertTooMany(() -> limiter.acquireProfileCheck(1L));
        assertThatCode(() -> limiter.acquireProfileCheck(2L)).doesNotThrowAnyException();

        clock.advance(Duration.ofMinutes(1).plusSeconds(1));
        assertThatCode(() -> limiter.acquireProfileCheck(1L)).doesNotThrowAnyException();
    }

    @Test
    void dailyLimitHoldsUntilDayPasses() {
        for (int i = 0; i < PROFILE_PER_DAY; i++) {
            limiter.acquireProfileCheck(1L);
            clock.advance(Duration.ofMinutes(2));
        }
        assertTooMany(() -> limiter.acquireProfileCheck(1L));

        clock.advance(Duration.ofDays(1));
        assertThatCode(() -> limiter.acquireProfileCheck(1L)).doesNotThrowAnyException();
    }

    /** Проверки роликов при расчёте считаются отдельно: исчерпанный лимит профиля их не блокирует. */
    @Test
    void videoChecksHaveTheirOwnBucket() {
        for (int i = 0; i < PROFILE_PER_MINUTE; i++) {
            limiter.acquireProfileCheck(1L);
        }
        assertTooMany(() -> limiter.acquireProfileCheck(1L));

        for (int i = 0; i < VerificationRateLimiter.Kind.VIDEO.perMinute; i++) {
            limiter.acquireVideoCheck(1L);
        }
        assertTooMany(() -> limiter.acquireVideoCheck(1L));
    }

    /** Регистрация бесплатная: общий потолок держит, сколько бы аккаунтов ни завели. */
    @Test
    void dailyTotalCapsAllCreatorsTogether() {
        VerificationRateLimiter capped = new VerificationRateLimiter(clock, DAILY_TOTAL);
        for (long user = 1; user <= DAILY_TOTAL; user++) {
            if (user % 2 == 0) {
                capped.acquireVideoCheck(user);
            } else {
                capped.acquireProfileCheck(user);
            }
        }

        assertTooMany(() -> capped.acquireProfileCheck(1_000L));
        assertTooMany(() -> capped.acquireVideoCheck(1_001L));

        clock.advance(Duration.ofDays(1).plusSeconds(1));
        assertThatCode(() -> capped.acquireVideoCheck(1_000L)).doesNotThrowAnyException();
    }

    /** Отказ по общему потолку не списывает лимит креатора. */
    @Test
    void rejectedByDailyTotalDoesNotSpendCreatorLimit() {
        VerificationRateLimiter capped = new VerificationRateLimiter(clock, 1);
        capped.acquireProfileCheck(1L);
        for (int i = 0; i < PROFILE_PER_MINUTE; i++) {
            assertTooMany(() -> capped.acquireProfileCheck(2L));
        }
        assertThat(capped.trackedKeys()).isEqualTo(1);

        clock.advance(Duration.ofDays(1).plusSeconds(1));
        assertThatCode(() -> capped.acquireProfileCheck(2L)).doesNotThrowAnyException();
    }

    /** Креаторы без проверок за сутки уходят из памяти: карта не растёт с каждым аккаунтом. */
    @Test
    void idleCreatorsArePurged() {
        limiter.acquireProfileCheck(1L);
        limiter.acquireVideoCheck(2L);
        clock.advance(Duration.ofHours(12));
        limiter.acquireProfileCheck(3L);
        assertThat(limiter.trackedKeys()).isEqualTo(3);

        clock.advance(Duration.ofHours(13));
        limiter.purgeIdle();

        assertThat(limiter.trackedKeys()).isEqualTo(1);
    }

    private static void assertTooMany(ThrowingCallable call) {
        assertThatThrownBy(call)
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

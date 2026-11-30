package ru.trafficmarkering.service.application.impl;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class QuoteThrottleTest {

    private Instant now = Instant.parse("2026-12-01T12:00:00Z");
    private final QuoteThrottle throttle = new QuoteThrottle(new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    });

    @Test
    void twoPerMinute_thenWait() {
        throttle.acquire(1L);
        throttle.acquire(1L);

        ResponseStatusException third = assertThrows(ResponseStatusException.class, () -> throttle.acquire(1L));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, third.getStatusCode());
        assertThat(third.getReason()).contains("подождите минуту");

        assertDoesNotThrow(() -> throttle.acquire(2L), "лимит у каждого креатора свой");

        now = now.plus(Duration.ofMinutes(1)).plusSeconds(1);
        assertDoesNotThrow(() -> throttle.acquire(1L));
    }

    @Test
    void refusedAttemptsDoNotEatTheLimit() {
        throttle.acquire(1L);
        throttle.acquire(1L);
        for (int i = 0; i < 10; i++) {
            assertThrows(ResponseStatusException.class, () -> throttle.acquire(1L));
        }

        now = now.plus(Duration.ofSeconds(61));
        assertDoesNotThrow(() -> throttle.acquire(1L));
    }

    @Test
    void hourlyCap() {
        for (int i = 0; i < QuoteThrottle.PER_HOUR; i++) {
            throttle.acquire(1L);
            now = now.plus(Duration.ofSeconds(31));
        }

        ResponseStatusException capped = assertThrows(ResponseStatusException.class, () -> throttle.acquire(1L));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, capped.getStatusCode());
        assertThat(capped.getReason()).contains("За час");

        now = now.plus(Duration.ofHours(1));
        assertDoesNotThrow(() -> throttle.acquire(1L));
    }
}

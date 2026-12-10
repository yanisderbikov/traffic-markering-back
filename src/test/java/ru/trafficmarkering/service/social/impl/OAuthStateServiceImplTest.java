package ru.trafficmarkering.service.social.impl;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.application.Platform;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Подписанный state для OAuth: по нему callback узнаёт креатора без заголовка авторизации */
class OAuthStateServiceImplTest {

    private static final String SECRET = "state-secret-state-secret-state-secret-0123456789";
    private static final SecretKey KEY = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));

    private final OAuthStateServiceImpl service = new OAuthStateServiceImpl(SECRET);

    @Test
    void issuedStateVerifiesBackToUser() {
        String state = service.issue(42L, Platform.TIKTOK);

        assertThat(service.verify(state, Platform.TIKTOK)).isEqualTo(42L);
        assertThat(service.issue(42L, Platform.TIKTOK)).isNotEqualTo(state);
    }

    @Test
    void stateOfAnotherPlatformIsRejected() {
        String state = service.issue(42L, Platform.TIKTOK);

        assertBadRequest(() -> service.verify(state, Platform.INSTAGRAM), "Некорректный параметр state");
    }

    @Test
    void missingStateIsRejected() {
        assertBadRequest(() -> service.verify(null, Platform.TIKTOK), "Не передан параметр state");
        assertBadRequest(() -> service.verify("  ", Platform.TIKTOK), "Не передан параметр state");
    }

    @Test
    void forgedOrGarbageStateIsRejected() {
        String foreign = new OAuthStateServiceImpl("another-secret-another-secret-another-secret-01")
                .issue(42L, Platform.TIKTOK);

        assertBadRequest(() -> service.verify(foreign, Platform.TIKTOK), "устарела");
        assertBadRequest(() -> service.verify("not-a-jwt", Platform.TIKTOK), "устарела");
    }

    @Test
    void expiredStateIsRejected() {
        String expired = Jwts.builder().subject("42").claim("typ", "social_state").claim("platform", "TIKTOK")
                .expiration(new Date(System.currentTimeMillis() - 60_000)).signWith(KEY).compact();

        assertBadRequest(() -> service.verify(expired, Platform.TIKTOK), "устарела");
    }

    @Test
    void ordinaryJwtWithSameKeyIsNotAState() {
        String loginToken = Jwts.builder().subject("42").claim("platform", "TIKTOK").signWith(KEY).compact();

        assertBadRequest(() -> service.verify(loginToken, Platform.TIKTOK), "Некорректный параметр state");
    }

    @Test
    void nonNumericSubjectIsRejected() {
        String state = Jwts.builder().subject("admin@x").claim("typ", "social_state").claim("platform", "TIKTOK")
                .signWith(KEY).compact();

        assertBadRequest(() -> service.verify(state, Platform.TIKTOK), "Некорректный параметр state");
    }

    private static void assertBadRequest(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String reason) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ResponseStatusException.class, e -> {
            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(e.getReason()).contains(reason);
        });
    }
}

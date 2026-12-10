package ru.trafficmarkering.service.auth.impl;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.trafficmarkering.model.Role;

import java.nio.charset.StandardCharsets;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;

class JwtTokenServiceImplTest {

    private static final String SECRET = "0123456789abcdef0123456789abcdef-test-secret";
    private final JwtTokenServiceImpl service = new JwtTokenServiceImpl(SECRET, 3600, "svc");

    @Test
    @DisplayName("Токен содержит логин, роль и обрезанное имя")
    void roundTrip() {
        String token = service.createToken("a@x.ru", Role.CREATOR, "  Аня  ");

        assertThat(service.isValid(token)).isTrue();
        assertThat(service.getUsername(token)).isEqualTo("a@x.ru");
        assertThat(service.getRole(token)).isEqualTo(Role.CREATOR);
        String name = Jwts.parser().verifyWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8))).build()
                .parseSignedClaims(token).getPayload().get("name", String.class);
        assertThat(name).isEqualTo("Аня");
    }

    @Test
    @DisplayName("Пустое имя в токен не кладётся")
    void blankNameOmitted() {
        String token = service.createToken("a@x.ru", Role.CUSTOMER, " ");
        assertThat(Jwts.parser().verifyWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8))).build()
                .parseSignedClaims(token).getPayload().get("name")).isNull();
    }

    @Test
    @DisplayName("Чужая подпись, мусор и просроченный токен невалидны")
    void invalidTokens() {
        JwtTokenServiceImpl other = new JwtTokenServiceImpl("another-secret-another-secret-another-1234", 3600, "svc");
        assertThat(service.isValid(other.createToken("a@x.ru", Role.ADMIN, null))).isFalse();
        assertThat(service.isValid("not.a.jwt")).isFalse();

        String expired = Jwts.builder().subject("a@x.ru").claim("role", "ADMIN")
                .expiration(new Date(0))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8))).compact();
        assertThat(service.isValid(expired)).isFalse();
    }

    @Test
    @DisplayName("Токен без роли даёт null")
    void tokenWithoutRole() {
        String token = Jwts.builder().subject("a@x.ru")
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8))).compact();
        assertThat(service.getRole(token)).isNull();
    }

    @Test
    @DisplayName("Роль, которой больше нет, даёт null, а не исключение: старый токен — просто анонимный запрос")
    void tokenWithUnknownRole() {
        String token = Jwts.builder().subject("a@x.ru").claim("role", "MARKETING_LEAD")
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8))).compact();
        assertThat(service.isValid(token)).isTrue();
        assertThat(service.getRole(token)).isNull();
    }

    @Test
    @DisplayName("Сервисный секрет: совпадение строго; не настроен — доступа нет ни у кого")
    void serviceToken() {
        assertThat(service.isServiceToken("svc")).isTrue();
        assertThat(service.isServiceToken("svc2")).isFalse();
        assertThat(service.isServiceToken(null)).isFalse();
        assertThat(new JwtTokenServiceImpl(SECRET, 60, "").isServiceToken("")).isFalse();
        assertThat(new JwtTokenServiceImpl(SECRET, 60, null).isServiceToken(null)).isFalse();
    }
}

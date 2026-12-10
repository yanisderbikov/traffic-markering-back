package ru.trafficmarkering.it;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.service.social.SocialTokenService;
import ru.trafficmarkering.util.TokenCipher;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Привязка соцсетей глазами креатора. В профиле бизнес-тестов флаг ScrapeCreators выключен
 * и ключи OAuth площадок пустые: работает режим OAUTH, но ни одна площадка не настроена.
 */
class SocialAccountBusinessTest extends BusinessTest {

    @Autowired
    private TokenCipher tokenCipher;

    @Autowired
    private SocialTokenService socialTokenService;

    private record Creator(String token, long id) {
    }

    private Creator newCreator(String prefix) {
        String email = uniqueEmail(prefix);
        String token = register(email, "Креатор", Role.CREATOR, null);
        Long id = jdbc.queryForObject("select id from users where username = ?", Long.class, email);
        return new Creator(token, id);
    }

    /** Аккаунт, привязанный через OAuth, прямо в базе: настоящая площадка в тестах недоступна */
    private UUID linkAccount(long userId, Platform platform, String username, String accessToken, Instant expiresAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into social_account (id, user_id, platform, external_id, username, followers, "
                        + "access_token, token_expires_at, status, link_method, connected_at) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', 'OAUTH', now())",
                id, userId, platform.name(), "ext-" + id, username, 1500L,
                tokenCipher.encrypt(accessToken), expiresAt == null ? null : Timestamp.from(expiresAt));
        return id;
    }

    private String statusOf(UUID accountId) {
        return jdbc.queryForObject("select status from social_account where id = ?", String.class, accountId);
    }

    @Test
    void modeIsOauthButUnavailableWithoutKeys() {
        getAs(creator(), "/api/social/mode")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("OAUTH"))
                .andExpect(jsonPath("$.available").value(false));
    }

    @Test
    void creatorSeesOnlyOwnLinkedAccounts() {
        Creator anya = newCreator("social-anya");
        Creator boris = newCreator("social-boris");
        UUID tiktok = linkAccount(anya.id(), Platform.TIKTOK, "anya.dance", "tok", null);

        JsonNode list = read(getAs(anya.token(), "/api/social/accounts").andExpect(status().isOk()));
        assertThat(list).hasSize(1);
        assertThat(list.get(0).get("id").asText()).isEqualTo(tiktok.toString());
        assertThat(list.get(0).get("platform").asText()).isEqualTo("TIKTOK");
        assertThat(list.get(0).get("username").asText()).isEqualTo("anya.dance");
        assertThat(list.get(0).get("followers").asLong()).isEqualTo(1500L);
        assertThat(list.get(0).get("linkMethod").asText()).isEqualTo("OAUTH");
        assertThat(list.get(0).has("accessToken")).isFalse();

        getAs(boris.token(), "/api/social/accounts")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void customerHasNoSocialAccounts() {
        getAs(customer(), "/api/social/accounts").andExpect(status().isForbidden());
        getAs(null, "/api/social/accounts").andExpect(status().is4xxClientError());
    }

    @Test
    void linkingStartsOnlyForConfiguredPlatform() {
        String token = creator();

        postAs(token, null, "/api/social/{platform}/authorize", "tiktok")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("Подключение площадки ещё не настроено, напишите в поддержку"));
        postAs(token, null, "/api/social/{platform}/authorize", "vk")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Площадка не поддерживается"));
    }

    @Test
    void codeVerificationIsClosedInOauthMode() {
        String token = creator();

        postAs(token, Map.of("account", "@anya"), "/api/social/{platform}/verification", "tiktok")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value(
                        "Привязка по коду выключена: подключите аккаунт через вход на площадке"));
        postAs(token, Map.of("account", "@anya"), "/api/social/{platform}/verification/confirm", "instagram")
                .andExpect(status().isNotFound());
        postAs(token, Map.of("account", " "), "/api/social/{platform}/verification", "tiktok")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Укажите ник или ссылку на профиль"));
    }

    @Test
    void callbackAlwaysReturnsBrowserToProfile() {
        // Ручка открыта: браузер приходит с площадки без заголовка авторизации
        call(get("/api/social/callback/{platform}", "tiktok").param("error", "access_denied"), null, null)
                .andExpect(status().isFound())
                .andExpect(header().string("Location",
                        "http://localhost:3000/app/profile?social=tiktok&status=denied"));

        String location = call(get("/api/social/callback/{platform}", "youtube")
                .param("code", "c").param("state", "s"), null, null)
                .andExpect(status().isFound())
                .result().getResponse().getHeader("Location");
        assertThat(location).startsWith("http://localhost:3000/app/profile?social=youtube&status=error&message=");
    }

    @Test
    void creatorUnlinksOwnAccountButNotForeign() {
        Creator owner = newCreator("social-owner");
        Creator stranger = newCreator("social-stranger");
        UUID first = linkAccount(owner.id(), Platform.INSTAGRAM, "owner.reels", "a", null);
        UUID second = linkAccount(owner.id(), Platform.YOUTUBE_SHORTS, "owner.shorts", "b", null);

        deleteAs(stranger.token(), "/api/social/accounts/{id}", first)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Это чужой аккаунт"));
        deleteAs(owner.token(), "/api/social/accounts/{id}", UUID.randomUUID())
                .andExpect(status().isNotFound());

        deleteAs(owner.token(), "/api/social/accounts/{id}", first).andExpect(status().isNoContent());

        JsonNode left = read(getAs(owner.token(), "/api/social/accounts").andExpect(status().isOk()));
        assertThat(left).hasSize(1);
        assertThat(left.get(0).get("id").asText()).isEqualTo(second.toString());
    }

    @Test
    void adminUnlinksAnyCreatorsAccount() {
        Creator owner = newCreator("social-victim");
        UUID account = linkAccount(owner.id(), Platform.TIKTOK, "victim", "t", null);

        deleteAs(staff(Role.ADMIN), "/api/social/accounts/{id}", account).andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("select count(*) from social_account where id = ?", Integer.class, account))
                .isZero();
    }

    @Test
    void storedTokenIsDecryptedForViewsAndDeadOneMarksAccountExpired() {
        Creator alive = newCreator("social-alive");
        UUID good = linkAccount(alive.id(), Platform.TIKTOK, "alive", "plain-token",
                Instant.now().plusSeconds(86_400));

        assertThat(socialTokenService.accessToken(alive.id(), Platform.TIKTOK)).contains("plain-token");
        assertThat(statusOf(good)).isEqualTo("ACTIVE");

        // Токен истёк, а обновить нечем — TikTok в тестах не настроен: креатору нужна повторная привязка
        Creator stale = newCreator("social-stale");
        UUID expired = linkAccount(stale.id(), Platform.TIKTOK, "stale", "old-token",
                Instant.now().minusSeconds(60));

        assertThat(socialTokenService.accessToken(stale.id(), Platform.TIKTOK)).isEmpty();
        assertThat(statusOf(expired)).isEqualTo("EXPIRED");
        getAs(stale.token(), "/api/social/accounts")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("EXPIRED"));
    }
}

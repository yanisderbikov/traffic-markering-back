package ru.trafficmarkering.service.social.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.MultiValueMap;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.service.http.JsonHttpClient;
import ru.trafficmarkering.service.social.RefreshedToken;
import ru.trafficmarkering.service.social.SocialAccountData;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TiktokOAuthProviderTest {

    private static final String TOKEN_URL = "https://open.tiktokapis.com/v2/oauth/token/";
    private static final String REDIRECT = "http://localhost:8090/api/social/callback/tiktok";

    private final JsonHttpClient http = mock(JsonHttpClient.class);
    private final TiktokOAuthProvider provider = new TiktokOAuthProvider(http);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(provider, "clientKey", "tt-key");
        ReflectionTestUtils.setField(provider, "clientSecret", "tt-secret");
    }

    @Test
    void describesItself() {
        assertThat(provider.slug()).isEqualTo("tiktok");
        assertThat(provider.platform()).isEqualTo(Platform.TIKTOK);
        assertThat(provider.isConfigured()).isTrue();
        ReflectionTestUtils.setField(provider, "clientKey", "");
        assertThat(provider.isConfigured()).isFalse();
    }

    @Test
    void authorizationUrlUsesClientKeyAndVideoScope() {
        String url = provider.authorizationUrl("s1", REDIRECT);

        assertThat(url).startsWith("https://www.tiktok.com/v2/auth/authorize/?")
                .contains("client_key=tt-key")
                .contains("video.list")
                .contains("state=s1");
    }

    @Test
    void exchangeCodeReadsUserInfo() {
        when(http.postForm(eq(TOKEN_URL), any(), eq("TikTok"))).thenReturn(Map.of(
                "access_token", "acc", "refresh_token", "ref", "expires_in", 86400,
                "open_id", "token-open-id", "scope", "user.info.basic,video.list"));
        when(http.getJson(anyString(), eq("acc"), eq("TikTok"))).thenReturn(Map.of("data", Map.of("user", Map.of(
                "open_id", "user-open-id", "display_name", "Dancer",
                "avatar_url", "https://cdn/av.jpg", "follower_count", 4200))));

        SocialAccountData data = provider.exchangeCode("code-1", REDIRECT);

        assertThat(data.externalId()).isEqualTo("user-open-id");
        assertThat(data.username()).isEqualTo("Dancer");
        assertThat(data.displayName()).isEqualTo("Dancer");
        assertThat(data.avatarUrl()).isEqualTo("https://cdn/av.jpg");
        assertThat(data.followers()).isEqualTo(4200L);
        assertThat(data.refreshToken()).isEqualTo("ref");
        assertThat(data.expiresAt()).isAfter(Instant.now().plusSeconds(86000));
        assertThat(data.scopes()).isEqualTo("user.info.basic,video.list");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<MultiValueMap<String, String>> form = ArgumentCaptor.forClass(MultiValueMap.class);
        verify(http).postForm(eq(TOKEN_URL), form.capture(), eq("TikTok"));
        assertThat(form.getValue().getFirst("client_key")).isEqualTo("tt-key");
        assertThat(form.getValue().getFirst("code")).isEqualTo("code-1");
    }

    @Test
    void exchangeCodeFallsBackToOpenIdFromToken() {
        when(http.postForm(any(), any(), any())).thenReturn(Map.of("access_token", "acc", "open_id", "from-token"));
        when(http.getJson(anyString(), any(), any())).thenReturn(Map.of("data", Map.of()));

        SocialAccountData data = provider.exchangeCode("c", REDIRECT);

        assertThat(data.externalId()).isEqualTo("from-token");
        assertThat(data.expiresAt()).isNull();
    }

    @Test
    void exchangeCodeWithoutAnyOpenIdIsBadGateway() {
        when(http.postForm(any(), any(), any())).thenReturn(Map.of("access_token", "acc"));
        when(http.getJson(anyString(), any(), any())).thenReturn(Map.of("error", Map.of("code", "x")));

        assertThatThrownBy(() -> provider.exchangeCode("c", REDIRECT))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
                    assertThat(e.getReason()).contains("идентификатор");
                });
    }

    @Test
    void tokenErrorDescriptionIsShownToUser() {
        when(http.postForm(any(), any(), any())).thenReturn(Map.of(
                "error", "invalid_grant", "error_description", "Authorization code expired", "log_id", "L1"));

        assertThatThrownBy(() -> provider.exchangeCode("c", REDIRECT))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
                    assertThat(e.getReason()).isEqualTo("TikTok не выдал токен доступа: Authorization code expired");
                });
        verify(http, never()).getJson(any(), any(), any());
    }

    @Test
    void tokenErrorWithoutDescription() {
        when(http.postForm(any(), any(), any())).thenReturn(Map.of("error", "server_error"));

        assertThatThrownBy(() -> provider.exchangeCode("c", REDIRECT))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getReason()).isEqualTo("TikTok не выдал токен доступа"));
    }

    @Test
    void refreshTakesRotatedRefreshToken() {
        when(http.postForm(eq(TOKEN_URL), any(), eq("TikTok")))
                .thenReturn(Map.of("access_token", "fresh", "refresh_token", "rotated", "expires_in", 60));

        Optional<RefreshedToken> token = provider.refresh("old", "ref");

        assertThat(token).get().satisfies(t -> {
            assertThat(t.accessToken()).isEqualTo("fresh");
            assertThat(t.refreshToken()).isEqualTo("rotated");
            assertThat(t.expiresAt()).isNotNull();
        });
    }

    @Test
    void refreshKeepsOldRefreshTokenWhenNotRotated() {
        when(http.postForm(any(), any(), any())).thenReturn(Map.of("access_token", "fresh"));

        assertThat(provider.refresh("old", "ref")).get().satisfies(t -> {
            assertThat(t.refreshToken()).isEqualTo("ref");
            assertThat(t.expiresAt()).isNull();
        });
    }

    @Test
    void refreshFailureIsEmpty() {
        when(http.postForm(any(), any(), any()))
                .thenReturn(Map.of("error", "invalid_grant", "error_description", "revoked"));

        assertThat(provider.refresh("old", "ref")).isEmpty();
    }

    @Test
    void refreshNeedsRefreshTokenAndConfiguration() {
        assertThat(provider.refresh("old", null)).isEmpty();
        ReflectionTestUtils.setField(provider, "clientSecret", null);
        assertThat(provider.refresh("old", "ref")).isEmpty();
        verifyNoInteractions(http);
    }
}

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
import ru.trafficmarkering.service.social.SocialAccountData;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class InstagramOAuthProviderTest {

    private static final String TOKEN_URL = "https://api.instagram.com/oauth/access_token";
    private static final String LONG_LIVED_URL = "https://graph.instagram.com/access_token";
    private static final String ME_URL = "https://graph.instagram.com/v21.0/me";
    private static final String REFRESH_URL = "https://graph.instagram.com/refresh_access_token";
    private static final String REDIRECT = "http://localhost:8090/api/social/callback/instagram";

    private final JsonHttpClient http = mock(JsonHttpClient.class);
    private final InstagramOAuthProvider provider = new InstagramOAuthProvider(http);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(provider, "clientId", "ig-client");
        ReflectionTestUtils.setField(provider, "clientSecret", "ig-secret");
    }

    @Test
    void describesItself() {
        assertThat(provider.slug()).isEqualTo("instagram");
        assertThat(provider.platform()).isEqualTo(Platform.INSTAGRAM);
        assertThat(provider.isConfigured()).isTrue();
        assertThat(provider.authorizationUrl("st", REDIRECT))
                .startsWith("https://www.instagram.com/oauth/authorize?")
                .contains("client_id=ig-client")
                .contains("instagram_business_manage_insights")
                .contains("state=st");
    }

    @Test
    void exchangeCodeSwapsForLongLivedTokenAndReadsProfile() {
        when(http.postForm(eq(TOKEN_URL), any(), eq("Instagram")))
                .thenReturn(Map.of("access_token", "short", "user_id", 111));
        when(http.getJson(startsWith(LONG_LIVED_URL), isNull(), eq("Instagram")))
                .thenReturn(Map.of("access_token", "long", "expires_in", 5_184_000));
        when(http.getJson(startsWith(ME_URL), isNull(), eq("Instagram")))
                .thenReturn(Map.of("user_id", "17841", "username", "reels.girl", "followers_count", 900));

        SocialAccountData data = provider.exchangeCode("abc#_", REDIRECT);

        assertThat(data.externalId()).isEqualTo("17841");
        assertThat(data.username()).isEqualTo("reels.girl");
        assertThat(data.displayName()).isEqualTo("reels.girl");
        assertThat(data.avatarUrl()).isNull();
        assertThat(data.followers()).isEqualTo(900L);
        assertThat(data.accessToken()).isEqualTo("long");
        assertThat(data.refreshToken()).isNull();
        assertThat(data.expiresAt()).isAfter(Instant.now().plusSeconds(5_000_000));
        assertThat(data.scopes()).contains("instagram_business_basic");

        // Instagram дописывает к коду «#_» — площадке он уходит без хвоста
        @SuppressWarnings("unchecked")
        ArgumentCaptor<MultiValueMap<String, String>> form = ArgumentCaptor.forClass(MultiValueMap.class);
        verify(http).postForm(eq(TOKEN_URL), form.capture(), eq("Instagram"));
        assertThat(form.getValue().getFirst("code")).isEqualTo("abc");

        ArgumentCaptor<String> urls = ArgumentCaptor.forClass(String.class);
        verify(http, org.mockito.Mockito.times(2)).getJson(urls.capture(), isNull(), eq("Instagram"));
        assertThat(urls.getAllValues().get(0))
                .contains("grant_type=ig_exchange_token").contains("access_token=short");
        assertThat(urls.getAllValues().get(1)).contains("access_token=long").contains("fields=");
    }

    @Test
    void longLivedFailureFallsBackToShortTokenAndUserIdFromFirstAnswer() {
        when(http.postForm(any(), any(), any())).thenReturn(Map.of("access_token", "short", "user_id", 111));
        when(http.getJson(startsWith(LONG_LIVED_URL), any(), any())).thenReturn(Map.of("error", "x"));
        when(http.getJson(startsWith(ME_URL), any(), any())).thenReturn(Map.of("username", "u"));

        SocialAccountData data = provider.exchangeCode("plain-code", REDIRECT);

        assertThat(data.accessToken()).isEqualTo("short");
        assertThat(data.externalId()).isEqualTo("111");
        assertThat(data.expiresAt()).isNull();
    }

    @Test
    void noShortTokenIsBadGateway() {
        when(http.postForm(any(), any(), any())).thenReturn(Map.of("error_message", "bad code"));

        assertThatThrownBy(() -> provider.exchangeCode("c", REDIRECT))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
                    assertThat(e.getReason()).contains("токен");
                });
    }

    @Test
    void noAccountIdIsBadGateway() {
        when(http.postForm(any(), any(), any())).thenReturn(Map.of("access_token", "short"));
        when(http.getJson(startsWith(LONG_LIVED_URL), any(), any())).thenReturn(Map.of("access_token", "long"));
        when(http.getJson(startsWith(ME_URL), any(), any())).thenReturn(Map.of("username", "u"));

        assertThatThrownBy(() -> provider.exchangeCode("c", REDIRECT))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getReason()).contains("идентификатор"));
    }

    @Test
    void refreshUsesAccessTokenItself() {
        when(http.getJson(startsWith(REFRESH_URL), isNull(), eq("Instagram")))
                .thenReturn(Map.of("access_token", "renewed", "expires_in", 100));

        assertThat(provider.refresh("current", null)).get().satisfies(t -> {
            assertThat(t.accessToken()).isEqualTo("renewed");
            assertThat(t.refreshToken()).isNull();
            assertThat(t.expiresAt()).isAfter(Instant.now());
        });
        ArgumentCaptor<String> url = ArgumentCaptor.forClass(String.class);
        verify(http).getJson(url.capture(), isNull(), eq("Instagram"));
        assertThat(url.getValue()).contains("grant_type=ig_refresh_token").contains("access_token=current");
    }

    @Test
    void refreshWithoutExpiryAndFailedRefresh() {
        when(http.getJson(startsWith(REFRESH_URL), any(), any())).thenReturn(Map.of("access_token", "renewed"));
        assertThat(provider.refresh("current", null)).get()
                .satisfies(t -> assertThat(t.expiresAt()).isNull());

        when(http.getJson(startsWith(REFRESH_URL), any(), any())).thenReturn(Map.of("error", "expired"));
        assertThat(provider.refresh("current", null)).isEmpty();
    }

    @Test
    void refreshNeedsAccessTokenAndConfiguration() {
        assertThat(provider.refresh(null, "r")).isEmpty();
        ReflectionTestUtils.setField(provider, "clientSecret", "");
        assertThat(provider.isConfigured()).isFalse();
        assertThat(provider.refresh("current", null)).isEmpty();
        verifyNoInteractions(http);
    }
}

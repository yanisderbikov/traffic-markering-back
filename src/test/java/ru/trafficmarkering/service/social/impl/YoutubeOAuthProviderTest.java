package ru.trafficmarkering.service.social.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.MultiValueMap;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.social.SocialAccount;
import ru.trafficmarkering.service.http.JsonHttpClient;
import ru.trafficmarkering.service.social.RefreshedToken;
import ru.trafficmarkering.service.social.SocialAccountData;

import java.time.Instant;
import java.util.List;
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

class YoutubeOAuthProviderTest {

    private static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
    private static final String REDIRECT = "http://localhost:8090/api/social/callback/youtube";

    private final JsonHttpClient http = mock(JsonHttpClient.class);
    private final YoutubeOAuthProvider provider = new YoutubeOAuthProvider(http);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(provider, "clientId", "yt-client");
        ReflectionTestUtils.setField(provider, "clientSecret", "yt-secret");
    }

    @Test
    void describesItself() {
        assertThat(provider.slug()).isEqualTo("youtube");
        assertThat(provider.platform()).isEqualTo(Platform.YOUTUBE_SHORTS);
        assertThat(provider.isConfigured()).isTrue();
        ReflectionTestUtils.setField(provider, "clientSecret", "");
        assertThat(provider.isConfigured()).isFalse();
    }

    @Test
    void authorizationUrlAsksForOfflineAccessAndAnalytics() {
        String url = provider.authorizationUrl("st.ate", REDIRECT);

        assertThat(url).startsWith("https://accounts.google.com/o/oauth2/v2/auth?")
                .contains("client_id=yt-client")
                .contains("redirect_uri=http://localhost:8090/api/social/callback/youtube")
                .contains("access_type=offline")
                .contains("state=st.ate")
                .contains("yt-analytics.readonly");
    }

    @Test
    void exchangeCodeReadsChannelAndToken() {
        when(http.postForm(eq(TOKEN_URL), any(), eq("YouTube"))).thenReturn(Map.of(
                "access_token", "acc", "refresh_token", "ref", "expires_in", 3600,
                "scope", "youtube.readonly " + SocialAccount.YOUTUBE_ANALYTICS_SCOPE));
        when(http.getJson(anyString(), eq("acc"), eq("YouTube"))).thenReturn(Map.of("items", List.of(Map.of(
                "id", "UC123",
                "snippet", Map.of("customUrl", "@chan", "title", "Канал",
                        "thumbnails", Map.of("default", Map.of("url", "https://img/a.jpg"))),
                "statistics", Map.of("subscriberCount", "1500")))));
        Instant before = Instant.now();

        SocialAccountData data = provider.exchangeCode("the-code", REDIRECT);

        assertThat(data.externalId()).isEqualTo("UC123");
        assertThat(data.username()).isEqualTo("@chan");
        assertThat(data.displayName()).isEqualTo("Канал");
        assertThat(data.avatarUrl()).isEqualTo("https://img/a.jpg");
        assertThat(data.followers()).isEqualTo(1500L);
        assertThat(data.accessToken()).isEqualTo("acc");
        assertThat(data.refreshToken()).isEqualTo("ref");
        assertThat(data.expiresAt()).isBetween(before.plusSeconds(3600), Instant.now().plusSeconds(3600));
        assertThat(data.scopes()).contains(SocialAccount.YOUTUBE_ANALYTICS_SCOPE);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<MultiValueMap<String, String>> form = ArgumentCaptor.forClass(MultiValueMap.class);
        verify(http).postForm(eq(TOKEN_URL), form.capture(), eq("YouTube"));
        assertThat(form.getValue().getFirst("code")).isEqualTo("the-code");
        assertThat(form.getValue().getFirst("grant_type")).isEqualTo("authorization_code");
        assertThat(form.getValue().getFirst("redirect_uri")).isEqualTo(REDIRECT);
        assertThat(form.getValue().getFirst("client_secret")).isEqualTo("yt-secret");
    }

    @Test
    void exchangeCodeWithoutExpiryLeavesItEmpty() {
        when(http.postForm(any(), any(), any())).thenReturn(Map.of("access_token", "acc"));
        when(http.getJson(anyString(), any(), any())).thenReturn(Map.of("items", List.of(Map.of("id", "UC1"))));

        SocialAccountData data = provider.exchangeCode("c", REDIRECT);

        assertThat(data.expiresAt()).isNull();
        assertThat(data.refreshToken()).isNull();
        assertThat(data.username()).isNull();
        assertThat(data.followers()).isNull();
    }

    @Test
    void exchangeCodeWithoutAccessTokenIsBadGateway() {
        when(http.postForm(any(), any(), any())).thenReturn(Map.of("error", "invalid_grant"));

        assertThatThrownBy(() -> provider.exchangeCode("c", REDIRECT))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));
        verify(http, never()).getJson(any(), any(), any());
    }

    @Test
    void googleAccountWithoutChannelIsBadRequest() {
        when(http.postForm(any(), any(), any())).thenReturn(Map.of("access_token", "acc"));
        when(http.getJson(anyString(), any(), any())).thenReturn(Map.of("items", List.of()));

        assertThatThrownBy(() -> provider.exchangeCode("c", REDIRECT))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).contains("нет канала YouTube");
                });
    }

    @Test
    void refreshKeepsRefreshTokenAndSetsExpiry() {
        when(http.postForm(eq(TOKEN_URL), any(), eq("YouTube")))
                .thenReturn(Map.of("access_token", "fresh", "expires_in", "120"));

        Optional<RefreshedToken> token = provider.refresh("old", "ref");

        assertThat(token).isPresent();
        assertThat(token.get().accessToken()).isEqualTo("fresh");
        assertThat(token.get().refreshToken()).isEqualTo("ref");
        assertThat(token.get().expiresAt()).isAfter(Instant.now().plusSeconds(100));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<MultiValueMap<String, String>> form = ArgumentCaptor.forClass(MultiValueMap.class);
        verify(http).postForm(eq(TOKEN_URL), form.capture(), eq("YouTube"));
        assertThat(form.getValue().getFirst("grant_type")).isEqualTo("refresh_token");
        assertThat(form.getValue().getFirst("refresh_token")).isEqualTo("ref");
    }

    @Test
    void refreshWithoutExpiryOrTokenInAnswer() {
        when(http.postForm(any(), any(), any())).thenReturn(Map.of("access_token", "fresh"));
        assertThat(provider.refresh("old", "ref")).get()
                .extracting(RefreshedToken::expiresAt).isNull();

        when(http.postForm(any(), any(), any())).thenReturn(Map.of("error", "invalid_grant"));
        assertThat(provider.refresh("old", "ref")).isEmpty();
    }

    @Test
    void refreshNeedsRefreshTokenAndConfiguration() {
        assertThat(provider.refresh("old", null)).isEmpty();
        assertThat(provider.refresh("old", " ")).isEmpty();
        ReflectionTestUtils.setField(provider, "clientId", null);
        assertThat(provider.refresh("old", "ref")).isEmpty();
        verifyNoInteractions(http);
    }
}

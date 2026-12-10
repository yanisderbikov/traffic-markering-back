package ru.trafficmarkering.service.views.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.social.SocialAccount;
import ru.trafficmarkering.repository.GetterSocialAccount;
import ru.trafficmarkering.service.http.JsonHttpClient;
import ru.trafficmarkering.service.social.SocialTokenService;
import ru.trafficmarkering.service.views.ViewCount;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class YoutubeViewCountProviderTest {

    private static final Long CREATOR_ID = 7L;
    private static final String VIDEO_ID = "abc123xyz";
    private static final String VIDEO_URL = "https://www.youtube.com/shorts/" + VIDEO_ID;
    private static final String DATA_API = "https://www.googleapis.com/youtube/v3/videos";
    private static final String ANALYTICS_API = "https://youtubeanalytics.googleapis.com/v2/reports";
    private static final String DATA_SCOPE = "https://www.googleapis.com/auth/youtube.readonly";
    private static final String TOKEN = "creator-oauth-token";

    private final JsonHttpClient httpClient = mock(JsonHttpClient.class);
    private final SocialTokenService socialTokenService = mock(SocialTokenService.class);
    private final GetterSocialAccount getterSocialAccount = mock(GetterSocialAccount.class);

    private final YoutubeViewCountProvider provider =
            new YoutubeViewCountProvider(httpClient, socialTokenService, getterSocialAccount);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(provider, "apiKey", "data-api-key");
        Map<String, Object> dataApiResponse = Map.of("items", List.of(
                Map.of("id", VIDEO_ID,
                        "statistics", Map.of("viewCount", "1000", "likeCount", "80", "commentCount", "5"),
                        "snippet", Map.of("publishedAt", "2026-09-01T10:00:00Z"))));
        when(httpClient.getJson(startsWith(DATA_API), isNull(), eq("YouTube"))).thenReturn(dataApiResponse);
    }

    @Test
    void fetchViews_withoutLinkedAccount_returnsTotalWithUnknownGeography() {
        when(getterSocialAccount.getActiveByUserIdAndPlatform(CREATOR_ID, Platform.YOUTUBE_SHORTS))
                .thenReturn(Optional.empty());

        Map<String, ViewCount> result = provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL));

        ViewCount count = result.get(VIDEO_URL);
        assertEquals(1000L, count.total());
        assertFalse(count.geographyKnown());
        assertEquals(80L, count.metrics().likes());
        assertEquals(5L, count.metrics().comments());
        assertEquals(Instant.parse("2026-09-01T10:00:00Z"), count.metrics().publishedAt());
        verify(httpClient, times(1)).getJson(any(), any(), any());
        verify(socialTokenService, never()).accessToken(any(), any());
    }

    @Test
    void fetchViews_withAnalyticsScope_attachesRetentionAndTrafficSources() {
        linkAccountWithAnalytics();
        when(httpClient.getJson(contains("dimensions=country"), eq(TOKEN), eq("YouTube")))
                .thenReturn(Map.of("rows", List.of(List.of("RU", 900))));
        when(httpClient.getJson(contains("engagedViews"), eq(TOKEN), eq("YouTube")))
                .thenReturn(Map.of(
                        "columnHeaders", List.of(Map.of("name", "views"), Map.of("name", "engagedViews"),
                                Map.of("name", "averageViewDuration"), Map.of("name", "averageViewPercentage"),
                                Map.of("name", "shares")),
                        "rows", List.of(List.of(1000, 250, 4.5, 31.2, 12))));
        when(httpClient.getJson(contains("insightTrafficSourceType"), eq(TOKEN), eq("YouTube")))
                .thenReturn(Map.of("rows", List.of(List.of("SHORTS", 100), List.of("EXT_URL", 800))));

        ViewCount count = provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL)).get(VIDEO_URL);

        assertEquals(Map.of("RU", 900L), count.byCountry());
        assertEquals(250L, count.metrics().engagedViews());
        assertEquals(4.5, count.metrics().avgWatchSeconds());
        assertEquals(31.2, count.metrics().avgViewPercentage());
        assertEquals(12L, count.metrics().shares());
        assertEquals(Map.of("SHORTS", 100L, "EXT_URL", 800L), count.metrics().trafficSources());
        verify(httpClient, times(4)).getJson(any(), any(), any());
    }

    @Test
    void fetchViews_whenEngagedViewsUnsupported_fallsBackToOtherRetentionMetrics() {
        linkAccountWithAnalytics();
        when(httpClient.getJson(contains("dimensions="), eq(TOKEN), eq("YouTube"))).thenReturn(Map.of());
        when(httpClient.getJson(contains("engagedViews"), eq(TOKEN), eq("YouTube")))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "unknown metric"));
        when(httpClient.getJson(contains("metrics=views,averageViewDuration"), eq(TOKEN), eq("YouTube")))
                .thenReturn(Map.of(
                        "columnHeaders", List.of(Map.of("name", "views"), Map.of("name", "averageViewDuration"),
                                Map.of("name", "averageViewPercentage"), Map.of("name", "shares")),
                        "rows", List.of(List.of(1000, 3.0, 20.0, 1))));

        ViewCount count = provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL)).get(VIDEO_URL);

        assertEquals(null, count.metrics().engagedViews());
        assertEquals(20.0, count.metrics().avgViewPercentage());
    }

    @Test
    void fetchViews_withoutAnalyticsScope_returnsTotalWithUnknownGeography() {
        when(getterSocialAccount.getActiveByUserIdAndPlatform(CREATOR_ID, Platform.YOUTUBE_SHORTS))
                .thenReturn(Optional.of(account(DATA_SCOPE)));

        Map<String, ViewCount> result = provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL));

        ViewCount count = result.get(VIDEO_URL);
        assertEquals(1000L, count.total());
        assertFalse(count.geographyKnown());
        verify(httpClient, times(1)).getJson(any(), any(), any());
        verify(socialTokenService, never()).accessToken(any(), any());
    }

    @Test
    void fetchViews_withAnalyticsScope_attachesCountryBreakdown() {
        linkAccountWithAnalytics();
        Map<String, Object> analyticsResponse = Map.of(
                "columnHeaders", List.of(Map.of("name", "country"), Map.of("name", "views")),
                "rows", List.of(List.of("RU", 700), List.of("ZZ", 5), List.of("KZ"), "garbage"));
        when(httpClient.getJson(startsWith(ANALYTICS_API), eq(TOKEN), eq("YouTube")))
                .thenReturn(analyticsResponse);

        Map<String, ViewCount> result = provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL));

        ViewCount count = result.get(VIDEO_URL);
        assertEquals(1000L, count.total());
        assertTrue(count.geographyKnown());
        assertEquals(Map.of("RU", 700L, "ZZ", 5L), count.byCountry());

        ArgumentCaptor<String> urls = ArgumentCaptor.forClass(String.class);
        verify(httpClient, times(4)).getJson(urls.capture(), any(), any());
        String analyticsUrl = urls.getAllValues().get(1);
        assertTrue(analyticsUrl.contains("youtubeanalytics.googleapis.com"));
        assertTrue(analyticsUrl.contains("ids=channel%3D%3DMINE"));
        assertTrue(analyticsUrl.contains("dimensions=country"));
        assertTrue(analyticsUrl.contains("filters=video%3D%3D" + VIDEO_ID));
    }

    @Test
    void fetchViews_whenAnalyticsFails_keepsTotalWithUnknownGeography() {
        linkAccountWithAnalytics();
        when(httpClient.getJson(startsWith(ANALYTICS_API), eq(TOKEN), eq("YouTube")))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "YouTube не отдал данные"));

        Map<String, ViewCount> result = assertDoesNotThrow(
                () -> provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL)));

        ViewCount count = result.get(VIDEO_URL);
        assertEquals(1000L, count.total());
        assertFalse(count.geographyKnown());
    }

    @Test
    void fetchViews_whenAnalyticsHasNoRows_reportsKnownEmptyGeography() {
        linkAccountWithAnalytics();
        Map<String, Object> analyticsResponse = Map.of(
                "columnHeaders", List.of(Map.of("name", "country"), Map.of("name", "views")));
        when(httpClient.getJson(startsWith(ANALYTICS_API), eq(TOKEN), eq("YouTube")))
                .thenReturn(analyticsResponse);

        Map<String, ViewCount> result = provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL));

        ViewCount count = result.get(VIDEO_URL);
        assertEquals(1000L, count.total());
        assertTrue(count.geographyKnown());
        assertTrue(count.byCountry().isEmpty());
    }

    @Test
    void describesItselfAndNeedsApiKey() {
        assertEquals(Platform.YOUTUBE_SHORTS, provider.platform());
        assertEquals(ru.trafficmarkering.model.application.ViewSource.YOUTUBE_API, provider.source());
        assertTrue(provider.isConfigured());
        ReflectionTestUtils.setField(provider, "apiKey", " ");
        assertFalse(provider.isConfigured());
    }

    @Test
    void fetchViews_unparsableLinksAreSkippedWithoutRequests() {
        assertTrue(provider.fetchViews(CREATOR_ID, List.of("https://vk.com/video1", "мусор")).isEmpty());
        verify(httpClient, never()).getJson(any(), any(), any());
    }

    @Test
    void fetchViews_skipsBrokenItemsAndQueriesInBatchesOfFifty() {
        when(getterSocialAccount.getActiveByUserIdAndPlatform(CREATOR_ID, Platform.YOUTUBE_SHORTS))
                .thenReturn(Optional.empty());
        List<String> urls = new java.util.ArrayList<>();
        for (int i = 0; i < 51; i++) {
            urls.add("https://www.youtube.com/shorts/vid" + String.format("%08d", i));
        }
        when(httpClient.getJson(startsWith(DATA_API), isNull(), eq("YouTube")))
                .thenReturn(Map.of("items", List.of("junk",
                        Map.of("id", "vid00000000", "statistics", Map.of("viewCount", "10"),
                                "snippet", Map.of("publishedAt", "не дата")),
                        Map.of("id", "vid00000001", "statistics", Map.of()))))
                .thenReturn(Map.of("items", List.of(
                        Map.of("id", "vid00000050", "statistics", Map.of("viewCount", 7)))));

        Map<String, ViewCount> result = provider.fetchViews(CREATOR_ID, urls);

        assertEquals(java.util.Set.of(urls.get(0), urls.get(50)), result.keySet());
        assertEquals(null, result.get(urls.get(0)).metrics().publishedAt());
        assertEquals(7L, result.get(urls.get(50)).total());
        ArgumentCaptor<String> requested = ArgumentCaptor.forClass(String.class);
        verify(httpClient, times(2)).getJson(requested.capture(), isNull(), eq("YouTube"));
        assertTrue(requested.getAllValues().get(0).contains("vid00000049"));
        assertFalse(requested.getAllValues().get(0).contains("vid00000050"));
        assertTrue(requested.getAllValues().get(1).contains("id=vid00000050&"));
    }

    @Test
    void fetchViews_analyticsScopeButDeadTokenKeepsGeographyUnknown() {
        when(getterSocialAccount.getActiveByUserIdAndPlatform(CREATOR_ID, Platform.YOUTUBE_SHORTS))
                .thenReturn(Optional.of(account(DATA_SCOPE + " " + SocialAccount.YOUTUBE_ANALYTICS_SCOPE)));
        when(socialTokenService.accessToken(CREATOR_ID, Platform.YOUTUBE_SHORTS)).thenReturn(Optional.empty());

        ViewCount count = provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL)).get(VIDEO_URL);

        assertFalse(count.geographyKnown());
        verify(httpClient, times(1)).getJson(any(), any(), any());
    }

    @Test
    void fetchViews_retentionAndTrafficFailuresKeepCountries() {
        linkAccountWithAnalytics();
        when(httpClient.getJson(contains("dimensions=country"), eq(TOKEN), eq("YouTube")))
                .thenReturn(Map.of("rows", List.of(List.of("RU", 10), List.of(" ", 3), List.of(5, 5))));
        when(httpClient.getJson(contains("averageViewDuration"), eq(TOKEN), eq("YouTube")))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "forbidden"));
        when(httpClient.getJson(contains("insightTrafficSourceType"), eq(TOKEN), eq("YouTube")))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "forbidden"));

        ViewCount count = provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL)).get(VIDEO_URL);

        assertEquals(Map.of("RU", 10L), count.byCountry());
        assertEquals(80L, count.metrics().likes());
        assertEquals(null, count.metrics().avgViewPercentage());
        assertEquals(null, count.metrics().trafficSources());
    }

    @Test
    void fetchViews_retentionWithoutRowsOrSharesLeavesEngagement() {
        linkAccountWithAnalytics();
        when(httpClient.getJson(contains("dimensions="), eq(TOKEN), eq("YouTube"))).thenReturn(Map.of());
        when(httpClient.getJson(contains("engagedViews"), eq(TOKEN), eq("YouTube")))
                .thenReturn(Map.of("columnHeaders", List.of(Map.of("name", "views"), "junk",
                                Map.of("name", "engagedViews")),
                        "rows", List.of(List.of(1000, "x"))));

        ViewCount count = provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL)).get(VIDEO_URL);

        assertEquals(null, count.metrics().engagedViews());
        assertEquals(null, count.metrics().shares());
        assertEquals(80L, count.metrics().likes());
    }

    private void linkAccountWithAnalytics() {
        when(getterSocialAccount.getActiveByUserIdAndPlatform(CREATOR_ID, Platform.YOUTUBE_SHORTS))
                .thenReturn(Optional.of(account(DATA_SCOPE + " " + SocialAccount.YOUTUBE_ANALYTICS_SCOPE)));
        when(socialTokenService.accessToken(CREATOR_ID, Platform.YOUTUBE_SHORTS))
                .thenReturn(Optional.of(TOKEN));
    }

    private static SocialAccount account(String scopes) {
        return SocialAccount.builder()
                .platform(Platform.YOUTUBE_SHORTS)
                .scopes(scopes)
                .build();
    }
}

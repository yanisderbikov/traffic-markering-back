package ru.trafficmarkering.service.views.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.config.FraudProperties;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.application.ApplicationStatus;
import ru.trafficmarkering.model.application.ApplicationViewSnapshot;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.application.ViewSource;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.social.SocialAccount;
import ru.trafficmarkering.repository.GetterSocialAccount;
import ru.trafficmarkering.service.fraud.FraudAssessment;
import ru.trafficmarkering.service.fraud.FraudScorer;
import ru.trafficmarkering.service.http.JsonHttpClient;
import ru.trafficmarkering.service.social.SocialTokenService;
import ru.trafficmarkering.service.views.VideoMetrics;
import ru.trafficmarkering.service.views.ViewCount;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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
    private static final String OWN_CHANNEL = "UC_own_channel";

    private final JsonHttpClient httpClient = mock(JsonHttpClient.class);
    private final SocialTokenService socialTokenService = mock(SocialTokenService.class);
    private final GetterSocialAccount getterSocialAccount = mock(GetterSocialAccount.class);

    private final YoutubeViewCountProvider provider =
            new YoutubeViewCountProvider(httpClient, socialTokenService, getterSocialAccount);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(provider, "apiKey", "data-api-key");
        dataApiReturns(dataItem(VIDEO_ID, OWN_CHANNEL, "1000"));
        when(getterSocialAccount.getAllActiveByUserIdAndPlatform(CREATOR_ID, Platform.YOUTUBE_SHORTS))
                .thenReturn(List.of(account(DATA_SCOPE)));
    }

    @Test
    void fetchViews_withoutAnalyticsAccount_returnsTotalWithUnknownGeography() {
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

    /** Ключ приложения отдаёт статистику любого публичного ролика: без привязанного канала считать нечего. */
    @Test
    void fetchViews_withoutLinkedChannel_returnsNothing() {
        when(getterSocialAccount.getAllActiveByUserIdAndPlatform(CREATOR_ID, Platform.YOUTUBE_SHORTS))
                .thenReturn(List.of());

        Map<String, ViewCount> result = provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL));

        assertTrue(result.isEmpty());
        verify(httpClient, never()).getJson(any(), any(), any());
    }

    @Test
    void fetchViews_videoFromSomeoneElsesChannel_isNotCounted() {
        String foreignId = "foreign1234";
        String foreignUrl = "https://www.youtube.com/shorts/" + foreignId;
        dataApiReturns(dataItem(VIDEO_ID, OWN_CHANNEL, "1000"), dataItem(foreignId, "UC_viral_channel", "2000000"));

        Map<String, ViewCount> result = provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL, foreignUrl));

        assertEquals(1000L, result.get(VIDEO_URL).total());
        assertFalse(result.containsKey(foreignUrl));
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

    /** Analytics отстаёт от Data API: пустой отчёт по свежему ролику — география неизвестна, а не ноль. */
    @Test
    void fetchViews_whenAnalyticsHasNoRows_leavesGeographyUnknown() {
        linkAccountWithAnalytics();
        Map<String, Object> analyticsResponse = Map.of(
                "columnHeaders", List.of(Map.of("name", "country"), Map.of("name", "views")));
        when(httpClient.getJson(startsWith(ANALYTICS_API), eq(TOKEN), eq("YouTube")))
                .thenReturn(analyticsResponse);

        Map<String, ViewCount> result = provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL));

        ViewCount count = result.get(VIDEO_URL);
        assertEquals(1000L, count.total());
        assertFalse(count.geographyKnown());
    }

    /** В отчёте за первый день 8 000 досмотров из 12 000, а счётчик уже 40 000: доля 66 %, а не 20 %. */
    @Test
    void fetchViews_scalesEngagedViewsToLiveCounter() {
        dataApiReturns(dataItem(VIDEO_ID, OWN_CHANNEL, "40000"));
        linkAccountWithAnalytics();
        when(httpClient.getJson(contains("dimensions="), eq(TOKEN), eq("YouTube"))).thenReturn(Map.of());
        when(httpClient.getJson(contains("engagedViews"), eq(TOKEN), eq("YouTube")))
                .thenReturn(Map.of(
                        "columnHeaders", List.of(Map.of("name", "views"), Map.of("name", "engagedViews")),
                        "rows", List.of(List.of(12_000, 8_000))));

        ViewCount count = provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL)).get(VIDEO_URL);

        assertEquals(40_000L, count.total());
        assertEquals(26_667L, count.metrics().engagedViews());
    }

    /**
     * Shorts выложен несколько часов назад: Data API уже показывает 8 000, а Analytics отдаёт строку нулей.
     * Досмотр 0 % и 0 секунд — лаг отчёта, а не данные: удержание неизвестно, LOW_RETENTION нет.
     */
    @Test
    void fetchViews_zeroAnalyticsRow_leavesRetentionUnknown() {
        dataApiReturns(dataItem(VIDEO_ID, OWN_CHANNEL, "8000"));
        linkAccountWithAnalytics();
        when(httpClient.getJson(contains("dimensions="), eq(TOKEN), eq("YouTube"))).thenReturn(Map.of());
        when(httpClient.getJson(contains("engagedViews"), eq(TOKEN), eq("YouTube")))
                .thenReturn(Map.of(
                        "columnHeaders", List.of(Map.of("name", "views"), Map.of("name", "engagedViews"),
                                Map.of("name", "averageViewDuration"), Map.of("name", "averageViewPercentage"),
                                Map.of("name", "shares")),
                        "rows", List.of(List.of(0, 0, 0, 0.0, 0))));

        ViewCount count = provider.fetchViews(CREATOR_ID, List.of(VIDEO_URL)).get(VIDEO_URL);

        VideoMetrics metrics = count.metrics();
        assertEquals(8000L, count.total());
        assertNull(metrics.engagedViews());
        assertNull(metrics.avgWatchSeconds());
        assertNull(metrics.avgViewPercentage());
        assertNull(metrics.shares());

        Instant now = Instant.now();
        Campaign campaign = Campaign.builder().id(UUID.randomUUID()).createdAt(now.minus(Duration.ofDays(30))).build();
        Application application = Application.builder()
                .id(UUID.randomUUID())
                .campaign(campaign)
                .status(ApplicationStatus.IN_PROGRESS)
                .createdAt(now.minus(Duration.ofDays(1)))
                .videoPublishedAt(now.minus(Duration.ofHours(6)))
                .build();
        ApplicationViewSnapshot snapshot = ApplicationViewSnapshot.builder()
                .application(application)
                .capturedAt(now)
                .views(count.total())
                .source(ViewSource.YOUTUBE_API)
                .likes(metrics.likes())
                .comments(metrics.comments())
                .shares(metrics.shares())
                .engagedViews(metrics.engagedViews())
                .avgWatchSeconds(metrics.avgWatchSeconds())
                .avgViewPercentage(metrics.avgViewPercentage())
                .trafficSources(metrics.trafficSources())
                .build();
        FraudAssessment assessment = new FraudScorer(new FraudProperties())
                .assess(application, campaign, List.of(snapshot), null);
        assertFalse(assessment.has(FraudScorer.LOW_RETENTION));
    }

    private void linkAccountWithAnalytics() {
        when(getterSocialAccount.getActiveByUserIdAndPlatform(CREATOR_ID, Platform.YOUTUBE_SHORTS))
                .thenReturn(Optional.of(account(DATA_SCOPE + " " + SocialAccount.YOUTUBE_ANALYTICS_SCOPE)));
        when(socialTokenService.accessToken(CREATOR_ID, Platform.YOUTUBE_SHORTS))
                .thenReturn(Optional.of(TOKEN));
    }

    private void dataApiReturns(Map<?, ?>... items) {
        when(httpClient.getJson(startsWith(DATA_API), isNull(), eq("YouTube")))
                .thenReturn(Map.of("items", List.of(items)));
    }

    private static Map<String, Object> dataItem(String videoId, String channelId, String views) {
        return Map.of("id", videoId,
                "statistics", Map.of("viewCount", views, "likeCount", "80", "commentCount", "5"),
                "snippet", Map.of("publishedAt", "2026-09-01T10:00:00Z", "channelId", channelId));
    }

    private static SocialAccount account(String scopes) {
        return SocialAccount.builder()
                .platform(Platform.YOUTUBE_SHORTS)
                .externalId(OWN_CHANNEL)
                .scopes(scopes)
                .build();
    }
}

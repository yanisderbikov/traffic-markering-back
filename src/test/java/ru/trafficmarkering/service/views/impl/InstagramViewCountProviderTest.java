package ru.trafficmarkering.service.views.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.application.ViewSource;
import ru.trafficmarkering.service.http.JsonHttpClient;
import ru.trafficmarkering.service.social.SocialTokenService;
import ru.trafficmarkering.service.views.VideoMetrics;
import ru.trafficmarkering.service.views.ViewCount;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Просмотры Instagram через Graph API: поиск медиа по ссылке, просмотры и метрики Reels */
class InstagramViewCountProviderTest {

    private static final Long CREATOR = 3L;
    private static final String TOKEN = "ig-token";
    private static final String MEDIA_URL = "https://graph.instagram.com/v21.0/me/media";
    private static final String PAGE_2 = "https://graph.instagram.com/v21.0/page-2";
    private static final String REEL_A = "https://www.instagram.com/reel/AAA111/?igsh=xyz";
    private static final String REEL_B = "https://instagram.com/reel/BBB222";

    private final JsonHttpClient http = mock(JsonHttpClient.class);
    private final SocialTokenService tokens = mock(SocialTokenService.class);
    private final InstagramViewCountProvider provider = new InstagramViewCountProvider(http, tokens);

    /** Ответы заглушки по признаку в адресе; первый подходящий выигрывает */
    private final Map<Function<String, Boolean>, Function<String, Map<String, Object>>> routes = new LinkedHashMap<>();

    @BeforeEach
    void setUp() {
        when(tokens.accessToken(CREATOR, Platform.INSTAGRAM)).thenReturn(Optional.of(TOKEN));
        when(http.getJson(anyString(), isNull(), eq("Instagram"))).thenAnswer(inv -> {
            String url = inv.getArgument(0);
            for (var route : routes.entrySet()) {
                if (route.getKey().apply(url)) {
                    return route.getValue().apply(url);
                }
            }
            throw new AssertionError("Неожиданный запрос: " + url);
        });
    }

    private void on(Function<String, Boolean> match, Map<String, Object> response) {
        routes.put(match, url -> response);
    }

    private void failOn(Function<String, Boolean> match) {
        routes.put(match, url -> {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Instagram не отдал данные");
        });
    }

    @Test
    void describesItself() {
        assertThat(provider.platform()).isEqualTo(Platform.INSTAGRAM);
        assertThat(provider.source()).isEqualTo(ViewSource.INSTAGRAM_API);
        assertThat(provider.isConfigured()).isTrue();
    }

    @Test
    void withoutLiveTokenNothingIsRequested() {
        when(tokens.accessToken(CREATOR, Platform.INSTAGRAM)).thenReturn(Optional.empty());

        assertThat(provider.fetchViews(CREATOR, List.of(REEL_A))).isEmpty();
        verifyNoInteractions(http);
    }

    @Test
    void unparsableLinksAreSkippedWithoutRequests() {
        assertThat(provider.fetchViews(CREATOR, List.of("not a url", " "))).isEmpty();
        verifyNoInteractions(http);
    }

    @Test
    void findsMediaAcrossPagesAndReadsViewsWithReelsMetrics() {
        on(url -> url.startsWith(MEDIA_URL), Map.of(
                "data", List.of(
                        "garbage",
                        Map.of("id", "other", "permalink", "https://www.instagram.com/p/ZZZ/"),
                        Map.of("id", "m-a", "permalink", "https://www.instagram.com/reel/AAA111/",
                                "timestamp", "2026-10-01T10:00:00+0000")),
                "paging", Map.of("next", PAGE_2)));
        on(url -> url.equals(PAGE_2), Map.of(
                "data", List.of(Map.of("id", "m-b", "permalink", "https://instagram.com/reel/BBB222/",
                        "timestamp", "2026-10-02T12:30:00Z")),
                "paging", Map.of("next", "https://graph.instagram.com/v21.0/page-3")));
        on(url -> url.contains("/m-a/insights") && url.contains("metric=views&"),
                Map.of("data", List.of(Map.of("name", "views", "values", List.of(Map.of("value", 5000))))));
        on(url -> url.contains("/m-a/insights"), Map.of("data", List.of(
                "junk",
                Map.of("name", "reach", "values", List.of(Map.of("value", 4000))),
                Map.of("name", "likes", "total_value", Map.of("value", 300)),
                Map.of("name", "comments", "values", List.of(Map.of("value", "12"))),
                Map.of("name", "shares", "values", List.of(Map.of("value", 4))),
                Map.of("name", "saved", "values", List.of(Map.of("value", 9))),
                Map.of("name", "ig_reels_avg_watch_time", "values", List.of(Map.of("value", 4500))),
                Map.of("name", "no_value"),
                Map.of("values", List.of(Map.of("value", 1))))));
        on(url -> url.contains("/m-b/insights") && url.contains("metric=views&"),
                Map.of("data", List.of(Map.of("name", "views", "values", List.of(Map.of("value", 70))))));
        on(url -> url.contains("/m-b/insights"), Map.of("data", List.of()));

        Map<String, ViewCount> result = provider.fetchViews(CREATOR, List.of(REEL_A, REEL_B, "not a url"));

        assertThat(result).containsOnlyKeys(REEL_A, REEL_B);
        ViewCount a = result.get(REEL_A);
        assertThat(a.total()).isEqualTo(5000L);
        assertThat(a.geographyKnown()).isFalse();
        VideoMetrics metrics = a.metrics();
        assertThat(metrics.publishedAt()).isEqualTo(Instant.parse("2026-10-01T10:00:00Z"));
        assertThat(metrics.reach()).isEqualTo(4000L);
        assertThat(metrics.likes()).isEqualTo(300L);
        assertThat(metrics.comments()).isEqualTo(12L);
        assertThat(metrics.shares()).isEqualTo(4L);
        assertThat(metrics.saves()).isEqualTo(9L);
        assertThat(metrics.avgWatchSeconds()).isEqualTo(4.5);

        ViewCount b = result.get(REEL_B);
        assertThat(b.total()).isEqualTo(70L);
        assertThat(b.metrics().publishedAt()).isEqualTo(Instant.parse("2026-10-02T12:30:00Z"));
        assertThat(b.metrics().likes()).isNull();
        assertThat(b.metrics().avgWatchSeconds()).isNull();
    }

    @Test
    void mediaWithoutViewsIsSkippedAndMissingExtrasDoNotHurt() {
        on(url -> url.startsWith(MEDIA_URL), Map.of("data", List.of(
                Map.of("id", "m-a", "permalink", "https://www.instagram.com/reel/AAA111/", "timestamp", "вчера"),
                Map.of("id", "m-b", "permalink", "https://www.instagram.com/reel/BBB222/"))));
        on(url -> url.contains("/m-a/insights") && url.contains("metric=views&"),
                Map.of("data", List.of(Map.of("name", "views", "values", List.of(Map.of("value", 10))))));
        failOn(url -> url.contains("/m-a/insights"));
        failOn(url -> url.contains("/m-b/insights"));

        Map<String, ViewCount> result = provider.fetchViews(CREATOR, List.of(REEL_A, REEL_B));

        assertThat(result).containsOnlyKeys(REEL_A);
        assertThat(result.get(REEL_A).total()).isEqualTo(10L);
        assertThat(result.get(REEL_A).metrics()).isEqualTo(VideoMetrics.empty());
    }

    @Test
    void failedMediaListGivesNothing() {
        failOn(url -> url.startsWith(MEDIA_URL));

        assertThat(provider.fetchViews(CREATOR, List.of(REEL_A))).isEmpty();
    }

    @Test
    void searchStopsAfterFivePages() {
        AtomicInteger pages = new AtomicInteger();
        routes.put(url -> true, url -> {
            pages.incrementAndGet();
            return Map.of("data", List.of(Map.of("id", "x", "permalink", "https://instagram.com/reel/OTHER")),
                    "paging", Map.of("next", PAGE_2));
        });

        assertThat(provider.fetchViews(CREATOR, List.of(REEL_A))).isEmpty();
        assertThat(pages).hasValue(5);
    }

    @Test
    void mediaListWithoutPagingEndsSearch() {
        on(url -> url.startsWith(MEDIA_URL), Map.of("data", List.of()));

        assertThat(provider.fetchViews(CREATOR, List.of(REEL_A))).isEmpty();
        org.mockito.Mockito.verify(http, org.mockito.Mockito.times(1)).getJson(any(), any(), any());
    }
}

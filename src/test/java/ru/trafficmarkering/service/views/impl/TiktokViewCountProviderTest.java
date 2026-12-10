package ru.trafficmarkering.service.views.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.application.ViewSource;
import ru.trafficmarkering.service.http.JsonHttpClient;
import ru.trafficmarkering.service.social.SocialTokenService;
import ru.trafficmarkering.service.views.ViewCount;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Просмотры TikTok через Display API: запрос пачками по 20 роликов */
class TiktokViewCountProviderTest {

    private static final Long CREATOR = 4L;
    private static final String TOKEN = "tt-token";

    private final JsonHttpClient http = mock(JsonHttpClient.class);
    private final SocialTokenService tokens = mock(SocialTokenService.class);
    private final TiktokViewCountProvider provider = new TiktokViewCountProvider(http, tokens);

    @BeforeEach
    void setUp() {
        when(tokens.accessToken(CREATOR, Platform.TIKTOK)).thenReturn(Optional.of(TOKEN));
    }

    private static String url(long n) {
        return "https://www.tiktok.com/@creator/video/" + (7300000000000000000L + n);
    }

    private static String id(long n) {
        return String.valueOf(7300000000000000000L + n);
    }

    @Test
    void describesItself() {
        assertThat(provider.platform()).isEqualTo(Platform.TIKTOK);
        assertThat(provider.source()).isEqualTo(ViewSource.TIKTOK_API);
        assertThat(provider.isConfigured()).isTrue();
    }

    @Test
    void withoutTokenOrParsableLinksNothingIsRequested() {
        assertThat(provider.fetchViews(CREATOR, List.of("https://vm.tiktok.com/ZMabc/"))).isEmpty();

        when(tokens.accessToken(CREATOR, Platform.TIKTOK)).thenReturn(Optional.empty());
        assertThat(provider.fetchViews(CREATOR, List.of(url(1)))).isEmpty();

        verifyNoInteractions(http);
    }

    @Test
    void readsCountersAndPublicationDate() {
        when(http.postJson(anyString(), any(), eq(TOKEN), eq("TikTok"))).thenReturn(Map.of("data", Map.of("videos", List.of(
                "junk",
                Map.of("id", id(1), "view_count", 12000, "like_count", 800, "comment_count", 40,
                        "share_count", 15, "create_time", 1_760_000_000L),
                Map.of("id", id(2), "view_count", "300", "create_time", 0),
                Map.of("id", id(3), "like_count", 5),
                Map.of("id", "999", "view_count", 1)))));

        Map<String, ViewCount> result = provider.fetchViews(CREATOR, List.of(url(1), url(2), url(3), "bad"));

        assertThat(result).containsOnlyKeys(url(1), url(2));
        ViewCount first = result.get(url(1));
        assertThat(first.total()).isEqualTo(12000L);
        assertThat(first.metrics().likes()).isEqualTo(800L);
        assertThat(first.metrics().comments()).isEqualTo(40L);
        assertThat(first.metrics().shares()).isEqualTo(15L);
        assertThat(first.metrics().publishedAt()).isEqualTo(Instant.ofEpochSecond(1_760_000_000L));
        ViewCount second = result.get(url(2));
        assertThat(second.total()).isEqualTo(300L);
        assertThat(second.metrics().publishedAt()).isNull();
        assertThat(second.metrics().likes()).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void queriesInBatchesOfTwenty() {
        List<String> urls = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            urls.add(url(i));
        }
        when(http.postJson(anyString(), any(), eq(TOKEN), eq("TikTok")))
                .thenReturn(Map.of("data", Map.of("videos", List.of(Map.of("id", id(0), "view_count", 1)))))
                .thenReturn(Map.of("data", Map.of("videos", List.of(Map.of("id", id(24), "view_count", 2)))));

        Map<String, ViewCount> result = provider.fetchViews(CREATOR, urls);

        assertThat(result).containsOnlyKeys(url(0), url(24));
        ArgumentCaptor<Object> bodies = ArgumentCaptor.forClass(Object.class);
        ArgumentCaptor<String> endpoints = ArgumentCaptor.forClass(String.class);
        verify(http, times(2)).postJson(endpoints.capture(), bodies.capture(), eq(TOKEN), eq("TikTok"));
        assertThat(endpoints.getValue()).startsWith("https://open.tiktokapis.com/v2/video/query/")
                .contains("view_count").contains("create_time");
        List<String> firstChunk = (List<String>) ((Map<String, Object>) ((Map<String, Object>) bodies.getAllValues()
                .get(0)).get("filters")).get("video_ids");
        List<String> secondChunk = (List<String>) ((Map<String, Object>) ((Map<String, Object>) bodies.getAllValues()
                .get(1)).get("filters")).get("video_ids");
        assertThat(firstChunk).hasSize(20).startsWith(id(0));
        assertThat(secondChunk).hasSize(5).endsWith(id(24));
    }
}

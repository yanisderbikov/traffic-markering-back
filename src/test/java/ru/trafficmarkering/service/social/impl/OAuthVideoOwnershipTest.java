package ru.trafficmarkering.service.social.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.social.SocialAccount;
import ru.trafficmarkering.repository.GetterSocialAccount;
import ru.trafficmarkering.service.http.JsonHttpClient;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OAuthVideoOwnershipTest {

    private static final String VIDEO_ID = "abc123xyz";
    private static final String URL = "https://www.youtube.com/shorts/" + VIDEO_ID;

    private final JsonHttpClient httpClient = mock(JsonHttpClient.class);
    private final GetterSocialAccount getterSocialAccount = mock(GetterSocialAccount.class);
    private final User creator = User.builder().id(2L).role(Role.CREATOR).build();
    private final OAuthVideoOwnership ownership = new OAuthVideoOwnership(httpClient, getterSocialAccount);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(ownership, "apiKey", "data-api-key");
        when(getterSocialAccount.getAllActiveByUserIdAndPlatform(2L, Platform.YOUTUBE_SHORTS)).thenReturn(List.of(
                SocialAccount.builder().externalId("UC_first").build(),
                SocialAccount.builder().externalId("UC_second").build()));
    }

    @Test
    void acceptsVideoFromAnyLinkedChannel() {
        videoFrom("UC_second", "Второй канал");

        assertThatCode(() -> ownership.requireOwnedBy(creator, Platform.YOUTUBE_SHORTS, URL))
                .doesNotThrowAnyException();
        verify(httpClient).getJson(contains("id=" + VIDEO_ID), isNull(), eq("YouTube"));
    }

    /** Чужой вирусный Shorts: ключ приложения отдаёт его статистику, но канал не креатора. */
    @Test
    void rejectsVideoFromSomeoneElsesChannel() {
        videoFrom("UC_viral", "Чужой канал");

        assertThatThrownBy(() -> ownership.requireOwnedBy(creator, Platform.YOUTUBE_SHORTS, URL))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).contains("«Чужой канал»");
                });
    }

    @Test
    void unavailableVideoIsRejected() {
        when(httpClient.getJson(any(), isNull(), eq("YouTube"))).thenReturn(Map.of("items", List.of()));

        assertThatThrownBy(() -> ownership.requireOwnedBy(creator, Platform.YOUTUBE_SHORTS, URL))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void withoutApiKeyRefusesInsteadOfAcceptingUnchecked() {
        ReflectionTestUtils.setField(ownership, "apiKey", "");

        assertThatThrownBy(() -> ownership.requireOwnedBy(creator, Platform.YOUTUBE_SHORTS, URL))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    /** TikTok и Instagram по токену креатора чужие ролики не отдают — лишних запросов не делаем. */
    @Test
    void otherPlatformsAreNotChecked() {
        ownership.requireOwnedBy(creator, Platform.TIKTOK, "https://www.tiktok.com/@someone/video/1");

        verify(httpClient, never()).getJson(any(), any(), any());
    }

    private void videoFrom(String channelId, String channelTitle) {
        when(httpClient.getJson(any(), isNull(), eq("YouTube"))).thenReturn(Map.of("items", List.of(
                Map.of("id", VIDEO_ID, "snippet", Map.of("channelId", channelId, "channelTitle", channelTitle)))));
    }
}

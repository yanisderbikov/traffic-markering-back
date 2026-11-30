package ru.trafficmarkering.service.social.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.util.UriComponentsBuilder;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.social.SocialAccount;
import ru.trafficmarkering.repository.GetterSocialAccount;
import ru.trafficmarkering.service.http.JsonHttpClient;
import ru.trafficmarkering.service.http.JsonNode;
import ru.trafficmarkering.util.VideoUrls;

import java.util.List;
import java.util.Map;

/**
 * Владелец ролика в режиме OAuth. TikTok и Instagram отдают просмотры только по токену креатора:
 * чужой ролик там просто не найдётся. YouTube читает статистику по ключу приложения у любого
 * публичного ролика, поэтому канал ролика сверяем с привязанными каналами сами.
 */
@Component
@RequiredArgsConstructor
class OAuthVideoOwnership {

    private static final String NAME = "YouTube";
    private static final String VIDEOS_URL = "https://www.googleapis.com/youtube/v3/videos";

    private final JsonHttpClient httpClient;
    private final GetterSocialAccount getterSocialAccount;

    @Value("${social.youtube.api-key}")
    private String apiKey;

    void requireOwnedBy(User creator, Platform platform, String videoUrl) {
        if (platform != Platform.YOUTUBE_SHORTS) {
            return;
        }
        if (!StringUtils.hasText(apiKey)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Проверка роликов ещё не настроена, напишите в поддержку");
        }
        List<SocialAccount> accounts = getterSocialAccount.getAllActiveByUserIdAndPlatform(creator.getId(), platform);
        if (accounts.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Привяжите аккаунт " + platform.getDescription()
                            + " в профиле: ролик должен быть выложен с подключённого аккаунта");
        }
        String videoId = VideoUrls.youtubeVideoId(videoUrl);
        if (videoId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Не разобрали ссылку на ролик " + platform.getDescription()
                            + ": вставьте ссылку на сам ролик, а не на канал или подборку");
        }

        String url = UriComponentsBuilder.fromUriString(VIDEOS_URL)
                .queryParam("part", "snippet")
                .queryParam("id", videoId)
                .queryParam("key", apiKey)
                .encode()
                .toUriString();
        Map<String, Object> snippet = JsonNode.object(
                JsonNode.firstObject(JsonNode.array(httpClient.getJson(url, null, NAME), "items")), "snippet");
        String channelId = JsonNode.text(snippet, "channelId");
        if (channelId == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Не открыли ролик по ссылке: проверьте, что он опубликован и доступен всем");
        }

        boolean owned = accounts.stream().anyMatch(account -> channelId.equals(account.getExternalId()));
        if (!owned) {
            String title = JsonNode.text(snippet, "channelTitle");
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Ролик выложен с канала " + (title != null ? "«" + title + "»" : channelId)
                            + ", а он не привязан к вашему профилю. Привяжите его и подайте ролик ещё раз");
        }
    }
}

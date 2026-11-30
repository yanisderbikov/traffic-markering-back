package ru.trafficmarkering.service.application.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.repository.GetterApplication;
import ru.trafficmarkering.repository.GetterSocialAccount;
import ru.trafficmarkering.service.http.ShortLinkResolver;
import ru.trafficmarkering.service.social.SocialVideoOwnership;
import ru.trafficmarkering.util.VideoUrls;

import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Проверки ролика перед тем, как он ляжет в отклик: и для обычного отклика, и для работы «ссылка и промокод».
 * Площадка из ссылки, аккаунт этой площадки в профиле, короткая ссылка развёрнута до полной, тот же ролик
 * нигде больше не подан, а под флагом ScrapeCreators ещё и выложен с привязанного аккаунта.
 */
@Component
@RequiredArgsConstructor
class VideoChecks {

    private final GetterApplication getterApplication;
    private final GetterSocialAccount getterSocialAccount;
    private final ShortLinkResolver shortLinkResolver;
    private final SocialVideoOwnership socialVideoOwnership;

    /** Прописывает проверенный ролик в отклик: площадка, полная ссылка, ключ. Статус не трогает. */
    void attach(Application application, Campaign campaign, User creator, String rawVideoUrl) {
        attach(application, campaign, creator, identify(rawVideoUrl));
    }

    /** То же для уже распознанного ролика ({@link #identify}): ссылку второй раз не разворачиваем. */
    void attach(Application application, Campaign campaign, User creator, Video video) {
        requireAcceptedByCampaign(campaign, video.platform());
        requireConnectedAccount(creator, video.platform());
        requireVideoNotSubmitted(video.key(), creator, application);
        socialVideoOwnership.requireOwnedBy(creator, video.platform(), video.url());

        application.setPlatform(video.platform());
        application.setVideoUrl(video.url());
        application.setVideoKey(video.key());
    }

    /**
     * Площадка, полная ссылка и ключ ролика — без платных запросов к площадке. Ключ строится только по id ролика:
     * короткую или редирект-ссылку сначала разворачиваем, а если id так и не нашёлся — 400. Ключ «по адресу»
     * давал бы каждой форме ссылки на один ролик свой ключ, и ролик подавался бы повторно.
     */
    Video identify(String rawVideoUrl) {
        Platform platform = requirePlatform(rawVideoUrl);
        String videoUrl = VideoUrls.videoId(platform, rawVideoUrl) != null
                ? rawVideoUrl
                : shortLinkResolver.resolve(rawVideoUrl);
        // Редирект увёл на другую площадку — это уже не тот ролик, который креатор подаёт
        String videoKey = VideoUrls.detectPlatform(videoUrl) == platform
                ? VideoUrls.videoKey(platform, videoUrl)
                : null;
        if (videoKey == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, unrecognizedVideoHint(platform));
        }
        return new Video(platform, videoUrl, videoKey);
    }

    private static String unrecognizedVideoHint(Platform platform) {
        String example = switch (platform) {
            case TIKTOK -> "tiktok.com/@ник/video/…";
            case INSTAGRAM -> "instagram.com/reel/…";
            default -> "youtube.com/shorts/…";
        };
        return "Не распознали ролик " + platform.getDescription() + " по ссылке — пришлите полную ссылку "
                + "на сам ролик вида " + example;
    }

    private Platform requirePlatform(String videoUrl) {
        Platform platform = VideoUrls.detectPlatform(videoUrl);
        if (platform == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Не удалось определить площадку по ссылке: принимаются ролики YouTube, TikTok и Instagram");
        }
        return platform;
    }

    private void requireAcceptedByCampaign(Campaign campaign, Platform platform) {
        if (campaign.acceptsPlatform(platform)) {
            return;
        }
        String accepted = campaign.getPlatforms().stream()
                .sorted()
                .map(Platform::getDescription)
                .collect(Collectors.joining(", "));
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Объявление не принимает ролики с " + platform.getDescription()
                        + (accepted.isEmpty() ? "" : ": подходят только " + accepted));
    }

    private void requireConnectedAccount(User creator, Platform platform) {
        if (getterSocialAccount.getActiveByUserIdAndPlatform(creator.getId(), platform).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Привяжите аккаунт " + platform.getDescription()
                            + " в профиле: ролик должен быть выложен с подключённого аккаунта");
        }
    }

    /** Тот же ролик в другом отклике — 409; в этом же (повторный расчёт по работе) — можно. */
    private void requireVideoNotSubmitted(String videoKey, User creator, Application current) {
        getterApplication.getActiveByVideoKey(videoKey).ifPresent(existing -> {
            if (current.getId() != null && Objects.equals(existing.getId(), current.getId())) {
                return;
            }
            if (Objects.equals(existing.getCreator().getId(), creator.getId())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Этот ролик уже подан по объявлению «" + existing.getCampaign().getTitle() + "»");
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Этот ролик уже подан на площадке другим креатором");
        });
    }

    /** Распознанный ролик: площадка, полная ссылка (после разворота) и ключ по id ролика. */
    record Video(Platform platform, String url, String key) {
    }
}

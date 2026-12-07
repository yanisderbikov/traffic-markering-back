package ru.trafficmarkering.service.application.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.application.PlacementCheck;
import ru.trafficmarkering.service.scrape.ScrapeCreatorsApi;
import ru.trafficmarkering.service.scrape.ScrapeCreatorsException;
import ru.trafficmarkering.service.scrape.ScrapeVideo;
import ru.trafficmarkering.service.social.SocialIntegration;
import ru.trafficmarkering.util.PromoLinks;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Автопроверка рекламной ссылки в описании ролика по публичным данным ScrapeCreators (1 кредит за запрос).
 * Ищем адрес в тексте описания и сравниваем с рекламной ссылкой так же, как ссылки профиля ({@link PromoLinks}).
 * «Не найдено» — только когда источник отдал описание и нашей ссылки в нём нет; сбой источника или описание,
 * которого источник не отдаёт, — «не удалось проверить», решает менеджер.
 */
@Log4j2
@Component
@RequiredArgsConstructor
class DescriptionLinkChecker {

    private static final int DETAIL_LINKS = 3;

    private final SocialIntegration socialIntegration;
    private final ScrapeCreatorsApi scrapeCreatorsApi;

    /** Проверяет описание ролика и записывает итог в надбавку за ссылку в описании. */
    PlacementCheck check(Application application) {
        Result result = run(application);
        application.description().recordCheck(result.check(), result.detail(), Instant.now());
        return result.check();
    }

    private Result run(Application application) {
        String expected = application.getCampaign().getPromoUrl();
        if (expected == null || application.getPlatform() == null || application.getVideoUrl() == null) {
            return new Result(PlacementCheck.UNKNOWN, "Нет ролика или рекламной ссылки для сравнения");
        }
        if (!socialIntegration.scrape() || !scrapeCreatorsApi.isConfigured()) {
            return new Result(PlacementCheck.UNKNOWN,
                    "Автопроверка описания не подключена — ссылку проверит менеджер");
        }
        ScrapeVideo video;
        try {
            video = scrapeCreatorsApi.video(application.getPlatform(), application.getVideoUrl());
        } catch (ScrapeCreatorsException e) {
            log.info("Ролик {} для проверки описания не открылся: {}", application.getVideoUrl(), e.getMessage());
            return new Result(PlacementCheck.UNKNOWN, "Ролик сейчас не открылся — описание проверит менеджер");
        } catch (RuntimeException e) {
            log.warn("Сбой проверки описания ролика {}", application.getVideoUrl(), e);
            return new Result(PlacementCheck.UNKNOWN, "Ролик сейчас не открылся — описание проверит менеджер");
        }
        String description = video.description();
        if (description == null) {
            return new Result(PlacementCheck.UNKNOWN, application.getPlatform().getDescription()
                    + " не отдал описание ролика — ссылку проверит менеджер");
        }
        Optional<String> found = PromoLinks.findInText(expected, description);
        if (found.isPresent()) {
            return new Result(PlacementCheck.FOUND, "Ссылка в описании ролика: " + found.get());
        }
        List<String> seen = PromoLinks.linksInText(description);
        if (seen.isEmpty()) {
            return new Result(PlacementCheck.MISSING, description.isBlank()
                    ? "У ролика нет описания"
                    : "В описании ролика нет ссылок");
        }
        return new Result(PlacementCheck.MISSING, "В описании ролика другие ссылки: "
                + String.join(", ", seen.subList(0, Math.min(DETAIL_LINKS, seen.size())))
                + (seen.size() > DETAIL_LINKS ? " и ещё " + (seen.size() - DETAIL_LINKS) : ""));
    }

    record Result(PlacementCheck check, String detail) {
    }
}

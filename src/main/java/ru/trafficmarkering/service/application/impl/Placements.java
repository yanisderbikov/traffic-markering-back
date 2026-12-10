package ru.trafficmarkering.service.application.impl;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.controller.FileController;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.application.Placement;
import ru.trafficmarkering.model.application.PlacementCheck;
import ru.trafficmarkering.model.application.PlacementKind;
import ru.trafficmarkering.model.application.PlacementState;
import ru.trafficmarkering.model.campaign.Campaign;

import java.time.Instant;

/** Правила выбора надбавок и доказательств, общие для взятия оффера, подачи и работы с поданной работой. */
final class Placements {

    private Placements() {
    }

    /**
     * Вариант участия по зафиксированным в отклике ставкам: надбавку можно взять, только если объявление
     * её предлагало, когда креатор брал оффер.
     */
    static void choose(Application application, Campaign campaign, boolean withLink, boolean withPromo) {
        if (withLink && !(application.rateParts().link() > 0 && campaign.getPromoUrl() != null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Объявление не платит надбавку за ссылку в профиле");
        }
        if (withPromo && !(application.rateParts().promo() > 0 && campaign.getPromoCode() != null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Объявление не платит надбавку за промокод в закрепе");
        }
        application.setLinkPlacement(Placement.of(withLink));
        application.setPromoPlacement(Placement.of(withPromo));
    }

    /**
     * Ставки надбавок за ссылку под роликом фиксируются один раз: при взятии оффера «ссылки и промокода»
     * или при подаче обычного ролика. Объявление надбавку не предлагает — 0.
     */
    static void freezeVideoLinkBonuses(Application application, Campaign campaign) {
        if (application.getDescriptionBonusKopecks() == null) {
            application.setDescriptionBonusKopecks(campaign.offersDescription() ? campaign.descriptionBonus() : 0L);
        }
        if (application.getCommentBonusKopecks() == null) {
            application.setCommentBonusKopecks(campaign.offersComment() ? campaign.commentBonus() : 0L);
        }
    }

    /** Креатор отметил при подаче, куда поставил рекламную ссылку: в описание ролика и (или) в комментарий. */
    static void chooseVideoLinks(Application application, Campaign campaign, boolean withDescription,
                                 boolean withComment) {
        freezeVideoLinkBonuses(application, campaign);
        if (withDescription && !(application.rateParts().description() > 0 && campaign.getPromoUrl() != null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Объявление не платит надбавку за ссылку в описании ролика");
        }
        if (withComment && !(application.rateParts().comment() > 0 && campaign.getPromoUrl() != null)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Объявление не платит надбавку за ссылку в комментарии");
        }
        application.setDescriptionPlacement(Placement.of(withDescription));
        application.setCommentPlacement(Placement.of(withComment));
    }

    /**
     * Ссылки под роликом при подаче: нашли ссылку в описании — надбавка подтверждена сразу, иначе ждёт
     * менеджера. Ссылку в комментарии автоматически не проверить — её всегда смотрит менеджер.
     *
     * @param descriptionCheck итог автопроверки описания; null — надбавка за описание не выбрана
     */
    static void submitVideoLinks(Application application, PlacementCheck descriptionCheck, String commentLinkUrl,
                                 Instant now) {
        Placement description = application.description();
        if (description.state().selected()) {
            description.resubmit(null, null);
            if (descriptionCheck == PlacementCheck.FOUND) {
                description.decide(PlacementState.VERIFIED, AUTO_DESCRIPTION, null, now);
            }
        }
        Placement comment = application.comment();
        if (comment.state().selected()) {
            comment.resubmit(null, proofUrl(commentLinkUrl));
        }
    }

    static final String AUTO_DESCRIPTION = "Подтверждено автоматически: ссылка найдена в описании ролика";

    /**
     * Решение модератора, заказчика или менеджера по одной надбавке. Подтверждение после конца срока размещения
     * сразу окончательно: держать ссылку дальше креатор не обязан.
     *
     * @return новое состояние надбавки
     */
    static PlacementState decide(Application application, PlacementKind kind, PlacementState decision, String reason,
                                 Long actorId, Instant now) {
        if (decision != PlacementState.VERIFIED && decision != PlacementState.REJECTED) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Надбавку можно только подтвердить или отклонить");
        }
        Placement placement = application.placement(kind);
        switch (placement.state()) {
            case NOT_SELECTED -> throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Креатор не выбирал эту надбавку");
            case EARNED -> throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Надбавка уже засчитана — решение окончательное");
            default -> {
            }
        }
        String note = trimToNull(reason);
        if (decision == PlacementState.REJECTED && note == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Укажите причину отказа: её увидит креатор");
        }
        boolean retentionOver = application.getPlacementRetainUntil() != null
                && !now.isBefore(application.getPlacementRetainUntil());
        PlacementState next = decision == PlacementState.VERIFIED && retentionOver ? PlacementState.EARNED : decision;
        placement.decide(next, note, actorId, now);
        return next;
    }

    /** Ключ доказательства — только из загрузки доказательств размещения. */
    static String proofKey(String value) {
        String key = trimToNull(value);
        if (key == null) {
            return null;
        }
        if (!key.startsWith(FileController.PLACEMENT_PROOF_PREFIX + "/") || key.contains("..")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Файл доказательства не из загрузки доказательств размещения: " + key);
        }
        return key;
    }

    /** Ссылка от креатора на комментарий или профиль: только http(s), чтобы её можно было открыть. */
    static String proofUrl(String value) {
        String url = trimToNull(value);
        if (url == null) {
            return null;
        }
        if (!(url.startsWith("https://") || url.startsWith("http://")) || url.length() > 1024) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Ссылка на комментарий должна начинаться с https://");
        }
        return url;
    }

    static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}

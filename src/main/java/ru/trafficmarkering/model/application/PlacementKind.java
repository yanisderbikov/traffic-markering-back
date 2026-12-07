package ru.trafficmarkering.model.application;

import java.util.List;
import java.util.Locale;

/**
 * Какая надбавка. Ссылка в профиле и промокод в закрепе есть только у объявлений «ссылка и промокод»;
 * ссылка в описании ролика и в комментарии под ним — у объявлений обоих способов оплаты.
 */
public enum PlacementKind {
    LINK("Ссылка в профиле"),
    PROMO("Промокод в закрепе"),
    DESCRIPTION("Ссылка в описании ролика"),
    COMMENT("Ссылка в комментарии");

    /** Надбавки за рекламную ссылку под самим роликом: их креатор отмечает при подаче, а проверяет менеджер */
    public static final List<PlacementKind> VIDEO_LINKS = List.of(DESCRIPTION, COMMENT);

    private final String description;

    PlacementKind(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }

    /** Надбавка за ссылку под роликом: есть у объявлений обоих способов оплаты. */
    public boolean videoLink() {
        return this == DESCRIPTION || this == COMMENT;
    }

    /** Из пути ручки: link / promo / description / comment в любом регистре; null — не распознано. */
    public static PlacementKind fromPath(String value) {
        if (value == null) {
            return null;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}

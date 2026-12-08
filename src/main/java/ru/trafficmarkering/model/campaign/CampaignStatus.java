package ru.trafficmarkering.model.campaign;

/**
 * Жизненный цикл объявления. На публичной доске показываются только ACTIVE:
 * DRAFT ещё не готов, AWAITING_BUDGET заполнен, но бюджет нулевой — запустится сам, как только владелец
 * выделит на него деньги из кошелька, PAUSED заказчик временно снял, COMPLETED отработал своё.
 */
public enum CampaignStatus {
    DRAFT("Черновик"),
    AWAITING_BUDGET("Ждёт бюджета"),
    ACTIVE("Активно"),
    PAUSED("На паузе"),
    COMPLETED("Завершено");

    private final String description;

    CampaignStatus(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }

    /** Запуск: ACTIVE и AWAITING_BUDGET — одно намерение «опубликовать», какое из них — решает бюджет. */
    public boolean isLaunch() {
        return this == ACTIVE || this == AWAITING_BUDGET;
    }

    /** Объявление уже показывали креаторам: черновик и ждущее бюджета — ещё нет, их видит только владелец. */
    public boolean isPublished() {
        return this != DRAFT && this != AWAITING_BUDGET;
    }
}

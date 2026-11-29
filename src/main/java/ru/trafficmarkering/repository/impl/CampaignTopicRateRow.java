package ru.trafficmarkering.repository.impl;

/**
 * Строка нативного запроса {@link CampaignTopicRepo#averageRates}. Публичный по той же причине,
 * что и {@link CampaignSegmentRow}: прокси проекции не любит непубличные интерфейсы.
 */
public interface CampaignTopicRateRow {

    String getCode();

    Double getAverageRate();

    Long getCampaigns();
}

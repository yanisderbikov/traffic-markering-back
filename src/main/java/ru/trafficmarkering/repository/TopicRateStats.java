package ru.trafficmarkering.repository;

/**
 * Ставки заказчиков по тематике в запущенных объявлениях.
 *
 * @param averageRatePerThousandKopecks средняя ставка за 1000 просмотров, в копейках
 * @param campaigns                     сколько объявлений поставили ставку за эту тематику
 */
public record TopicRateStats(long averageRatePerThousandKopecks, long campaigns) {
}

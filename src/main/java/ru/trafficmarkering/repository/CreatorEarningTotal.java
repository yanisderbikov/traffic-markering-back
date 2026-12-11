package ru.trafficmarkering.repository;

import java.time.Instant;

/**
 * Итог начислений EARNING одного креатора по одному объявлению — строка агрегирующего запроса,
 * чтобы рейтинг не поднимал в память весь журнал.
 *
 * @param campaignPublicId null — объявление удалено
 * @param earnedKopecks    сумма начислений в центах
 * @param accruals         сколько было начислений
 */
public record CreatorEarningTotal(Long userId, String accountName, String login,
                                  String campaignPublicId, String campaignTitle,
                                  Long earnedKopecks, Long accruals, Instant lastEarningAt) {
}

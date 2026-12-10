package ru.trafficmarkering.service.rating;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Рейтинг креаторов на момент расчёта: неизменяемый, поэтому один экземпляр
 * спокойно раздаётся из кеша всем запросам сразу.
 *
 * @param standings    креаторы по убыванию заработка, место — позиция в списке
 * @param calculatedAt когда посчитан
 */
public record CreatorRatingSnapshot(List<CreatorStanding> standings, Instant calculatedAt) {

    public CreatorRatingSnapshot {
        standings = List.copyOf(standings);
    }

    public static CreatorRatingSnapshot empty(Instant calculatedAt) {
        return new CreatorRatingSnapshot(List.of(), calculatedAt);
    }

    public int size() {
        return standings.size();
    }

    public Optional<CreatorStanding> find(Long userId) {
        return standings.stream().filter(standing -> standing.userId().equals(userId)).findFirst();
    }

    /**
     * Креатор в рейтинге.
     *
     * @param place         место, с единицы
     * @param name          публичное имя: из профиля, иначе из учётной записи
     * @param earnedKopecks сколько всего начислено за просмотры
     * @param campaigns     заработок по объявлениям, больший сверху
     */
    public record CreatorStanding(int place, Long userId, String name, long earnedKopecks,
                                  List<CampaignEarning> campaigns, Instant lastEarningAt) {

        public CreatorStanding {
            campaigns = List.copyOf(campaigns);
        }
    }

    /**
     * Сколько креатор получил по одному объявлению.
     *
     * @param campaignPublicId публичный номер объявления; null — объявление удалено
     * @param accruals         сколько было начислений
     */
    public record CampaignEarning(String campaignPublicId, String campaignTitle, long earnedKopecks,
                                  int accruals, Instant lastEarningAt) {
    }
}

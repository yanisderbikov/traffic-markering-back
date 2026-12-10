package ru.trafficmarkering.dto.rating;

import io.swagger.v3.oas.annotations.media.Schema;
import ru.trafficmarkering.service.rating.CreatorRatingSnapshot.CreatorStanding;

/** Только публичное: ни почты, ни логина, ни кошелька — то же, что видно в витрине креатора. */
@Schema(description = "Строка рейтинга креаторов")
public record CreatorRatingRowDTO(
        @Schema(description = "Место, с единицы") int place,
        @Schema(description = "ID пользователя-креатора: ведёт на его страницу в рейтинге") Long userId,
        @Schema(description = "Отображаемое имя из профиля, иначе имя учётной записи") String name,
        @Schema(description = "Заработано за просмотры всего, копейки") long earnedKopecks,
        @Schema(description = "По скольким объявлениям были начисления") int campaignsCount
) {
    public static CreatorRatingRowDTO from(CreatorStanding standing) {
        return new CreatorRatingRowDTO(standing.place(), standing.userId(), standing.name(),
                standing.earnedKopecks(), standing.campaigns().size());
    }
}

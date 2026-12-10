package ru.trafficmarkering.dto.rating;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(description = "Креатор в рейтинге: место и заработок по объявлениям")
public record CreatorRatingDetailDTO(
        int place,
        Long userId,
        String name,
        @Schema(description = "Заработано за просмотры всего, копейки") long earnedKopecks,
        @Schema(description = "Креаторов в рейтинге всего") int totalCreators,
        @Schema(description = "Последнее начисление, ISO-8601") String lastEarningAt,
        @Schema(description = "Заработок по объявлениям, больший сверху") List<CreatorCampaignEarningDTO> campaigns,
        @Schema(description = "Когда рейтинг пересчитан, ISO-8601") String updatedAt
) {
}

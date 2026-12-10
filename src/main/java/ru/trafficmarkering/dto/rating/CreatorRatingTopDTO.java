package ru.trafficmarkering.dto.rating;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(description = "Верх рейтинга для плашки на главной")
public record CreatorRatingTopDTO(
        List<CreatorRatingRowDTO> creators,
        @Schema(description = "Сколько креаторов в рейтинге всего") int totalCreators,
        @Schema(description = "Когда рейтинг пересчитан, ISO-8601") String updatedAt
) {
}

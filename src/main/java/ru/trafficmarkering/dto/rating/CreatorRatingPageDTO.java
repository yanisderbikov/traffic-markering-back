package ru.trafficmarkering.dto.rating;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(description = "Страница рейтинга креаторов")
public record CreatorRatingPageDTO(
        List<CreatorRatingRowDTO> items,
        @Schema(description = "Номер страницы, с нуля") int page,
        @Schema(description = "Размер страницы") int size,
        @Schema(description = "Креаторов в рейтинге всего") int totalItems,
        @Schema(description = "Страниц всего") int totalPages,
        @Schema(description = "Когда рейтинг пересчитан, ISO-8601") String updatedAt
) {
}

package ru.trafficmarkering.dto.rating;

import io.swagger.v3.oas.annotations.media.Schema;
import ru.trafficmarkering.service.rating.CreatorRatingSnapshot.CampaignEarning;

@Schema(description = "Сколько креатор заработал на одном объявлении")
public record CreatorCampaignEarningDTO(
        @Schema(description = "Публичный номер объявления; null — объявление удалено") String campaignPublicId,
        String campaignTitle,
        @Schema(description = "Заработано по объявлению, копейки") long earnedKopecks,
        @Schema(description = "Сколько было начислений") int accruals,
        @Schema(description = "Последнее начисление, ISO-8601") String lastEarningAt
) {
    public static CreatorCampaignEarningDTO from(CampaignEarning earning) {
        return new CreatorCampaignEarningDTO(earning.campaignPublicId(), earning.campaignTitle(),
                earning.earnedKopecks(), earning.accruals(),
                earning.lastEarningAt() != null ? earning.lastEarningAt().toString() : null);
    }
}

package ru.trafficmarkering.dto.campaign;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Тематика объявления со средней ставкой по ней и рекомендованной ставкой")
public record CampaignTopicDTO(
        @Schema(description = "Код тематики; его передают в topic при сохранении объявления", example = "TECH")
        String code,
        @Schema(description = "Название тематики", example = "Технологии и гаджеты") String description,
        @Schema(description = "Средняя ставка за 1000 просмотров по тематике, в копейках: по ставкам других заказчиков, "
                + "если их хотя бы три, иначе — оценка рынка из справочника. null — неизвестна", example = "20000")
        Long averageRatePerThousandKopecks,
        @Schema(description = "Сколько объявлений легли в среднюю; 0 — средняя взята из справочника", example = "12")
        long ratedCampaigns,
        @Schema(description = "Рекомендованная ставка: средняя + 5%, округлённая до рубля, в копейках; "
                + "null — средней нет", example = "21000")
        Long recommendedRatePerThousandKopecks
) {
}

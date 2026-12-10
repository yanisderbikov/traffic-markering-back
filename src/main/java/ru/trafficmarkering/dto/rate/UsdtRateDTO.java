package ru.trafficmarkering.dto.rate;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

@Schema(description = "Курс USDT/USD: сколько долларов стоит 1 USDT; суммы платформы в долларах, USDT идёт по номиналу")
public record UsdtRateDTO(
        @Schema(description = "Цена покупки 1 USDT в долларах", example = "1") BigDecimal askPrice,
        @Schema(description = "Цена продажи 1 USDT в долларах", example = "1") BigDecimal bidPrice,
        @Schema(description = "Когда курс получен с биржи, ISO-8601") String fetchedAt,
        @Schema(description = "Источник курса", example = "fixed") String source
) {
}

package ru.trafficmarkering.dto.application;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Просмотры ролика от внешнего анализатора")
public class ViewsUpdateRequestDTO {

    /**
     * Триллион — в десятки раз больше, чем у самого просматриваемого ролика в мире. Потолок нужен, чтобы
     * просмотры × ставка и сумма просмотров по странам не переполняли long.
     */
    public static final long MAX_VIEWS = 1_000_000_000_000L;

    @NotNull(message = "Количество просмотров обязательно")
    @PositiveOrZero(message = "Просмотры не могут быть отрицательными")
    @Max(value = MAX_VIEWS, message = "Просмотров не может быть больше триллиона")
    @Schema(description = "Накопленное число просмотров ролика", required = true, example = "12400")
    private Long views;

    @Schema(description = "Просмотры по странам, коды ISO 3166-1 alpha-2, например {\"RU\": 12000, \"KZ\": 300}; null — география неизвестна")
    private Map<String, @Max(value = MAX_VIEWS, message = "Просмотров по стране не может быть больше триллиона") Long>
            countryViews;
}

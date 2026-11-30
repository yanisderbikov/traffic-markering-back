package ru.trafficmarkering.dto.wallet;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Заявка заказчика на пополнение: сколько он собирается перевести")
public class TopUpCreateRequestDTO {

    @NotNull(message = "Сумма обязательна")
    @Min(value = AmountLimits.MIN_KOPECKS, message = "Сумма должна быть не меньше 1 ₽")
    @Max(value = AmountLimits.MAX_KOPECKS, message = "Сумма должна быть не больше 1 000 000 000 ₽")
    @Schema(description = "Сумма в копейках", requiredMode = Schema.RequiredMode.REQUIRED, example = "5000000")
    private Long amountKopecks;
}

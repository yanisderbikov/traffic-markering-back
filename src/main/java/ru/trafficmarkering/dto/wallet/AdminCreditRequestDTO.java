package ru.trafficmarkering.dto.wallet;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Зачисление админом на кошелёк пользователя без перевода (только dev)")
public class AdminCreditRequestDTO {

    /** Миллиард долларов — чтобы сумма с остатком не переполнила long */
    public static final long MAX_KOPECKS = 100_000_000_000L;

    @NotNull(message = "Сумма обязательна")
    @Positive(message = "Сумма должна быть больше нуля")
    @Max(value = MAX_KOPECKS, message = "Не больше миллиарда долларов за раз")
    @Schema(description = "Сумма в центах", requiredMode = Schema.RequiredMode.REQUIRED, example = "5000000")
    private Long amountKopecks;

    @Size(max = 500, message = "Комментарий не длиннее 500 символов")
    @Schema(description = "Зачем зачислили; пусто — «Зачислено администратором»", example = "Тест запуска оффера")
    private String comment;
}

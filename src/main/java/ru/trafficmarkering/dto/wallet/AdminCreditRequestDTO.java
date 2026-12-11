package ru.trafficmarkering.dto.wallet;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Зачисление админом на кошелёк пользователя по пришедшему напрямую переводу, без комиссии")
public class AdminCreditRequestDTO {

    /** Миллиард долларов — чтобы сумма с остатком не переполнила long */
    public static final long MAX_KOPECKS = 100_000_000_000L;

    @NotNull(message = "Сумма обязательна")
    @Positive(message = "Сумма должна быть больше нуля")
    @Max(value = MAX_KOPECKS, message = "Не больше миллиарда долларов за раз")
    @Schema(description = "Сумма в центах: столько и ляжет на кошелёк, комиссия не удерживается",
            requiredMode = Schema.RequiredMode.REQUIRED, example = "5000000")
    private Long amountKopecks;

    @NotBlank(message = "Укажите номер транзакции перевода")
    @Size(max = 255, message = "Номер транзакции не длиннее 255 символов")
    @Schema(description = "Номер (хеш) транзакции, по которой пришли деньги; один перевод зачисляется только один раз",
            requiredMode = Schema.RequiredMode.REQUIRED, example = "7c1e0f…9a2b")
    private String txId;

    @Size(max = 10, message = "Не больше 10 файлов")
    @Schema(description = "Скриншоты или файлы перевода: ключи из /api/files/transfer-proof/presign; необязательны")
    private List<@Size(max = 512) String> proofKeys;

    @Size(max = 500, message = "Комментарий не длиннее 500 символов")
    @Schema(description = "За что деньги; пусто — «Зачислено администратором»", example = "Оплата по счёту №12")
    private String comment;
}

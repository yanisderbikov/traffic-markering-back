package ru.trafficmarkering.dto.wallet;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Финансист подтверждает поступление: хеш перевода, который он нашёл на адресе платформы")
public class TopUpConfirmRequestDTO {

    @Size(max = 255, message = "Номер транзакции не длиннее 255 символов")
    @Schema(description = "Хеш транзакции TRON (64 символа 0–9, a–f) или ссылка на неё в tronscan. Нужен, если "
            + "заказчик хеш не указал или указал не тот; иначе берётся хеш из заявки",
            example = "https://tronscan.org/#/transaction/7c1e0f…9a2b")
    private String txId;
}

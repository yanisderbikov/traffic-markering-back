package ru.trafficmarkering.dto.wallet;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Можно ли сейчас зачислять деньги вручную")
public record AdminCreditStatusDTO(
        @Schema(description = "true — на этом окружении включено (WALLET_ADMIN_CREDIT_ENABLED), обычно только dev")
        boolean enabled
) {
}

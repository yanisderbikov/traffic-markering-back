package ru.trafficmarkering.dto.wallet;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Можно ли сейчас зачислять деньги вручную")
public record AdminCreditStatusDTO(
        @Schema(description = "true — на этом окружении включено (только Railway development и локально)")
        boolean enabled
) {
}

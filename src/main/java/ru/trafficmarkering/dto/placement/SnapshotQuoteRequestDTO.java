package ru.trafficmarkering.dto.placement;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Ролик для расчёта работы «ссылка и промокод»")
public class SnapshotQuoteRequestDTO {

    @NotBlank(message = "Ссылка на ролик обязательна")
    @Size(max = 1024, message = "Ссылка не длиннее 1024 символов")
    @Schema(description = "Ссылка на выложенный ролик: YouTube, TikTok или Instagram", required = true,
            example = "https://www.tiktok.com/@demo/video/123")
    private String videoUrl;

    @Size(max = 64, message = "Тематика не длиннее 64 символов")
    @Schema(description = "Тематика ролика из contentRates объявления; обязательна, если заказчик задал ставки по тематикам",
            example = "CS и Dota 2")
    private String contentTopic;

    @Schema(description = "Рекламная ссылка объявления стоит в описании ролика — надбавка за ссылку в описании")
    private boolean withDescriptionLink;

    @Schema(description = "Рекламная ссылка объявления оставлена в комментарии к ролику — надбавка за ссылку в комментарии")
    private boolean withCommentLink;
}

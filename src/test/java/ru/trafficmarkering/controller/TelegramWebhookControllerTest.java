package ru.trafficmarkering.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.trafficmarkering.service.studio.telegram.StudioBot;
import ru.trafficmarkering.service.studio.telegram.StudioBotInfo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Вебхук пропускает только запросы с секретом Telegram */
class TelegramWebhookControllerTest {

    private final StudioBotInfo info = mock(StudioBotInfo.class);
    private final StudioBot bot = mock(StudioBot.class);
    private final TelegramWebhookController controller = new TelegramWebhookController(info, bot);
    private JsonNode update;

    @BeforeEach
    void setUp() throws Exception {
        update = new ObjectMapper().readTree("{\"update_id\":1}");
        when(info.enabled()).thenReturn(true);
        when(info.webhookSecret()).thenReturn("s3cret");
    }

    @Test
    void disabledBotIsNotFound() {
        when(info.enabled()).thenReturn(false);

        assertThat(controller.update("s3cret", update).getStatusCode().value()).isEqualTo(404);
        verify(bot, never()).accept(any());
    }

    @Test
    void missingOrWrongSecretIsUnauthorized() {
        assertThat(controller.update(null, update).getStatusCode().value()).isEqualTo(401);
        assertThat(controller.update("s3cre", update).getStatusCode().value()).isEqualTo(401);
        assertThat(controller.update("S3CRET", update).getStatusCode().value()).isEqualTo(401);
        verify(bot, never()).accept(any());
    }

    @Test
    void rightSecretHandsUpdateToBot() {
        assertThat(controller.update("s3cret", update).getStatusCode().value()).isEqualTo(200);
        verify(bot).accept(update);
    }
}

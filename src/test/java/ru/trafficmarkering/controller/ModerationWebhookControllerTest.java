package ru.trafficmarkering.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.trafficmarkering.service.moderation.ModerationBot;
import ru.trafficmarkering.service.moderation.ModerationTelegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Вебхук бота модерации пропускает только запросы с верным секретом */
class ModerationWebhookControllerTest {

    private final ModerationTelegram telegram = mock(ModerationTelegram.class);
    private final ModerationBot bot = mock(ModerationBot.class);
    private final ModerationWebhookController controller = new ModerationWebhookController(telegram, bot);
    private final JsonNode update = new ObjectMapper().createObjectNode().put("update_id", 1);

    @BeforeEach
    void setUp() {
        when(telegram.enabled()).thenReturn(true);
        when(telegram.webhookSecret()).thenReturn("s3cret");
    }

    @Test
    @DisplayName("Бот не настроен — 404")
    void disabledBot() {
        when(telegram.enabled()).thenReturn(false);
        assertThat(controller.update("s3cret", update).getStatusCode().value()).isEqualTo(404);
        verify(bot, never()).accept(any());
    }

    @Test
    @DisplayName("Без секрета или с чужим — 401, обновление не обрабатывается")
    void wrongSecret() {
        assertThat(controller.update(null, update).getStatusCode().value()).isEqualTo(401);
        assertThat(controller.update("guess", update).getStatusCode().value()).isEqualTo(401);
        verify(bot, never()).accept(any());
    }

    @Test
    @DisplayName("Верный секрет — обновление уходит боту")
    void rightSecret() {
        assertThat(controller.update("s3cret", update).getStatusCode().value()).isEqualTo(200);
        verify(bot).accept(update);
    }
}

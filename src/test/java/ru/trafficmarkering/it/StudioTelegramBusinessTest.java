package ru.trafficmarkering.it;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ru.trafficmarkering.service.studio.telegram.StudioBotInfo;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Вебхук Telegram-бота студии в окружении без токена бота: адрес открыт без JWT (его зовёт Telegram),
 * но при выключенном боте отвечает 404 и ничего не делает.
 */
class StudioTelegramBusinessTest extends BusinessTest {

    @Autowired
    private StudioBotInfo botInfo;

    private static Map<String, Object> update() {
        return Map.of("update_id", 1, "message", Map.of("message_id", 1, "text", "/start",
                "chat", Map.of("id", 555, "type", "private"), "from", Map.of("id", 555)));
    }

    @Test
    void webhookOfDisabledBotIsNotFoundEvenWithSecret() {
        assertThat(botInfo.enabled()).isFalse();
        assertThat(botInfo.username()).isNull();

        call(post(StudioBotInfo.WEBHOOK_PATH), null, update()).andExpect(status().isNotFound());
        call(post(StudioBotInfo.WEBHOOK_PATH).header("X-Telegram-Bot-Api-Secret-Token", botInfo.webhookSecret()),
                null, update()).andExpect(status().isNotFound());
    }

    @Test
    void webhookDoesNotNeedUserToken() {
        // с токеном пользователя или без — ответ одинаковый: вебхук не про пользователей сайта
        call(post(StudioBotInfo.WEBHOOK_PATH), creator(), update()).andExpect(status().isNotFound());
    }

    @Test
    void webhookAddressPointsToController() {
        assertThat(botInfo.webhookUrl()).endsWith(StudioBotInfo.WEBHOOK_PATH);
    }
}

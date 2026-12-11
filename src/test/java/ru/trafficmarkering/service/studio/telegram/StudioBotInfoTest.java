package ru.trafficmarkering.service.studio.telegram;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.trafficmarkering.config.StudioProperties;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Имя бота, секрет и адрес вебхука, регистрация при старте */
class StudioBotInfoTest {

    private final ObjectMapper json = new ObjectMapper();
    private final TelegramClient client = mock(TelegramClient.class);
    private StudioProperties properties;

    @BeforeEach
    void setUp() {
        properties = new StudioProperties();
        properties.getTelegram().setBotToken("123:abc");
    }

    private StudioBotInfo info(String backUrl, String siteUrl) {
        return new StudioBotInfo(properties, client, backUrl, siteUrl);
    }

    @Test
    void disabledBotHasNoNameAndRegistersNothing() {
        properties.getTelegram().setBotToken("");
        StudioBotInfo info = info("https://back", "https://site");

        assertThat(info.enabled()).isFalse();
        assertThat(info.username()).isNull();
        info.register();

        verifyNoInteractions(client);
    }

    @Test
    void configuredUsernameIsCleanedAndNotAskedFromTelegram() {
        properties.getTelegram().setBotUsername(" @offer_bot ");

        assertThat(info("https://back", "https://site").username()).isEqualTo("offer_bot");
        verifyNoInteractions(client);
    }

    @Test
    void usernameIsTakenFromGetMeOnceAndRetriedAfterFailure() throws Exception {
        when(client.call(eq("getMe"), anyMap()))
                .thenThrow(new TelegramClient.TelegramException(0, "Telegram недоступен"))
                .thenReturn(json.readTree("{\"username\":\"from_api_bot\"}"));
        StudioBotInfo info = info("https://back", "https://site");

        assertThat(info.username()).isNull();
        assertThat(info.username()).isEqualTo("from_api_bot");
        assertThat(info.username()).isEqualTo("from_api_bot");
        verify(client, times(2)).call(eq("getMe"), anyMap());
    }

    @Test
    void webhookSecretFromSettingsOrDerivedFromToken() {
        properties.getTelegram().setWebhookSecret("  my-secret ");
        assertThat(info("https://back", "https://site").webhookSecret()).isEqualTo("my-secret");

        properties.getTelegram().setWebhookSecret("");
        String derived = info("https://back", "https://site").webhookSecret();
        assertThat(derived).hasSize(48).matches("[0-9a-f]+");
        // стабилен между перезапусками и зависит от токена
        assertThat(info("https://back", "https://site").webhookSecret()).isEqualTo(derived);
        properties.getTelegram().setBotToken("other:token");
        assertThat(info("https://back", "https://site").webhookSecret()).isNotEqualTo(derived);
    }

    @Test
    void webhookUrlFromBaseOrBackUrl() {
        assertThat(info("https://api.getoffer.now/", null).webhookUrl())
                .isEqualTo("https://api.getoffer.now/api/telegram/webhook");
        properties.getTelegram().setWebhookBaseUrl("https://hook.getoffer.now//");
        assertThat(info("https://api.getoffer.now", null).webhookUrl())
                .isEqualTo("https://hook.getoffer.now/api/telegram/webhook");
    }

    @Test
    @SuppressWarnings("unchecked")
    void registerSetsWebhookCommandsMenuAndName() throws Exception {
        when(client.call(eq("getMe"), anyMap())).thenReturn(json.readTree("{\"username\":\"offer_bot\"}"));
        StudioBotInfo info = info("https://api.getoffer.now", "https://getoffer.now/");

        info.register();

        ArgumentCaptor<Map<String, Object>> webhook = ArgumentCaptor.forClass(Map.class);
        verify(client).call(eq("setWebhook"), webhook.capture());
        assertThat(webhook.getValue())
                .containsEntry("url", "https://api.getoffer.now/api/telegram/webhook")
                .containsEntry("secret_token", info.webhookSecret())
                .containsEntry("allowed_updates", List.of("message", "callback_query"));
        ArgumentCaptor<Map<String, Object>> commands = ArgumentCaptor.forClass(Map.class);
        verify(client).call(eq("setMyCommands"), commands.capture());
        assertThat(commands.getValue().get("commands").toString()).contains("command=login", "command=jobs", "command=help");
        ArgumentCaptor<Map<String, Object>> menu = ArgumentCaptor.forClass(Map.class);
        verify(client).call(eq("setChatMenuButton"), menu.capture());
        assertThat(menu.getValue().toString()).contains("url=https://getoffer.now/app");
        // облако Telegram: разлогиниваться не нужно
        verify(client, never()).logOutFromCloud();
        assertThat(info.username()).isEqualTo("offer_bot");
    }

    @Test
    void registerOnLocalServerLogsOutFromCloudFirst() throws Exception {
        properties.getTelegram().setApiUrl("http://telegram-bot-api:8081");
        when(client.call(eq("getMe"), anyMap())).thenReturn(json.readTree("{}"));
        properties.getTelegram().setBotUsername("configured_bot");
        StudioBotInfo info = info("https://api.getoffer.now", "http://localhost:3000");

        info.register();

        var order = inOrder(client);
        order.verify(client).logOutFromCloud();
        order.verify(client).call(eq("setWebhook"), anyMap());
        // мини-приложение только по HTTPS — кнопку меню не ставим
        verify(client, never()).call(eq("setChatMenuButton"), anyMap());
        // getMe без имени — остаётся имя из настроек
        assertThat(info.username()).isEqualTo("configured_bot");
    }

    @Test
    void registerSkipsWhenTurnedOffOrNotHttps() {
        properties.getTelegram().setRegisterWebhook(false);
        info("https://back", "https://site").register();
        verifyNoInteractions(client);

        properties.getTelegram().setRegisterWebhook(true);
        info("http://localhost:8090", "https://site").register();
        verifyNoInteractions(client);
    }

    @Test
    void registerFailureIsLoggedNotThrown() {
        when(client.call(anyString(), any())).thenThrow(new TelegramClient.TelegramException(401, "Unauthorized"));

        info("https://back", "https://site").register();

        verify(client).call(eq("setWebhook"), anyMap());
        verify(client, never()).call(eq("setMyCommands"), anyMap());
    }
}

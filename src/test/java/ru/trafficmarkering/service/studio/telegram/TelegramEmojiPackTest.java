package ru.trafficmarkering.service.studio.telegram;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.trafficmarkering.config.StudioProperties;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Пак иконок грузится из Telegram один раз и дополняет ручную разметку */
class TelegramEmojiPackTest {

    private final ObjectMapper json = new ObjectMapper();
    private final TelegramClient studioClient = mock(TelegramClient.class);
    private StudioProperties properties;

    @BeforeEach
    void setUp() {
        properties = new StudioProperties();
        properties.getTelegram().setBotToken("123:abc");
        TelegramEmoji.reset();
    }

    @AfterEach
    void reset() {
        TelegramEmoji.reset();
    }

    private static final String SET = "{\"name\":\"tgiosicons\",\"stickers\":["
            + "{\"emoji\":\"⏸\",\"custom_emoji_id\":\"111\"},"
            + "{\"emoji\":\"⏸\",\"custom_emoji_id\":\"112\"},"
            + "{\"emoji\":\"\",\"custom_emoji_id\":\"113\"},"
            + "{\"emoji\":\"🔔\"}]}";

    @Test
    void parseTakesFirstIconPerEmojiAndSkipsBroken() throws Exception {
        assertThat(TelegramEmojiPack.parse(json.readTree(SET))).isEqualTo(Map.of("⏸", "111"));
        assertThat(TelegramEmojiPack.parse(json.readTree("{}"))).isEmpty();
    }

    @Test
    void loadsOnStartOnceAndExtendsMapping() throws Exception {
        when(studioClient.call(eq("getStickerSet"), anyMap())).thenReturn(json.readTree(SET));
        TelegramEmojiPack pack = new TelegramEmojiPack(studioClient, properties);
        assertThat(TelegramEmoji.known("⏸")).isFalse();

        pack.loadOnStart();
        pack.loadWith(mock(TelegramClient.class));
        pack.loadOnStart();

        verify(studioClient, times(1)).call("getStickerSet", Map.of("name", "tgiosicons"));
        assertThat(TelegramEmoji.known("⏸")).isTrue();
        assertThat(TelegramEmoji.html("⏸ пауза")).contains("emoji-id=\"111\"");
    }

    @Test
    void failedLoadKeepsManualMappingAndRetriesWithAnotherBot() throws Exception {
        when(studioClient.call(eq("getStickerSet"), anyMap()))
                .thenThrow(new TelegramClient.TelegramException(400, "STICKERSET_INVALID"));
        TelegramClient moderationClient = mock(TelegramClient.class);
        when(moderationClient.call(eq("getStickerSet"), anyMap())).thenReturn(json.readTree(SET));
        TelegramEmojiPack pack = new TelegramEmojiPack(studioClient, properties);

        pack.loadOnStart();
        assertThat(TelegramEmoji.known("⏸")).isFalse();
        assertThat(TelegramEmoji.known("✅")).isTrue();

        pack.loadWith(moderationClient);
        assertThat(TelegramEmoji.known("⏸")).isTrue();
    }

    @Test
    void nothingLoadedWhenBotOffEmojiOffOrNoPack() {
        properties.getTelegram().setBotToken("");
        new TelegramEmojiPack(studioClient, properties).loadOnStart();

        properties.getTelegram().setBotToken("123:abc");
        properties.getTelegram().setCustomEmoji(false);
        new TelegramEmojiPack(studioClient, properties).loadOnStart();

        properties.getTelegram().setCustomEmoji(true);
        properties.getTelegram().setEmojiPack(" ");
        new TelegramEmojiPack(studioClient, properties).loadOnStart();
        properties.getTelegram().setEmojiPack(null);
        new TelegramEmojiPack(studioClient, properties).loadWith(studioClient);

        verifyNoInteractions(studioClient);
    }
}

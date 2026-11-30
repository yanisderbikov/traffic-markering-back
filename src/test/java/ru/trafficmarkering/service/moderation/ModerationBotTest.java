package ru.trafficmarkering.service.moderation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ru.trafficmarkering.config.ModerationProperties;
import ru.trafficmarkering.model.application.ApplicationStatus;
import ru.trafficmarkering.model.moderation.Moderator;
import ru.trafficmarkering.service.studio.telegram.TelegramClient;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Менеджер всегда получает ответ бота — даже когда обработка нажатия упала */
class ModerationBotTest {

    private static final long TELEGRAM_ID = 77L;

    private final ObjectMapper json = new ObjectMapper();
    private final ModerationTelegram telegram = mock(ModerationTelegram.class);
    private final TelegramClient client = mock(TelegramClient.class);
    private final ModerationQueue queue = mock(ModerationQueue.class);
    private final ModeratorRoster roster = mock(ModeratorRoster.class);
    private ModerationBot bot;

    @BeforeEach
    void setUp() {
        when(telegram.client()).thenReturn(client);
        Moderator moderator = Moderator.builder().id(1L).username("ivan_moder").telegramId(TELEGRAM_ID).build();
        when(roster.access(eq(TELEGRAM_ID), any(), any(), anyLong())).thenReturn(Optional.of(moderator));
        bot = new ModerationBot(telegram, queue, roster, new ModerationProperties());
    }

    @AfterEach
    void tearDown() {
        bot.stop();
    }

    private JsonNode update(String body) throws Exception {
        return json.readTree(body.replace('\'', '"'));
    }

    @Test
    void buttonIsAnsweredWhenDecisionFails() throws Exception {
        when(queue.decide(5L, TELEGRAM_ID, ApplicationStatus.APPROVED, null)).thenThrow(new RuntimeException("Database exception"));

        bot.handle(update("{'update_id':1,'callback_query':{'id':'cb1','data':'ok:5','from':{'id':77,'username':'ivan_moder'},"
                + "'message':{'message_id':100,'chat':{'id':77,'type':'private'}}}}"));

        verify(client).answerCallback(eq("cb1"), contains("ещё раз"));
    }

    @Test
    void buttonIsAnsweredWhenRosterFails() throws Exception {
        when(roster.access(anyLong(), any(), any(), anyLong())).thenThrow(new RuntimeException("Database exception"));

        bot.handle(update("{'update_id':2,'callback_query':{'id':'cb2','data':'ok:5','from':{'id':77},"
                + "'message':{'message_id':100,'chat':{'id':77,'type':'private'}}}}"));

        verify(client).answerCallback(eq("cb2"), contains("ещё раз"));
    }

    @Test
    void customReasonFailureIsReported() throws Exception {
        when(queue.awaitingReason(TELEGRAM_ID)).thenReturn(Optional.of(5L));
        when(queue.decide(eq(5L), eq(TELEGRAM_ID), eq(ApplicationStatus.REJECTED), anyString()))
                .thenThrow(new RuntimeException("Database exception"));

        bot.handle(update("{'update_id':3,'message':{'message_id':101,'text':'Нет логотипа в кадре',"
                + "'from':{'id':77,'username':'ivan_moder'},'chat':{'id':77,'type':'private'}}}"));

        verify(client).sendMessage(eq(TELEGRAM_ID), contains("отправьте причину ещё раз"), isNull(), isNull());
    }
}

package ru.trafficmarkering.service.studio.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import ru.trafficmarkering.config.StudioProperties;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.studio.StudioChatDraft;
import ru.trafficmarkering.model.studio.StudioProfile;
import ru.trafficmarkering.repository.StudioChatDraftRepository;
import ru.trafficmarkering.repository.StudioJobRepository;
import ru.trafficmarkering.repository.StudioProfileRepository;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.service.auth.telegram.TelegramAuthService;
import ru.trafficmarkering.service.studio.StudioService;
import ru.trafficmarkering.service.studio.StudioStorage;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StudioBotTest {

    private final ObjectMapper json = new ObjectMapper();

    @Mock private TelegramClient client;
    @Mock private StudioService studio;
    @Mock private StudioNotifier notifier;
    @Mock private StudioStorage storage;
    @Mock private StudioProfileRepository profiles;
    @Mock private StudioChatDraftRepository drafts;
    @Mock private StudioJobRepository jobs;
    @Mock private UserRepository users;
    @Mock private ru.trafficmarkering.service.auth.telegram.TelegramAuthService authService;

    private StudioBot bot;
    private final User user = User.builder().id(7L).role(Role.CREATOR).name("Аня").username("anya@example.com").build();

    @BeforeEach
    void setUp() {
        bot = new StudioBot(client, studio, notifier, storage, profiles, drafts, jobs, users, new StudioProperties(),
                "https://dev.getoffer.now", new TelegramAuthBot(client, authService));
        when(users.findById(7L)).thenReturn(Optional.of(user));
        when(drafts.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private JsonNode message(String extra) throws Exception {
        return json.readTree("{\"update_id\":1,\"message\":{\"message_id\":10,\"chat\":{\"id\":555,\"type\":\"private\"},"
                + "\"from\":{\"id\":555,\"username\":\"anya\"}," + extra + "}}");
    }

    private JsonNode callback(String data) throws Exception {
        return callback(data, 555L);
    }

    private JsonNode callback(String data, long from) throws Exception {
        return json.readTree("{\"update_id\":3,\"callback_query\":{\"id\":\"cb\",\"data\":\"" + data + "\","
                + "\"from\":{\"id\":" + from + ",\"username\":\"anya\"},\"message\":{\"message_id\":11,\"chat\":{\"id\":" + from + "}}}}");
    }

    @Test
    void startWithLinkCodeAsksBeforeLinking() throws Exception {
        // Ссылку прислал посторонний: Telegram жертвы уже привязан к её учётке — без кнопки он не переезжает
        User victim = User.builder().id(9L).role(Role.CREATOR).name("Аня").username("real.anya@example.com").build();
        when(studio.previewTelegramLink("link_abc", 555L)).thenReturn(new StudioService.TelegramLinkPreview(user, victim, "@old_anya"));

        bot.handle(message("\"text\":\"/start link_abc\""));

        verify(studio, never()).confirmTelegramLink(anyString(), anyLong(), any());
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object> markup = ArgumentCaptor.forClass(Object.class);
        verify(client).sendMessage(eq(555L), text.capture(), markup.capture(), isNull());
        // Своя учётка — почтой целиком, чужая — маской: похожую маску и то же имя подобрать можно, полную почту — нет
        assertThat(text.getValue()).contains("Привязать этот Telegram", "an***@example.com",
                "Это другой аккаунт", "привязан к вашему аккаунту", "(real.anya@example.com)",
                "Имена совпадают", "Telegram @old_anya — его заменит этот", "Это не я")
                .doesNotContain("re***@example.com");
        assertThat(markup.getValue().toString()).contains("lk:link_abc:555:ok", "lk:link_abc:555:no");
    }

    @Test
    void linkButtonConfirmsLink() throws Exception {
        when(studio.confirmTelegramLink("link_abc", 555L, "anya")).thenReturn(7L);

        bot.handle(callback("lk:link_abc:555:ok"));

        verify(studio, times(1)).confirmTelegramLink("link_abc", 555L, "anya");
        verify(client).editMessage(eq(555L), eq(11L), contains("Telegram привязан к аккаунту"), any());
    }

    @Test
    void forwardedLinkQuestionCannotBeConfirmedByAnotherTelegram() throws Exception {
        // Вопрос открыл злоумышленник (555) и переслал жертве (999): её нажатие ничего не привязывает и ничего ей не пишет
        bot.handle(callback("lk:link_abc:555:ok", 999L));
        bot.handle(callback("lk:link_abc:555:no", 999L));

        verify(studio, never()).confirmTelegramLink(anyString(), anyLong(), any());
        verify(client, times(2)).answerCallback(eq("cb"), contains("не для вас"));
        verify(client, never()).editMessage(anyLong(), anyLong(), any(), any());
        verify(client, never()).sendMessage(anyLong(), any(), any(), any());
    }

    @Test
    void linkButtonWithoutOpenerIsStale() throws Exception {
        bot.handle(callback("lk:link_abc:ok"));
        bot.handle(callback("lk:link_abc:x:ok"));

        verify(studio, never()).confirmTelegramLink(anyString(), anyLong(), any());
        verify(client, times(2)).answerCallback(eq("cb"), contains("устарела"));
    }

    @Test
    void notMeButtonLeavesAccountsAlone() throws Exception {
        bot.handle(callback("lk:link_abc:555:no"));

        verify(studio, never()).confirmTelegramLink(anyString(), anyLong(), any());
        verify(client).editMessage(eq(555L), eq(11L), contains("Привязка отменена"), isNull());
    }

    @Test
    void sameAccountRelinkNeedsNoQuestion() throws Exception {
        when(studio.previewTelegramLink("link_abc", 555L)).thenReturn(new StudioService.TelegramLinkPreview(user, user, null));
        when(studio.confirmTelegramLink("link_abc", 555L, "anya")).thenReturn(7L);

        bot.handle(message("\"text\":\"/start link_abc\""));

        verify(studio).confirmTelegramLink("link_abc", 555L, "anya");
        verify(client).sendMessage(eq(555L), contains("привязан"), any(), isNull());
    }

    @Test
    void accountIsMasked() {
        assertThat(StudioBot.maskedAccount(user)).isEqualTo(" (an***@example.com)");
        assertThat(StudioBot.maskedAccount(User.builder().username("ab@x.ru").build())).isEqualTo(" (a***@x.ru)");
        assertThat(StudioBot.maskedAccount(User.builder().username("tg:555").build())).isEqualTo(" (вход через Telegram)");
        assertThat(StudioBot.fullAccount(user)).isEqualTo(" (anya@example.com)");
        // Самый длинный Telegram ID (52 бита) — всё равно в лимит callback_data
        assertThat(("lk:link_" + "0".repeat(32) + ":" + ((1L << 52) - 1) + ":ok").length()).isLessThanOrEqualTo(64);
    }

    @Test
    void accountAgeIsShownWithoutTimeZones() {
        java.time.Instant now = java.time.Instant.parse("2026-12-01T12:00:00Z");
        assertThat(StudioBot.created(User.builder().build(), now)).isEmpty();
        assertThat(StudioBot.created(User.builder().createdAt(now.minusSeconds(3600)).build(), now))
                .isEqualTo(", создан меньше суток назад");
        assertThat(StudioBot.created(User.builder().createdAt(now.minus(java.time.Duration.ofDays(1))).build(), now))
                .isEqualTo(", создан 1 день назад");
        assertThat(StudioBot.created(User.builder().createdAt(now.minus(java.time.Duration.ofDays(3))).build(), now))
                .isEqualTo(", создан 3 дня назад");
        assertThat(StudioBot.created(User.builder().createdAt(now.minus(java.time.Duration.ofDays(11))).build(), now))
                .isEqualTo(", создан 11 дней назад");
        assertThat(StudioBot.created(User.builder().createdAt(now.minus(java.time.Duration.ofDays(150))).build(), now))
                .isEqualTo(", создан 5 месяцев назад");
        assertThat(StudioBot.created(User.builder().createdAt(now.minus(java.time.Duration.ofDays(800))).build(), now))
                .isEqualTo(", создан 2 года назад");
    }

    @Test
    void doubleTapOnModeImportsVideoOnce() throws Exception {
        when(profiles.findByTelegramId(555L)).thenReturn(Optional.of(StudioProfile.builder().userId(7L).telegramId(555L).build()));
        java.util.UUID draftId = java.util.UUID.randomUUID();
        when(drafts.findById(draftId)).thenReturn(Optional.of(StudioChatDraft.builder().id(draftId).userId(7L).chatId(555L)
                .messageId(10L).fileId("F1").filename("clip.mp4").createdAt(java.time.Instant.now()).build()));
        when(drafts.consume(eq(draftId), eq(7L), any())).thenReturn(1, 0);
        when(studio.remaining(user)).thenReturn(5);
        when(studio.enqueue(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new ru.trafficmarkering.service.studio.StudioException("Дневной лимит исчерпан."));

        bot.handle(callback("d:" + draftId + ":q:small"));
        bot.handle(callback("d:" + draftId + ":q:small"));

        verify(client, times(1)).download(eq("F1"), any(), anyLong());
        verify(client).answerCallback("cb", "Это видео уже обрабатывается");
    }

    @Test
    void emailLoginWithTelegramIsAnnouncedInChat() {
        new TelegramAuthBot(client, authService).onLinked(
                new ru.trafficmarkering.service.auth.telegram.TelegramLinkedEvent(555L, "Аня", "anya@example.com", true));
        verify(client).sendMessage(eq(555L), contains("вы вошли на сайт"), any(), isNull());
    }

    @Test
    void unlinkedUserIsOfferedLoginOrRegistration() throws Exception {
        when(profiles.findByTelegramId(555L)).thenReturn(Optional.empty());
        when(authService.openFromBot(any(), isNull())).thenReturn(new TelegramAuthService.BotStep(
                TelegramAuthService.Step.CHOOSE_ACCOUNT, "abc", null, null, null, null));
        bot.handle(message("\"text\":\"/jobs\""));
        ArgumentCaptor<Object> markup = ArgumentCaptor.forClass(Object.class);
        verify(client).sendMessage(eq(555L), contains("не привязан"), markup.capture(), isNull());
        assertThat(markup.getValue().toString()).contains("au:abc:have", "au:abc:cr", "au:abc:cu")
                .doesNotContain("au:abc:no");
    }

    @Test
    void creatorStartLinkGreetsCreator() throws Exception {
        when(profiles.findByTelegramId(555L)).thenReturn(Optional.empty());
        when(authService.openFromBot(any(), eq(ru.trafficmarkering.model.Role.CREATOR))).thenReturn(new TelegramAuthService.BotStep(
                TelegramAuthService.Step.CHOOSE_ACCOUNT, "abc", null, ru.trafficmarkering.model.Role.CREATOR, null, null));
        bot.handle(message("\"text\":\"/start creator\""));
        ArgumentCaptor<Object> markup = ArgumentCaptor.forClass(Object.class);
        verify(client).sendMessage(eq(555L), contains("Привет, креатор"), markup.capture(), isNull());
        assertThat(markup.getValue().toString()).contains("au:abc:cr", "au:abc:have").doesNotContain("au:abc:cu");
    }

    @Test
    void customerStartLinkGreetsCustomer() throws Exception {
        when(profiles.findByTelegramId(555L)).thenReturn(Optional.empty());
        when(authService.openFromBot(any(), eq(ru.trafficmarkering.model.Role.CUSTOMER))).thenReturn(new TelegramAuthService.BotStep(
                TelegramAuthService.Step.CHOOSE_ACCOUNT, "abc", null, ru.trafficmarkering.model.Role.CUSTOMER, null, null));
        bot.handle(message("\"text\":\"/start customer\""));
        ArgumentCaptor<Object> markup = ArgumentCaptor.forClass(Object.class);
        verify(client).sendMessage(eq(555L), contains("для рекламодателей"), markup.capture(), isNull());
        assertThat(markup.getValue().toString()).contains("au:abc:cu").doesNotContain("au:abc:cr");
    }

    @Test
    void startFromSiteAsksConfirmationForLinkedAccount() throws Exception {
        when(authService.openFromSite(eq("abc"), any())).thenReturn(new TelegramAuthService.BotStep(
                TelegramAuthService.Step.CONFIRM_LOGIN, "abc", user, null, null, "Chrome, macOS"));
        bot.handle(message("\"text\":\"/start auth_abc\""));
        ArgumentCaptor<Object> markup = ArgumentCaptor.forClass(Object.class);
        verify(client).sendMessage(eq(555L), contains("Chrome, macOS"), markup.capture(), isNull());
        assertThat(markup.getValue().toString()).contains("au:abc:ok", "au:abc:no");
    }

    @Test
    void foreignTelegramCannotPressLoginButton() throws Exception {
        when(authService.decide(eq("abc"), eq("ok"), any())).thenReturn(new TelegramAuthService.BotStep(
                TelegramAuthService.Step.FOREIGN, null, null, null, null, null));
        bot.handle(json.readTree("{\"update_id\":2,\"callback_query\":{\"id\":\"cb\",\"data\":\"au:abc:ok\","
                + "\"from\":{\"id\":999},\"message\":{\"message_id\":3,\"chat\":{\"id\":999}}}}"));
        verify(client).answerCallback(eq("cb"), contains("другого"));
        verify(client, never()).editMessage(anyLong(), anyLong(), any(), any());
    }

    @Test
    void videoWithoutAutoTemplateOffersModes() throws Exception {
        when(profiles.findByTelegramId(555L)).thenReturn(Optional.of(StudioProfile.builder().userId(7L).telegramId(555L).build()));
        when(studio.profile(7L)).thenReturn(StudioProfile.builder().userId(7L).build());
        when(studio.ownTemplates(7L)).thenReturn(List.of());
        bot.handle(message("\"video\":{\"file_id\":\"F1\",\"file_size\":1000,\"file_name\":\"clip.mp4\"}"));
        ArgumentCaptor<Object> markup = ArgumentCaptor.forClass(Object.class);
        verify(client).sendMessage(eq(555L), contains("Как смонтировать"), markup.capture(), eq(10L));
        String buttons = markup.getValue().toString();
        assertThat(buttons).contains("9:16 · видео в круге").contains(":q:circle");
        verify(drafts).save(any(StudioChatDraft.class));
    }

    @Test
    void oversizedVideoIsRejectedBeforeDownload() throws Exception {
        when(profiles.findByTelegramId(555L)).thenReturn(Optional.of(StudioProfile.builder().userId(7L).telegramId(555L).build()));
        bot.handle(message("\"video\":{\"file_id\":\"F1\",\"file_size\":30000000}"));
        verify(client).sendMessage(eq(555L), contains("больше 20 МБ"), argThat(markup -> markup.toString().contains("web_app")), eq(10L));
        verify(client, never()).download(any(), any(), anyLong());
    }

    @Test
    void customerGetsNotificationsBotWithoutVideoEditing() throws Exception {
        User customer = User.builder().id(8L).role(Role.CUSTOMER).name("Босс").username("boss@example.com").build();
        when(users.findById(8L)).thenReturn(Optional.of(customer));
        when(profiles.findByTelegramId(555L)).thenReturn(Optional.of(StudioProfile.builder().userId(8L).telegramId(555L).build()));
        bot.handle(message("\"video\":{\"file_id\":\"F1\",\"file_size\":1000}"));
        verify(client).sendMessage(eq(555L), contains("доступен креаторам"), any(), isNull());
        verify(client, never()).download(any(), any(), anyLong());
        verify(drafts, never()).save(any());
    }

    @Test
    void groupChatsAreIgnored() throws Exception {
        bot.handle(json.readTree("{\"update_id\":2,\"message\":{\"message_id\":1,\"chat\":{\"id\":-1,\"type\":\"group\"},"
                + "\"from\":{\"id\":555},\"text\":\"/start\"}}"));
        verify(client, never()).sendMessage(anyLong(), any(), any(), any());
    }

    @Test
    void quickModesMatchOriginalBot() {
        assertThat(StudioBot.QUICK_MODES.keySet()).containsExactly("small", "compact", "vertical", "circle");
        assertThat(StudioBot.QUICK_MODES.get("compact").settings().getSizeLimit()).isEqualTo(25);
        assertThat(StudioBot.QUICK_MODES.get("circle").settings().getShape()).isEqualTo("circle");
        assertThat(("d:" + java.util.UUID.randomUUID() + ":t:" + StudioBot.shortId(java.util.UUID.randomUUID())).length())
                .isLessThanOrEqualTo(64);
        assertThat(Map.of()).isEmpty();
    }
}

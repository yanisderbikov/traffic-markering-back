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
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.service.auth.telegram.TelegramAttachRejectedEvent;
import ru.trafficmarkering.service.auth.telegram.TelegramAuthService;
import ru.trafficmarkering.service.auth.telegram.TelegramAuthService.BotStep;
import ru.trafficmarkering.service.auth.telegram.TelegramAuthService.Step;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TelegramAuthBotTest {

    private final ObjectMapper json = new ObjectMapper();

    @Mock private TelegramClient client;
    @Mock private TelegramAuthService authService;

    private TelegramAuthBot bot;

    @BeforeEach
    void setUp() {
        bot = new TelegramAuthBot(client, authService);
        ReflectionTestUtils.setField(bot, "siteUrl", "https://getoffer.now/");
    }

    private JsonNode from() throws Exception {
        return json.readTree("{\"id\":555,\"username\":\"anya\"}");
    }

    private String sentText(ArgumentCaptor<Object> markup) {
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(client).sendMessage(eq(555L), text.capture(), markup.capture(), isNull());
        return text.getValue();
    }

    @Test
    void siteRegistrationShowsDeviceSiteAndCancel() throws Exception {
        when(authService.openFromSite(eq("abc"), any())).thenReturn(
                new BotStep(Step.CHOOSE_ACCOUNT, "abc", null, Role.CREATOR, null, "Chrome, Windows"));
        bot.openFromSite(555L, from(), "auth_abc");

        ArgumentCaptor<Object> markup = ArgumentCaptor.forClass(Object.class);
        String text = sentText(markup);
        assertThat(text).contains("Устройство: Chrome, Windows", "Если это не вы", "«Отмена»",
                        // Роль передаёт только страница регистрации — там кнопка «Зарегистрироваться через Telegram»
                        "Запрос регистрации с сайта getoffer.now", "«Зарегистрироваться через Telegram»")
                .doesNotContain("Запрос входа", "«Войти через Telegram»");
        assertThat(markup.getValue().toString()).contains("au:abc:cr", "au:abc:have", "au:abc:no");
    }

    @Test
    void siteLoginWithoutAccountWarnsEvenWithoutDevice() throws Exception {
        when(authService.openFromSite(eq("abc"), any())).thenReturn(
                new BotStep(Step.CHOOSE_ACCOUNT, "abc", null, null, null, null));
        bot.openFromSite(555L, from(), "auth_abc");

        String text = sentText(ArgumentCaptor.forClass(Object.class));
        assertThat(text).contains("Если это не вы", "«Отмена»", "Запрос входа с сайта getoffer.now",
                        "«Войти через Telegram»")
                .doesNotContain("Устройство", "Зарегистрироваться");
    }

    @Test
    void registrationButtonWithLinkedTelegramNamesRegistrationButton() throws Exception {
        User user = User.builder().id(7L).role(Role.CREATOR).name("Аня").username("anya@example.com").build();
        when(authService.openFromSite(eq("abc"), any())).thenReturn(
                new BotStep(Step.CONFIRM_LOGIN, "abc", user, Role.CREATOR, null, "Chrome, Windows"));
        bot.openFromSite(555L, from(), "auth_abc");

        String text = sentText(ArgumentCaptor.forClass(Object.class));
        assertThat(text).contains("не нажимали «Зарегистрироваться через Telegram» на сайте getoffer.now", "«Это не я»")
                .doesNotContain("«Войти через Telegram»");
    }

    @Test
    void emailLinkWarnsThatAnotherTelegramIsNotReplaced() throws Exception {
        when(authService.decide(eq("abc"), eq("have"), any())).thenReturn(
                new BotStep(Step.EMAIL_LINK, "abc", null, null, "https://getoffer.now/login#s", null));
        bot.onCallback("cb", "au:abc:have", from(), 555L, 3L);

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(client).editMessage(eq(555L), eq(3L), text.capture(), any());
        assertThat(text.getValue()).contains(TelegramAuthBot.ANOTHER_TELEGRAM_HINT);
    }

    @Test
    void rejectedAttachIsReportedInBotWithoutAccountData() throws Exception {
        bot.onAttachRejected(new TelegramAttachRejectedEvent(555L));

        String text = sentText(ArgumentCaptor.forClass(Object.class));
        assertThat(text).contains("Telegram не привязан", "уже привязан другой Telegram", "/login")
                .doesNotContain("@");
        // Событие публикуется перед 409, транзакция откатывается: после коммита оно не пришло бы никогда
        TransactionalEventListener listener = TelegramAuthBot.class
                .getMethod("onAttachRejected", TelegramAttachRejectedEvent.class)
                .getAnnotation(TransactionalEventListener.class);
        assertThat(listener.phase()).isEqualTo(TransactionPhase.AFTER_ROLLBACK);
    }

    @Test
    void loginFromBotHasNoSiteWarning() throws Exception {
        when(authService.openFromBot(any(), isNull())).thenReturn(
                new BotStep(Step.CHOOSE_ACCOUNT, "abc", null, null, null, null));
        bot.login(555L, from(), null);

        ArgumentCaptor<Object> markup = ArgumentCaptor.forClass(Object.class);
        String text = sentText(markup);
        assertThat(text).contains("не привязан").doesNotContain("Если это не вы", "Отмена");
        assertThat(markup.getValue().toString()).doesNotContain("au:abc:no");
    }

    @Test
    void siteLoginConfirmationNamesTheRealSite() throws Exception {
        User user = User.builder().id(7L).role(Role.CREATOR).name("Аня").username("anya@example.com").build();
        when(authService.openFromSite(eq("abc"), any())).thenReturn(
                new BotStep(Step.CONFIRM_LOGIN, "abc", user, null, null, "Safari, iOS"));
        bot.openFromSite(555L, from(), "auth_abc");

        String text = sentText(ArgumentCaptor.forClass(Object.class));
        assertThat(text).contains("Устройство: Safari, iOS", "не нажимали «Войти через Telegram» на сайте getoffer.now",
                "«Это не я»");
    }

    @Test
    void choiceAfterLoginButtonKeepsTheWarning() throws Exception {
        when(authService.decide(eq("abc"), eq("ok"), any())).thenReturn(
                new BotStep(Step.CHOOSE_ACCOUNT, "abc", null, null, null, "Chrome, macOS"));
        bot.onCallback("cb", "au:abc:ok", from(), 555L, 3L);

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(client).editMessage(eq(555L), eq(3L), text.capture(), any());
        assertThat(text.getValue()).contains("Устройство: Chrome, macOS", "Если это не вы");
    }
}

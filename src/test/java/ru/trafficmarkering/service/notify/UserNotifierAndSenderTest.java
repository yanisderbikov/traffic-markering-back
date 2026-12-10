package ru.trafficmarkering.service.notify;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.trafficmarkering.dto.notify.NotificationPayload;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.repository.StudioProfileRepository;
import ru.trafficmarkering.service.email.EmailService;
import ru.trafficmarkering.service.studio.telegram.TelegramClient;
import ru.trafficmarkering.service.task.TaskAdder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class UserNotifierAndSenderTest {

    @Test
    @DisplayName("Без учётки или без id уведомление не ставится")
    void notifierSkipsMissingUser() {
        StudioProfileRepository profiles = mock(StudioProfileRepository.class);
        TaskAdder tasks = mock(TaskAdder.class);
        UserNotifier notifier = new UserNotifier(profiles, tasks);

        notifier.notify(null, "t", "x", null, null);
        notifier.notify(User.builder().username("a@x.ru").build(), "t", "x", null, null);

        verifyNoInteractions(profiles, tasks);
    }

    @Test
    @DisplayName("Учётка из Telegram без привязанного бота: писать некуда — тихо пропускаем")
    void notifierSkipsUnreachable() {
        StudioProfileRepository profiles = mock(StudioProfileRepository.class);
        TaskAdder tasks = mock(TaskAdder.class);
        when(profiles.findById(3L)).thenReturn(Optional.empty());

        new UserNotifier(profiles, tasks).notify(User.builder().id(3L).username("tg:3").build(), "t", "x", null, null);

        verify(tasks, never()).addTask(any());
    }

    @Test
    @DisplayName("Сообщение без чата и почты — ошибка")
    void senderRejectsMessageWithoutChannel() {
        NotificationSender sender = new NotificationSender(mock(TelegramClient.class), mock(EmailService.class), null);

        assertThatThrownBy(() -> sender.send(NotificationPayload.builder().title("t").text("x").build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ни чата Telegram, ни почты");
    }

    @Test
    @DisplayName("Ссылки: относительные — от сайта, внешние как есть; письмо разбивает абзацы и экранирует кавычки")
    void senderLinksAndEmailHtml() {
        NotificationSender sender = new NotificationSender(mock(TelegramClient.class), mock(EmailService.class),
                "https://offer.ru//");
        assertThat(sender.absolute(null)).isEqualTo("https://offer.ru/app");
        assertThat(sender.absolute(" ")).isEqualTo("https://offer.ru/app");
        assertThat(sender.absolute("/app/x")).isEqualTo("https://offer.ru/app/x");
        assertThat(sender.absolute("https://other.ru")).isEqualTo("https://other.ru");

        String html = sender.emailHtml(NotificationPayload.builder().title("Скидка \"50\"").text("Первая\n\nВторая")
                .buttonText(" ").buttonUrl("https://other.ru").build());
        assertThat(html).contains("Скидка &quot;50&quot;")
                .contains("<p style=\"margin:0 0 12px\">Первая</p><br><p style=\"margin:0 0 12px\">Вторая</p>")
                .contains(">Открыть Offer</a>")
                .contains("href=\"https://other.ru\"");

        // Внешняя ссылка в Telegram — обычная url-кнопка, не мини-приложение
        assertThat(sender.telegramMarkup(NotificationPayload.builder().buttonText("Сайт").buttonUrl("https://other.ru")
                .build()).toString()).doesNotContain("web_app").contains("https://other.ru").contains("Сайт");
    }
}

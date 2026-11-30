package ru.trafficmarkering.service.studio.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.service.auth.telegram.TelegramAttachRejectedEvent;
import ru.trafficmarkering.service.auth.telegram.TelegramAuthService;
import ru.trafficmarkering.service.auth.telegram.TelegramAuthService.BotStep;
import ru.trafficmarkering.service.auth.telegram.TelegramAuthService.TgUser;
import ru.trafficmarkering.service.auth.telegram.TelegramIdentity;
import ru.trafficmarkering.service.auth.telegram.TelegramLinkedEvent;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static ru.trafficmarkering.service.studio.telegram.TelegramClient.appButton;
import static ru.trafficmarkering.service.studio.telegram.TelegramClient.button;
import static ru.trafficmarkering.service.studio.telegram.TelegramClient.escape;
import static ru.trafficmarkering.service.studio.telegram.TelegramClient.keyboard;
import static ru.trafficmarkering.service.studio.telegram.TelegramClient.urlButton;

/**
 * Вход и регистрация на сайте через бота: экраны и кнопки. Логика — в {@link TelegramAuthService}.
 * Кнопки: «au:&lt;id&gt;:&lt;действие&gt;» и «al» — новая ссылка для входа на сайт.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TelegramAuthBot {

    static final String CALLBACK_PREFIX = "au:";
    static final String LOGIN_CALLBACK = "al";
    /** Привязка по почте не заменяет уже привязанный Telegram (409 на /telegram/attach) */
    static final String ANOTHER_TELEGRAM_HINT =
            "Если к аккаунту уже привязан другой Telegram, этот не привяжется — сначала отвяжите старый в профиле.";

    private final TelegramClient client;
    private final TelegramAuthService auth;
    @Value("${studio.site-url:}")
    private String siteUrl;

    static TgUser tgUser(JsonNode from) {
        return new TgUser(from.path("id").asLong(), from.path("username").asText(null),
                from.path("first_name").asText(null), from.path("last_name").asText(null));
    }

    /** /start auth_&lt;id&gt; — человек нажал «Войти через Telegram» на сайте */
    void openFromSite(long chatId, JsonNode from, String argument) {
        String id = argument.substring(TelegramAuthService.START_PREFIX.length());
        render(chatId, null, auth.openFromSite(id, tgUser(from)), true);
    }

    /** /login, кнопка «Войти на сайт» или любое сообщение от непривязанного Telegram */
    void login(long chatId, JsonNode from, Long editMessageId) {
        login(chatId, from, editMessageId, null);
    }

    /** role — роль из ссылки t.me/bot?start=creator|customer, приветствие и кнопка под неё */
    void login(long chatId, JsonNode from, Long editMessageId, Role role) {
        render(chatId, editMessageId, auth.openFromBot(tgUser(from), role), false);
    }

    /**
     * Роль из параметра /start: ссылки t.me/bot?start=creator и ?start=customer.
     * null — параметра нет или он не про роль.
     */
    static Role startRole(String argument) {
        if (argument == null) {
            return null;
        }
        return switch (argument.strip().toLowerCase(java.util.Locale.ROOT)) {
            case "creator", "creators", "cr" -> Role.CREATOR;
            case "customer", "customers", "advertiser", "client", "cu" -> Role.CUSTOMER;
            default -> null;
        };
    }

    /** @return true — кнопка входа, обработана */
    boolean onCallback(String callbackId, String data, JsonNode from, long chatId, Long messageId) {
        if (LOGIN_CALLBACK.equals(data)) {
            client.answerCallback(callbackId, null);
            login(chatId, from, null);
            return true;
        }
        if (!data.startsWith(CALLBACK_PREFIX)) {
            return false;
        }
        String[] parts = data.split(":");
        if (parts.length != 3) {
            client.answerCallback(callbackId, null);
            return true;
        }
        BotStep step;
        try {
            step = auth.decide(parts[1], parts[2], tgUser(from));
        } catch (ResponseStatusException e) {
            client.answerCallback(callbackId, null);
            send(chatId, messageId, escape(e.getReason()), null);
            return true;
        }
        if (step.step() == TelegramAuthService.Step.FOREIGN) {
            client.answerCallback(callbackId, "Эта кнопка для другого аккаунта Telegram");
            return true;
        }
        client.answerCallback(callbackId, null);
        render(chatId, messageId, step, true);
        return true;
    }

    /** После входа по почте на сайте: в чат приходит «готово», чтобы было понятно, что делать дальше */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onLinked(TelegramLinkedEvent event) {
        send(event.telegramId(), null, "✅ <b>Готово — вы вошли на сайт</b>\n\n"
                + "Аккаунт: <b>" + escape(event.name()) + "</b>"
                + (event.email() != null ? " (" + escape(event.email()) + ")" : "") + "\n"
                + "Этот Telegram теперь привязан к нему. Дальше:\n"
                + "• «Открыть Offer» — кабинет прямо в Telegram, без входа;\n"
                + "• на сайте нажимайте «Войти через Telegram» — почта и код больше не нужны;\n"
                + "• или отправьте здесь /login — пришлю ссылку для входа;\n"
                + (event.creator() ? "• пришлите сюда ролик — смонтирую видео."
                : "• сюда будут приходить уведомления о новых роликах по вашим кампаниям."),
                keyboard(List.of(List.of(appButton("📱 Открыть Offer", appUrl())),
                        List.of(button("🔐 Войти в браузере", LOGIN_CALLBACK)))));
    }

    /**
     * Вошли на сайте по почте, а Telegram не привязался: у учётки уже есть другой.
     * Сайт этот ответ может не показать, а здесь человек ждёт «Готово» после «У меня есть аккаунт».
     * Учётку не называем: ссылку на сайт мог переслать посторонний, и этот чат — его.
     */
    @Async
    @TransactionalEventListener(phase = TransactionPhase.AFTER_ROLLBACK, fallbackExecution = true)
    public void onAttachRejected(TelegramAttachRejectedEvent event) {
        send(event.telegramId(), null, "⚠️ <b>Telegram не привязан</b>\n\n"
                + "На сайте вошли по почте в аккаунт, к которому уже привязан другой Telegram, — "
                + "заменять его мы не стали.\n\n"
                + "Если это ваш аккаунт: отвяжите старый Telegram в профиле на сайте, "
                + "затем отправьте здесь /login и снова нажмите «У меня есть аккаунт».", null);
    }

    private String appUrl() {
        return (siteUrl == null ? "" : siteUrl.replaceAll("/+$", "")) + "/app";
    }

    private void render(long chatId, Long messageId, BotStep step, boolean fromSite) {
        switch (step.step()) {
            case EXPIRED -> send(chatId, messageId, "Ссылка для входа устарела или уже использована.\n\n"
                    + "Нажмите «Войти через Telegram» на сайте ещё раз или отправьте /login — пришлю новую ссылку.", null);
            case CANCELLED -> send(chatId, messageId,
                    "Вход отменён. Если входили не вы — ничего делать не нужно, аккаунт в безопасности.", null);
            case CONFIRM_LOGIN -> send(chatId, messageId, "🔐 <b>Вход на сайт Offer</b>\n\n"
                    + "Аккаунт: <b>" + escape(step.user().getName()) + "</b>" + account(step.user()) + "\n"
                    + (step.clientInfo() != null ? "Устройство: " + escape(step.clientInfo()) + "\n" : "")
                    + "\nЕсли вы не нажимали " + siteButton(step) + " на сайте" + siteHost()
                    + " — нажмите «Это не я».",
                    keyboard(List.of(List.of(button("✅ Войти", cb(step, "ok")), button("Это не я", cb(step, "no"))))));
            case CHOOSE_ACCOUNT -> send(chatId, messageId,
                    chooseText(step) + (fromSite ? siteRequestWarning(step) : ""), chooseMarkup(step, fromSite));
            case SITE_LOGGED_IN -> send(chatId, messageId, "✅ Готово — вы вошли на сайт как <b>"
                    + escape(step.user().getName()) + "</b>. Вернитесь во вкладку браузера.\n\n"
                    + (ru.trafficmarkering.service.studio.StudioService.allowed(step.user())
                    ? "Здесь же можно монтировать видео: пришлите ролик."
                    : "Сюда будут приходить уведомления о роликах по вашим кампаниям."), null);
            case SITE_USE_EMAIL -> send(chatId, messageId, "Telegram подтверждён.\n\n"
                    + "Вернитесь на сайт и войдите по почте — после входа этот Telegram привяжется к вашему аккаунту, "
                    + "и дальше можно будет входить через него.\n\n"
                    + ANOTHER_TELEGRAM_HINT, null);
            case LOGIN_LINK -> send(chatId, messageId, "👋 Вы вошли как <b>" + escape(step.user().getName()) + "</b>"
                    + account(step.user()) + ".\n\n"
                    + "«Открыть Offer» — кабинет прямо в Telegram, входить не нужно.\n"
                    + "«Войти в браузере» — одноразовая ссылка на 10 минут, никому её не пересылайте. Новая — по /login.",
                    keyboard(List.of(List.of(appButton("📱 Открыть Offer", appUrl())),
                            List.of(urlButton("🔐 Войти в браузере", step.url())))));
            case EMAIL_LINK -> send(chatId, messageId, "Откройте сайт и войдите по почте — Telegram привяжется "
                    + "к вашему аккаунту. Ссылка действует 30 минут.\n\n" + ANOTHER_TELEGRAM_HINT,
                    keyboard(List.of(List.of(urlButton("Войти по почте", step.url())))));
            default -> {
            }
        }
    }

    private static String chooseText(BotStep step) {
        if (step.presetRole() != null) {
            return roleGreeting(step.presetRole())
                    + "Создайте аккаунт одной кнопкой — он будет привязан к этому Telegram, почта и пароль не нужны. "
                    + "Почту можно добавить потом в профиле.\n\n"
                    + "Уже есть аккаунт Offer с почтой? Нажмите «У меня есть аккаунт» — войдёте по почте, "
                    + "и Telegram привяжется к нему, второй аккаунт не появится.";
        }
        return "<b>Offer</b> — реклама у креаторов и монтаж видео.\n\n"
                + "Этот Telegram ещё не привязан к аккаунту.\n"
                + "• Уже есть аккаунт с почтой — нажмите «У меня есть аккаунт»: войдёте по почте, "
                + "и Telegram привяжется к нему.\n"
                + "• Впервые здесь — создайте аккаунт одной кнопкой, почта не нужна.";
    }

    /**
     * Регистрация по ссылке с сайта: токен новой учётки получит браузер, с которого начали вход, а не этот чат.
     * Если ссылку прислал кто-то другой, отличить его попытку от своей можно только по устройству и адресу сайта.
     */
    private String siteRequestWarning(BotStep step) {
        return "\n\n🔐 <b>" + (registration(step) ? "Запрос регистрации" : "Запрос входа") + " с сайта" + siteHost()
                + "</b>\n"
                + (step.clientInfo() != null ? "Устройство: " + escape(step.clientInfo()) + "\n" : "")
                + "Если это не вы (вы не нажимали " + siteButton(step) + " на сайте) — нажмите «Отмена»: "
                + "иначе в аккаунт войдёт тот, кто прислал вам ссылку.";
    }

    /** Роль в попытку кладёт только страница регистрации — на входе роли нет */
    private static boolean registration(BotStep step) {
        return step.presetRole() != null;
    }

    /** Кнопка, которую человек нажимал на сайте: на входе и на регистрации она называется по-разному */
    private static String siteButton(BotStep step) {
        return registration(step) ? "«Зарегистрироваться через Telegram»" : "«Войти через Telegram»";
    }

    /** Адрес настоящего сайта: человек сверит его со страницей, где нажимал кнопку */
    private String siteHost() {
        if (siteUrl == null || siteUrl.isBlank()) {
            return "";
        }
        try {
            String host = URI.create(siteUrl.strip()).getHost();
            return host == null ? "" : " " + escape(host);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    private static Map<String, Object> chooseMarkup(BotStep step, boolean fromSite) {
        List<List<Map<String, Object>>> rows = new ArrayList<>();
        if (step.presetRole() != null) {
            rows.add(List.of(button("✅ Создать аккаунт", cb(step, step.presetRole() == Role.CUSTOMER ? "cu" : "cr"))));
        } else {
            rows.add(List.of(button("Я креатор — создать", cb(step, "cr"))));
            rows.add(List.of(button("Я рекламодатель — создать", cb(step, "cu"))));
        }
        rows.add(List.of(button("У меня есть аккаунт", cb(step, "have"))));
        if (fromSite) {
            rows.add(List.of(button("Отмена", cb(step, "no"))));
        }
        return keyboard(rows);
    }

    private static String account(User user) {
        return TelegramIdentity.telegramOnly(user) ? "" : " (" + escape(user.getUsername()) + ")";
    }

    private static String roleGreeting(Role role) {
        if (role == Role.CUSTOMER) {
            return "👋 <b>Здравствуйте! Это Offer для рекламодателей</b>\n\n"
                    + "Запускайте рекламу у креаторов: создаёте кампанию, креаторы снимают и публикуют ролики, "
                    + "а сюда приходят уведомления о новых роликах и всём, что требует вашего решения.\n\n";
        }
        return "👋 <b>Привет, креатор! Это Offer</b>\n\n"
                + "Здесь вы берёте рекламные кампании, снимаете ролики и зарабатываете на них. "
                + "А ещё бот монтирует видео: пришлите ролик — сделает вертикальный формат, сожмёт или наложит шаблон.\n\n";
    }

    private static String cb(BotStep step, String action) {
        return CALLBACK_PREFIX + step.authId() + ":" + action;
    }

    private void send(long chatId, Long messageId, String html, Object markup) {
        try {
            if (messageId != null) {
                client.editMessage(chatId, messageId, html, markup);
            } else {
                client.sendMessage(chatId, html, markup, null);
            }
        } catch (TelegramClient.TelegramException e) {
            log.warn("Вход через Telegram: сообщение в чат {} не отправлено: {}", chatId, e.getMessage());
        }
    }
}

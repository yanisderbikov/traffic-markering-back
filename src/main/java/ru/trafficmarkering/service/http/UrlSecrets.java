package ru.trafficmarkering.service.http;

import java.util.regex.Pattern;

/**
 * Маска секретов в адресах и текстах ошибок перед записью в лог. Площадки принимают ключи в query:
 * Instagram — client_secret и токен креатора (access_token, он же в paging.next), YouTube Data API — key,
 * OAuth-колбэки — code. Сами адреса для отладки нужны, значения — нет.
 */
public final class UrlSecrets {

    private static final String SECRET_NAMES = "[\\w.-]*(?:token|secret|key|password)|code";
    /** ?access_token=… и &key=… — значение до следующего параметра, якоря или конца адреса. */
    private static final Pattern QUERY_SECRET =
            Pattern.compile("(?i)([?&](?:" + SECRET_NAMES + ")=)[^&#\\s\"'<>]+");
    /** "access_token": "…" — в JSON-теле ответа с ошибкой. */
    private static final Pattern JSON_SECRET =
            Pattern.compile("(?i)(\"(?:" + SECRET_NAMES + ")\"\\s*:\\s*\")[^\"]+");
    /** Токен Telegram-бота стоит прямо в пути: /bot123456:AA…/sendMessage. */
    private static final Pattern BOT_TOKEN = Pattern.compile("(/bot)\\d+:[\\w-]+");

    static final String MASK = "***";

    private UrlSecrets() {
    }

    public static String mask(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String masked = QUERY_SECRET.matcher(text).replaceAll("$1" + MASK);
        masked = JSON_SECRET.matcher(masked).replaceAll("$1" + MASK);
        return BOT_TOKEN.matcher(masked).replaceAll("$1" + MASK);
    }
}

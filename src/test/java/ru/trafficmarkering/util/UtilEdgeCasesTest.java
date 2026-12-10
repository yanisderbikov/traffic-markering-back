package ru.trafficmarkering.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.trafficmarkering.model.application.Platform;

import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UtilEdgeCasesTest {

    // ───────────── TokenCipher ─────────────

    @Test
    @DisplayName("Шифр токенов: расшифровка возвращает исходник, каждый раз новый IV")
    void tokenCipherRoundTrip() {
        TokenCipher cipher = new TokenCipher("secret");
        String first = cipher.encrypt("oauth-token-ёжик");
        String second = cipher.encrypt("oauth-token-ёжик");

        assertThat(first).isNotEqualTo(second);
        assertThat(cipher.decrypt(first)).isEqualTo("oauth-token-ёжик");
        assertThat(cipher.decrypt(second)).isEqualTo("oauth-token-ёжик");
        // 12 байт IV + 16 байт тега + сам текст
        assertThat(Base64.getDecoder().decode(first)).hasSize(12 + 16 + "oauth-token-ёжик".getBytes().length);
    }

    @Test
    @DisplayName("Шифр токенов: null остаётся null")
    void tokenCipherNulls() {
        TokenCipher cipher = new TokenCipher("secret");
        assertThat(cipher.encrypt(null)).isNull();
        assertThat(cipher.decrypt(null)).isNull();
    }

    @Test
    @DisplayName("Шифр токенов: чужой ключ, подмена и мусор не расшифровываются")
    void tokenCipherRejectsForeignAndTampered() {
        String encrypted = new TokenCipher("secret").encrypt("token");
        TokenCipher other = new TokenCipher("other-secret");

        assertThatThrownBy(() -> other.decrypt(encrypted))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Не удалось расшифровать токен площадки");

        byte[] raw = Base64.getDecoder().decode(encrypted);
        raw[raw.length - 1] ^= 1;
        String tampered = Base64.getEncoder().encodeToString(raw);
        assertThatThrownBy(() -> new TokenCipher("secret").decrypt(tampered)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TokenCipher("secret").decrypt("!!!not-base64")).isInstanceOf(IllegalStateException.class);
    }

    // ───────────── PublicIdGenerator ─────────────

    @Test
    @DisplayName("Публичный номер: 8 символов из A–Z и 0–9, занятые пропускаются")
    void publicIdSkipsTaken() {
        AtomicInteger calls = new AtomicInteger();
        String id = PublicIdGenerator.generateUnique(candidate -> calls.incrementAndGet() < 3);

        assertThat(id).matches("[A-Z0-9]{8}");
        assertThat(calls).hasValue(3);
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < 50; i++) {
            ids.add(PublicIdGenerator.generateUnique(candidate -> false));
        }
        assertThat(ids).hasSize(50);
    }

    @Test
    @DisplayName("Публичный номер: после 12 занятых подряд — ошибка, а не вечный цикл")
    void publicIdGivesUp() {
        AtomicInteger calls = new AtomicInteger();
        assertThatThrownBy(() -> PublicIdGenerator.generateUnique(candidate -> {
            calls.incrementAndGet();
            return true;
        })).isInstanceOf(IllegalStateException.class).hasMessageContaining("уникальный публичный номер");
        assertThat(calls).hasValue(12);
    }

    // ───────────── PromoLinks ─────────────

    @Test
    @DisplayName("Рекламная ссылка: длина, синтаксис, отсутствие хоста, нелатинский домен")
    void campaignUrlEdgeCases() {
        assertThat(PromoLinks.validateCampaignUrl("https://example.com/" + "a".repeat(1024)))
                .contains("Рекламная ссылка не длиннее 1024 символов");
        assertThat(PromoLinks.validateCampaignUrl("https://exa mple.com"))
                .contains("Рекламная ссылка не похожа на адрес страницы");
        assertThat(PromoLinks.validateCampaignUrl("https:///path")).contains("В рекламной ссылке нет адреса сайта");
        assertThat(PromoLinks.validateCampaignUrl("https://" + "a".repeat(70) + ".com"))
                .contains("В рекламной ссылке нет адреса сайта");
        assertThat(PromoLinks.validateCampaignUrl("https://user:pass@example.com"))
                .contains("В рекламной ссылке не должно быть логина и пароля");
        assertThat(PromoLinks.validateCampaignUrl("https://shop.internal/x")).isPresent();
        assertThat(PromoLinks.validateCampaignUrl("https://xn--e1afmkfd.xn--p1ai/akciya")).isEmpty();
    }

    @Test
    @DisplayName("Кириллический домен: проходит проверку и совпадает со своей punycode-записью")
    void cyrillicDomain() {
        assertThat(PromoLinks.validateCampaignUrl("https://пример.рф/акция")).isEmpty();
        assertThat(PromoLinks.validateCampaignUrl("https://магазин.пример.рф:8443/акция?utm=1")).isEmpty();
        assertThat(PromoLinks.validateCampaignUrl("https://user:pass@пример.рф/акция"))
                .contains("В рекламной ссылке не должно быть логина и пароля");
        assertThat(PromoLinks.validateCampaignUrl("https://пример/акция")).contains("В рекламной ссылке нет адреса сайта");

        assertThat(PromoLinks.matches("https://пример.рф/акция", "https://xn--e1afmkfd.xn--p1ai/акция")).isTrue();
        assertThat(PromoLinks.matches("пример.рф/акция", "https://www.пример.рф/акция")).isTrue();
        assertThat(PromoLinks.matches("https://пример.рф/акция", "https://другой.рф/акция")).isFalse();
    }

    @Test
    @DisplayName("Промокод: пустой и null отклоняются")
    void promoCodeNull() {
        assertThat(PromoLinks.validatePromoCode(null)).contains("Укажите промокод");
        assertThat(PromoLinks.validatePromoCode("SALE-10")).isEmpty();
    }

    @Test
    @DisplayName("Сравнение: битые адреса, чужие схемы, хост без имени не совпадают")
    void matchesRejectsBrokenLinks() {
        String campaign = "https://example.com/app?ref=1";
        assertThat(PromoLinks.matches(campaign, null)).isFalse();
        assertThat(PromoLinks.matches(campaign, " ")).isFalse();
        assertThat(PromoLinks.matches(null, campaign)).isFalse();
        assertThat(PromoLinks.matches(campaign, "https://exa mple.com/app?ref=1")).isFalse();
        assertThat(PromoLinks.matches(campaign, "ftp://example.com/app?ref=1")).isFalse();
        assertThat(PromoLinks.matches(campaign, "https://_bad_host_/app?ref=1")).isFalse();
        assertThat(PromoLinks.matches(campaign, "https://example.com/app?ref=2")).isFalse();
        assertThat(PromoLinks.containsMatch(campaign, null)).isFalse();
        assertThat(PromoLinks.containsMatch(campaign, List.of("x", "example.com/app/?x=&&ref=1"))).isTrue();
    }

    @Test
    @DisplayName("Сравнение: битое %-кодирование не совпадает, параметр без значения — пустая строка")
    void matchesQueryEdgeCases() {
        assertThat(PromoLinks.matches("https://example.com/a?code=%zz", "https://example.com/a?code=%zz")).isFalse();
        assertThat(PromoLinks.matches("https://example.com/a?code=a+b", "https://example.com/a?code=a%2Bb")).isTrue();
        assertThat(PromoLinks.matches("https://example.com/a?flag", "https://example.com/a?flag&utm=1")).isTrue();
        assertThat(PromoLinks.matches("https://example.com/a?flag", "https://example.com/a?flag=1")).isFalse();
    }

    @Test
    @DisplayName("Разворачивание обёрток ограничено тремя уровнями")
    void unwrapStopsAfterThreeLevels() {
        String target = "https://example.com/app";
        String level1 = "https://l.instagram.com/?u=" + java.net.URLEncoder.encode(target, java.nio.charset.StandardCharsets.UTF_8);
        String level2 = "https://l.facebook.com/?u=" + java.net.URLEncoder.encode(level1, java.nio.charset.StandardCharsets.UTF_8);
        String level3 = "https://youtube.com/redirect?q=" + java.net.URLEncoder.encode(level2, java.nio.charset.StandardCharsets.UTF_8);
        String level4 = "https://lm.facebook.com/?u=" + java.net.URLEncoder.encode(level3, java.nio.charset.StandardCharsets.UTF_8);

        assertThat(PromoLinks.unwrap(level3)).isEqualTo(target);
        assertThat(PromoLinks.unwrap(level4)).isEqualTo(level1);
        assertThat(PromoLinks.unwrap("https://l.instagram.com/?u=")).isEqualTo("https://l.instagram.com/?u=");
        assertThat(PromoLinks.unwrap("ftp://x")).isEqualTo("ftp://x");
        assertThat(PromoLinks.unwrap(null)).isNull();
    }

    // ───────────── VideoUrls ─────────────

    @Test
    @DisplayName("Ключ ролика: без площадки или адреса — null, нераспознанный адрес — как есть в нижнем регистре")
    void videoKeyFallbacks() {
        assertThat(VideoUrls.videoKey(null, "https://x")).isNull();
        assertThat(VideoUrls.videoKey(Platform.TIKTOK, null)).isNull();
        assertThat(VideoUrls.videoKey(Platform.TIKTOK, " ")).isNull();
        assertThat(VideoUrls.videoKey(Platform.INSTAGRAM, "Not A Url")).isEqualTo("INSTAGRAM:not a url");
        assertThat(VideoUrls.tiktokVideoId(null)).isNull();
        assertThat(VideoUrls.tiktokVideoId(" ")).isNull();
        assertThat(VideoUrls.canonical("Not A Url")).isNull();
        assertThat(VideoUrls.canonical(null)).isNull();
    }
}

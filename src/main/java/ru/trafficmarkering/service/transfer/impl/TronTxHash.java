package ru.trafficmarkering.service.transfer.impl;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Хеш транзакции TRON — 64 шестнадцатеричных символа. Сверять переводы можно только по нему: свободный текст
 * («0x…», ссылка tronscan, другой регистр) делал бы из одного перевода два разных и пропускал повторное
 * зачисление. Хеш достаётся из любого ввода, где он есть целиком, и хранится в нижнем регистре.
 */
final class TronTxHash {

    /** Ровно 64 hex-символа подряд: кусок более длинной hex-строки хешем не считается */
    private static final Pattern HASH = Pattern.compile("(?<![0-9a-fA-F])[0-9a-fA-F]{64}(?![0-9a-fA-F])");

    private TronTxHash() {
    }

    /**
     * Хеш из того, что ввёл человек: {@code null} — поле пустое; 400 — текст есть, а хеша в нём нет
     * или их несколько разных.
     */
    static String parse(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        Set<String> hashes = hashesIn(value);
        if (hashes.size() == 1) {
            return hashes.iterator().next();
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, hashes.isEmpty()
                ? "Номер транзакции не похож на хеш TRON: нужны 64 символа 0–9 и a–f. "
                + "Можно вставить ссылку на транзакцию в tronscan"
                : "Укажите один номер транзакции, а не несколько");
    }

    /** Хеш из уже сохранённого значения — в старых заявках там бывает ссылка или «0x…»; без ошибки, если его нет */
    static Optional<String> find(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        Set<String> hashes = hashesIn(value);
        return hashes.size() == 1 ? Optional.of(hashes.iterator().next()) : Optional.empty();
    }

    /** Ключ advisory-блокировки Postgres: первые 16 hex-символов хеша как 64-битное число */
    static long lockKey(String hash) {
        return Long.parseUnsignedLong(hash.substring(0, 16), 16);
    }

    private static Set<String> hashesIn(String value) {
        Set<String> hashes = new LinkedHashSet<>();
        Matcher matcher = HASH.matcher(value);
        while (matcher.find()) {
            hashes.add(matcher.group().toLowerCase(Locale.ROOT));
        }
        return hashes;
    }
}

package ru.trafficmarkering.service.transfer.impl;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TronTxHashTest {

    private static final String HASH = "7c1e0f5b2a9d4e3f8b6a1c0d9e8f7a6b5c4d3e2f1a0b9c8d7e6f5a4b3c2d1e0f";

    @Test
    void oneTransferWrittenDifferentlyIsOneHash() {
        assertThat(TronTxHash.parse(HASH)).isEqualTo(HASH);
        assertThat(TronTxHash.parse("  " + HASH.toUpperCase() + "\n")).isEqualTo(HASH);
        assertThat(TronTxHash.parse("0x" + HASH)).isEqualTo(HASH);
        assertThat(TronTxHash.parse("0X" + HASH.toUpperCase())).isEqualTo(HASH);
        assertThat(TronTxHash.parse("https://tronscan.org/#/transaction/" + HASH)).isEqualTo(HASH);
        assertThat(TronTxHash.parse("https://tronscan.org/#/transaction/" + HASH + "?lang=ru")).isEqualTo(HASH);
        assertThat(TronTxHash.parse(HASH + " и ещё раз " + HASH.toUpperCase())).isEqualTo(HASH);
    }

    @Test
    void emptyInputIsNoHash() {
        assertThat(TronTxHash.parse(null)).isNull();
        assertThat(TronTxHash.parse("   ")).isNull();
    }

    @Test
    void textWithoutWholeHashIsBadRequest() {
        for (String value : new String[]{"abc123", "перевод с биржи", HASH.substring(1), HASH + "a", "g" + HASH.substring(1)}) {
            assertThatThrownBy(() -> TronTxHash.parse(value))
                    .isInstanceOf(ResponseStatusException.class)
                    .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                    .isEqualTo(HttpStatus.BAD_REQUEST);
        }
    }

    @Test
    void twoDifferentHashesAreBadRequest() {
        String other = HASH.replace('7', '8');

        assertThatThrownBy(() -> TronTxHash.parse(HASH + ", " + other))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("один");
    }

    @Test
    void storedValueWithoutHashIsJustEmpty() {
        assertThat(TronTxHash.find("перевёл с биржи")).isEmpty();
        assertThat(TronTxHash.find(null)).isEmpty();
        assertThat(TronTxHash.find("https://tronscan.org/#/transaction/" + HASH.toUpperCase())).contains(HASH);
    }

    @Test
    void lockKeyDependsOnlyOnHash() {
        assertThat(TronTxHash.lockKey(HASH)).isEqualTo(TronTxHash.lockKey(TronTxHash.parse("0x" + HASH.toUpperCase())));
        assertThat(TronTxHash.lockKey("f" + HASH.substring(1))).isNegative();
    }
}

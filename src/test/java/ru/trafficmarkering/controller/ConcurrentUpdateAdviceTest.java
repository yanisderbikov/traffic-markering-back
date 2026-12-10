package ru.trafficmarkering.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ConcurrentUpdateAdviceTest {

    @Test
    void lostOptimisticLockBecomesConflictWithHint() {
        ResponseEntity<Map<String, String>> response = new ConcurrentUpdateAdvice()
                .handleConcurrentUpdate(new ObjectOptimisticLockingFailureException("Wallet", 1L));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody())
                .containsEntry("message", "Данные успели измениться — обновите страницу и повторите");
    }
}

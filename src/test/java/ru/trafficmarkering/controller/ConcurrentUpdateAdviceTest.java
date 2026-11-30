package ru.trafficmarkering.controller;

import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.sql.SQLException;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ConcurrentUpdateAdviceTest {

    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new FailingController())
            .setControllerAdvice(new ConcurrentUpdateAdvice())
            .build();

    /** Гонка двух подач одного ролика: менеджер завернул ошибку уникального индекса в RuntimeException. */
    @Test
    void duplicateVideoKeyIsConflictWithClearMessage() throws Exception {
        mvc.perform(get("/video-key"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Этот ролик уже подан — обновите страницу"));
    }

    @Test
    void otherUniqueViolationIsConflictWithNeutralMessage() throws Exception {
        mvc.perform(get("/other-unique"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(ConcurrentUpdateAdvice.DUPLICATE_MESSAGE));
    }

    /** CHECK — ошибка в коде, а не гонка: остаётся 500, как было, а не маскируется под конфликт. */
    @Test
    void checkViolationIsNotTurnedIntoConflict() {
        assertThatThrownBy(() -> mvc.perform(get("/check")))
                .hasRootCauseInstanceOf(SQLException.class)
                .rootCause().hasMessageContaining("accrued_kopecks");
    }

    @Test
    void optimisticLockStillConflict() throws Exception {
        mvc.perform(get("/optimistic"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Данные успели измениться — обновите страницу и повторите"));
    }

    @Test
    void recognizesUniqueViolationBySqlState() {
        assertThat(ConcurrentUpdateAdvice.isUniqueViolation(violation("23505", "uq_x"))).isTrue();
        assertThat(ConcurrentUpdateAdvice.isUniqueViolation(violation("23514", "ck_x"))).isFalse();
        assertThat(ConcurrentUpdateAdvice.isUniqueViolation(violation("23503", "fk_x"))).isFalse();
        assertThat(ConcurrentUpdateAdvice.isUniqueViolation(new DataIntegrityViolationException("x"))).isFalse();
    }

    private static DataIntegrityViolationException violation(String sqlState, String constraint) {
        SQLException sql = new SQLException("violates constraint \"" + constraint + "\" (" + constraint
                + " accrued_kopecks)", sqlState);
        return new DataIntegrityViolationException("could not execute statement",
                new ConstraintViolationException("could not execute statement", sql, constraint));
    }

    @RestController
    static class FailingController {

        @GetMapping("/video-key")
        String videoKey() {
            throw new RuntimeException("Database exception", violation("23505", "uq_application_video_key"));
        }

        @GetMapping("/other-unique")
        String otherUnique() {
            throw violation("23505", "uq_social_account_platform_external");
        }

        @GetMapping("/check")
        String check() {
            throw new RuntimeException("Database exception", violation("23514", "campaign_accrued_check"));
        }

        @GetMapping("/optimistic")
        String optimistic() {
            throw new OptimisticLockingFailureException("stale");
        }

        /** Как в настоящих контроллерах: свой обработчик ResponseStatusException не должен перехватить чужое. */
        @ExceptionHandler(ResponseStatusException.class)
        ResponseEntity<Map<String, String>> handleResponseStatus(ResponseStatusException e) {
            return ResponseEntity.status(HttpStatus.I_AM_A_TEAPOT).body(Map.of("message", "local"));
        }
    }
}

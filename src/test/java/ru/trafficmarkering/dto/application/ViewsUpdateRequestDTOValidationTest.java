package ru.trafficmarkering.dto.application;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.trafficmarkering.dto.application.ViewsUpdateRequestDTO.MAX_VIEWS;

class ViewsUpdateRequestDTOValidationTest {

    private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();
    private static final Validator VALIDATOR = FACTORY.getValidator();

    @AfterAll
    static void close() {
        FACTORY.close();
    }

    @Test
    void realViewsPass() {
        assertThat(VALIDATOR.validate(new ViewsUpdateRequestDTO(12_400L, Map.of("RU", 12_000L, "KZ", 300L)))).isEmpty();
        assertThat(VALIDATOR.validate(new ViewsUpdateRequestDTO(MAX_VIEWS, Map.of("RU", MAX_VIEWS)))).isEmpty();
    }

    /** Просмотры Long.MAX_VALUE переполняли views × ставка, а пара таких стран — сумму по странам. */
    @Test
    void viewsAboveCeilingAreRejected() {
        assertThat(VALIDATOR.validate(new ViewsUpdateRequestDTO(Long.MAX_VALUE, null)))
                .extracting(ConstraintViolation::getMessage)
                .containsExactly("Просмотров не может быть больше триллиона");
        assertThat(VALIDATOR.validate(new ViewsUpdateRequestDTO(100L, Map.of("RU", Long.MAX_VALUE, "KZ", 1L))))
                .extracting(ConstraintViolation::getMessage)
                .containsExactly("Просмотров по стране не может быть больше триллиона");
    }
}

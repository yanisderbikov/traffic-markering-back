package ru.trafficmarkering.model.fraud;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FraudFlagsConverterTest {

    private final FraudFlagsConverter converter = new FraudFlagsConverter();

    @Test
    @DisplayName("Флаги хранятся JSON-массивом и читаются обратно без потерь")
    void roundTrip() {
        List<FraudFlag> flags = List.of(
                new FraudFlag("LOW_LIKES", "Мало лайков", 30, "0,1% лайков к просмотрам"),
                new FraudFlag("SPIKE", "Скачок", 40, null));

        String json = converter.convertToDatabaseColumn(flags);

        assertThat(json).startsWith("[").contains("\"code\":\"LOW_LIKES\"").contains("\"points\":30");
        assertThat(converter.convertToEntityAttribute(json)).isEqualTo(flags);
    }

    @Test
    @DisplayName("Пустой список хранится как NULL, пустая колонка читается пустым списком")
    void emptyValues() {
        assertThat(converter.convertToDatabaseColumn(null)).isNull();
        assertThat(converter.convertToDatabaseColumn(List.of())).isNull();
        assertThat(converter.convertToEntityAttribute(null)).isEmpty();
        assertThat(converter.convertToEntityAttribute("  ")).isEmpty();
    }

    @Test
    @DisplayName("Битый JSON в колонке — понятная ошибка с содержимым")
    void brokenJson() {
        assertThatThrownBy(() -> converter.convertToEntityAttribute("{oops"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Не удалось прочитать флаги антифрода: {oops");
    }

    @Test
    @DisplayName("Решения админа по накрутке")
    void decisions() {
        assertThat(FraudDecision.values()).containsExactly(FraudDecision.VERIFIED, FraudDecision.FRAUD, FraudDecision.AUTO);
        assertThat(FraudDecision.valueOf("AUTO")).isEqualTo(FraudDecision.AUTO);
    }
}

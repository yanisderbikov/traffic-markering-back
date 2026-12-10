package ru.trafficmarkering.service.http;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Безопасное чтение JSON-ответов площадок: любое несовпадение типа — пустое значение, а не исключение */
class JsonNodeTest {

    private final Map<String, Object> source = Map.of(
            "obj", Map.of("k", "v"),
            "arr", List.of(Map.of("id", "1"), "x"),
            "str", "  hello  ",
            "blank", "   ",
            "num", 42,
            "numText", " 17 ",
            "badNum", "12abc",
            "bool", true);

    @Test
    void objectReturnsNestedMapOrEmpty() {
        assertThat(JsonNode.object(source, "obj")).containsEntry("k", "v");
        assertThat(JsonNode.object(source, "str")).isEmpty();
        assertThat(JsonNode.object(source, "missing")).isEmpty();
        assertThat(JsonNode.object(null, "obj")).isEmpty();
    }

    @Test
    void arrayReturnsListOrEmpty() {
        assertThat(JsonNode.array(source, "arr")).hasSize(2);
        assertThat(JsonNode.array(source, "obj")).isEmpty();
        assertThat(JsonNode.array(null, "arr")).isEmpty();
    }

    @Test
    void firstObjectTakesHeadOnlyIfItIsMap() {
        assertThat(JsonNode.firstObject(JsonNode.array(source, "arr"))).containsEntry("id", "1");
        assertThat(JsonNode.firstObject(List.of("x", Map.of("id", "2")))).isEmpty();
        assertThat(JsonNode.firstObject(List.of())).isEmpty();
        assertThat(JsonNode.firstObject(null)).isEmpty();
    }

    @Test
    void textTrimsAndTurnsBlankIntoNull() {
        assertThat(JsonNode.text(source, "str")).isEqualTo("hello");
        assertThat(JsonNode.text(source, "num")).isEqualTo("42");
        assertThat(JsonNode.text(source, "blank")).isNull();
        assertThat(JsonNode.text(source, "missing")).isNull();
        assertThat(JsonNode.text(null, "str")).isNull();
    }

    @Test
    void numberAcceptsNumbersAndNumericStrings() {
        assertThat(JsonNode.number(source, "num")).isEqualTo(42L);
        assertThat(JsonNode.number(Map.of("d", 3.9), "d")).isEqualTo(3L);
        assertThat(JsonNode.number(source, "numText")).isEqualTo(17L);
        assertThat(JsonNode.number(source, "badNum")).isNull();
        assertThat(JsonNode.number(source, "bool")).isNull();
        assertThat(JsonNode.number(source, "missing")).isNull();
        assertThat(JsonNode.number(null, "num")).isNull();
        Map<String, Object> withNull = new HashMap<>();
        withNull.put("n", null);
        assertThat(JsonNode.number(withNull, "n")).isNull();
        assertThat(JsonNode.text(withNull, "n")).isNull();
    }
}

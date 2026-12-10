package ru.trafficmarkering.repository;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class RepositoryValueTypesTest {

    @Test
    @DisplayName("Шаг ряда дашборда: аргументы для Postgres и запас по числу точек")
    void seriesStep() {
        assertThat(SeriesStep.DAY.unit()).isEqualTo("day");
        assertThat(SeriesStep.WEEK.interval()).isEqualTo("1 week");
        assertThat(SeriesStep.MONTH.unit()).isEqualTo("month");
        assertThat(SeriesStep.MONTH.interval()).isEqualTo("1 month");
        // 90 дней по самому короткому месяцу (28 дней) — 3 шага и 2 про запас
        assertThat(SeriesStep.MONTH.maxBuckets(Duration.ofDays(90))).isEqualTo(5);
        assertThat(SeriesStep.DAY.maxBuckets(Duration.ofDays(7))).isEqualTo(9);
    }

    @Test
    @DisplayName("Итоги по заказчику: пустые суммы считаются нулём")
    void campaignTotals() {
        CampaignTotals empty = new CampaignTotals(1L, null, null);
        assertThat(empty.budget()).isZero();
        assertThat(empty.spent()).isZero();
        CampaignTotals filled = new CampaignTotals(1L, 500L, 200L);
        assertThat(filled.budget()).isEqualTo(500L);
        assertThat(filled.spent()).isEqualTo(200L);
    }
}

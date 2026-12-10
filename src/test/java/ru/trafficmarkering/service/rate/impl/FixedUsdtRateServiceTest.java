package ru.trafficmarkering.service.rate.impl;

import org.junit.jupiter.api.Test;
import ru.trafficmarkering.dto.rate.UsdtRateDTO;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class FixedUsdtRateServiceTest {

    @Test
    void usdtGoesAtParWithDollar() {
        UsdtRateDTO rate = new FixedUsdtRateService().current();

        assertThat(rate.askPrice()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(rate.bidPrice()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(rate.source()).isEqualTo("fixed");
        assertThat(rate.fetchedAt()).isNotBlank();
    }
}

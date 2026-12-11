package ru.trafficmarkering.service.rate.impl;

import org.springframework.stereotype.Service;
import ru.trafficmarkering.dto.rate.UsdtRateDTO;
import ru.trafficmarkering.service.rate.UsdtRateService;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Суммы платформы в долларах, а переводы идут в USDT — по номиналу, 1 USDT = 1 $. Биржа не нужна:
 * курс постоянный, но остаётся в заявках и API, чтобы сумма к переводу считалась так же, как раньше.
 */
@Service
class FixedUsdtRateService implements UsdtRateService {

    static final String SOURCE = "fixed";

    @Override
    public UsdtRateDTO current() {
        return new UsdtRateDTO(BigDecimal.ONE, BigDecimal.ONE, Instant.now().toString(), SOURCE);
    }
}

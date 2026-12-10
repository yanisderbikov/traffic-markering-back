package ru.trafficmarkering.it;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import ru.trafficmarkering.dto.rate.UsdtRateDTO;
import ru.trafficmarkering.service.email.EmailService;
import ru.trafficmarkering.service.rate.UsdtRateService;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Подмены внешних сервисов для бизнес-тестов: почта не уходит, курс USDT фиксированный */
@TestConfiguration
public class BusinessTestConfig {

    public static final BigDecimal USDT_RATE = new BigDecimal("100.00");

    @Bean
    @Primary
    public RecordingEmailService recordingEmailService() {
        return new RecordingEmailService();
    }

    @Bean
    @Primary
    public UsdtRateService fixedUsdtRateService() {
        return () -> new UsdtRateDTO(USDT_RATE, USDT_RATE, Instant.now().toString(), "IT");
    }

    /** Запоминает последнее письмо на каждый адрес, чтобы тест прочитал код входа */
    public static class RecordingEmailService implements EmailService {

        private static final Pattern CODE = Pattern.compile("(\\d{6})");

        private final Map<String, String> lastSubject = new ConcurrentHashMap<>();

        @Override
        public void sendEmail(String to, String subject, String htmlBody) {
            lastSubject.put(to, subject);
        }

        public String lastCode(String email) {
            String subject = lastSubject.get(email);
            if (subject == null) {
                throw new IllegalStateException("На " + email + " письмо не отправлялось");
            }
            Matcher matcher = CODE.matcher(subject);
            if (!matcher.find()) {
                throw new IllegalStateException("В письме на " + email + " нет кода: " + subject);
            }
            return matcher.group(1);
        }

        public boolean sentTo(String email) {
            return lastSubject.containsKey(email);
        }
    }
}

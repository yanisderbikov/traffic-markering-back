package ru.trafficmarkering.service.task;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ru.trafficmarkering.service.social.SocialTokenService;

import java.util.List;
import java.util.UUID;

/**
 * Токен Instagram продлевается только пока он жив, а нужен он лишь при подаче ролика: без фонового
 * продления через 60 дней привязка молча умирает. Сбой одного аккаунта не мешает остальным.
 */
@Log4j2
@Component
@RequiredArgsConstructor
public class SocialTokenRenewalTask {

    private final SocialTokenService socialTokenService;

    @Scheduled(cron = "${social.token.renew-cron:0 30 3 * * *}", zone = "UTC")
    public void process() {
        List<UUID> due;
        try {
            due = socialTokenService.dueForRenewal();
        } catch (Exception e) {
            log.error("Не удалось выбрать токены соцсетей для продления", e);
            return;
        }
        int failed = 0;
        for (UUID accountId : due) {
            try {
                socialTokenService.renew(accountId);
            } catch (Exception e) {
                failed++;
                log.warn("Не удалось продлить токен аккаунта {}: {}", accountId, e.getMessage());
            }
        }
        if (!due.isEmpty()) {
            log.info("Продление токенов соцсетей: аккаунтов {}, с ошибкой {}", due.size(), failed);
        }
    }
}

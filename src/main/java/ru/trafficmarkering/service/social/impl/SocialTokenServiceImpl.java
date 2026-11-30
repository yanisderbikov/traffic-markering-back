package ru.trafficmarkering.service.social.impl;

import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClientResponseException;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.social.SocialAccount;
import ru.trafficmarkering.model.social.SocialAccountStatus;
import ru.trafficmarkering.repository.GetterSocialAccount;
import ru.trafficmarkering.repository.SaverSocialAccount;
import ru.trafficmarkering.service.social.RefreshedToken;
import ru.trafficmarkering.service.social.SocialOAuthProvider;
import ru.trafficmarkering.service.social.SocialTokenService;
import ru.trafficmarkering.util.TokenCipher;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Живой токен креатора. Чтение идёт в транзакции вызывающего, а обновление токена и пометка
 * EXPIRED — в своей отдельной транзакции: новый refresh_token фиксируется, даже если расчёт или
 * подача, внутри которых он понадобился, потом откатятся, а блокировка строки аккаунта держится
 * только на время запроса к площадке.
 */
@Service
@Log4j2
class SocialTokenServiceImpl implements SocialTokenService {

    private static final Duration DEFAULT_REFRESH_MARGIN = Duration.ofMinutes(5);

    private final Map<Platform, SocialOAuthProvider> providers;
    private final GetterSocialAccount getterSocialAccount;
    private final SaverSocialAccount saverSocialAccount;
    private final TokenCipher tokenCipher;
    private final TransactionTemplate ownTransaction;

    SocialTokenServiceImpl(List<SocialOAuthProvider> providers,
                           GetterSocialAccount getterSocialAccount,
                           SaverSocialAccount saverSocialAccount,
                           TokenCipher tokenCipher,
                           PlatformTransactionManager transactionManager) {
        this.providers = providers.stream()
                .collect(Collectors.toMap(SocialOAuthProvider::platform, Function.identity()));
        this.getterSocialAccount = getterSocialAccount;
        this.saverSocialAccount = saverSocialAccount;
        this.tokenCipher = tokenCipher;
        this.ownTransaction = new TransactionTemplate(transactionManager);
        this.ownTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public Optional<String> accessToken(Long userId, Platform platform) {
        return getterSocialAccount.getActiveByUserIdAndPlatform(userId, platform)
                .flatMap(this::liveToken);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UUID> dueForRenewal() {
        List<UUID> due = new ArrayList<>();
        for (SocialOAuthProvider provider : providers.values()) {
            if (!provider.renewsOnlyLiveToken() || !provider.isConfigured()) {
                continue;
            }
            Instant before = Instant.now().plus(provider.refreshMargin());
            getterSocialAccount.getActiveWithTokenExpiringBefore(provider.platform(), before)
                    .forEach(account -> due.add(account.getId()));
        }
        return due;
    }

    @Override
    public void renew(UUID accountId) {
        getterSocialAccount.getById(accountId)
                .filter(account -> account.getStatus() == SocialAccountStatus.ACTIVE)
                .ifPresent(this::liveToken);
    }

    /**
     * Свежий токен отдаём как есть. Остальное — обновление или нерасшифровываемый токен — уходит
     * в отдельную транзакцию. Найденный аккаунт не меняем: он может жить в контексте транзакции
     * вызывающего, и её flush не должен перетереть новый токен старым.
     */
    private Optional<String> liveToken(SocialAccount found) {
        if (!needsRefresh(found, providers.get(found.getPlatform()))) {
            try {
                return Optional.ofNullable(tokenCipher.decrypt(found.getAccessToken()));
            } catch (Exception e) {
                log.error("Токен аккаунта {} не расшифровывается", found.getId(), e);
            }
        }
        Optional<String> token = ownTransaction.execute(status -> refreshLocked(found.getId()));
        return token != null ? token : Optional.empty();
    }

    /**
     * Перечитываем под блокировкой: параллельный запрос мог уже обновить токен, а TikTok
     * при обновлении выдаёт новый refresh_token, и старый второй раз не примет.
     */
    private Optional<String> refreshLocked(UUID accountId) {
        SocialAccount account = getterSocialAccount.getByIdForUpdate(accountId)
                .filter(locked -> locked.getStatus() == SocialAccountStatus.ACTIVE)
                .orElse(null);
        if (account == null) {
            return Optional.empty();
        }
        SocialOAuthProvider provider = providers.get(account.getPlatform());

        String access;
        String refresh;
        try {
            access = tokenCipher.decrypt(account.getAccessToken());
            refresh = tokenCipher.decrypt(account.getRefreshToken());
        } catch (Exception e) {
            log.error("Токен аккаунта {} не расшифровывается, помечаем как истёкший", account.getId(), e);
            return expire(account);
        }

        if (!needsRefresh(account, provider)) {
            return Optional.ofNullable(access);
        }

        if (provider == null || !provider.isConfigured()) {
            return stillValid(account) ? Optional.ofNullable(access) : expire(account);
        }

        try {
            Optional<RefreshedToken> refreshed = provider.refresh(access, refresh);
            if (refreshed.isEmpty()) {
                return expire(account);
            }
            RefreshedToken token = refreshed.get();
            account.setAccessToken(tokenCipher.encrypt(token.accessToken()));
            if (token.refreshToken() != null) {
                account.setRefreshToken(tokenCipher.encrypt(token.refreshToken()));
            }
            account.setTokenExpiresAt(token.expiresAt());
            saverSocialAccount.save(account);
            log.info("Токен {} для аккаунта {} обновлён", account.getPlatform(), account.getExternalId());
            return Optional.of(token.accessToken());
        } catch (Exception e) {
            if (rejectedByPlatform(e)) {
                log.warn("Площадка отклонила обновление токена {} для аккаунта {}, нужна повторная привязка: {}",
                        account.getPlatform(), account.getExternalId(), e.getMessage());
                return expire(account);
            }
            // Таймаут или 5xx — сбой площадки, а не отзыв доступа: привязку не трогаем, обновим при следующем обращении
            log.warn("Не удалось обновить токен {} для аккаунта {}, попробуем позже: {}",
                    account.getPlatform(), account.getExternalId(), e.getMessage());
            return stillValid(account) ? Optional.ofNullable(access) : Optional.empty();
        }
    }

    private static boolean needsRefresh(SocialAccount account, SocialOAuthProvider provider) {
        Instant expiresAt = account.getTokenExpiresAt();
        Duration margin = provider != null ? provider.refreshMargin() : DEFAULT_REFRESH_MARGIN;
        return expiresAt != null && Instant.now().plus(margin).isAfter(expiresAt);
    }

    private static boolean stillValid(SocialAccount account) {
        Instant expiresAt = account.getTokenExpiresAt();
        return expiresAt != null && Instant.now().isBefore(expiresAt);
    }

    /**
     * 400 и 401 на обновлении — площадка не принимает refresh_token (invalid_grant, отозванный
     * доступ, истёкший токен Instagram). Остальное, включая 429 и 5xx, — временный сбой.
     */
    private static boolean rejectedByPlatform(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof RestClientResponseException response) {
                int status = response.getStatusCode().value();
                return status == 400 || status == 401;
            }
        }
        return false;
    }

    private Optional<String> expire(SocialAccount account) {
        account.setStatus(SocialAccountStatus.EXPIRED);
        saverSocialAccount.save(account);
        return Optional.empty();
    }
}

package ru.trafficmarkering.repository;

import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.social.SocialAccount;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Выборки по способу привязки, который сейчас включён флагом social.scrape.enabled:
 * аккаунты, привязанные другим способом, сюда не попадают. Исключение — {@link #getById}.
 */
public interface GetterSocialAccount {

    List<SocialAccount> getByUserId(Long userId);

    Optional<SocialAccount> getById(UUID id);

    /** Перечитывает аккаунт из базы и блокирует строку до конца транзакции. Как и getById, без фильтра по способу привязки. */
    Optional<SocialAccount> getByIdForUpdate(UUID id);

    Optional<SocialAccount> getByPlatformAndExternalId(Platform platform, String externalId);

    Optional<SocialAccount> getActiveByUserIdAndPlatform(Long userId, Platform platform);

    List<SocialAccount> getAllActiveByUserIdAndPlatform(Long userId, Platform platform);

    List<SocialAccount> getActiveWithTokenExpiringBefore(Platform platform, Instant before);
}

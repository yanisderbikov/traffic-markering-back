package ru.trafficmarkering.service.social;

import ru.trafficmarkering.model.application.Platform;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface SocialTokenService {

    Optional<String> accessToken(Long userId, Platform platform);

    /** Аккаунты, чей токен пора продлить заранее, пока площадка ещё готова его продлить. */
    List<UUID> dueForRenewal();

    /** Продлевает токен аккаунта, если он всё ещё ждёт продления. Каждый аккаунт — отдельная транзакция. */
    void renew(UUID accountId);
}

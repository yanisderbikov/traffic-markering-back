package ru.trafficmarkering.repository;

import ru.trafficmarkering.model.profile.CreatorProfile;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface GetterCreatorProfile {

    /** Профиль креатора по id учётной записи: связь один-к-одному, поэтому не список. */
    Optional<CreatorProfile> getByUserId(Long userId);

    /**
     * Профиль под блокировкой строки (SELECT … FOR UPDATE) до конца транзакции, с перечитанным
     * состоянием: репутацию (trust_*) пишут и админ, и автоматика — без блокировки одна запись
     * затирала бы другую или оставляла «рваную» строку (ручная блокировка с автоматическим уровнем).
     */
    Optional<CreatorProfile> getByUserIdForUpdate(Long userId);

    /**
     * Профили сразу для пачки креаторов — чтобы список откликов не превращался
     * в N+1 запросов ради одного телеграма на карточку.
     */
    List<CreatorProfile> getAllByUserIds(Collection<Long> userIds);
}

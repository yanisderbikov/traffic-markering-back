package ru.trafficmarkering.repository.impl;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.AllArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.social.SocialAccount;
import ru.trafficmarkering.model.social.SocialAccountStatus;
import ru.trafficmarkering.repository.GetterSocialAccount;
import ru.trafficmarkering.repository.SaverSocialAccount;
import ru.trafficmarkering.repository.SocialAccountDeleter;
import ru.trafficmarkering.service.social.SocialIntegration;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
@AllArgsConstructor
@Log4j2
class SocialAccountManager implements GetterSocialAccount, SaverSocialAccount, SocialAccountDeleter {

    private final SocialAccountRepo socialAccountRepo;
    private final SocialIntegration socialIntegration;
    private final EntityManager entityManager;

    @Override
    public List<SocialAccount> getByUserId(Long userId) {
        if (userId == null) {
            return List.of();
        }
        try {
            return socialAccountRepo.findByUserIdAndLinkMethodOrderByConnectedAtAsc(
                    userId, socialIntegration.linkMethod());
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public Optional<SocialAccount> getById(UUID id) {
        if (id == null) {
            return Optional.empty();
        }
        try {
            return socialAccountRepo.findById(id);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public Optional<SocialAccount> getByIdForUpdate(UUID id) {
        if (id == null) {
            return Optional.empty();
        }
        try {
            SocialAccount account = entityManager.find(SocialAccount.class, id);
            if (account == null) {
                return Optional.empty();
            }
            entityManager.refresh(account, LockModeType.PESSIMISTIC_WRITE);
            return Optional.of(account);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public Optional<SocialAccount> getByPlatformAndExternalId(Platform platform, String externalId) {
        if (platform == null || externalId == null) {
            return Optional.empty();
        }
        try {
            return socialAccountRepo.findByPlatformAndLinkMethodAndExternalId(
                    platform, socialIntegration.linkMethod(), externalId);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public Optional<SocialAccount> getActiveByUserIdAndPlatform(Long userId, Platform platform) {
        if (userId == null || platform == null) {
            return Optional.empty();
        }
        try {
            return socialAccountRepo.findFirstByUserIdAndPlatformAndLinkMethodAndStatusOrderByConnectedAtAsc(
                    userId, platform, socialIntegration.linkMethod(), SocialAccountStatus.ACTIVE);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public List<SocialAccount> getAllActiveByUserIdAndPlatform(Long userId, Platform platform) {
        if (userId == null || platform == null) {
            return List.of();
        }
        try {
            return socialAccountRepo.findByUserIdAndPlatformAndLinkMethodAndStatusOrderByConnectedAtAsc(
                    userId, platform, socialIntegration.linkMethod(), SocialAccountStatus.ACTIVE);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public List<SocialAccount> getActiveWithTokenExpiringBefore(Platform platform, Instant before) {
        if (platform == null || before == null) {
            return List.of();
        }
        try {
            return socialAccountRepo.findByPlatformAndLinkMethodAndStatusAndTokenExpiresAtBefore(
                    platform, socialIntegration.linkMethod(), SocialAccountStatus.ACTIVE, before);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    /**
     * Нарушение уникальности пробрасываем как есть: один аккаунт привязывают двумя запросами
     * одновременно — сервис отдаёт уже привязанный аккаунт или 409, а не «ошибку базы».
     */
    @Override
    public SocialAccount save(SocialAccount socialAccount) {
        try {
            return socialAccountRepo.saveAndFlush(socialAccount);
        } catch (DataIntegrityViolationException e) {
            throw e;
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public void deleteById(UUID id) {
        try {
            socialAccountRepo.deleteById(id);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }
}

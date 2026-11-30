package ru.trafficmarkering.repository.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.trafficmarkering.model.LoginCode;
import ru.trafficmarkering.repository.LoginCodeStore;

import java.time.Instant;
import java.util.Optional;

@Component
@RequiredArgsConstructor
@Log4j2
class LoginCodeManager implements LoginCodeStore {

    /** Пространство advisory-блокировок выпуска кода входа */
    static final int ISSUE_LOCK_NAMESPACE = 0x4C43;

    private final LoginCodeRepo loginCodeRepo;

    @Override
    public Optional<LoginCode> getLatestActive(String email) {
        try {
            return loginCodeRepo.findTopByEmailAndUsedFalseOrderByCreatedAtDesc(email);
        } catch (Exception e) {
            log.error("getLatestActive failed", e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public LoginCode save(LoginCode code) {
        try {
            return loginCodeRepo.save(code);
        } catch (Exception e) {
            log.error("save failed", e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    @Transactional
    public void invalidateAll(String email) {
        try {
            loginCodeRepo.invalidateAllByEmail(email);
        } catch (Exception e) {
            log.error("invalidateAll failed", e);
            throw new RuntimeException("Database exception", e);
        }
    }

    // REQUIRES_NEW: попытка фиксируется сразу, и откат вызывающего (ответ «неверный код») её не вернёт
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean reserveAttempt(Long id) {
        try {
            return loginCodeRepo.reserveAttempt(id, LoginCode.MAX_ATTEMPTS) == 1;
        } catch (Exception e) {
            log.error("reserveAttempt failed", e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    @Transactional
    public boolean markUsed(Long id) {
        try {
            return loginCodeRepo.markUsed(id) == 1;
        } catch (Exception e) {
            log.error("markUsed failed", e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public long countIssuedSince(String email, Instant since) {
        try {
            return loginCodeRepo.countByEmailAndCreatedAtAfter(email, since);
        } catch (Exception e) {
            log.error("countIssuedSince failed", e);
            throw new RuntimeException("Database exception", e);
        }
    }

    // MANDATORY: блокировка живёт до конца транзакции вызывающего; вне транзакции она снялась бы сразу
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean tryLockIssue(String email) {
        try {
            return loginCodeRepo.tryAdvisoryXactLock(ISSUE_LOCK_NAMESPACE, email);
        } catch (Exception e) {
            log.error("tryLockIssue failed", e);
            throw new RuntimeException("Database exception", e);
        }
    }
}

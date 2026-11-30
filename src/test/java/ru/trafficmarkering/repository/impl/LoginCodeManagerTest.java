package ru.trafficmarkering.repository.impl;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionAttribute;
import ru.trafficmarkering.model.LoginCode;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LoginCodeManagerTest {

    private final LoginCodeRepo loginCodeRepo = mock(LoginCodeRepo.class);
    private final LoginCodeManager manager = new LoginCodeManager(loginCodeRepo);

    @Test
    void attemptIsCommittedInItsOwnTransaction() throws NoSuchMethodException {
        // Ровно тот атрибут, который применит Spring-прокси: ответ «неверный код» откатывает транзакцию
        // вызывающего, а списанная попытка обязана пережить этот откат
        TransactionAttribute attribute = new AnnotationTransactionAttributeSource().getTransactionAttribute(
                LoginCodeManager.class.getMethod("reserveAttempt", Long.class), LoginCodeManager.class);

        assertThat(attribute).isNotNull();
        assertThat(attribute.getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Test
    void reserveAttemptSucceedsOnlyWhenRowWasUpdated() {
        when(loginCodeRepo.reserveAttempt(7L, LoginCode.MAX_ATTEMPTS)).thenReturn(1, 0);

        assertThat(manager.reserveAttempt(7L)).isTrue();
        assertThat(manager.reserveAttempt(7L)).isFalse();
    }

    @Test
    void markUsedSucceedsOnlyForFirstCaller() {
        when(loginCodeRepo.markUsed(7L)).thenReturn(1, 0);

        assertThat(manager.markUsed(7L)).isTrue();
        assertThat(manager.markUsed(7L)).isFalse();
    }

    @Test
    void countIssuedSinceDelegatesToRepo() {
        Instant since = Instant.parse("2026-12-01T10:00:00Z");
        when(loginCodeRepo.countByEmailAndCreatedAtAfter("a@b.ru", since)).thenReturn(3L);

        assertThat(manager.countIssuedSince("a@b.ru", since)).isEqualTo(3L);
        verify(loginCodeRepo).countByEmailAndCreatedAtAfter("a@b.ru", since);
    }

    @Test
    void issueLockRequiresCallersTransaction() throws NoSuchMethodException {
        // Транзакционная advisory-блокировка вне транзакции снялась бы сразу после запроса и ничего не защитила
        TransactionAttribute attribute = new AnnotationTransactionAttributeSource().getTransactionAttribute(
                LoginCodeManager.class.getMethod("tryLockIssue", String.class), LoginCodeManager.class);

        assertThat(attribute).isNotNull();
        assertThat(attribute.getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_MANDATORY);
    }

    @Test
    void issueLockUsesOwnNamespaceAndReportsBusyLock() {
        when(loginCodeRepo.tryAdvisoryXactLock(LoginCodeManager.ISSUE_LOCK_NAMESPACE, "a@b.ru")).thenReturn(true, false);

        assertThat(manager.tryLockIssue("a@b.ru")).isTrue();
        assertThat(manager.tryLockIssue("a@b.ru")).isFalse();
    }
}

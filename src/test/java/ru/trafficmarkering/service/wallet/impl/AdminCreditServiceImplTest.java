package ru.trafficmarkering.service.wallet.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.dto.wallet.AdminCreditRequestDTO;
import ru.trafficmarkering.dto.wallet.OperationDetailDTO;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.wallet.Wallet;
import ru.trafficmarkering.model.wallet.WalletTransaction;
import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
import ru.trafficmarkering.repository.GetterTransfer;
import ru.trafficmarkering.repository.GetterWallet;
import ru.trafficmarkering.repository.GetterWalletTransaction;
import ru.trafficmarkering.repository.SaverWallet;
import ru.trafficmarkering.repository.SaverWalletTransaction;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.service.auth.CurrentUserService;
import ru.trafficmarkering.service.storage.FileStorage;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AdminCreditServiceImplTest {

    private final GetterWallet getterWallet = mock(GetterWallet.class);
    private final SaverWallet saverWallet = mock(SaverWallet.class);
    private final GetterWalletTransaction getterWalletTransaction = mock(GetterWalletTransaction.class);
    private final SaverWalletTransaction saverWalletTransaction = mock(SaverWalletTransaction.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final CurrentUserService currentUserService = mock(CurrentUserService.class);

    private final User admin = User.builder().id(1L).username("boss@traffic.ru").name("Босс").role(Role.SUPER_ADMIN).build();
    private final User creator = User.builder().id(2L).username("creator@traffic.ru").name("Креатор").role(Role.CREATOR).build();
    private final User finance = User.builder().id(3L).username("money@traffic.ru").name("Финансист").role(Role.FINANCE_MANAGER).build();
    private final Wallet wallet = Wallet.builder().id(20L).user(creator).balanceKopecks(100_00L).build();

    @BeforeEach
    void setUp() {
        when(currentUserService.require(Role.SUPER_ADMIN)).thenReturn(admin);
        when(saverWallet.save(any(Wallet.class))).thenAnswer(inv -> inv.getArgument(0));
        when(saverWalletTransaction.save(any(WalletTransaction.class))).thenAnswer(inv -> inv.getArgument(0));
        when(getterWallet.getByUserIdForUpdate(2L)).thenReturn(Optional.of(wallet));
        when(userRepository.findById(2L)).thenReturn(Optional.of(creator));
        when(userRepository.findById(3L)).thenReturn(Optional.of(finance));
    }

    private AdminCreditServiceImpl service(boolean enabled) {
        return new AdminCreditServiceImpl(
                new WalletLedgerImpl(getterWallet, saverWallet, getterWalletTransaction, saverWalletTransaction),
                new OperationReaderImpl(mock(GetterTransfer.class), mock(FileStorage.class)),
                userRepository, currentUserService, enabled);
    }

    private static AdminCreditRequestDTO request(long kopecks, String comment) {
        return AdminCreditRequestDTO.builder().amountKopecks(kopecks).comment(comment).build();
    }

    @Test
    void creditsAnyWalletAsLedgerPostingByAdmin() {
        OperationDetailDTO detail = service(true).credit(2L, request(5_000_00L, "  "));

        assertThat(wallet.balance()).isEqualTo(5_100_00L);
        ArgumentCaptor<WalletTransaction> saved = ArgumentCaptor.forClass(WalletTransaction.class);
        verify(saverWalletTransaction).save(saved.capture());
        WalletTransaction transaction = saved.getValue();
        assertThat(transaction.getType()).isEqualTo(WalletTransactionType.ADMIN_CREDIT);
        assertThat(transaction.getStatus()).isEqualTo(WalletTransactionStatus.DONE);
        assertThat(transaction.getAmountKopecks()).isEqualTo(5_000_00L);
        assertThat(transaction.getBalanceAfterKopecks()).isEqualTo(5_100_00L);
        assertThat(transaction.getActor()).isSameAs(admin);
        assertThat(transaction.getComment()).isEqualTo(AdminCreditServiceImpl.DEFAULT_COMMENT);
        assertThat(detail.transaction().source().kind()).isEqualTo("ADMIN");
        assertThat(detail.transaction().destination().kind()).isEqualTo("CREATOR_WALLET");
    }

    @Test
    void refusesWhenDisabledByFlag() {
        assertThatThrownBy(() -> service(false).credit(2L, request(100L, null)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("WALLET_ADMIN_CREDIT_ENABLED");
        assertThat(wallet.balance()).isEqualTo(100_00L);
        verify(saverWalletTransaction, never()).save(any());
    }

    @Test
    void refusesRoleWithoutWallet() {
        assertThatThrownBy(() -> service(true).credit(3L, request(100L, null)))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("менеджер финансов");
    }

    @Test
    void reportsWhetherEnabled() {
        assertThat(service(true).status().enabled()).isTrue();
        assertThat(service(false).status().enabled()).isFalse();
    }
}

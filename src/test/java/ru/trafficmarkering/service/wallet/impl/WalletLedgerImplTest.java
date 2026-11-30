package ru.trafficmarkering.service.wallet.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.wallet.Wallet;
import ru.trafficmarkering.model.wallet.WalletTransaction;
import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
import ru.trafficmarkering.repository.GetterWallet;
import ru.trafficmarkering.repository.GetterWalletTransaction;
import ru.trafficmarkering.repository.SaverWallet;
import ru.trafficmarkering.repository.SaverWalletTransaction;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WalletLedgerImplTest {

    private static final long NEAR_MAX = Long.MAX_VALUE - 10;

    private final GetterWallet getterWallet = mock(GetterWallet.class);
    private final SaverWallet saverWallet = mock(SaverWallet.class);
    private final GetterWalletTransaction getterWalletTransaction = mock(GetterWalletTransaction.class);
    private final SaverWalletTransaction saverWalletTransaction = mock(SaverWalletTransaction.class);
    private final WalletLedgerImpl ledger =
            new WalletLedgerImpl(getterWallet, saverWallet, getterWalletTransaction, saverWalletTransaction);

    private final User customer = User.builder().id(1L).username("customer@traffic.ru").name("Заказчик").role(Role.CUSTOMER).build();
    private final Wallet wallet = Wallet.builder().id(10L).user(customer).balanceKopecks(NEAR_MAX).build();

    @BeforeEach
    void setUp() {
        when(getterWallet.getByIdForUpdate(10L)).thenReturn(Optional.of(wallet));
    }

    @Test
    void postRefusesAmountThatWouldOverflowBalance() {
        assertThatThrownBy(() -> ledger.post(wallet, WalletTransactionType.TOP_UP, 100L, WalletTransactionStatus.DONE,
                null, customer, null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(wallet.balance()).isEqualTo(NEAR_MAX);
        verify(saverWallet, never()).save(any());
        verify(saverWalletTransaction, never()).save(any());
    }

    @Test
    void restoreRefusesReturnThatWouldOverflowBalance() {
        WalletTransaction payout = WalletTransaction.builder().id(100L).publicId("PO000100").wallet(wallet)
                .type(WalletTransactionType.PAYOUT).amountKopecks(-100L).balanceAfterKopecks(NEAR_MAX)
                .status(WalletTransactionStatus.PENDING).build();

        assertThatThrownBy(() -> ledger.restore(payout, WalletTransactionStatus.CANCELLED))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(wallet.balance()).isEqualTo(NEAR_MAX);
        assertThat(payout.getStatus()).isEqualTo(WalletTransactionStatus.PENDING);
    }
}

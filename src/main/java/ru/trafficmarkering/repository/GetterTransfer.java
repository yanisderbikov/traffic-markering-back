package ru.trafficmarkering.repository;

import ru.trafficmarkering.model.wallet.Transfer;
import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface GetterTransfer {

    Optional<Transfer> getByTransactionId(Long transactionId);

    List<Transfer> getByTransactionIds(Collection<Long> transactionIds);

    List<Transfer> getOverdue(WalletTransactionType type, WalletTransactionStatus status, Instant now);

    List<Transfer> getWithoutUsdtRate(Collection<WalletTransactionStatus> statuses);

    /**
     * Публичные номера операций этого типа и статусов, у которых тот же номер транзакции TRON —
     * без учёта регистра и пробелов по краям; операция {@code excludeTransactionId} не в счёт.
     * {@code txId} уже нормализован: обрезан и в нижнем регистре.
     */
    List<String> getPublicIdsByTxId(WalletTransactionType type, String txId, Long excludeTransactionId,
                                    Collection<WalletTransactionStatus> statuses);
}

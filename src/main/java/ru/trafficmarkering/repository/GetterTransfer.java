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
     * Пополнения в одном из {@code statuses}, к которым приложен перевод с этим хешем TRON, кроме
     * {@code excludeTransactionId}; самые ранние первыми. {@code txHash} — канонический: 64 hex-символа
     * в нижнем регистре. Совпадением считается и старая запись, где хеш лежит внутри ссылки или с «0x».
     */
    List<TopUpTxClaim> getTopUpsByTxHash(String txHash, Long excludeTransactionId,
                                         Collection<WalletTransactionStatus> statuses);

    /**
     * Advisory-блокировка Postgres до конца текущей транзакции: подтверждения пополнений с одним хешем
     * идут по очереди, и второе видит первое уже зачисленным — даже если хеш у обеих заявок появился
     * только в момент подтверждения.
     */
    void lockTxHash(long key);
}

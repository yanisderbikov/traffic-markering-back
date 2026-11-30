package ru.trafficmarkering.repository.impl;

import lombok.AllArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;
import ru.trafficmarkering.model.wallet.Transfer;
import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
import ru.trafficmarkering.repository.GetterTransfer;
import ru.trafficmarkering.repository.SaverTransfer;
import ru.trafficmarkering.repository.TopUpTxClaim;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Component
@AllArgsConstructor
@Log4j2
class TransferManager implements GetterTransfer, SaverTransfer {

    private final TransferRepo transferRepo;

    @Override
    public Optional<Transfer> getByTransactionId(Long transactionId) {
        if (transactionId == null) {
            return Optional.empty();
        }
        try {
            return transferRepo.findByTransactionId(transactionId);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public List<Transfer> getByTransactionIds(Collection<Long> transactionIds) {
        if (transactionIds == null || transactionIds.isEmpty()) {
            return List.of();
        }
        try {
            return transferRepo.findAllByTransactionIdIn(transactionIds);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public List<Transfer> getOverdue(WalletTransactionType type, WalletTransactionStatus status, Instant now) {
        try {
            return transferRepo.findOverdue(type, status, now);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public List<Transfer> getWithoutUsdtRate(Collection<WalletTransactionStatus> statuses) {
        try {
            return transferRepo.findWithoutUsdtRate(statuses);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public List<TopUpTxClaim> getTopUpsByTxHash(String txHash, Long excludeTransactionId,
                                                Collection<WalletTransactionStatus> statuses) {
        if (txHash == null || txHash.isBlank() || statuses == null || statuses.isEmpty()) {
            return List.of();
        }
        try {
            // Хеш — только 0-9a-f, спецсимволов like в нём нет
            return transferRepo.findClaimsByTxIdLike(WalletTransactionType.TOP_UP, "%" + txHash + "%",
                    excludeTransactionId != null ? excludeTransactionId : -1L, statuses);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public void lockTxHash(long key) {
        try {
            transferRepo.lockAdvisory(key);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public Transfer save(Transfer transfer) {
        try {
            return transferRepo.saveAndFlush(transfer);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }
}

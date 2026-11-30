package ru.trafficmarkering.repository.impl;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import ru.trafficmarkering.model.wallet.Transfer;
import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
import ru.trafficmarkering.repository.TopUpTxClaim;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
interface TransferRepo extends JpaRepository<Transfer, Long> {

    @Query("select t from Transfer t left join fetch t.processedBy where t.transaction.id = :transactionId")
    Optional<Transfer> findByTransactionId(@Param("transactionId") Long transactionId);

    @Query("select t from Transfer t left join fetch t.processedBy where t.transaction.id in :transactionIds")
    List<Transfer> findAllByTransactionIdIn(@Param("transactionIds") Collection<Long> transactionIds);

    @Query("select t from Transfer t join fetch t.transaction tx "
            + "where tx.type = :type and tx.status = :status and t.expiresAt <= :now")
    List<Transfer> findOverdue(@Param("type") WalletTransactionType type,
                               @Param("status") WalletTransactionStatus status,
                               @Param("now") Instant now);

    @Query("select t from Transfer t join t.transaction tx where t.usdtRate is null and tx.status in :statuses")
    List<Transfer> findWithoutUsdtRate(@Param("statuses") Collection<WalletTransactionStatus> statuses);

    @Query("select new ru.trafficmarkering.repository.TopUpTxClaim(tx.publicId, tx.status, w.id) "
            + "from Transfer t join t.transaction tx join tx.wallet w "
            + "where tx.type = :type and tx.status in :statuses and tx.id <> :excludeTransactionId "
            + "and lower(t.txId) like :pattern order by tx.createdAt, tx.id")
    List<TopUpTxClaim> findClaimsByTxIdLike(@Param("type") WalletTransactionType type,
                                            @Param("pattern") String pattern,
                                            @Param("excludeTransactionId") Long excludeTransactionId,
                                            @Param("statuses") Collection<WalletTransactionStatus> statuses);

    @Query(value = "select 1 from pg_advisory_xact_lock(:key)", nativeQuery = true)
    Integer lockAdvisory(@Param("key") long key);
}

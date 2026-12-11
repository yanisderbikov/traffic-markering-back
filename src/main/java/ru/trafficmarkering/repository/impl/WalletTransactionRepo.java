package ru.trafficmarkering.repository.impl;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.wallet.WalletTransaction;
import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
import ru.trafficmarkering.repository.CreatorEarningTotal;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
interface WalletTransactionRepo extends JpaRepository<WalletTransaction, Long> {

    @Query("select t from WalletTransaction t join fetch t.wallet w join fetch w.user "
            + "left join fetch t.campaign left join fetch t.actor "
            + "where w.id = :walletId order by t.createdAt desc, t.id desc")
    List<WalletTransaction> findByWalletId(@Param("walletId") Long walletId);

    @Query("select t from WalletTransaction t join fetch t.wallet w join fetch w.user "
            + "left join fetch t.campaign left join fetch t.actor order by t.createdAt desc, t.id desc")
    List<WalletTransaction> findAllWithDetails();

    @Query("select t from WalletTransaction t join fetch t.wallet w join fetch w.user "
            + "left join fetch t.campaign left join fetch t.actor where t.publicId = :publicId")
    Optional<WalletTransaction> findByPublicIdWithDetails(@Param("publicId") String publicId);

    @Query("select t.id from WalletTransaction t where t.publicId = :publicId")
    Optional<Long> findIdByPublicId(@Param("publicId") String publicId);

    boolean existsByPublicId(String publicId);

    @Query("select t from WalletTransaction t join fetch t.wallet w join fetch w.user "
            + "left join fetch t.campaign left join fetch t.actor "
            + "where t.type = :type order by t.createdAt desc, t.id desc")
    List<WalletTransaction> findByType(@Param("type") WalletTransactionType type);

    /** Начисления, сложенные в базе по креатору и объявлению: рейтинг получает итоги, а не весь журнал */
    @Query("select new ru.trafficmarkering.repository.CreatorEarningTotal("
            + "u.id, u.name, u.username, c.publicId, c.title, "
            + "sum(t.amountKopecks), count(t), max(t.createdAt)) "
            + "from WalletTransaction t join t.wallet w join w.user u left join t.campaign c "
            + "where t.type = :type and t.status in :statuses and t.amountKopecks > 0 and u.role = :role "
            + "group by u.id, u.name, u.username, c.id, c.publicId, c.title")
    List<CreatorEarningTotal> sumEarnings(@Param("type") WalletTransactionType type,
                                          @Param("statuses") Collection<WalletTransactionStatus> statuses,
                                          @Param("role") Role role);
}

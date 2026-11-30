package ru.trafficmarkering.repository.impl;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.TypedQuery;
import lombok.AllArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;
import ru.trafficmarkering.model.wallet.WalletTransaction;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
import ru.trafficmarkering.repository.GetterWalletTransaction;
import ru.trafficmarkering.repository.SaverWalletTransaction;
import ru.trafficmarkering.repository.WalletTransactionFilter;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
@AllArgsConstructor
@Log4j2
class WalletTransactionManager implements GetterWalletTransaction, SaverWalletTransaction {

    private final WalletTransactionRepo walletTransactionRepo;
    private final EntityManager entityManager;

    @Override
    public List<WalletTransaction> getByWalletId(Long walletId) {
        if (walletId == null) {
            return List.of();
        }
        try {
            return walletTransactionRepo.findByWalletId(walletId);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public Optional<WalletTransaction> getByPublicIdWithDetails(String publicId) {
        if (publicId == null || publicId.isBlank()) {
            return Optional.empty();
        }
        try {
            return walletTransactionRepo.findByPublicIdWithDetails(publicId.trim());
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public Optional<WalletTransaction> getByPublicIdForUpdate(String publicId) {
        if (publicId == null || publicId.isBlank()) {
            return Optional.empty();
        }
        try {
            Long id = walletTransactionRepo.findIdByPublicId(publicId.trim()).orElse(null);
            if (id == null) {
                return Optional.empty();
            }
            WalletTransaction transaction = entityManager.find(WalletTransaction.class, id);
            if (transaction == null) {
                return Optional.empty();
            }
            entityManager.refresh(transaction, LockModeType.PESSIMISTIC_WRITE);
            return Optional.of(transaction);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public boolean existsByPublicId(String publicId) {
        try {
            return walletTransactionRepo.existsByPublicId(publicId);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public List<WalletTransaction> getByType(WalletTransactionType type) {
        try {
            return walletTransactionRepo.findByType(type);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    /**
     * Условие на каждый заданный фильтр, а не «:x is null or …»: в запрос не уходят параметры без типа,
     * и база выбирает индекс под реальный набор фильтров. Все join fetch — «к одному», поэтому limit
     * выполняется в SQL, а не в памяти.
     */
    @Override
    public List<WalletTransaction> search(WalletTransactionFilter filter) {
        StringBuilder jpql = new StringBuilder("select t from WalletTransaction t join fetch t.wallet w "
                + "join fetch w.user u left join fetch t.campaign left join fetch t.actor where 1 = 1");
        Map<String, Object> params = new LinkedHashMap<>();
        if (filter.userId() != null) {
            jpql.append(" and u.id = :userId");
            params.put("userId", filter.userId());
        }
        if (filter.type() != null) {
            jpql.append(" and t.type = :type");
            params.put("type", filter.type());
        }
        if (filter.status() != null) {
            jpql.append(" and t.status = :status");
            params.put("status", filter.status());
        }
        if (filter.beforeCreatedAt() != null && filter.beforeId() != null) {
            jpql.append(" and (t.createdAt < :beforeCreatedAt or (t.createdAt = :beforeCreatedAt and t.id < :beforeId))");
            params.put("beforeCreatedAt", filter.beforeCreatedAt());
            params.put("beforeId", filter.beforeId());
        }
        jpql.append(" order by t.createdAt desc, t.id desc");
        try {
            TypedQuery<WalletTransaction> query = entityManager.createQuery(jpql.toString(), WalletTransaction.class);
            params.forEach(query::setParameter);
            if (filter.limit() != null) {
                query.setMaxResults(filter.limit());
            }
            return query.getResultList();
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public List<WalletTransaction> getAllWithDetails() {
        try {
            return walletTransactionRepo.findAllWithDetails();
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }

    @Override
    public WalletTransaction save(WalletTransaction transaction) {
        try {
            return walletTransactionRepo.saveAndFlush(transaction);
        } catch (Exception e) {
            log.error(e);
            throw new RuntimeException("Database exception", e);
        }
    }
}

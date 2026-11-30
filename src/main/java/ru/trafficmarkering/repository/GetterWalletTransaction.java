package ru.trafficmarkering.repository;

import ru.trafficmarkering.model.wallet.WalletTransaction;
import ru.trafficmarkering.model.wallet.WalletTransactionType;

import java.util.List;
import java.util.Optional;

public interface GetterWalletTransaction {

    List<WalletTransaction> getByWalletId(Long walletId);

    Optional<WalletTransaction> getByPublicIdWithDetails(String publicId);

    Optional<WalletTransaction> getByPublicIdForUpdate(String publicId);

    boolean existsByPublicId(String publicId);

    List<WalletTransaction> getByType(WalletTransactionType type);

    /** Страница журнала по фильтрам одним запросом, новые сверху; строк не больше {@code filter.limit()} */
    List<WalletTransaction> search(WalletTransactionFilter filter);

    List<WalletTransaction> getAllWithDetails();
}

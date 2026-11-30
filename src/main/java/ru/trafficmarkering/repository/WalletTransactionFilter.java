package ru.trafficmarkering.repository;

import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;

import java.time.Instant;

/**
 * Выборка журнала операций: необязательные фильтры (null — не фильтровать), курсор и размер страницы.
 * Курсор — момент и id последней показанной строки: следующая страница начинается со строк строго старше неё
 * в порядке «новые сверху» (created_at desc, id desc).
 */
public record WalletTransactionFilter(Long userId,
                                      WalletTransactionType type,
                                      WalletTransactionStatus status,
                                      Instant beforeCreatedAt,
                                      Long beforeId,
                                      int limit) {
}

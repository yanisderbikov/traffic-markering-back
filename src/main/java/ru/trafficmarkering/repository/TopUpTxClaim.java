package ru.trafficmarkering.repository;

import ru.trafficmarkering.model.wallet.WalletTransactionStatus;

/** Заявка на пополнение, к которой уже приложен перевод с тем же хешем: номер, статус и чей кошелёк */
public record TopUpTxClaim(String publicId, WalletTransactionStatus status, Long walletId) {
}

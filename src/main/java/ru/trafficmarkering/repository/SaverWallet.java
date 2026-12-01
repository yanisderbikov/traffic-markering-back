package ru.trafficmarkering.repository;

import ru.trafficmarkering.model.wallet.Wallet;

public interface SaverWallet {
    Wallet save(Wallet wallet);

    /**
     * Пустой кошелёк, если у пользователя его ещё нет. Безопасно при параллельных запросах:
     * второй вставки просто не будет, вместо ошибки уникальности wallet_user_id_key.
     */
    void createIfAbsent(Long userId);
}

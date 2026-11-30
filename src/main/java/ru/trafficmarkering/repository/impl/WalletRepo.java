package ru.trafficmarkering.repository.impl;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.wallet.Wallet;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
interface WalletRepo extends JpaRepository<Wallet, Long> {

    Optional<Wallet> findByUserId(Long userId);

    /** Первый экран дёргает несколько ручек сразу — кошелёк заводят все, а вставит только одна */
    @Transactional
    @Modifying
    @Query(value = "insert into wallet (user_id, balance_kopecks, version, created_at, updated_at) "
            + "values (:userId, 0, 0, now(), now()) on conflict (user_id) do nothing", nativeQuery = true)
    int insertIfAbsent(@Param("userId") Long userId);

    @Query("select w from Wallet w join fetch w.user u where u.role in :roles order by u.createdAt desc")
    List<Wallet> findAllWithUserByRoleIn(@Param("roles") Collection<Role> roles);
}

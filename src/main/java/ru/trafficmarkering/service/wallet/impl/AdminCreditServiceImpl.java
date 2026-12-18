package ru.trafficmarkering.service.wallet.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.controller.FileController;
import ru.trafficmarkering.dto.wallet.AdminCreditRequestDTO;
import ru.trafficmarkering.dto.wallet.OperationDetailDTO;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.wallet.Transfer;
import ru.trafficmarkering.model.wallet.Wallet;
import ru.trafficmarkering.model.wallet.WalletTransaction;
import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
import ru.trafficmarkering.repository.GetterTransfer;
import ru.trafficmarkering.repository.SaverTransfer;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.service.auth.CurrentUserService;
import ru.trafficmarkering.service.wallet.AdminCreditService;
import ru.trafficmarkering.service.wallet.OperationReader;
import ru.trafficmarkering.service.wallet.WalletLedger;

import java.util.List;

/**
 * Супер-админ зачисляет на кошелёк деньги, которые пришли напрямую, мимо заявки на пополнение.
 * Это проводка ADMIN_CREDIT с переводом (Transfer): номер транзакции обязателен, скриншоты — по желанию,
 * комиссия 0. Один и тот же номер транзакции второй раз не зачислить — ни вручную, ни поверх пополнения.
 * <p>
 * Выключатель {@code wallet.admin-credit-enabled} (по умолчанию выключено) и потолок суммы за раз
 * {@code wallet.admin-credit-max-usd}: зачисление можно быстро выключить переменной окружения без релиза.
 */
@Slf4j
@Service
class AdminCreditServiceImpl implements AdminCreditService {

    static final String DEFAULT_COMMENT = "Зачислено администратором";

    private final WalletLedger ledger;
    private final OperationReader operationReader;
    private final UserRepository userRepository;
    private final CurrentUserService currentUserService;
    private final GetterTransfer getterTransfer;
    private final SaverTransfer saverTransfer;
    private final boolean enabled;
    private final long maxKopecks;

    AdminCreditServiceImpl(WalletLedger ledger,
                           OperationReader operationReader,
                           UserRepository userRepository,
                           CurrentUserService currentUserService,
                           GetterTransfer getterTransfer,
                           SaverTransfer saverTransfer,
                           @Value("${wallet.admin-credit-enabled}") boolean enabled,
                           @Value("${wallet.admin-credit-max-usd}") long maxUsd) {
        this.ledger = ledger;
        this.operationReader = operationReader;
        this.userRepository = userRepository;
        this.currentUserService = currentUserService;
        this.getterTransfer = getterTransfer;
        this.saverTransfer = saverTransfer;
        this.enabled = enabled;
        this.maxKopecks = Math.multiplyExact(maxUsd, 100L);
    }

    @Override
    @Transactional
    public OperationDetailDTO credit(Long userId, AdminCreditRequestDTO request) {
        User admin = currentUserService.require(Role.SUPER_ADMIN);
        if (!enabled) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Ручное зачисление выключено на этом окружении (WALLET_ADMIN_CREDIT_ENABLED)");
        }
        requireWithinLimit(request.getAmountKopecks());
        String txId = requireTxId(request.getTxId());
        List<String> proofKeys = proofKeys(request.getProofKeys());
        User recipient = requireWalletOwner(userId);
        requireNotCreditedYet(txId);

        Wallet wallet = ledger.lockWallet(recipient);
        String comment = comment(request);
        WalletTransaction transaction = ledger.post(wallet, WalletTransactionType.ADMIN_CREDIT,
                request.getAmountKopecks(), WalletTransactionStatus.DONE, null, admin, comment);
        Transfer transfer = Transfer.builder()
                .transaction(transaction)
                .commissionKopecks(0L)
                .build();
        transfer.send(admin, txId, proofKeys, null);
        transfer.confirm(admin);
        saverTransfer.save(transfer);
        log.info("Супер-админ {} зачислил {} центов на кошелёк пользователя {} по транзакции {} (операция {})",
                admin.getUsername(), request.getAmountKopecks(), recipient.getId(), txId, transaction.getPublicId());
        return operationReader.detail(transaction, transfer);
    }

    private void requireWithinLimit(Long amountKopecks) {
        if (amountKopecks != null && amountKopecks > maxKopecks) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Не больше " + maxKopecks / 100 + " $ за одно зачисление");
        }
    }

    private static String requireTxId(String value) {
        String txId = value == null ? "" : value.trim();
        if (txId.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Укажите номер транзакции перевода");
        }
        return txId;
    }

    private static List<String> proofKeys(List<String> keys) {
        List<String> proofKeys = keys == null ? List.of()
                : keys.stream().filter(key -> key != null).map(String::trim).filter(key -> !key.isEmpty()).toList();
        for (String key : proofKeys) {
            if (!key.startsWith(FileController.TRANSFER_PROOF_PREFIX + "/") || key.contains("..")) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Ключ файла не из загрузки подтверждений переводов: " + key);
            }
        }
        return proofKeys;
    }

    /** Под блокировкой номера транзакции: параллельный повтор того же запроса дождётся этого и получит 409 */
    private void requireNotCreditedYet(String txId) {
        getterTransfer.getCreditedByTxIdForUpdate(txId).stream().findFirst().ifPresent(existing -> {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Транзакция " + txId + " уже зачислена: операция " + existing.getTransaction().getPublicId());
        });
    }

    private User requireWalletOwner(Long userId) {
        User user = userId == null ? null : userRepository.findById(userId).orElse(null);
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Пользователь не найден: " + userId);
        }
        if (!user.getRole().implies(Role.CUSTOMER) && !user.getRole().implies(Role.CREATOR)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Кошелёк есть только у заказчиков и креаторов, а у " + user.getUsername() + " роль "
                            + user.getRole().getDescription().toLowerCase());
        }
        return user;
    }

    private static String comment(AdminCreditRequestDTO request) {
        String comment = request.getComment() == null ? "" : request.getComment().trim();
        return comment.isEmpty() ? DEFAULT_COMMENT : comment;
    }
}

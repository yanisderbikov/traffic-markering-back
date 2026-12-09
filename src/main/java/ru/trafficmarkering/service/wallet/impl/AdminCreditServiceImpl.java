package ru.trafficmarkering.service.wallet.impl;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.dto.wallet.AdminCreditRequestDTO;
import ru.trafficmarkering.dto.wallet.AdminCreditStatusDTO;
import ru.trafficmarkering.dto.wallet.OperationDetailDTO;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.wallet.Wallet;
import ru.trafficmarkering.model.wallet.WalletTransaction;
import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.service.auth.CurrentUserService;
import ru.trafficmarkering.service.wallet.AdminCreditService;
import ru.trafficmarkering.service.wallet.OperationReader;
import ru.trafficmarkering.service.wallet.WalletLedger;

@Slf4j
@Service
class AdminCreditServiceImpl implements AdminCreditService {

    static final String DEFAULT_COMMENT = "Зачислено администратором";

    private final WalletLedger ledger;
    private final OperationReader operationReader;
    private final UserRepository userRepository;
    private final CurrentUserService currentUserService;
    private final boolean enabled;

    /**
     * Включено, только если окружение Railway совпадает с wallet.admin-credit-environment (development).
     * RAILWAY_ENVIRONMENT_NAME Railway задаёт сам; локально его нет — считаем это dev
     */
    @Autowired
    AdminCreditServiceImpl(WalletLedger ledger,
                           OperationReader operationReader,
                           UserRepository userRepository,
                           CurrentUserService currentUserService,
                           @Value("${wallet.admin-credit-environment}") String creditEnvironment,
                           @Value("${RAILWAY_ENVIRONMENT_NAME:development}") String currentEnvironment) {
        this(ledger, operationReader, userRepository, currentUserService,
                creditEnvironment.equals(currentEnvironment));
    }

    AdminCreditServiceImpl(WalletLedger ledger,
                           OperationReader operationReader,
                           UserRepository userRepository,
                           CurrentUserService currentUserService,
                           boolean enabled) {
        this.ledger = ledger;
        this.operationReader = operationReader;
        this.userRepository = userRepository;
        this.currentUserService = currentUserService;
        this.enabled = enabled;
    }

    @Override
    public AdminCreditStatusDTO status() {
        currentUserService.require(Role.SUPER_ADMIN);
        return new AdminCreditStatusDTO(enabled);
    }

    @Override
    @Transactional
    public OperationDetailDTO credit(Long userId, AdminCreditRequestDTO request) {
        User admin = currentUserService.require(Role.SUPER_ADMIN);
        if (!enabled) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Ручное зачисление работает только на dev-окружении");
        }
        User recipient = requireWalletOwner(userId);
        Wallet wallet = ledger.lockWallet(recipient);
        WalletTransaction transaction = ledger.post(wallet, WalletTransactionType.ADMIN_CREDIT,
                request.getAmountKopecks(), WalletTransactionStatus.DONE, null, admin, comment(request));
        log.info("Супер-админ {} зачислил {} коп. на кошелёк пользователя {} (операция {})",
                admin.getUsername(), request.getAmountKopecks(), recipient.getId(), transaction.getPublicId());
        return operationReader.detail(transaction);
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

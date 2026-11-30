package ru.trafficmarkering.service.wallet.impl;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.config.CommissionProperties;
import ru.trafficmarkering.dto.wallet.OperationDetailDTO;
import ru.trafficmarkering.dto.wallet.OperationRowDTO;
import ru.trafficmarkering.dto.wallet.WalletDTO;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.profile.CustomerProfile;
import ru.trafficmarkering.model.wallet.Transfer;
import ru.trafficmarkering.model.wallet.Wallet;
import ru.trafficmarkering.model.wallet.WalletTransaction;
import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
import ru.trafficmarkering.repository.CampaignTotals;
import ru.trafficmarkering.repository.GetterCampaign;
import ru.trafficmarkering.repository.GetterCustomerProfile;
import ru.trafficmarkering.repository.GetterTransfer;
import ru.trafficmarkering.repository.GetterWallet;
import ru.trafficmarkering.repository.GetterWalletTransaction;
import ru.trafficmarkering.repository.SaverTransfer;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.repository.WalletTransactionFilter;
import ru.trafficmarkering.service.auth.CurrentUserService;
import ru.trafficmarkering.service.partner.ReferralRewardService;
import ru.trafficmarkering.service.wallet.OperationReader;
import ru.trafficmarkering.service.wallet.WalletLedger;
import ru.trafficmarkering.service.wallet.WalletService;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
class WalletServiceImpl implements WalletService {

    private static final Set<Role> CUSTOMER_WALLET_ROLES = EnumSet.of(Role.CUSTOMER, Role.ADMIN, Role.SUPER_ADMIN);

    /** Страница журнала финансиста: сколько строк отдавать без limit и сколько можно попросить за раз */
    static final int OPERATIONS_DEFAULT_LIMIT = 500;
    static final int OPERATIONS_MAX_LIMIT = 2000;

    private final WalletLedger ledger;
    private final OperationReader operationReader;
    private final GetterWallet getterWallet;
    private final GetterWalletTransaction getterWalletTransaction;
    private final GetterTransfer getterTransfer;
    private final SaverTransfer saverTransfer;
    private final GetterCampaign getterCampaign;
    private final GetterCustomerProfile getterCustomerProfile;
    private final UserRepository userRepository;
    private final CurrentUserService currentUserService;
    private final CommissionProperties commissionProperties;
    private final ReferralRewardService referralRewardService;
    private final String topUpTronAddress;

    WalletServiceImpl(WalletLedger ledger,
                      OperationReader operationReader,
                      GetterWallet getterWallet,
                      GetterWalletTransaction getterWalletTransaction,
                      GetterTransfer getterTransfer,
                      SaverTransfer saverTransfer,
                      GetterCampaign getterCampaign,
                      GetterCustomerProfile getterCustomerProfile,
                      UserRepository userRepository,
                      CurrentUserService currentUserService,
                      CommissionProperties commissionProperties,
                      ReferralRewardService referralRewardService,
                      @Value("${wallet.top-up-tron-address}") String topUpTronAddress) {
        this.ledger = ledger;
        this.operationReader = operationReader;
        this.getterWallet = getterWallet;
        this.getterWalletTransaction = getterWalletTransaction;
        this.getterTransfer = getterTransfer;
        this.saverTransfer = saverTransfer;
        this.getterCampaign = getterCampaign;
        this.getterCustomerProfile = getterCustomerProfile;
        this.userRepository = userRepository;
        this.currentUserService = currentUserService;
        this.commissionProperties = commissionProperties;
        this.referralRewardService = referralRewardService;
        this.topUpTronAddress = requireTronOrNull(trimToNull(topUpTronAddress));
    }

    @Override
    @Transactional
    public WalletDTO myWallet() {
        User customer = currentUserService.require(Role.CUSTOMER);
        return toDTO(ledger.walletOf(customer), customer);
    }

    @Override
    @Transactional
    public List<OperationRowDTO> myOperations() {
        User customer = currentUserService.require(Role.CUSTOMER);
        Wallet wallet = ledger.walletOf(customer);
        return operationReader.rows(getterWalletTransaction.getByWalletId(wallet.getId()));
    }

    @Override
    @Transactional(readOnly = true)
    public OperationDetailDTO myOperation(String publicId) {
        User customer = currentUserService.require(Role.CUSTOMER);
        WalletTransaction transaction = requireTransaction(publicId);
        if (!transaction.isVisibleTo(customer)) {
            throw notFound(publicId);
        }
        return operationReader.detail(transaction);
    }

    @Override
    @Transactional
    public OperationDetailDTO confirm(String publicId) {
        User customer = currentUserService.require(Role.CUSTOMER);
        WalletTransaction transaction = lockTransaction(publicId);
        if (!transaction.belongsTo(customer)) {
            throw notFound(publicId);
        }
        if (transaction.getType() != WalletTransactionType.WITHDRAWAL) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Подтверждают только вывод");
        }
        if (transaction.getStatus() != WalletTransactionStatus.SENT) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Подтвердить можно только операцию, которая ждёт подтверждения, сейчас она "
                            + transaction.getStatus().getDescription().toLowerCase());
        }
        Transfer transfer = getterTransfer.getByTransactionId(transaction.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Перевод не найден для операции " + transaction.getPublicId()));
        if (transfer.isExpired(Instant.now())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Время на подтверждение вышло — если деньги не пришли, напишите менеджеру финансов @getoffermanager");
        }
        transfer.confirm();
        saverTransfer.save(transfer);
        transaction.setStatus(WalletTransactionStatus.CONFIRMED);
        referralRewardService.reward(transaction, transfer);
        return operationReader.detail(transaction, transfer);
    }

    @Override
    public String topUpTronAddress() {
        return topUpTronAddress;
    }

    @Override
    @Transactional(readOnly = true)
    public List<WalletDTO> customers() {
        currentUserService.require(Role.FINANCE_MANAGER);
        List<Wallet> wallets = getterWallet.getAllWithUserByRoles(CUSTOMER_WALLET_ROLES);
        Map<Long, CampaignTotals> totals = getterCampaign.getTotalsByCustomer().stream()
                .collect(Collectors.toMap(CampaignTotals::customerId, Function.identity()));
        Set<Long> userIds = wallets.stream().map(wallet -> wallet.getUser().getId()).collect(Collectors.toSet());
        Map<Long, CustomerProfile> profiles = getterCustomerProfile.getAllByUserIds(userIds).stream()
                .collect(Collectors.toMap(profile -> profile.getUser().getId(), Function.identity()));
        return wallets.stream()
                .map(wallet -> {
                    Long userId = wallet.getUser().getId();
                    CampaignTotals total = totals.get(userId);
                    return WalletDTO.from(wallet, wallet.getUser(), profiles.get(userId),
                            total != null ? total.budget() : 0L,
                            total != null ? total.spent() : 0L,
                            topUpTronAddress,
                            commissionProperties.getPercent());
                })
                .toList();
    }

    @Override
    @Transactional
    public WalletDTO customer(Long userId) {
        currentUserService.require(Role.FINANCE_MANAGER);
        User customer = requireCustomer(userId);
        return toDTO(ledger.walletOf(customer), customer);
    }

    @Override
    @Transactional(readOnly = true)
    public List<OperationRowDTO> operations(Long userId, WalletTransactionType type, WalletTransactionStatus status,
                                            String before, Integer limit) {
        currentUserService.require(Role.FINANCE_MANAGER);
        int size = limit != null ? limit : OPERATIONS_DEFAULT_LIMIT;
        if (size < 1 || size > OPERATIONS_MAX_LIMIT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "limit — от 1 до " + OPERATIONS_MAX_LIMIT + " строк");
        }
        WalletTransaction cursor = null;
        if (before != null && !before.isBlank()) {
            cursor = getterWalletTransaction.getByPublicIdWithDetails(before)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "before: операция " + before.trim() + " не найдена"));
        }
        // Все фильтры и размер страницы — в одном запросе к базе: журнал растёт с каждым ночным начислением,
        // и поднимать его целиком на каждое открытие вкладки нельзя
        return operationReader.rows(getterWalletTransaction.search(new WalletTransactionFilter(userId, type, status,
                cursor != null ? cursor.getCreatedAt() : null, cursor != null ? cursor.getId() : null, size)));
    }

    @Override
    @Transactional(readOnly = true)
    public OperationDetailDTO operation(String publicId) {
        currentUserService.require(Role.FINANCE_MANAGER);
        return operationReader.detail(requireTransaction(publicId));
    }

    @Override
    @Transactional
    public void reallocate(Campaign campaign, long previousBudgetKopecks, long nextBudgetKopecks) {
        long delta = nextBudgetKopecks - previousBudgetKopecks;
        if (delta == 0) {
            return;
        }
        User actor = currentUserService.require();
        Wallet wallet = ledger.lockWallet(campaign.getCustomer());
        WalletTransactionType type = delta > 0 ? WalletTransactionType.ALLOCATION : WalletTransactionType.RELEASE;
        ledger.post(wallet, type, -delta, WalletTransactionStatus.DONE, campaign, actor, campaign.displayTitle());
    }

    @Override
    @Transactional
    public void releaseBeforeDelete(Campaign campaign) {
        long budget = campaign.getBudgetKopecks() != null ? campaign.getBudgetKopecks() : 0L;
        if (budget <= 0) {
            return;
        }
        User actor = currentUserService.require();
        Wallet wallet = ledger.lockWallet(campaign.getCustomer());
        ledger.post(wallet, WalletTransactionType.RELEASE, budget, WalletTransactionStatus.DONE, null, actor,
                "Удалено объявление «" + campaign.displayTitle() + "»");
    }

    private WalletTransaction requireTransaction(String publicId) {
        return getterWalletTransaction.getByPublicIdWithDetails(publicId).orElseThrow(() -> notFound(publicId));
    }

    private WalletTransaction lockTransaction(String publicId) {
        return getterWalletTransaction.getByPublicIdForUpdate(publicId).orElseThrow(() -> notFound(publicId));
    }

    private ResponseStatusException notFound(String publicId) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Операция не найдена: " + publicId);
    }

    @Override
    @Transactional(readOnly = true)
    public User requireCustomer(Long userId) {
        User user = userId == null ? null : userRepository.findById(userId).orElse(null);
        if (user == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Заказчик не найден: " + userId);
        }
        if (!user.getRole().implies(Role.CUSTOMER)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Кошелёк заказчика есть только у заказчиков, а у " + user.getUsername() + " роль "
                            + user.getRole().getDescription().toLowerCase());
        }
        return user;
    }

    private WalletDTO toDTO(Wallet wallet, User customer) {
        List<Campaign> campaigns = getterCampaign.getByCustomerId(customer.getId());
        long allocated = campaigns.stream()
                .mapToLong(campaign -> campaign.getBudgetKopecks() != null ? campaign.getBudgetKopecks() : 0L)
                .sum();
        long spent = campaigns.stream()
                .mapToLong(campaign -> campaign.getSpentKopecks() != null ? campaign.getSpentKopecks() : 0L)
                .sum();
        CustomerProfile profile = getterCustomerProfile.getByUserId(customer.getId()).orElse(null);
        return WalletDTO.from(wallet, customer, profile, allocated, spent, topUpTronAddress,
                commissionProperties.getPercent());
    }

    private String trimToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    private String requireTronOrNull(String address) {
        if (address != null && !Transfer.isTronAddress(address)) {
            throw new IllegalStateException("wallet.top-up-tron-address (TOP_UP_TRON_ADDRESS) должен быть адресом TRON: "
                    + "T и ещё 33 символа base58, сейчас «" + address + "»");
        }
        return address;
    }
}

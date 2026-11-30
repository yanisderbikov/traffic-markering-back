package ru.trafficmarkering.service.earnings.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.config.CommissionProperties;
import ru.trafficmarkering.dto.earnings.CreatorWalletDTO;
import ru.trafficmarkering.dto.earnings.PayoutCreateRequestDTO;
import ru.trafficmarkering.dto.wallet.AmountLimits;
import ru.trafficmarkering.dto.wallet.OperationDetailDTO;
import ru.trafficmarkering.dto.wallet.OperationRowDTO;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.fraud.TrustLevel;
import ru.trafficmarkering.model.wallet.Transfer;
import ru.trafficmarkering.model.wallet.Wallet;
import ru.trafficmarkering.model.wallet.WalletTransaction;
import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
import ru.trafficmarkering.repository.GetterApplication;
import ru.trafficmarkering.repository.GetterTransfer;
import ru.trafficmarkering.repository.GetterWalletTransaction;
import ru.trafficmarkering.repository.SaverTransfer;
import ru.trafficmarkering.service.auth.CurrentUserService;
import ru.trafficmarkering.service.earnings.EarningsService;
import ru.trafficmarkering.service.fraud.CreatorTrustService;
import ru.trafficmarkering.service.rate.UsdtRateService;
import ru.trafficmarkering.service.wallet.OperationReader;
import ru.trafficmarkering.service.wallet.WalletLedger;
import ru.trafficmarkering.util.MoneyUtil;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Log4j2
class EarningsServiceImpl implements EarningsService {

    private final WalletLedger ledger;
    private final OperationReader operationReader;
    private final GetterWalletTransaction getterWalletTransaction;
    private final GetterTransfer getterTransfer;
    private final SaverTransfer saverTransfer;
    private final GetterApplication getterApplication;
    private final CurrentUserService currentUserService;
    private final CreatorTrustService creatorTrustService;
    private final UsdtRateService usdtRateService;
    private final CommissionProperties commissionProperties;
    private final EarningsCreditor creditor;

    /**
     * Минимум одной заявки на вывод. Каждую заявку финансист переводит руками, а комиссия сети TRON за перевод
     * USDT — порядка доллара и больше: заявки на копейки и рубли только нагружают финансиста и сжигают комиссию.
     * Ниже {@link AmountLimits#MIN_KOPECKS} не опускается.
     */
    @Value("${earnings.min-payout-kopecks:50000}")
    private long minPayoutKopecks;

    @Override
    @Transactional
    public CreatorWalletDTO myWallet() {
        User creator = currentUserService.require(Role.CREATOR);
        Wallet wallet = ledger.walletOf(creator);
        long reserved = 0L;
        long paidOut = 0L;
        long earned = 0L;
        for (WalletTransaction transaction : getterWalletTransaction.getByWalletId(wallet.getId())) {
            if (transaction.getType() == WalletTransactionType.EARNING) {
                earned += transaction.amount();
            } else if (transaction.getType() == WalletTransactionType.PAYOUT) {
                if (transaction.getStatus().isOpen()) {
                    reserved += -transaction.amount();
                } else if (transaction.getStatus() == WalletTransactionStatus.CONFIRMED) {
                    paidOut += -transaction.amount();
                }
            }
        }
        TrustLevel trust = creatorTrustService.levelOf(creator.getId());
        long pending = trust.blocksCredit() ? 0L : getterApplication.getByCreatorId(creator.getId()).stream()
                .filter(application -> application.isAccruable() && !application.fraudStatus().blocksCredit())
                .mapToLong(Application::uncreditedKopecks)
                .filter(delta -> delta > 0)
                .sum();
        long minPayout = minPayout();
        return new CreatorWalletDTO(creator.getId(), wallet.balance(), reserved, paidOut, earned, pending,
                wallet.balance() >= minPayout && !trust.blocksCredit(),
                minPayout,
                commissionProperties.getPercent(),
                wallet.getUpdatedAt() != null ? wallet.getUpdatedAt().toString() : null);
    }

    @Override
    @Transactional
    public List<OperationRowDTO> myOperations() {
        User creator = currentUserService.require(Role.CREATOR);
        Wallet wallet = ledger.walletOf(creator);
        return operationReader.rows(getterWalletTransaction.getByWalletId(wallet.getId()));
    }

    @Override
    @Transactional(readOnly = true)
    public OperationDetailDTO myOperation(String publicId) {
        User creator = currentUserService.require(Role.CREATOR);
        WalletTransaction transaction = getterWalletTransaction.getByPublicIdWithDetails(publicId)
                .filter(found -> found.isVisibleTo(creator))
                .orElseThrow(() -> notFound(publicId));
        return detail(transaction);
    }

    @Override
    @Transactional
    public OperationDetailDTO requestPayout(PayoutCreateRequestDTO request) {
        User creator = currentUserService.require(Role.CREATOR);
        if (creatorTrustService.levelOf(creator.getId()).blocksCredit()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "Вывод недоступен: аккаунт заблокирован антифродом");
        }
        long amount = request.getAmountKopecks();
        long minPayout = minPayout();
        if (amount < minPayout) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Минимальная сумма вывода — " + MoneyUtil.formatRubles(minPayout)
                            + ": каждый перевод USDT финансист делает вручную, и сеть берёт за него комиссию");
        }
        String address = request.getTronAddress().trim();
        if (!Transfer.isTronAddress(address)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Адрес не похож на кошелёк TRON (TRC-20): он начинается с T и состоит из 34 символов");
        }
        BigDecimal usdtRate = usdtRateService.current().askPrice();
        Wallet wallet = ledger.lockWallet(creator);
        WalletTransaction transaction = ledger.post(wallet, WalletTransactionType.PAYOUT, -amount,
                WalletTransactionStatus.PENDING, null, creator, "USDT TRC-20 → " + address);
        Transfer transfer = saverTransfer.save(Transfer.builder()
                .transaction(transaction)
                .tronAddress(address)
                .usdtRate(usdtRate)
                .commissionKopecks(commissionProperties.commissionOf(amount))
                .build());
        return operationReader.detail(transaction, transfer);
    }

    @Override
    @Transactional
    public OperationDetailDTO confirmPayout(String publicId) {
        User creator = currentUserService.require(Role.CREATOR);
        WalletTransaction transaction = requireOwnPayout(publicId, creator);
        if (transaction.getStatus() != WalletTransactionStatus.SENT) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Подтвердить можно только выплату, которую финансист уже отправил");
        }
        Transfer transfer = requireTransfer(transaction);
        transfer.confirm();
        saverTransfer.save(transfer);
        transaction.setStatus(WalletTransactionStatus.CONFIRMED);
        return detail(transaction);
    }

    @Override
    @Transactional
    public OperationDetailDTO cancelPayout(String publicId) {
        User creator = currentUserService.require(Role.CREATOR);
        WalletTransaction transaction = requireOwnPayout(publicId, creator);
        if (transaction.getStatus() != WalletTransactionStatus.PENDING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Отменить можно только заявку, которую финансист ещё не отправил");
        }
        Transfer transfer = requireTransfer(transaction);
        // Финансист взял заявку и, возможно, уже переводит USDT: возврат суммы в баланс дал бы выплатить её дважды
        if (transfer.getProcessedBy() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Заявку уже взял в работу финансист, отменить её нельзя. "
                            + "Если что-то не так, напишите менеджеру финансов @getoffermanager");
        }
        ledger.restore(transaction, WalletTransactionStatus.CANCELLED);
        transfer.cancel();
        saverTransfer.save(transfer);
        return detail(transaction);
    }

    /**
     * Без общей транзакции: каждый креатор зачисляется в своей, и сбой одного не мешает остальным — они получают
     * деньги этой же ночью, а его отклики доедут при следующем прогоне. Если сбой был хоть у одного креатора,
     * прогон в конце бросает 500 со счётчиками: уже зачисленное остаётся, а ручной запуск
     * ({@code POST /api/tech/earnings/credit}) не отвечает «всё хорошо» на неудачную ночь. Повторный запуск
     * ничего не задваивает.
     */
    @Override
    public int creditAccrued() {
        Map<Long, List<UUID>> byCreator = getterApplication.getCreditable().stream()
                .collect(Collectors.groupingBy(application -> application.getCreator().getId(),
                        LinkedHashMap::new, Collectors.mapping(Application::getId, Collectors.toList())));
        Instant matureBefore = creditor.matureBefore(Instant.now());
        int credited = 0;
        int held = 0;
        int frozen = 0;
        int failed = 0;
        for (Map.Entry<Long, List<UUID>> applications : byCreator.entrySet()) {
            Long creatorId = applications.getKey();
            try {
                EarningsCreditor.Result result = creditor.creditCreator(creatorId, applications.getValue(), matureBefore);
                credited += result.credited();
                held += result.held();
                frozen += result.frozen();
            } catch (RuntimeException e) {
                failed++;
                log.error("Зачисление креатору {} не прошло, его отклики дождутся следующего прогона", creatorId, e);
            }
        }
        log.info("Начисления в кошельки креаторов: откликов {}, креаторов {}, ждут порога или окна {}, "
                + "заморожено антифродом {}, креаторов со сбоем {}", credited, byCreator.size(), held, frozen, failed);
        if (failed > 0) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,
                    "Зачисление прошло не у всех: зачислено откликов " + credited + ", сбой у " + failed
                            + " из " + byCreator.size() + " креаторов — подробности в логе. Их отклики доедут "
                            + "при следующем прогоне, повторный запуск ничего не задвоит");
        }
        return credited;
    }

    private long minPayout() {
        return Math.max(AmountLimits.MIN_KOPECKS, minPayoutKopecks);
    }

    private WalletTransaction requireOwnPayout(String publicId, User creator) {
        WalletTransaction transaction = getterWalletTransaction.getByPublicIdForUpdate(publicId)
                .filter(found -> found.belongsTo(creator))
                .orElseThrow(() -> notFound(publicId));
        if (transaction.getType() != WalletTransactionType.PAYOUT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Это не заявка на вывод");
        }
        return transaction;
    }

    private ResponseStatusException notFound(String publicId) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Операция не найдена: " + publicId);
    }

    private Transfer requireTransfer(WalletTransaction transaction) {
        return getterTransfer.getByTransactionId(transaction.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Перевод не найден для операции " + transaction.getPublicId()));
    }

    private OperationDetailDTO detail(WalletTransaction transaction) {
        return operationReader.detail(transaction);
    }
}

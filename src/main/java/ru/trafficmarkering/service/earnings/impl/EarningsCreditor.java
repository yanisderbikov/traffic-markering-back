package ru.trafficmarkering.service.earnings.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.trafficmarkering.config.FraudProperties;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.application.ApplicationViewSnapshot;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.campaign.ViewRegion;
import ru.trafficmarkering.model.fraud.FraudStatus;
import ru.trafficmarkering.model.fraud.TrustLevel;
import ru.trafficmarkering.model.wallet.Wallet;
import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
import ru.trafficmarkering.repository.GetterApplication;
import ru.trafficmarkering.repository.GetterViewSnapshot;
import ru.trafficmarkering.repository.SaverApplication;
import ru.trafficmarkering.service.fraud.CreatorTrustService;
import ru.trafficmarkering.service.wallet.WalletLedger;
import ru.trafficmarkering.util.PayoutCalculator;
import ru.trafficmarkering.util.SnapshotPayout;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Ночное зачисление одного креатора — в своей транзакции, чтобы дедлок, обрыв соединения или кривые данные
 * у одного креатора не откатывали зачисления остальным, а блокировки его откликов и кошелька не держались
 * до конца всего прогона. Повторный прогон ничего не задваивает: разница считается от credited_kopecks,
 * перечитанного под блокировкой отклика.
 */
@Component
@RequiredArgsConstructor
class EarningsCreditor {

    private final WalletLedger ledger;
    private final GetterApplication getterApplication;
    private final SaverApplication saverApplication;
    private final GetterViewSnapshot getterViewSnapshot;
    private final CreatorTrustService creatorTrustService;
    private final FraudProperties fraudProperties;

    /** Окно удержания в днях: в кошелёк уезжают только просмотры, снятые не позже чем N дней назад */
    @Value("${earnings.hold-days:7}")
    private int holdDays;

    record Result(int credited, int held, int frozen) {
    }

    /** Публичный: зовётся через прокси, а непубличный метод CGLIB-прокси может выполнить на себе без holdDays */
    public Instant matureBefore(Instant now) {
        return now.minus(Duration.ofDays(Math.max(0, holdDays)));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Result creditCreator(Long creatorId, List<UUID> applicationIds, Instant matureBefore) {
        TrustLevel trust = creatorTrustService.levelOf(creatorId);
        if (trust.blocksCredit()) {
            return new Result(0, 0, applicationIds.size());
        }
        Map<UUID, Long> accruedByCampaign = accruedByCampaign(creatorId);
        int credited = 0;
        int held = 0;
        int frozen = 0;
        Wallet wallet = null;
        for (UUID applicationId : applicationIds) {
            Application application = getterApplication.getByIdForUpdate(applicationId).orElse(null);
            long delta = application != null ? application.uncreditedKopecks() : 0L;
            if (delta <= 0) {
                continue;
            }
            // Антифрод: подозрительный ролик ждёт решения, ограниченный креатор — ручной проверки каждого
            if (application.fraudStatus().blocksCredit()
                    || (trust.requiresManualVerification() && application.fraudStatus() != FraudStatus.VERIFIED)) {
                frozen++;
                continue;
            }
            Campaign campaign = application.getCampaign();
            if (accruedByCampaign.getOrDefault(campaign.getId(), 0L) < campaign.minPayout()) {
                held++;
                continue;
            }
            long amount = Math.min(delta, maturedUncredited(application, campaign, trust, matureBefore));
            if (amount <= 0) {
                held++;
                continue;
            }
            if (wallet == null) {
                wallet = ledger.lockWallet(application.getCreator());
            }
            ledger.post(wallet, WalletTransactionType.EARNING, amount, WalletTransactionStatus.DONE,
                    campaign, null, campaign.getTitle());
            long already = application.getCreditedKopecks() != null ? application.getCreditedKopecks() : 0L;
            application.setCreditedKopecks(already + amount);
            saverApplication.save(application);
            credited++;
        }
        creatorTrustService.refresh(creatorId);
        return new Result(credited, held, frozen);
    }

    /**
     * Сколько из начисленного уже «созрело»: начисление пересчитывается от замера, снятого
     * не позже границы окна удержания, и режется текущим замером — если площадка с тех пор
     * списала просмотры, платим по меньшему. Без замера старше окна не созрело ничего.
     */
    private long maturedUncredited(Application application, Campaign campaign, TrustLevel trust, Instant matureBefore) {
        if (application.submittedBySnapshot()) {
            return maturedSnapshotUncredited(application, campaign, trust, matureBefore);
        }
        long credited = application.getCreditedKopecks() != null ? application.getCreditedKopecks() : 0L;
        if (holdDays <= 0) {
            return application.accrued() - credited;
        }
        List<ApplicationViewSnapshot> snapshots = getterViewSnapshot.getByApplicationId(application.getId());
        ApplicationViewSnapshot latest = snapshots.isEmpty() ? null : snapshots.get(0);
        ApplicationViewSnapshot matured = snapshots.stream()
                .filter(snapshot -> snapshot.getCapturedAt() != null && !snapshot.getCapturedAt().isAfter(matureBefore))
                .findFirst()
                .orElse(null);
        if (latest == null || matured == null) {
            return 0L;
        }
        ViewRegion region = campaign.viewRegion();
        long views = Math.min(matured.payableViews(region).views(), latest.payableViews(region).views());
        if (trust.capsPayableViews()) {
            views = Math.min(views, fraudProperties.getNewCreatorMaxPayableViews());
        }
        if (!campaign.paysViews(views)) {
            return 0L;
        }
        long maturedAccrual = Math.min(application.accrued(),
                PayoutCalculator.accrual(views, application.rateFor(campaign), Long.MAX_VALUE));
        return maturedAccrual - credited;
    }

    /**
     * Работа «ссылка и промокод»: в кошелёк уходит база и только засчитанные надбавки — условные ждут конца
     * срока размещения. Снимок при подаче созревает за то же окно удержания, что и обычные замеры, а если
     * площадка с тех пор списала просмотры, платим по меньшему — как у обычных откликов.
     */
    private long maturedSnapshotUncredited(Application application, Campaign campaign, TrustLevel trust,
                                           Instant matureBefore) {
        long credited = application.getCreditedKopecks() != null ? application.getCreditedKopecks() : 0L;
        long views = application.billingViewsValue();
        if (holdDays > 0) {
            ApplicationViewSnapshot billing = application.getBillingSnapshot();
            if (billing == null || billing.getCapturedAt() == null || billing.getCapturedAt().isAfter(matureBefore)) {
                return 0L;
            }
            List<ApplicationViewSnapshot> snapshots = getterViewSnapshot.getByApplicationId(application.getId());
            if (!snapshots.isEmpty()) {
                Long cap = trust.capsPayableViews() ? fraudProperties.getNewCreatorMaxPayableViews() : null;
                long latest = SnapshotPayout.billableViews(snapshots.get(0).payableViews(campaign.viewRegion()).views(), cap);
                views = Math.min(views, latest);
            }
        }
        if (!campaign.paysViews(views)) {
            return 0L;
        }
        long matured = Math.min(application.accrued(),
                SnapshotPayout.reward(views, application.creditableRate(), campaign.getMaxRewardPerVideoKopecks()));
        return matured - credited;
    }

    private Map<UUID, Long> accruedByCampaign(Long creatorId) {
        return getterApplication.getByCreatorId(creatorId).stream()
                .collect(Collectors.groupingBy(application -> application.getCampaign().getId(),
                        Collectors.summingLong(Application::accrued)));
    }
}

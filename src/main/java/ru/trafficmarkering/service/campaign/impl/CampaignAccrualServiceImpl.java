package ru.trafficmarkering.service.campaign.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ru.trafficmarkering.config.FraudProperties;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.fraud.TrustLevel;
import ru.trafficmarkering.repository.GetterApplication;
import ru.trafficmarkering.repository.GetterCampaign;
import ru.trafficmarkering.repository.SaverApplication;
import ru.trafficmarkering.repository.SaverCampaign;
import ru.trafficmarkering.service.campaign.CampaignAccrualService;
import ru.trafficmarkering.service.fraud.CreatorTrustService;
import ru.trafficmarkering.util.PayoutCalculator;
import ru.trafficmarkering.util.SnapshotPayout;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Отклики читаем через репозиторий, а не через ApplicationService: пересчёт зовётся
 * из самого сервиса откликов, и зависимость через сервис замкнулась бы в цикл.
 */
@Slf4j
@Service
@RequiredArgsConstructor
class CampaignAccrualServiceImpl implements CampaignAccrualService {

    private final GetterApplication getterApplication;
    private final SaverApplication saverApplication;
    private final SaverCampaign saverCampaign;
    private final CreatorTrustService creatorTrustService;
    private final FraudProperties fraudProperties;
    private final GetterCampaign getterCampaign;

    @Override
    @Transactional
    public void recalculate(Campaign campaign) {
        long budget = campaign.getBudgetKopecks() != null ? campaign.getBudgetKopecks() : 0L;

        List<Application> applications = getterApplication.getByCampaignIdOrderByCreatedAt(campaign.getId());
        Map<Long, TrustLevel> trust = creatorTrustService.levelsOf(
                applications.stream().map(application -> application.getCreator().getId()).distinct().toList());

        // Зачисленное уже в кошельках креаторов и обратно не списывается, поэтому занимает бюджет первым.
        // Иначе отказ, вердикт антифрода или ранний по очереди отклик «освобождают» выплаченное,
        // и его платят второй раз — другому креатору или возвратом заказчику
        long spent = applications.stream().mapToLong(CampaignAccrualServiceImpl::credited).sum();
        long free = Math.max(0L, budget - spent);

        // Остаток раздаём по порядку: бюджет достаётся тем, кто откликнулся раньше
        for (Application application : applications) {
            long credited = credited(application);
            long due = due(application, campaign, trust);
            long extra = Math.min(Math.max(0L, due - credited), free);
            free -= extra;
            spent += extra;
            // Неодобренным (PENDING, REJECTED) начисление опускаем до зачисленного, обычно до нуля: отклик мог быть
            // одобрен, а потом отклонён — незачисленная сумма не должна висеть на нём и в бюджете
            long accrued = credited + extra;
            if (!Objects.equals(application.getAccruedKopecks(), accrued)) {
                if (due < credited) {
                    log.warn("Отклику {} зачислено {} коп., а причитается {} коп.: разницу креатор уже получил, "
                            + "вернуть её можно только вручную", application.getId(), credited, due);
                }
                application.setAccruedKopecks(accrued);
                saverApplication.save(application);
            }
        }

        campaign.setSpentKopecks(spent);
        saverCampaign.save(campaign);
    }

    @Override
    @Transactional
    public void recalculate(UUID campaignId) {
        getterCampaign.getById(campaignId).ifPresent(this::recalculate);
    }

    /** Сколько отклик заработал без учёта остатка бюджета. */
    private long due(Application application, Campaign campaign, Map<Long, TrustLevel> trust) {
        // isAccruable учитывает и статус отклика, и вердикт антифрода: за накрутку не платим
        if (!application.isAccruable()) {
            return 0L;
        }
        if (application.submittedBySnapshot()) {
            // «Ссылка и промокод»: просмотры и ставки зафиксированы при подаче, надбавки без отказа занимают бюджет
            long views = application.billingViewsValue();
            return campaign.paysViews(views)
                    ? SnapshotPayout.reward(views, application.reservedRate(), campaign.getMaxRewardPerVideoKopecks())
                    : 0L;
        }
        long views = payableViews(application, campaign,
                trust.getOrDefault(application.getCreator().getId(), TrustLevel.NEW));
        return campaign.paysViews(views)
                ? PayoutCalculator.accrual(views, application.rateFor(campaign), Long.MAX_VALUE)
                : 0L;
    }

    private static long credited(Application application) {
        Long credited = application.getCreditedKopecks();
        return credited != null ? Math.max(0L, credited) : 0L;
    }

    /** Новичкам и ограниченным креаторам оплачиваемые просмотры одного ролика режутся потолком. */
    private long payableViews(Application application, Campaign campaign, TrustLevel level) {
        long views = application.payableViews(campaign.viewRegion()).views();
        if (level.capsPayableViews()) {
            return Math.min(views, fraudProperties.getNewCreatorMaxPayableViews());
        }
        return views;
    }
}

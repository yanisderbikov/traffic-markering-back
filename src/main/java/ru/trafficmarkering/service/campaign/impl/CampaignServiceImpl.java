package ru.trafficmarkering.service.campaign.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.config.CampaignProperties;
import ru.trafficmarkering.dto.application.ApplicationDTO;
import ru.trafficmarkering.dto.campaign.CampaignCreateUpdateRequestDTO;
import ru.trafficmarkering.dto.campaign.CampaignDTO;
import ru.trafficmarkering.dto.campaign.CampaignMaterialDTO;
import ru.trafficmarkering.dto.campaign.CampaignMaterialRequestDTO;
import ru.trafficmarkering.dto.campaign.CampaignStatusUpdateRequestDTO;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.application.ApplicationStatus;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.campaign.CampaignMaterial;
import ru.trafficmarkering.model.campaign.CampaignStatus;
import ru.trafficmarkering.model.campaign.CampaignTopic;
import ru.trafficmarkering.model.campaign.MaterialKind;
import ru.trafficmarkering.model.campaign.PaymentModel;
import ru.trafficmarkering.model.campaign.ViewRegion;
import ru.trafficmarkering.model.profile.CustomerProfile;
import ru.trafficmarkering.repository.CampaignDeleter;
import ru.trafficmarkering.repository.GetterApplication;
import ru.trafficmarkering.repository.GetterCampaign;
import ru.trafficmarkering.repository.GetterCampaignTopic;
import ru.trafficmarkering.repository.GetterCustomerProfile;
import ru.trafficmarkering.repository.SaverCampaign;
import ru.trafficmarkering.service.application.ApplicationService;
import ru.trafficmarkering.service.auth.CurrentUserService;
import ru.trafficmarkering.controller.FileController;
import ru.trafficmarkering.service.campaign.CampaignAccrualService;
import ru.trafficmarkering.service.campaign.CampaignService;
import ru.trafficmarkering.service.storage.FileStorage;
import ru.trafficmarkering.service.wallet.WalletService;
import ru.trafficmarkering.util.MoneyUtil;
import ru.trafficmarkering.util.PromoLinks;
import ru.trafficmarkering.util.PublicIdGenerator;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.HashSet;
import ru.trafficmarkering.model.campaign.CampaignContentRate;
import ru.trafficmarkering.dto.campaign.CampaignContentRateDTO;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
class CampaignServiceImpl implements CampaignService {

    /** Поданные и не отклонённые ролики: их оплата уже посчитана по текущим условиям объявления */
    private static final Set<ApplicationStatus> SUBMITTED =
            EnumSet.of(ApplicationStatus.PENDING, ApplicationStatus.APPROVED, ApplicationStatus.COMPLETED);

    private final GetterCampaign getterCampaign;
    private final GetterCampaignTopic getterCampaignTopic;
    private final SaverCampaign saverCampaign;
    private final CampaignDeleter campaignDeleter;
    private final GetterApplication getterApplication;
    private final GetterCustomerProfile getterCustomerProfile;
    private final CurrentUserService currentUserService;
    private final CampaignAccrualService campaignAccrualService;
    private final ApplicationService applicationService;
    private final FileStorage fileStorage;
    private final WalletService walletService;
    private final CampaignProperties campaignProperties;

    @Override
    @Transactional(readOnly = true)
    public List<CampaignDTO> getMyCampaigns() {
        User customer = currentUserService.require();
        // Все объявления списка принадлежат одному заказчику — профиль достаём один раз
        CustomerProfile profile = customerProfile(customer);
        return getterCampaign.getByCustomerId(customer.getId()).stream()
                .map(campaign -> toDTO(campaign, profile))
                .toList();
    }

    @Override
    @Transactional
    public CampaignDTO startDraft(boolean restart) {
        User customer = currentUserService.require();
        List<Campaign> drafts = unfinishedDrafts(customer);
        if (!restart && !drafts.isEmpty()) {
            return toDTO(drafts.get(0), customerProfile(customer));
        }
        drafts.forEach(this::deleteReleasingBudget);
        Campaign draft = saverCampaign.save(Campaign.builder()
                .publicId(PublicIdGenerator.generateUnique(getterCampaign::existsByPublicId))
                .customer(customer)
                .platforms(EnumSet.copyOf(Platform.acceptingVideos()))
                .viewRegion(ViewRegion.WORLD)
                .spentKopecks(0L)
                .status(CampaignStatus.DRAFT)
                .build());
        return toDTO(draft, customerProfile(customer));
    }

    @Override
    @Transactional
    public CampaignDTO create(CampaignCreateUpdateRequestDTO request) {
        User customer = currentUserService.require();
        Campaign campaign = Campaign.builder()
                .publicId(PublicIdGenerator.generateUnique(getterCampaign::existsByPublicId))
                .customer(customer)
                .spentKopecks(0L)
                .status(request.getStatus() != null ? request.getStatus() : CampaignStatus.DRAFT)
                .build();
        if (campaign.getStatus() == CampaignStatus.DRAFT && !unfinishedDrafts(customer).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "У вас уже есть незаконченный черновик — дозаполните его или начните заново");
        }
        apply(campaign, request);
        requireFilledOutsideDraft(campaign);
        Campaign saved = saverCampaign.save(campaign);
        walletService.reallocate(saved, 0L, budgetOf(saved));
        return toDTO(saved, customerProfile(customer));
    }

    @Override
    @Transactional(readOnly = true)
    public CampaignDTO getById(UUID id) {
        Campaign campaign = requireAccessible(id);
        return toDTO(campaign, customerProfile(campaign.getCustomer()));
    }

    @Override
    @Transactional
    public CampaignDTO update(UUID id, CampaignCreateUpdateRequestDTO request) {
        Campaign campaign = requireAccessible(id);
        long previousBudget = budgetOf(campaign);
        List<Application> applications = getterApplication.getByCampaignIdOrderByCreatedAt(campaign.getId());
        requireBudgetCoversSpent(campaign, applications, request.getBudgetKopecks());
        requirePromoTermsKept(campaign, request);
        Long minPaidViews = requirePayTermsNotTightened(campaign, applications, request);
        apply(campaign, request);
        campaign.setMinPaidViews(minPaidViews);
        if (request.getStatus() != null) {
            requireNotBackToDraft(campaign, request.getStatus());
            campaign.setStatus(request.getStatus());
        }
        requireFilledOutsideDraft(campaign);
        Campaign saved = saverCampaign.save(campaign);
        walletService.reallocate(saved, previousBudget, budgetOf(saved));
        campaignAccrualService.recalculate(saved);
        return toDTO(saved, customerProfile(saved.getCustomer()));
    }

    @Override
    @Transactional
    public CampaignDTO updateStatus(UUID id, CampaignStatusUpdateRequestDTO request) {
        Campaign campaign = requireAccessible(id);
        requireNotBackToDraft(campaign, request.getStatus());
        boolean leavesDraft = campaign.getStatus() == CampaignStatus.DRAFT
                && request.getStatus() != CampaignStatus.DRAFT;
        // Снятие с паузы проверяем как запуск: на паузе бюджет могли опустить ниже минимального
        boolean launches = request.getStatus() == CampaignStatus.ACTIVE
                && campaign.getStatus() != CampaignStatus.ACTIVE;
        campaign.setStatus(request.getStatus());
        if (leavesDraft || launches) {
            requireFilledOutsideDraft(campaign);
        }
        Campaign saved = saverCampaign.save(campaign);
        return toDTO(saved, customerProfile(saved.getCustomer()));
    }

    @Override
    @Transactional
    public void delete(UUID id) {
        Campaign campaign = requireAccessible(id);
        if (getterApplication.countByCampaignId(campaign.getId()) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "По объявлению уже есть отклики — его нельзя удалить. Переведите его в статус «завершено».");
        }
        deleteReleasingBudget(campaign);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ApplicationDTO> getApplications(UUID campaignId) {
        User user = currentUserService.require();
        // Сборку DTO отклика не дублируем: она живёт в сервисе откликов.
        // Админу владельца не проверяем — ему открыты чужие объявления
        Long ownerId = user.getRole().isAdmin() ? null : user.getId();
        return applicationService.getByCampaignId(campaignId, ownerId);
    }

    @Override
    @Transactional(readOnly = true)
    public Campaign requireOwned(UUID campaignId, Long customerId) {
        Campaign campaign = getterCampaign.getById(campaignId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Объявление не найдено: " + campaignId));
        User owner = campaign.getCustomer();
        if (owner == null || !owner.getId().equals(customerId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Это чужое объявление");
        }
        return campaign;
    }

    /** Админ ходит по чужим объявлениям как по своим — остальным нужно быть владельцем. */
    private Campaign requireAccessible(UUID campaignId) {
        User user = currentUserService.require();
        if (user.getRole().isAdmin()) {
            return getterCampaign.getById(campaignId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                            "Объявление не найдено: " + campaignId));
        }
        return requireOwned(campaignId, user.getId());
    }

    /**
     * Счётчик откликов и просмотры берём из одного списка: сумму просмотров
     * по одобренным откликам всё равно негде взять, кроме как из самих откликов.
     */
    private CampaignDTO toDTO(Campaign campaign, CustomerProfile customerProfile) {
        List<Application> applications = getterApplication.getByCampaignIdOrderByCreatedAt(campaign.getId());
        long totalViews = applications.stream()
                .filter(Application::isAccruable)
                .mapToLong(application -> application.getViews() != null ? application.getViews() : 0L)
                .sum();
        return CampaignDTO.from(campaign, campaign.getCustomer(), customerProfile,
                fileStorage.presignedUrl(campaign.getPhotoKey()),
                CampaignMaterials.toDTO(campaign, fileStorage), applications.size(), totalViews);
    }

    private void apply(Campaign campaign, CampaignCreateUpdateRequestDTO request) {
        campaign.setTitle(trimToNull(request.getTitle()));
        campaign.setDescription(trimToNull(request.getDescription()));
        campaign.setPhotoKey(validPhotoKey(request.getPhotoKey()));
        campaign.setTopic(topicOrNull(request.getTopic()));
        campaign.setRatePerThousandKopecks(request.getRatePerThousandKopecks());
        applyContentRates(campaign, request.getContentRates());
        campaign.setBudgetKopecks(request.getBudgetKopecks());
        campaign.setMinPayoutKopecks(request.getMinPayoutKopecks());
        campaign.getPlatforms().clear();
        campaign.getPlatforms().addAll(requireAcceptingVideos(request.getPlatforms()));
        campaign.setViewRegion(request.getViewRegion() != null ? request.getViewRegion() : ViewRegion.WORLD);
        campaign.setMinVideoSeconds(request.getMinVideoSeconds());
        campaign.setMinPaidViews(request.getMinPaidViews());
        campaign.setMaxVideosPerCreator(request.getMaxVideosPerCreator());
        campaign.setStartsAt(request.getStartsAt());
        campaign.setEndsAt(requireEndAfterStart(request.getStartsAt(), request.getEndsAt()));
        campaign.getMaterials().clear();
        campaign.getMaterials().addAll(toMaterials(request.getMaterials()));
        applyPromoTerms(campaign, request);
    }

    /**
     * Ставки по тематикам роликов. У поданных роликов ставка зафиксирована при подаче, поэтому тематики можно
     * править и у работающего объявления. Общая ставка становится наибольшей — её видно на доске как «до».
     */
    private void applyContentRates(Campaign campaign, List<CampaignContentRateDTO> requested) {
        campaign.getContentRates().clear();
        if (requested == null || requested.isEmpty()) {
            return;
        }
        Set<String> seen = new HashSet<>();
        for (CampaignContentRateDTO rate : requested) {
            // Тематика из справочника называется так, как в справочнике; основная тематика объявления — первая из них
            CampaignTopic topic = topicOrNull(rate.topicCode());
            String name = topic != null ? topic.getName() : rate.name().strip().replaceAll("\\s+", " ");
            if (!seen.add(CampaignTopic.normalize(name))) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Тематика указана дважды: " + name);
            }
            if (topic != null && campaign.getTopic() == null) {
                campaign.setTopic(topic);
            }
            campaign.getContentRates().add(new CampaignContentRate(name, rate.ratePerThousandKopecks(),
                    topic != null ? topic.getCode() : null));
        }
        campaign.setRatePerThousandKopecks(campaign.getContentRates().stream()
                .mapToLong(CampaignContentRate::getRatePerThousandKopecks)
                .max()
                .orElseThrow());
    }

    /**
     * «Ссылка и промокод». Ссылку и код проверяем сразу при сохранении — даже в черновике, чтобы заказчик
     * узнал об опечатке до запуска; обязательность по надбавкам проверяет missingForLaunch.
     */
    private void applyPromoTerms(Campaign campaign, CampaignCreateUpdateRequestDTO request) {
        // null — не менять: у нового объявления это CONTINUOUS
        PaymentModel model = request.getPaymentModel() != null ? request.getPaymentModel() : campaign.paymentModel();
        campaign.setPaymentModel(model);
        if (model != PaymentModel.SNAPSHOT) {
            campaign.setPromoUrl(null);
            campaign.setPromoCode(null);
            campaign.setPromoBenefit(null);
            campaign.setLinkBonusPerThousandKopecks(null);
            campaign.setPromoBonusPerThousandKopecks(null);
            campaign.setPlacementRetentionDays(null);
            campaign.setMaxRewardPerVideoKopecks(null);
            return;
        }
        String url = trimToNull(request.getPromoUrl());
        if (url != null) {
            PromoLinks.validateCampaignUrl(url).ifPresent(error -> {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, error);
            });
        }
        String code = trimToNull(request.getPromoCode());
        if (code != null) {
            PromoLinks.validatePromoCode(code).ifPresent(error -> {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, error);
            });
        }
        campaign.setPromoUrl(url);
        campaign.setPromoCode(code);
        campaign.setPromoBenefit(trimToNull(request.getPromoBenefit()));
        campaign.setLinkBonusPerThousandKopecks(request.getLinkBonusPerThousandKopecks());
        campaign.setPromoBonusPerThousandKopecks(request.getPromoBonusPerThousandKopecks());
        campaign.setPlacementRetentionDays(request.getPlacementRetentionDays());
        campaign.setMaxRewardPerVideoKopecks(request.getMaxRewardPerVideoKopecks());
    }

    /**
     * Ссылку, промокод и способ оплаты нельзя молча поменять тем, кто уже взял оффер: они разместили
     * прежние, а работы посчитаны по прежним правилам. Ставки менять можно — у поданных роликов они зафиксированы.
     */
    private void requirePromoTermsKept(Campaign campaign, CampaignCreateUpdateRequestDTO request) {
        if (getterApplication.countByCampaignId(campaign.getId()) == 0) {
            return;
        }
        PaymentModel next = request.getPaymentModel() != null ? request.getPaymentModel() : campaign.paymentModel();
        if (next != campaign.paymentModel()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "По объявлению уже есть отклики — способ оплаты не поменять. Запустите новое объявление");
        }
        if (!campaign.paysBySnapshot()) {
            return;
        }
        if (!Objects.equals(campaign.getPromoUrl(), trimToNull(request.getPromoUrl()))
                || !Objects.equals(campaign.getPromoCode(), trimToNull(request.getPromoCode()))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Оффер уже взяли креаторы и разместили прежние ссылку и промокод — их не поменять. "
                            + "Если они перестали работать, поставьте объявление на паузу и запустите новое");
        }
    }

    /**
     * Порог просмотров, потолок за ролик, регион и порог вывода не зафиксированы в отклике — пересчёт и зачисление
     * читают их из объявления. Ужесточи их заказчик у поданных роликов, он задним числом срезал бы оплату уже
     * опубликованной рекламы или придержал бы её в объявлении: пока ничего не зачислено, одобренный ролик ещё можно
     * отклонить. Смягчать можно: креаторы от этого только выигрывают.
     *
     * @return порог оплачиваемых просмотров, который остаётся у объявления
     */
    private Long requirePayTermsNotTightened(Campaign campaign, List<Application> applications,
                                             CampaignCreateUpdateRequestDTO request) {
        boolean submitted = applications.stream().anyMatch(application -> SUBMITTED.contains(application.getStatus()));
        if (!submitted) {
            return request.getMinPaidViews();
        }
        List<String> tightened = new ArrayList<>();
        Long minPaidViews = request.getMinPaidViews();
        if (orZero(minPaidViews) > orZero(campaign.getMinPaidViews())) {
            if (minPaidKeptInRubles(campaign, request)) {
                // Порог не трогали — его «сдвинул» пересчёт рублей в просмотры: оставляем прежний
                minPaidViews = campaign.getMinPaidViews();
            } else {
                tightened.add("порог оплачиваемых просмотров");
            }
        }
        if (orZero(request.getMinPayoutKopecks()) > campaign.minPayout()) {
            tightened.add("порог вывода");
        }
        if (campaign.paysBySnapshot()
                && lowersCap(campaign.getMaxRewardPerVideoKopecks(), request.getMaxRewardPerVideoKopecks())) {
            tightened.add("потолок вознаграждения за ролик");
        }
        ViewRegion region = request.getViewRegion() != null ? request.getViewRegion() : ViewRegion.WORLD;
        if (region != campaign.viewRegion() && !region.isWorld()) {
            tightened.add("регион просмотров");
        }
        if (!tightened.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "По объявлению уже поданы ролики — условия оплаты не ужесточить задним числом: "
                            + String.join(", ", tightened) + ". Смягчить их можно, а для новых условий "
                            + "запустите новое объявление");
        }
        return minPaidViews;
    }

    /**
     * Фронт показывает порог в рублях — просмотры × общая ставка, округлённые до рубля, — а шлёт обратно просмотры,
     * пересчитанные по ставке из формы. Порог, которого заказчик не трогал, от этого растёт: на округлении
     * (715 просмотров по 700 ₽ → 501 ₽ → 716) и при смене ставки (500 ₽ по 350 ₽ — 1429, по 300 ₽ — 1667).
     * Рост в пределах рубля от прежнего порога в деньгах — не правка порога. Сохранить его при этом нельзя:
     * у поданных роликов ставка прежняя, и для них это был бы настоящий рост порога.
     */
    private static boolean minPaidKeptInRubles(Campaign campaign, CampaignCreateUpdateRequestDTO request) {
        long views = orZero(campaign.getMinPaidViews());
        long previousRate = orZero(campaign.getRatePerThousandKopecks());
        long nextRate = requestedRate(request);
        if (views <= 0 || previousRate <= 0 || nextRate <= 0) {
            return false;
        }
        try {
            // Прежний порог в деньгах округляем вверх до рубля: так всё равно, как именно округлил фронт
            long thresholdKopecks = Math.multiplyExact(
                    Math.ceilDiv(Math.multiplyExact(views, previousRate), 1000L * 100L), 100L);
            long sameThresholdViews = Math.ceilDiv(Math.multiplyExact(thresholdKopecks, 1000L), nextRate);
            return orZero(request.getMinPaidViews()) <= sameThresholdViews;
        } catch (ArithmeticException overflow) {
            // Таких порогов и ставок не бывает: сравниваем просмотры как есть
            return false;
        }
    }

    /** Общая ставка, которую получит объявление: при тематиках — наибольшая из них, как в applyContentRates. */
    private static long requestedRate(CampaignCreateUpdateRequestDTO request) {
        List<CampaignContentRateDTO> rates = request.getContentRates();
        if (rates == null || rates.isEmpty()) {
            return orZero(request.getRatePerThousandKopecks());
        }
        return rates.stream()
                .map(CampaignContentRateDTO::ratePerThousandKopecks)
                .filter(Objects::nonNull)
                .mapToLong(Long::longValue)
                .max()
                .orElse(0L);
    }

    private static long orZero(Long value) {
        return value != null ? value : 0L;
    }

    /** null — без потолка, поэтому появление потолка — тоже ужесточение. */
    private static boolean lowersCap(Long previous, Long next) {
        return next != null && (previous == null || next < previous);
    }

    private CampaignTopic topicOrNull(String code) {
        String trimmed = trimToNull(code);
        if (trimmed == null) {
            return null;
        }
        return getterCampaignTopic.getByCode(trimmed)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Тематика не найдена: " + trimmed));
    }

    private List<Campaign> unfinishedDrafts(User customer) {
        return getterCampaign.getByCustomerId(customer.getId()).stream()
                .filter(campaign -> campaign.getStatus() == CampaignStatus.DRAFT)
                .filter(campaign -> getterApplication.countByCampaignId(campaign.getId()) == 0)
                .sorted(Comparator.comparing(Campaign::getUpdatedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    private void deleteReleasingBudget(Campaign campaign) {
        walletService.releaseBeforeDelete(campaign);
        campaignDeleter.deleteById(campaign.getId());
    }

    private void requireNotBackToDraft(Campaign campaign, CampaignStatus next) {
        if (next == CampaignStatus.DRAFT && campaign.getStatus() != CampaignStatus.DRAFT) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Запущенное объявление нельзя вернуть в черновик — поставьте его на паузу");
        }
    }

    private void requireFilledOutsideDraft(Campaign campaign) {
        if (campaign.getStatus() == CampaignStatus.DRAFT) {
            return;
        }
        List<String> missing = campaign.missingForLaunch();
        if (!missing.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Не заполнено: " + String.join(", ", missing)
                            + ". Без этого объявление можно сохранить только черновиком");
        }
        // Минимум бюджета и доля порога — условия работы объявления. На паузе и после завершения заказчик
        // забирает неизрасходованный остаток вплоть до начисленного, иначе он застревал бы в объявлении навсегда.
        // Поднять порог вывода поданным роликам не даёт requirePayTermsNotTightened, а снятие с паузы снова
        // проверяет и минимум, и долю порога
        if (campaign.getStatus() != CampaignStatus.ACTIVE) {
            return;
        }
        long minBudgetKopecks = campaignProperties.minBudgetKopecks();
        if (budgetOf(campaign) < minBudgetKopecks) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Минимальный бюджет объявления — " + MoneyUtil.formatRubles(minBudgetKopecks));
        }
        long maxMinPayoutKopecks = campaignProperties.maxMinPayoutKopecks(budgetOf(campaign));
        if (campaign.minPayout() > maxMinPayoutKopecks) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Порог вывода — не больше " + campaignProperties.getMaxPayoutBudgetPercent()
                            + "% бюджета: до " + MoneyUtil.formatRubles(maxMinPayoutKopecks));
        }
    }

    private long budgetOf(Campaign campaign) {
        return campaign.getBudgetKopecks() != null ? campaign.getBudgetKopecks() : 0L;
    }

    private Instant requireEndAfterStart(Instant startsAt, Instant endsAt) {
        if (startsAt != null && endsAt != null && endsAt.isBefore(startsAt)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Окончание действия объявления раньше его начала");
        }
        return endsAt;
    }

    private List<CampaignMaterial> toMaterials(List<CampaignMaterialRequestDTO> materials) {
        List<CampaignMaterial> result = new ArrayList<>();
        if (materials == null) {
            return result;
        }
        for (CampaignMaterialRequestDTO material : materials) {
            result.add(material.getKind() == MaterialKind.FILE ? fileMaterial(material) : linkMaterial(material));
        }
        return result;
    }

    private CampaignMaterial fileMaterial(CampaignMaterialRequestDTO material) {
        String key = material.getFileKey() == null ? "" : material.getFileKey().trim();
        if (!key.startsWith(FileController.CAMPAIGN_MATERIAL_PREFIX + "/") || key.contains("..")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Ключ файла не из загрузки материалов: " + key);
        }
        String title = trimToNull(material.getTitle());
        return CampaignMaterial.builder()
                .kind(MaterialKind.FILE)
                .title(title != null ? title : key.substring(key.lastIndexOf('/') + 1))
                .fileKey(key)
                .contentType(trimToNull(material.getContentType()))
                .sizeBytes(material.getSizeBytes())
                .build();
    }

    private CampaignMaterial linkMaterial(CampaignMaterialRequestDTO material) {
        String url = trimToNull(material.getUrl());
        if (url == null || !(url.startsWith("https://") || url.startsWith("http://"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Ссылка на материал должна начинаться с http:// или https://");
        }
        String title = trimToNull(material.getTitle());
        return CampaignMaterial.builder()
                .kind(MaterialKind.LINK)
                .title(title != null ? title : url)
                .url(url)
                .build();
    }

    private String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private Set<Platform> requireAcceptingVideos(Set<Platform> platforms) {
        if (platforms == null || platforms.isEmpty()) {
            return EnumSet.noneOf(Platform.class);
        }
        Set<Platform> accepting = Platform.acceptingVideos();
        String unsupported = platforms.stream()
                .filter(platform -> !accepting.contains(platform))
                .map(Platform::getDescription)
                .collect(Collectors.joining(", "));
        if (!unsupported.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Площадка не принимает ролики: " + unsupported);
        }
        return EnumSet.copyOf(platforms);
    }

    /**
     * Зачисленное креаторам сверяем и напрямую: у объявлений, где оно разошлось со spent до того, как пересчёт
     * стал его учитывать, spent станет верным только после пересчёта, а он идёт уже после возврата остатка.
     */
    private void requireBudgetCoversSpent(Campaign campaign, List<Application> applications, Long budgetKopecks) {
        long credited = applications.stream()
                .map(Application::getCreditedKopecks)
                .filter(Objects::nonNull)
                .mapToLong(Long::longValue)
                .sum();
        long spent = Math.max(campaign.getSpentKopecks() != null ? campaign.getSpentKopecks() : 0L, credited);
        long budget = budgetKopecks != null ? budgetKopecks : 0L;
        if (budget < spent) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Бюджет нельзя опустить ниже уже начисленного креаторам: " + MoneyUtil.formatRubles(spent));
        }
    }

    private String validPhotoKey(String photoKey) {
        String key = trimToNull(photoKey);
        if (key == null) {
            return null;
        }
        if (!key.startsWith(FileController.CAMPAIGN_PHOTO_PREFIX + "/") || key.contains("..")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Ключ фотографии не из загрузки объявлений: " + key);
        }
        return key;
    }

    /** Профиль может быть не заполнен — в DTO тогда просто не будет компании. */
    private CustomerProfile customerProfile(User customer) {
        return customer != null
                ? getterCustomerProfile.getByUserId(customer.getId()).orElse(null)
                : null;
    }
}

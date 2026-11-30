package ru.trafficmarkering.service.campaign.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.config.CampaignProperties;
import ru.trafficmarkering.dto.campaign.CampaignCreateUpdateRequestDTO;
import ru.trafficmarkering.dto.campaign.CampaignContentRateDTO;
import ru.trafficmarkering.dto.campaign.CampaignDTO;
import ru.trafficmarkering.dto.campaign.CampaignStatusUpdateRequestDTO;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.application.ApplicationStatus;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.campaign.CampaignStatus;
import ru.trafficmarkering.model.campaign.CampaignTopic;
import ru.trafficmarkering.model.campaign.PaymentModel;
import ru.trafficmarkering.model.campaign.ViewRegion;
import ru.trafficmarkering.repository.CampaignDeleter;
import ru.trafficmarkering.repository.GetterApplication;
import ru.trafficmarkering.repository.GetterCampaign;
import ru.trafficmarkering.repository.GetterCampaignTopic;
import ru.trafficmarkering.repository.GetterCustomerProfile;
import ru.trafficmarkering.repository.SaverCampaign;
import ru.trafficmarkering.service.application.ApplicationService;
import ru.trafficmarkering.service.auth.CurrentUserService;
import ru.trafficmarkering.service.campaign.CampaignAccrualService;
import ru.trafficmarkering.service.storage.FileStorage;
import ru.trafficmarkering.service.wallet.WalletService;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CampaignServiceImplTest {

    private final GetterCampaign getterCampaign = mock(GetterCampaign.class);
    private final GetterCampaignTopic getterCampaignTopic = mock(GetterCampaignTopic.class);
    private final SaverCampaign saverCampaign = mock(SaverCampaign.class);
    private final CampaignDeleter campaignDeleter = mock(CampaignDeleter.class);
    private final GetterApplication getterApplication = mock(GetterApplication.class);
    private final GetterCustomerProfile getterCustomerProfile = mock(GetterCustomerProfile.class);
    private final CurrentUserService currentUserService = mock(CurrentUserService.class);
    private final CampaignAccrualService campaignAccrualService = mock(CampaignAccrualService.class);
    private final ApplicationService applicationService = mock(ApplicationService.class);
    private final FileStorage fileStorage = mock(FileStorage.class);
    private final WalletService walletService = mock(WalletService.class);
    private final CampaignProperties campaignProperties = new CampaignProperties();

    private final CampaignServiceImpl service = new CampaignServiceImpl(
            getterCampaign, getterCampaignTopic, saverCampaign, campaignDeleter, getterApplication,
            getterCustomerProfile, currentUserService, campaignAccrualService, applicationService, fileStorage, walletService,
            campaignProperties);

    private final User customer = User.builder().id(1L).username("brand@traffic.ru").name("Бренд").role(Role.CUSTOMER).build();

    @BeforeEach
    void setUp() {
        when(currentUserService.require()).thenReturn(customer);
        when(getterCustomerProfile.getByUserId(1L)).thenReturn(Optional.empty());
        when(saverCampaign.save(any(Campaign.class))).thenAnswer(inv -> {
            Campaign campaign = inv.getArgument(0);
            if (campaign.getId() == null) {
                campaign.setId(UUID.randomUUID());
            }
            return campaign;
        });
    }

    private Campaign campaign(CampaignStatus status, String title, Instant updatedAt) {
        Campaign campaign = Campaign.builder()
                .id(UUID.randomUUID())
                .customer(customer)
                .title(title)
                .status(status)
                .budgetKopecks(10_000_00L)
                .spentKopecks(0L)
                .build();
        campaign.setUpdatedAt(updatedAt);
        when(getterCampaign.getById(campaign.getId())).thenReturn(Optional.of(campaign));
        return campaign;
    }

    private void customerHas(Campaign... campaigns) {
        when(getterCampaign.getByCustomerId(1L)).thenReturn(List.of(campaigns));
    }

    @Test
    void startDraftOffersLatestUnfinishedDraftInsteadOfCreatingAnother() {
        Campaign older = campaign(CampaignStatus.DRAFT, "Старый", Instant.parse("2026-09-20T10:00:00Z"));
        Campaign latest = campaign(CampaignStatus.DRAFT, "Свежий", Instant.parse("2026-09-24T10:00:00Z"));
        customerHas(older, latest);

        CampaignDTO draft = service.startDraft(false);

        assertThat(draft.id()).isEqualTo(latest.getId());
        verify(saverCampaign, never()).save(any());
        verify(campaignDeleter, never()).deleteById(any());
    }

    @Test
    void startDraftCreatesBlankDraftWhenNoneIsUnfinished() {
        Campaign active = campaign(CampaignStatus.ACTIVE, "Идёт", Instant.now());
        Campaign draftWithApplications = campaign(CampaignStatus.DRAFT, "С откликами", Instant.now());
        when(getterApplication.countByCampaignId(draftWithApplications.getId())).thenReturn(2L);
        customerHas(active, draftWithApplications);

        CampaignDTO draft = service.startDraft(false);

        ArgumentCaptor<Campaign> saved = ArgumentCaptor.forClass(Campaign.class);
        verify(saverCampaign).save(saved.capture());
        assertThat(saved.getValue().getStatus()).isEqualTo(CampaignStatus.DRAFT);
        assertThat(saved.getValue().getTitle()).isNull();
        assertThat(saved.getValue().getPlatforms()).isNotEmpty();
        assertThat(draft.id()).isEqualTo(saved.getValue().getId());
        verify(campaignDeleter, never()).deleteById(any());
    }

    @Test
    void restartDeletesUnfinishedDraftsWithTheirBudgetAndCreatesBlankOne() {
        Campaign first = campaign(CampaignStatus.DRAFT, "Первый", Instant.parse("2026-09-20T10:00:00Z"));
        Campaign second = campaign(CampaignStatus.DRAFT, null, Instant.parse("2026-09-21T10:00:00Z"));
        Campaign active = campaign(CampaignStatus.ACTIVE, "Идёт", Instant.now());
        customerHas(first, second, active);

        CampaignDTO draft = service.startDraft(true);

        verify(walletService).releaseBeforeDelete(first);
        verify(walletService).releaseBeforeDelete(second);
        verify(campaignDeleter).deleteById(first.getId());
        verify(campaignDeleter).deleteById(second.getId());
        verify(campaignDeleter, never()).deleteById(active.getId());
        assertThat(draft.id()).isNotIn(first.getId(), second.getId(), active.getId());
        assertThat(draft.title()).isNull();
    }

    @Test
    void createRefusesSecondUnfinishedDraft() {
        customerHas(campaign(CampaignStatus.DRAFT, "Уже есть", Instant.now()));

        assertThatThrownBy(() -> service.create(CampaignCreateUpdateRequestDTO.builder().title("Ещё один").build()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
        verify(saverCampaign, never()).save(any());
    }

    @Test
    void launchedCampaignCannotGoBackToDraft() {
        Campaign active = campaign(CampaignStatus.ACTIVE, "Идёт", Instant.now());

        assertThatThrownBy(() -> service.updateStatus(active.getId(),
                CampaignStatusUpdateRequestDTO.builder().status(CampaignStatus.DRAFT).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThat(active.getStatus()).isEqualTo(CampaignStatus.ACTIVE);
        verify(saverCampaign, never()).save(any());
    }

    @Test
    void draftCannotLaunchUntilFilled() {
        Campaign draft = campaign(CampaignStatus.DRAFT, "Только название", Instant.now());

        assertThatThrownBy(() -> service.updateStatus(draft.getId(),
                CampaignStatusUpdateRequestDTO.builder().status(CampaignStatus.ACTIVE).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).contains("описание", "обложка", "ставка");
                });
        verify(saverCampaign, never()).save(any());
    }

    private Campaign filledDraft(long budgetKopecks) {
        return filledDraft(budgetKopecks, 1_000_00L);
    }

    private Campaign filledDraft(long budgetKopecks, long minPayoutKopecks) {
        Campaign draft = campaign(CampaignStatus.DRAFT, "Обзор приложения", Instant.now());
        draft.setDescription("Снять короткий ролик");
        draft.setPhotoKey("campaign-photos/cover.png");
        draft.setTopic(CampaignTopic.builder().code("TECH").name("Технологии и гаджеты").build());
        draft.setPlatforms(EnumSet.of(Platform.TIKTOK));
        draft.setRatePerThousandKopecks(350_00L);
        draft.setMinPayoutKopecks(minPayoutKopecks);
        draft.setBudgetKopecks(budgetKopecks);
        return draft;
    }

    @Test
    void launchRefusesBudgetBelowConfiguredMinimum() {
        campaignProperties.setMinBudgetRub(20_000);
        Campaign draft = filledDraft(19_999_00L);

        assertThatThrownBy(() -> service.updateStatus(draft.getId(),
                CampaignStatusUpdateRequestDTO.builder().status(CampaignStatus.ACTIVE).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).isEqualTo("Минимальный бюджет объявления — 20\u00A0000\u00A0₽");
                });
        verify(saverCampaign, never()).save(any());
    }

    @Test
    void launchAcceptsBudgetEqualToConfiguredMinimum() {
        campaignProperties.setMinBudgetRub(20_000);
        Campaign draft = filledDraft(20_000_00L);

        CampaignDTO launched = service.updateStatus(draft.getId(),
                CampaignStatusUpdateRequestDTO.builder().status(CampaignStatus.ACTIVE).build());

        assertThat(launched.status()).isEqualTo("ACTIVE");
    }

    @Test
    void launchRefusesPayoutThresholdAboveBudgetShare() {
        Campaign draft = filledDraft(20_000_00L, 2_000_01L);

        assertThatThrownBy(() -> service.updateStatus(draft.getId(),
                CampaignStatusUpdateRequestDTO.builder().status(CampaignStatus.ACTIVE).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).isEqualTo("Порог вывода — не больше 10% бюджета: до 2\u00A0000\u00A0₽");
                });
        verify(saverCampaign, never()).save(any());
    }

    @Test
    void launchAcceptsPayoutThresholdEqualToBudgetShare() {
        Campaign draft = filledDraft(20_000_00L, 2_000_00L);

        CampaignDTO launched = service.updateStatus(draft.getId(),
                CampaignStatusUpdateRequestDTO.builder().status(CampaignStatus.ACTIVE).build());

        assertThat(launched.status()).isEqualTo("ACTIVE");
    }

    @Test
    void launchedCampaignCannotShrinkBudgetBelowPayoutThresholdShare() {
        Campaign active = filledDraft(20_000_00L, 2_000_00L);
        active.setStatus(CampaignStatus.ACTIVE);
        when(getterCampaignTopic.getByCode("TECH")).thenReturn(Optional.of(active.getTopic()));

        assertThatThrownBy(() -> service.update(active.getId(), CampaignCreateUpdateRequestDTO.builder()
                .title(active.getTitle())
                .description(active.getDescription())
                .photoKey(active.getPhotoKey())
                .topic("TECH")
                .platforms(EnumSet.of(Platform.TIKTOK))
                .ratePerThousandKopecks(active.getRatePerThousandKopecks())
                .budgetKopecks(15_000_00L)
                .minPayoutKopecks(2_000_00L)
                .build()))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).isEqualTo("Порог вывода — не больше 10% бюджета: до 1\u00A0500\u00A0₽");
                });
        verify(saverCampaign, never()).save(any());
    }

    @Test
    void updateStoresTopicFoundByCode() {
        Campaign draft = campaign(CampaignStatus.DRAFT, "Черновик", Instant.now());
        CampaignTopic cooking = CampaignTopic.builder().code("K7Q2M9XA").name("Кулинария").build();
        when(getterCampaignTopic.getByCode("K7Q2M9XA")).thenReturn(Optional.of(cooking));

        CampaignDTO updated = service.update(draft.getId(),
                CampaignCreateUpdateRequestDTO.builder().title("Черновик").topic(" K7Q2M9XA ").build());

        assertThat(draft.getTopic()).isSameAs(cooking);
        assertThat(updated.topic()).isEqualTo("K7Q2M9XA");
        assertThat(updated.topicDescription()).isEqualTo("Кулинария");
        assertThat(updated.topicAverageRatePerThousandKopecks()).isNull();
    }

    @Test
    void updateRejectsUnknownTopic() {
        Campaign draft = campaign(CampaignStatus.DRAFT, "Черновик", Instant.now());
        when(getterCampaignTopic.getByCode("NOPE")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(draft.getId(),
                CampaignCreateUpdateRequestDTO.builder().topic("NOPE").build()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(saverCampaign, never()).save(any());
    }

    @Test
    void updateStoresSeveralTopicsWithOwnRates() {
        Campaign draft = campaign(CampaignStatus.DRAFT, "Черновик", Instant.now());
        CampaignTopic gaming = CampaignTopic.builder().code("GAMING").name("Игры").build();
        CampaignTopic tech = CampaignTopic.builder().code("TECH").name("Технологии и гаджеты").build();
        when(getterCampaignTopic.getByCode("GAMING")).thenReturn(Optional.of(gaming));
        when(getterCampaignTopic.getByCode("TECH")).thenReturn(Optional.of(tech));

        CampaignDTO updated = service.update(draft.getId(), CampaignCreateUpdateRequestDTO.builder()
                .title("Черновик")
                .contentRates(List.of(
                        new CampaignContentRateDTO("игры", 100_00L, "GAMING"),
                        new CampaignContentRateDTO("Технологии и гаджеты", 250_00L, "TECH")))
                .build());

        assertThat(updated.contentRates()).containsExactly(
                new CampaignContentRateDTO("Игры", 100_00L, "GAMING"),
                new CampaignContentRateDTO("Технологии и гаджеты", 250_00L, "TECH"));
        assertThat(updated.topic()).isEqualTo("GAMING");
        assertThat(updated.ratePerThousandKopecks()).isEqualTo(250_00L);
    }

    private Campaign running(CampaignStatus status, long budgetKopecks, long minPayoutKopecks) {
        Campaign campaign = filledDraft(budgetKopecks, minPayoutKopecks);
        campaign.setStatus(status);
        when(getterCampaignTopic.getByCode("TECH")).thenReturn(Optional.of(campaign.getTopic()));
        return campaign;
    }

    /** Форма объявления как её шлёт фронт: все поля целиком, меняется только то, что поменял заказчик. */
    private CampaignCreateUpdateRequestDTO.CampaignCreateUpdateRequestDTOBuilder sameTerms(Campaign campaign) {
        return CampaignCreateUpdateRequestDTO.builder()
                .title(campaign.getTitle())
                .description(campaign.getDescription())
                .photoKey(campaign.getPhotoKey())
                .topic("TECH")
                .platforms(EnumSet.of(Platform.TIKTOK))
                .ratePerThousandKopecks(campaign.getRatePerThousandKopecks())
                .budgetKopecks(campaign.getBudgetKopecks())
                .minPayoutKopecks(campaign.getMinPayoutKopecks())
                .viewRegion(campaign.getViewRegion())
                .minPaidViews(campaign.getMinPaidViews())
                .paymentModel(campaign.getPaymentModel())
                .maxRewardPerVideoKopecks(campaign.getMaxRewardPerVideoKopecks());
    }

    private void hasApplications(Campaign campaign, Application... applications) {
        when(getterApplication.getByCampaignIdOrderByCreatedAt(campaign.getId())).thenReturn(List.of(applications));
        when(getterApplication.countByCampaignId(campaign.getId())).thenReturn((long) applications.length);
    }

    private Application application(ApplicationStatus status, long creditedKopecks) {
        return Application.builder()
                .id(UUID.randomUUID())
                .status(status)
                .creditedKopecks(creditedKopecks)
                .build();
    }

    @Test
    void updateRefusesBudgetBelowAlreadyCreditedEvenBeforeRecalculation() {
        // spent разошёлся с зачисленным до того, как пересчёт стал его учитывать: выплаченное заказчику не вернуть
        Campaign active = running(CampaignStatus.ACTIVE, 50_000_00L, 1_000_00L);
        hasApplications(active, application(ApplicationStatus.REJECTED, 20_000_00L));

        assertThatThrownBy(() -> service.update(active.getId(), sameTerms(active).budgetKopecks(15_000_00L).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).isEqualTo(
                            "Бюджет нельзя опустить ниже уже начисленного креаторам: 20\u00A0000\u00A0₽");
                });
        verify(walletService, never()).reallocate(any(), anyLong(), anyLong());
    }

    @Test
    void completedCampaignReturnsRemainderBelowMinimumBudget() {
        // Потрачено 3 000 ₽ из 50 000 ₽: после завершения заказчик забирает остаток целиком, минимум бюджета не мешает
        Campaign completed = running(CampaignStatus.COMPLETED, 50_000_00L, 5_000_00L);
        completed.setSpentKopecks(3_000_00L);
        hasApplications(completed, application(ApplicationStatus.APPROVED, 3_000_00L));

        service.update(completed.getId(), sameTerms(completed).budgetKopecks(3_000_00L).build());

        assertThat(completed.getBudgetKopecks()).isEqualTo(3_000_00L);
        verify(walletService).reallocate(completed, 50_000_00L, 3_000_00L);
    }

    @Test
    void pausedCampaignStillCannotGoBelowSpent() {
        Campaign paused = running(CampaignStatus.PAUSED, 50_000_00L, 5_000_00L);
        paused.setSpentKopecks(3_000_00L);

        assertThatThrownBy(() -> service.update(paused.getId(), sameTerms(paused).budgetKopecks(2_999_99L).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(walletService, never()).reallocate(any(), anyLong(), anyLong());
    }

    @Test
    void pausedCampaignCannotResumeBelowMinimumBudget() {
        // На паузе бюджет опустили до потраченного — снова запустить его можно только с минимальным бюджетом
        Campaign paused = running(CampaignStatus.PAUSED, 3_000_00L, 300_00L);

        assertThatThrownBy(() -> service.updateStatus(paused.getId(),
                CampaignStatusUpdateRequestDTO.builder().status(CampaignStatus.ACTIVE).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).isEqualTo("Минимальный бюджет объявления — 10\u00A0000\u00A0₽");
                });
        verify(saverCampaign, never()).save(any());
    }

    @Test
    void activeCampaignStillCannotShrinkBelowMinimumBudget() {
        Campaign active = running(CampaignStatus.ACTIVE, 50_000_00L, 300_00L);

        assertThatThrownBy(() -> service.update(active.getId(), sameTerms(active).budgetKopecks(3_000_00L).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).isEqualTo("Минимальный бюджет объявления — 10\u00A0000\u00A0₽");
                });
    }

    @Test
    void updateRefusesTighteningPayTermsOfSubmittedVideos() {
        Campaign active = running(CampaignStatus.ACTIVE, 50_000_00L, 1_000_00L);
        active.setMinPaidViews(1_000L);
        hasApplications(active, application(ApplicationStatus.APPROVED, 0L));

        assertThatThrownBy(() -> service.update(active.getId(), sameTerms(active).minPaidViews(5_000L).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getReason()).contains("порог оплачиваемых просмотров");
                });
        assertThatThrownBy(() -> service.update(active.getId(),
                sameTerms(active).viewRegion(ViewRegion.CIS).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getReason()).contains("регион просмотров");
                });
        assertThat(active.getMinPaidViews()).isEqualTo(1_000L);
        assertThat(active.getViewRegion()).isEqualTo(ViewRegion.WORLD);
        verify(campaignAccrualService, never()).recalculate(any(Campaign.class));
        verify(walletService, never()).reallocate(any(), anyLong(), anyLong());
    }

    @Test
    void updateRefusesLoweringPerVideoCapOfSubmittedWorks() {
        Campaign active = running(CampaignStatus.ACTIVE, 50_000_00L, 1_000_00L);
        active.setPaymentModel(PaymentModel.SNAPSHOT);
        active.setMaxRewardPerVideoKopecks(5_000_00L);
        hasApplications(active, application(ApplicationStatus.PENDING, 0L));

        assertThatThrownBy(() -> service.update(active.getId(),
                sameTerms(active).maxRewardPerVideoKopecks(500_00L).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getReason()).contains("потолок вознаграждения за ролик");
                });
        assertThat(active.getMaxRewardPerVideoKopecks()).isEqualTo(5_000_00L);

        // Поднять потолок можно: креаторы от этого только выигрывают
        service.update(active.getId(), sameTerms(active).maxRewardPerVideoKopecks(6_000_00L).build());
        assertThat(active.getMaxRewardPerVideoKopecks()).isEqualTo(6_000_00L);
    }

    @Test
    void updateAllowsLooseningPayTermsOfSubmittedVideos() {
        Campaign active = running(CampaignStatus.ACTIVE, 50_000_00L, 1_000_00L);
        active.setMinPaidViews(5_000L);
        active.setViewRegion(ViewRegion.CIS);
        hasApplications(active, application(ApplicationStatus.APPROVED, 0L));

        service.update(active.getId(), sameTerms(active).minPaidViews(1_000L).viewRegion(ViewRegion.WORLD).build());

        assertThat(active.getMinPaidViews()).isEqualTo(1_000L);
        assertThat(active.getViewRegion()).isEqualTo(ViewRegion.WORLD);
        verify(campaignAccrualService).recalculate(active);
    }

    @Test
    void updateAllowsTighteningPayTermsWithoutSubmittedVideos() {
        // Взятые в работу без ролика и отклонённые по условиям объявления ещё не посчитаны
        Campaign active = running(CampaignStatus.ACTIVE, 50_000_00L, 1_000_00L);
        hasApplications(active, application(ApplicationStatus.IN_PROGRESS, 0L),
                application(ApplicationStatus.REJECTED, 0L));

        service.update(active.getId(), sameTerms(active).minPaidViews(5_000L).viewRegion(ViewRegion.CIS).build());

        assertThat(active.getMinPaidViews()).isEqualTo(5_000L);
        assertThat(active.getViewRegion()).isEqualTo(ViewRegion.CIS);
    }

    @Test
    void updateLowersRateWithoutTouchingThresholdOfSubmittedVideos() {
        // Порог 500 ₽ при ставке 350 ₽ — 1429 просмотров. Ставку снизили до 300 ₽, а фронт пересчитал те же 500 ₽
        // в 1667 просмотров: порог заказчик не трогал, а поданным роликам (ставка у них прежняя) он вырос бы
        Campaign active = running(CampaignStatus.ACTIVE, 50_000_00L, 1_000_00L);
        active.setMinPaidViews(1_429L);
        hasApplications(active, application(ApplicationStatus.APPROVED, 0L));

        service.update(active.getId(), sameTerms(active).ratePerThousandKopecks(300_00L).minPaidViews(1_667L).build());

        assertThat(active.getRatePerThousandKopecks()).isEqualTo(300_00L);
        assertThat(active.getMinPaidViews()).isEqualTo(1_429L);
        verify(campaignAccrualService).recalculate(active);
    }

    @Test
    void updateIgnoresThresholdDriftFromRublesRoundTripOfUntouchedForm() {
        // Фронт показывает порог в рублях с округлением до рубля и шлёт обратно просмотры: 715 по 700 ₽ — 500,5 ₽,
        // на форме 501 ₽, обратно 716. Правка описания не должна упираться в «ужесточение порога»
        assertThresholdKept(700_00L, 715L, 716L);
        // Порог с копейками: 150,50 ₽ по 350 ₽ — 430 просмотров, на форме 151 ₽, обратно 432
        assertThresholdKept(350_00L, 430L, 432L);
        // Порог в просмотрах, записанный не формулой фронта: 1500 по 333 ₽ — 499,5 ₽, на форме 500 ₽, обратно 1502
        assertThresholdKept(333_00L, 1_500L, 1_502L);
    }

    private void assertThresholdKept(long rateKopecks, long storedViews, long sentViews) {
        Campaign active = running(CampaignStatus.ACTIVE, 50_000_00L, 1_000_00L);
        active.setRatePerThousandKopecks(rateKopecks);
        active.setMinPaidViews(storedViews);
        hasApplications(active, application(ApplicationStatus.PENDING, 0L));

        service.update(active.getId(), sameTerms(active).description("Новое описание").minPaidViews(sentViews).build());

        assertThat(active.getDescription()).isEqualTo("Новое описание");
        assertThat(active.getMinPaidViews()).isEqualTo(storedViews);
    }

    @Test
    void completedCampaignReturnsRemainderThroughFormWithRecomputedThreshold() {
        // Фронт шлёт форму целиком: порог, «сдвинутый» округлением, не мешает забрать остаток бюджета
        Campaign completed = running(CampaignStatus.COMPLETED, 50_000_00L, 1_000_00L);
        completed.setRatePerThousandKopecks(700_00L);
        completed.setMinPaidViews(715L);
        completed.setSpentKopecks(3_000_00L);
        hasApplications(completed, application(ApplicationStatus.APPROVED, 3_000_00L));

        service.update(completed.getId(), sameTerms(completed).budgetKopecks(3_000_00L).minPaidViews(716L).build());

        assertThat(completed.getBudgetKopecks()).isEqualTo(3_000_00L);
        assertThat(completed.getMinPaidViews()).isEqualTo(715L);
        verify(walletService).reallocate(completed, 50_000_00L, 3_000_00L);
    }

    @Test
    void updateStillRefusesRealThresholdRiseAlongWithRateChange() {
        // Порог подняли на самом деле — с 500 ₽ до 700 ₽ — и заодно сменили ставку: это ужесточение
        Campaign active = running(CampaignStatus.ACTIVE, 50_000_00L, 1_000_00L);
        active.setMinPaidViews(1_429L);
        hasApplications(active, application(ApplicationStatus.APPROVED, 0L));

        assertThatThrownBy(() -> service.update(active.getId(),
                sameTerms(active).ratePerThousandKopecks(300_00L).minPaidViews(2_334L).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getReason()).contains("порог оплачиваемых просмотров");
                });
        assertThat(active.getMinPaidViews()).isEqualTo(1_429L);
        assertThat(active.getRatePerThousandKopecks()).isEqualTo(350_00L);
    }

    @Test
    void pausedCampaignCannotRaiseMinPayoutOfSubmittedVideos() {
        // Порог вывода держит зачисления: подними его на паузе — одобренный ролик так и не получит денег,
        // а пока ничего не зачислено, заказчик может его отклонить и забрать бюджет
        Campaign paused = running(CampaignStatus.PAUSED, 50_000_00L, 1_000_00L);
        hasApplications(paused, application(ApplicationStatus.APPROVED, 0L));

        assertThatThrownBy(() -> service.update(paused.getId(),
                sameTerms(paused).minPayoutKopecks(10_000_000_00L).build()))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getReason()).contains("порог вывода");
                });
        assertThat(paused.getMinPayoutKopecks()).isEqualTo(1_000_00L);
        verify(walletService, never()).reallocate(any(), anyLong(), anyLong());

        // Снизить порог можно: деньги до креаторов дойдут раньше
        service.update(paused.getId(), sameTerms(paused).minPayoutKopecks(500_00L).build());
        assertThat(paused.getMinPayoutKopecks()).isEqualTo(500_00L);
    }
}

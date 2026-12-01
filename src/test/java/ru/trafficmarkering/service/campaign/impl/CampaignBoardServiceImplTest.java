package ru.trafficmarkering.service.campaign.impl;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.dto.campaign.CampaignBoardDTO;
import ru.trafficmarkering.dto.campaign.CampaignDTO;
import ru.trafficmarkering.model.campaign.CampaignMaterial;
import ru.trafficmarkering.model.campaign.MaterialKind;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.campaign.CampaignStatus;
import ru.trafficmarkering.repository.GetterApplication;
import ru.trafficmarkering.repository.GetterCampaign;
import ru.trafficmarkering.repository.GetterCustomerProfile;
import ru.trafficmarkering.service.auth.CurrentUserService;
import ru.trafficmarkering.service.storage.FileStorage;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CampaignBoardServiceImplTest {

    private final GetterCampaign getterCampaign = mock(GetterCampaign.class);
    private final GetterApplication getterApplication = mock(GetterApplication.class);
    private final GetterCustomerProfile getterCustomerProfile = mock(GetterCustomerProfile.class);

    private final CurrentUserService currentUserService = mock(CurrentUserService.class);
    private final FileStorage fileStorage = mock(FileStorage.class);

    private final CampaignBoardServiceImpl service = new CampaignBoardServiceImpl(
            getterCampaign, getterApplication, getterCustomerProfile, fileStorage, currentUserService);

    private final User customer = User.builder().id(1L).name("Заказчик").role(Role.CUSTOMER).build();

    @Test
    void publicCard_hidesDraftLikeMissingCampaign() {
        Campaign draft = campaign("DRAFT001", CampaignStatus.DRAFT);
        when(getterCampaign.getByPublicId("DRAFT001")).thenReturn(Optional.of(draft));
        when(getterCampaign.getByPublicId("NOPE0000")).thenReturn(Optional.empty());

        ResponseStatusException hidden = assertThrows(ResponseStatusException.class,
                () -> service.getByPublicId("DRAFT001"));
        ResponseStatusException missing = assertThrows(ResponseStatusException.class,
                () -> service.getByPublicId("NOPE0000"));

        assertEquals(HttpStatus.NOT_FOUND, hidden.getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, missing.getStatusCode());
    }

    @Test
    void publicCard_showsActivePausedAndCompleted() {
        for (CampaignStatus status : List.of(CampaignStatus.ACTIVE, CampaignStatus.PAUSED, CampaignStatus.COMPLETED)) {
            String publicId = "PUB" + status.ordinal() + "0000";
            Campaign campaign = campaign(publicId, status);
            when(getterCampaign.getByPublicId(publicId)).thenReturn(Optional.of(campaign));
            when(getterApplication.getByCampaignIdOrderByCreatedAt(any())).thenReturn(List.of());
            when(getterCustomerProfile.getByUserId(any())).thenReturn(Optional.empty());

            CampaignDTO card = service.getByPublicId(publicId);

            assertEquals(publicId, card.publicId(), "карточка в статусе " + status);
        }
    }

    @Test
    void guestCard_keepsOfferAndPayButHidesCustomerBudgetAndFiles() {
        Campaign campaign = campaign("PUB10000", CampaignStatus.ACTIVE);
        campaign.setDescription("Снимите обзор");
        campaign.setPhotoKey("campaign-photos/cover.png");
        campaign.setPromoUrl("https://example.com/app");
        campaign.setPromoCode("OFFER20");
        campaign.setSpentKopecks(30_000_00L);
        campaign.setMaterials(new ArrayList<>(List.of(CampaignMaterial.builder()
                .kind(MaterialKind.FILE).title("banner.png").fileKey("campaign-materials/banner.png")
                .contentType("image/png").sizeBytes(1024L).build())));
        when(getterCampaign.getByPublicId("PUB10000")).thenReturn(Optional.of(campaign));
        when(getterApplication.getByCampaignIdOrderByCreatedAt(any())).thenReturn(List.of());
        when(getterCustomerProfile.getByUserId(any())).thenReturn(Optional.empty());
        when(fileStorage.presignedUrl(any())).thenAnswer(inv -> inv.getArgument(0) == null ? null
                : "https://s3.example/" + inv.getArgument(0));
        when(fileStorage.presignedUrl(any(), any(), anyBoolean()))
                .thenAnswer(inv -> "https://s3.example/" + inv.getArgument(0));

        when(currentUserService.isAuthenticated()).thenReturn(false);
        CampaignDTO guest = service.getByPublicId("PUB10000");

        assertEquals("Оффер", guest.title());
        assertEquals("Снимите обзор", guest.description());
        assertEquals("https://s3.example/campaign-photos/cover.png", guest.photoUrl());
        assertEquals(50_00L, guest.ratePerThousandKopecks());
        assertEquals(70_000_00L, guest.remainingKopecks());
        assertNull(guest.photoKey());
        assertNull(guest.budgetKopecks());
        assertNull(guest.spentKopecks());
        assertNull(guest.customerId());
        assertNull(guest.customerName());
        assertNull(guest.applicationsCount());
        assertNull(guest.totalViews());
        assertNull(guest.promoUrl());
        assertNull(guest.promoCode());
        assertEquals(1, guest.materials().size());
        assertEquals("banner.png", guest.materials().get(0).title());
        assertNull(guest.materials().get(0).url());
        assertNull(guest.materials().get(0).fileKey());

        when(currentUserService.isAuthenticated()).thenReturn(true);
        CampaignDTO signedIn = service.getByPublicId("PUB10000");

        assertEquals(100_000_00L, signedIn.budgetKopecks());
        assertEquals("Заказчик", signedIn.customerName());
        assertEquals(customer.getId(), signedIn.customerId());
        assertEquals("https://s3.example/campaign-materials/banner.png", signedIn.materials().get(0).url());
    }

    @Test
    void guestBoard_hidesCustomerNameBudgetAndApplications() {
        Campaign campaign = campaign("PUB20000", CampaignStatus.ACTIVE);
        when(getterCampaign.getActive()).thenReturn(List.of(campaign));
        when(getterCustomerProfile.getAllByUserIds(any())).thenReturn(List.of());
        when(getterApplication.countByCampaignId(any())).thenReturn(3L);

        when(currentUserService.isAuthenticated()).thenReturn(false);
        CampaignBoardDTO guest = service.getBoard().get(0);

        assertEquals("PUB20000", guest.publicId());
        assertEquals(100_000_00L, guest.remainingKopecks());
        assertNull(guest.budgetKopecks());
        assertNull(guest.spentKopecks());
        assertNull(guest.customerName());
        assertNull(guest.applicationsCount());

        when(currentUserService.isAuthenticated()).thenReturn(true);
        CampaignBoardDTO signedIn = service.getBoard().get(0);

        assertEquals(100_000_00L, signedIn.budgetKopecks());
        assertEquals(3, signedIn.applicationsCount());
    }

    private Campaign campaign(String publicId, CampaignStatus status) {
        return Campaign.builder()
                .id(UUID.randomUUID())
                .publicId(publicId)
                .title("Оффер")
                .customer(customer)
                .status(status)
                .ratePerThousandKopecks(50_00L)
                .budgetKopecks(100_000_00L)
                .spentKopecks(0L)
                .build();
    }
}

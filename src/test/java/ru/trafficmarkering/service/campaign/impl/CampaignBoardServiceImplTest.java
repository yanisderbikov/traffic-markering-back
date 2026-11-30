package ru.trafficmarkering.service.campaign.impl;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.dto.campaign.CampaignBoardDTO;
import ru.trafficmarkering.dto.campaign.CampaignDTO;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.campaign.CampaignStatus;
import ru.trafficmarkering.repository.GetterApplication;
import ru.trafficmarkering.repository.GetterCampaign;
import ru.trafficmarkering.repository.GetterCustomerProfile;
import ru.trafficmarkering.service.storage.FileStorage;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CampaignBoardServiceImplTest {

    private final GetterCampaign getterCampaign = mock(GetterCampaign.class);
    private final GetterApplication getterApplication = mock(GetterApplication.class);
    private final GetterCustomerProfile getterCustomerProfile = mock(GetterCustomerProfile.class);

    private final CampaignBoardServiceImpl service = new CampaignBoardServiceImpl(
            getterCampaign, getterApplication, getterCustomerProfile, mock(FileStorage.class));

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

    /** Исчерпанный бюджет: платить за новые ролики нечем — на доске оффер собирал бы бесплатную работу. */
    @Test
    void board_hidesCampaignsWithExhaustedBudget() {
        Campaign open = campaign("OPEN0000", CampaignStatus.ACTIVE);
        Campaign almost = campaign("ALMOST00", CampaignStatus.ACTIVE);
        almost.setSpentKopecks(almost.getBudgetKopecks() - 1);
        Campaign spent = campaign("SPENT000", CampaignStatus.ACTIVE);
        spent.setSpentKopecks(spent.getBudgetKopecks());
        when(getterCampaign.getActive()).thenReturn(List.of(open, almost, spent));

        List<String> board = service.getBoard().stream().map(CampaignBoardDTO::publicId).toList();

        assertEquals(List.of("OPEN0000", "ALMOST00"), board);
    }

    /**
     * По сохранённой ссылке карточка с исчерпанным бюджетом открывается, но новые отклики не принимает:
     * ролик одобрили бы с начислением 0.
     */
    @Test
    void publicCard_exhaustedBudgetDoesNotAcceptApplications() {
        Campaign open = campaign("OPEN0000", CampaignStatus.ACTIVE);
        Campaign spent = campaign("SPENT000", CampaignStatus.ACTIVE);
        spent.setSpentKopecks(spent.getBudgetKopecks());
        when(getterCampaign.getByPublicId("OPEN0000")).thenReturn(Optional.of(open));
        when(getterCampaign.getByPublicId("SPENT000")).thenReturn(Optional.of(spent));
        when(getterApplication.getByCampaignIdOrderByCreatedAt(any())).thenReturn(List.of());
        when(getterCustomerProfile.getByUserId(any())).thenReturn(Optional.empty());

        CampaignDTO openCard = service.getByPublicId("OPEN0000");
        CampaignDTO spentCard = service.getByPublicId("SPENT000");

        assertTrue(openCard.acceptingApplications());
        assertFalse(spentCard.acceptingApplications());
        assertEquals(0L, spentCard.remainingKopecks());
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

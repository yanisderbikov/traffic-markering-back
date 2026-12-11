package ru.trafficmarkering.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.google.common.cache.Cache;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
import ru.trafficmarkering.repository.GetterCampaign;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.service.rating.CreatorRatingService;
import ru.trafficmarkering.service.wallet.WalletLedger;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Рейтинг креаторов по заработку: место, сумма и разбивка по объявлениям */
class CreatorRatingBusinessTest extends CustomerMoneySupport {

    @Autowired
    private WalletLedger ledger;

    @Autowired
    private UserRepository users;

    @Autowired
    private GetterCampaign campaigns;

    @Autowired
    private CreatorRatingService ratingService;

    @Autowired
    private TransactionTemplate tx;

    @Test
    void creatorWithEarningsAppearsInRatingWithPerCampaignBreakdown() {
        String customer = fundedCustomer(MIN_BUDGET);
        JsonNode campaign = activeCampaign(customer, "Оффер для рейтинга", MIN_BUDGET);
        String creator = register(uniqueEmail("rated"), "Звезда рейтинга", ru.trafficmarkering.model.Role.CREATOR, null);
        long creatorId = meId(creator);

        // Начисления за просмотры по объявлению — так их проводит начисление по откликам
        earn(creatorId, campaign.get("id").asText(), 600_000_00L);
        earn(creatorId, campaign.get("id").asText(), 400_000_00L);
        // Отклонённое начисление в рейтинг не идёт — его отсекает агрегирующий запрос
        earn(creatorId, campaign.get("id").asText(), 777_00L, WalletTransactionStatus.REJECTED);
        resetRatingCache();

        JsonNode detail = getAs(customer, "/api/rating/creators/{id}", creatorId).andExpect(status().isOk()).json();
        assertThat(detail.get("userId").asLong()).isEqualTo(creatorId);
        assertThat(detail.get("name").asText()).isEqualTo("Звезда рейтинга");
        assertThat(detail.get("earnedKopecks").asLong()).isEqualTo(1_000_000_00L);
        assertThat(detail.get("lastEarningAt").asText()).isNotBlank();
        assertThat(detail.get("campaigns")).hasSize(1);
        assertThat(detail.at("/campaigns/0/campaignPublicId").asText()).isEqualTo(campaign.get("publicId").asText());
        assertThat(detail.at("/campaigns/0/campaignTitle").asText()).isEqualTo("Оффер для рейтинга");
        assertThat(detail.at("/campaigns/0/earnedKopecks").asLong()).isEqualTo(1_000_000_00L);
        assertThat(detail.at("/campaigns/0/accruals").asInt()).isEqualTo(2);

        int place = detail.get("place").asInt();
        assertThat(place).isBetween(1, detail.get("totalCreators").asInt());
        JsonNode page = getAs(creator, "/api/rating?page={p}&size=1", place - 1).andExpect(status().isOk()).json();
        assertThat(page.at("/items/0/userId").asLong()).isEqualTo(creatorId);
        assertThat(page.at("/items/0/place").asInt()).isEqualTo(place);
        assertThat(page.at("/items/0/campaignsCount").asInt()).isEqualTo(1);
        assertThat(page.get("totalPages").asInt()).isEqualTo(page.get("totalItems").asInt());

        getAs(creator, "/api/rating/top?limit=10")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalCreators").value(detail.get("totalCreators").asInt()));
    }

    private void earn(long creatorId, String campaignId, long amountKopecks) {
        earn(creatorId, campaignId, amountKopecks, WalletTransactionStatus.DONE);
    }

    private void earn(long creatorId, String campaignId, long amountKopecks, WalletTransactionStatus earningStatus) {
        tx.executeWithoutResult(status -> {
            User creator = users.findById(creatorId).orElseThrow();
            Campaign campaign = campaigns.getById(UUID.fromString(campaignId)).orElseThrow();
            ledger.post(ledger.lockWallet(creator), WalletTransactionType.EARNING, amountKopecks,
                    earningStatus, campaign, null, "Просмотры");
        });
    }

    /** Сводка рейтинга кешируется на час: сбрасываем, чтобы увидеть только что проведённые начисления */
    private void resetRatingCache() {
        Object target = AopTestUtils.getUltimateTargetObject(ratingService);
        Cache<?, ?> cache = (Cache<?, ?>) ReflectionTestUtils.getField(target, "cache");
        cache.invalidateAll();
    }
}

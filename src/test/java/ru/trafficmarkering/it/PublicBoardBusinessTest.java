package ru.trafficmarkering.it;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Публичная доска: гость видит оффер и оплату, но не заказчика лично, не общий бюджет и не файлы */
class PublicBoardBusinessTest extends CustomerMoneySupport {

    @Test
    void guestSeesOfferWithoutPrivateFieldsAndSignedInUserSeesMore() {
        String customer = fundedCustomer(MIN_BUDGET);
        putAs(customer, Map.of("company", "Бренд на доске"), "/api/profile/customer").andExpect(status().isOk());
        Map<String, Object> body = campaign("Оффер для доски", MIN_BUDGET);
        body.put("status", "ACTIVE");
        body.put("paymentModel", "SNAPSHOT");
        body.put("linkBonusPerThousandKopecks", 30_00L);
        body.put("promoUrl", "https://example.com/app");
        body.put("materials", List.of(
                Map.of("kind", "FILE", "fileKey", "campaign-materials/it/brief.pdf", "title", "Бриф"),
                Map.of("kind", "LINK", "url", "https://example.com/refs", "title", "Референсы")));
        String publicId = postAs(customer, body, "/api/campaigns").andExpect(status().isCreated()).json()
                .get("publicId").asText();

        JsonNode guestCard = find(getAs(null, "/api/public/campaigns").andExpect(status().isOk()).json(), "publicId", publicId);
        assertThat(guestCard).isNotNull();
        assertThat(guestCard.get("title").asText()).isEqualTo("Оффер для доски");
        assertThat(guestCard.get("remainingKopecks").asLong()).isEqualTo(MIN_BUDGET);
        assertThat(guestCard.get("customerCompany").asText()).isEqualTo("Бренд на доске");
        assertThat(guestCard.get("customerName").isNull()).isTrue();
        assertThat(guestCard.get("budgetKopecks").isNull()).isTrue();
        assertThat(guestCard.get("spentKopecks").isNull()).isTrue();
        assertThat(guestCard.get("applicationsCount").isNull()).isTrue();

        String creator = creator();
        JsonNode creatorCard = find(getAs(creator, "/api/public/campaigns").andExpect(status().isOk()).json(), "publicId", publicId);
        assertThat(creatorCard.get("customerName").asText()).isEqualTo("Заказчик");
        assertThat(creatorCard.get("budgetKopecks").asLong()).isEqualTo(MIN_BUDGET);
        assertThat(creatorCard.get("applicationsCount").asInt()).isZero();

        JsonNode guestPage = getAs(null, "/api/public/campaigns/{id}", publicId).andExpect(status().isOk()).json();
        assertThat(guestPage.get("status").asText()).isEqualTo("ACTIVE");
        assertThat(guestPage.get("offersLink").asBoolean()).isTrue();
        assertThat(guestPage.get("promoUrl").isNull()).isTrue();
        assertThat(guestPage.get("photoKey").isNull()).isTrue();
        assertThat(guestPage.get("customerId").isNull()).isTrue();
        assertThat(guestPage.get("budgetKopecks").isNull()).isTrue();
        assertThat(texts(guestPage.get("materials"), "title")).containsExactly("Бриф", "Референсы");
        assertThat(guestPage.at("/materials/0/url").isNull()).isTrue();
        assertThat(guestPage.at("/materials/1/url").isNull()).isTrue();

        JsonNode creatorPage = getAs(creator, "/api/public/campaigns/{id}", publicId).andExpect(status().isOk()).json();
        // Рекламную ссылку креатор получает, только когда берёт оффер в работу
        assertThat(creatorPage.get("promoUrl").isNull()).isTrue();
        assertThat(creatorPage.get("budgetKopecks").asLong()).isEqualTo(MIN_BUDGET);
        assertThat(creatorPage.get("customerName").asText()).isEqualTo("Заказчик");
        assertThat(creatorPage.at("/materials/0/url").asText()).isNotBlank();
        assertThat(creatorPage.at("/materials/1/url").asText()).isEqualTo("https://example.com/refs");
    }

    @Test
    void draftIsHiddenAndPausedCampaignLeavesTheBoardButKeepsItsPage() {
        String customer = fundedCustomer(MIN_BUDGET);
        String draft = postAs(customer, null, "/api/campaigns/drafts").andExpect(status().isOk()).json()
                .get("publicId").asText();
        getAs(null, "/api/public/campaigns/{id}", draft).andExpect(status().isNotFound());
        getAs(creator(), "/api/public/campaigns/{id}", draft).andExpect(status().isNotFound());
        getAs(null, "/api/public/campaigns/{id}", "NO-SUCH-CAMPAIGN").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Объявление не найдено: NO-SUCH-CAMPAIGN"));

        JsonNode active = activeCampaign(customer, "Скоро пауза", MIN_BUDGET);
        String publicId = active.get("publicId").asText();
        patchAs(customer, Map.of("status", "PAUSED"), "/api/campaigns/{id}/status", active.get("id").asText())
                .andExpect(status().isOk());

        JsonNode board = getAs(null, "/api/public/campaigns").andExpect(status().isOk()).json();
        assertThat(texts(board, "publicId")).doesNotContain(publicId, draft);
        getAs(null, "/api/public/campaigns/{id}", publicId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAUSED"));
    }

    @Test
    void campaignIsComparedWithItsSegment() {
        String customer = fundedCustomer(8 * MIN_BUDGET);
        String topicName = "Сегмент " + UUID.randomUUID().toString().replaceAll("[^a-f]", "");
        String topic = postAs(customer, Map.of("name", topicName), "/api/campaigns/topics")
                .andExpect(status().isOk())
                .json().get("code").asText();

        segmentCampaign(customer, topic, 100_00L, MIN_BUDGET);
        segmentCampaign(customer, topic, 200_00L, 2 * MIN_BUDGET);
        segmentCampaign(customer, topic, 300_00L, 3 * MIN_BUDGET);
        String target = segmentCampaign(customer, topic, 250_00L, 2 * MIN_BUDGET);

        JsonNode own = getAs(customer, "/api/public/campaigns/{id}/segment", target).andExpect(status().isOk()).json();
        assertThat(own.get("topic").asText()).isEqualTo(topic);
        assertThat(own.get("campaignsCount").asLong()).isEqualTo(3);
        assertThat(own.get("comparable").asBoolean()).isTrue();
        assertThat(own.at("/rate/kopecks").asLong()).isEqualTo(250_00L);
        assertThat(own.at("/rate/medianKopecks").asLong()).isEqualTo(200_00L);
        assertThat(own.at("/rate/diffPercent").asInt()).isEqualTo(25);
        assertThat(own.at("/rate/higherThanPercent").asInt()).isEqualTo(67);
        assertThat(own.at("/budget/kopecks").asLong()).isEqualTo(2 * MIN_BUDGET);
        assertThat(own.at("/budget/medianKopecks").asLong()).isEqualTo(2 * MIN_BUDGET);
        assertThat(own.at("/budget/diffPercent").asInt()).isZero();
        assertThat(own.at("/budget/higherThanPercent").asInt()).isEqualTo(33);
        assertThat(own.get("marketRatePerThousandKopecks").asLong()).isEqualTo(200_00L);
        assertThat(own.get("marketRateDiffPercent").asInt()).isEqualTo(25);

        // Гостю общий бюджет не показываем — и в сравнении тоже
        JsonNode guest = getAs(null, "/api/public/campaigns/{id}/segment", target).andExpect(status().isOk()).json();
        assertThat(guest.at("/rate/medianKopecks").asLong()).isEqualTo(200_00L);
        assertThat(guest.at("/budget/kopecks").isNull()).isTrue();
        assertThat(guest.at("/budget/medianKopecks").isNull()).isTrue();

        // Средняя по тематике в справочнике считается по всем четырём объявлениям
        JsonNode found = getAs(customer, "/api/campaigns/topics?query={q}", topicName).andExpect(status().isOk()).json();
        JsonNode dictionary = find(found, "code", topic);
        assertThat(dictionary.get("ratedCampaigns").asLong()).isEqualTo(4);
        assertThat(dictionary.get("averageRatePerThousandKopecks").asLong()).isEqualTo(212_50L);
        assertThat(dictionary.get("recommendedRatePerThousandKopecks").asLong()).isEqualTo(223_13L);
        assertThat(balance(customer)).isZero();
    }

    @Test
    void draftSegmentIsVisibleOnlyToItsOwner() {
        String customer = customer();
        String draft = postAs(customer, null, "/api/campaigns/drafts").andExpect(status().isOk()).json()
                .get("publicId").asText();

        // У черновика нет тематики — сравнивать не с чем
        getAs(customer, "/api/public/campaigns/{id}/segment", draft)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.topic").doesNotExist())
                .andExpect(jsonPath("$.comparable").value(false))
                .andExpect(jsonPath("$.minCampaignsCount").value(3));
        getAs(null, "/api/public/campaigns/{id}/segment", draft).andExpect(status().isNotFound());
        getAs(customer(), "/api/public/campaigns/{id}/segment", draft).andExpect(status().isNotFound());
    }

    @Test
    void creatorShowcaseAndUsdtRateArePublic() {
        String email = uniqueEmail("showcase");
        String creator = register(email, "Витрина", ru.trafficmarkering.model.Role.CREATOR, null);
        long creatorId = meId(creator);

        getAs(null, "/api/public/creators/{id}", creatorId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value(creatorId))
                .andExpect(jsonPath("$.name").value("Витрина"));
        getAs(null, "/api/public/creators/{id}", meId(customer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Креатор не найден"));

        getAs(null, "/api/public/rates/usdt")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.askPrice").value(1.0))
                .andExpect(jsonPath("$.source").value("fixed"));
    }

    private String segmentCampaign(String customer, String topic, long rate, long budget) {
        Map<String, Object> body = campaign("Сегмент " + rate, budget);
        body.put("topic", topic);
        body.put("ratePerThousandKopecks", rate);
        body.put("status", "ACTIVE");
        return postAs(customer, body, "/api/campaigns").andExpect(status().isCreated()).json().get("publicId").asText();
    }
}

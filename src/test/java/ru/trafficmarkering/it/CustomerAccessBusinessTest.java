package ru.trafficmarkering.it;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import ru.trafficmarkering.model.Role;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Кто куда может зайти: разделы по ролям, загрузка файлов по presigned-ссылкам и рейтинг креаторов */
class CustomerAccessBusinessTest extends CustomerMoneySupport {

    @Test
    void moneySectionsAreSplitByRole() {
        String creator = creator();
        String customer = customer();
        String finance = staff(Role.FINANCE_MANAGER);

        getAs(creator, "/api/wallet").andExpect(status().isForbidden());
        postAs(creator, Map.of("amountKopecks", 100L), "/api/wallet/top-ups").andExpect(status().isForbidden());
        getAs(customer, "/api/finance/customers").andExpect(status().isForbidden());
        getAs(customer, "/api/finance/top-ups").andExpect(status().isForbidden());
        getAs(finance, "/api/wallet").andExpect(status().isForbidden());
        getAs(finance, "/api/campaigns").andExpect(status().isForbidden());
        getAs(null, "/api/wallet").andExpect(status().isUnauthorized());
        getAs(null, "/api/finance/payouts").andExpect(status().isUnauthorized());

        // Супер-админ заходит в кабинет финансиста
        getAs(superAdmin(), "/api/finance/payouts").andExpect(status().isOk());
        getAs(customer, "/api/wallet").andExpect(status().isOk()).andExpect(jsonPath("$.balanceKopecks").value(0));
    }

    @Test
    void presignedUploadsAcceptOnlyAllowedFiles() {
        String customer = customer();
        String creator = creator();
        String finance = staff(Role.FINANCE_MANAGER);

        JsonNode photo = postAs(customer, Map.of("filename", "cover.png", "contentType", "image/png"),
                "/api/files/campaign-photo/presign")
                .andExpect(status().isOk())
                .json();
        assertThat(photo.get("key").asText()).startsWith("campaign-photos/").endsWith(".png");
        assertThat(photo.get("uploadUrl").asText()).contains("localhost:9").contains("campaign-photos");
        postAs(customer, Map.of("filename", "cover.svg", "contentType", "image/svg+xml"), "/api/files/campaign-photo/presign")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Можно загрузить только изображение: JPEG, PNG, WebP или GIF"));
        postAs(customer, Map.of("filename", " ", "contentType", "image/png"), "/api/files/campaign-photo/presign")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Имя файла обязательно"));

        assertThat(presign(customer, "/api/files/transfer-proof/presign", "receipt.pdf", "application/pdf"))
                .startsWith("transfer-proofs/");
        assertThat(presign(finance, "/api/files/transfer-proof/presign", "screen.jpg", "image/jpeg"))
                .startsWith("transfer-proofs/");
        postAs(customer, Map.of("filename", "x.zip", "contentType", "application/zip"), "/api/files/transfer-proof/presign")
                .andExpect(status().isBadRequest());

        assertThat(presign(customer, "/api/files/campaign-material/presign", "brief.zip", "application/zip"))
                .startsWith("campaign-materials/");
        postAs(customer, Map.of("filename", "page.html", "contentType", "TEXT/HTML"), "/api/files/campaign-material/presign")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Страницы, скрипты и SVG в материалы не принимаются — заархивируйте их"));

        assertThat(presign(creator, "/api/files/placement-proof/presign", "screen.mov", "video/quicktime"))
                .startsWith("placement-proofs/");
        postAs(creator, Map.of("filename", "doc.pdf", "contentType", "application/pdf"), "/api/files/placement-proof/presign")
                .andExpect(status().isBadRequest());

        // Чужие разделы загрузки закрыты
        postAs(customer, Map.of("filename", "a.png", "contentType", "image/png"), "/api/files/placement-proof/presign")
                .andExpect(status().isForbidden());
        postAs(creator, Map.of("filename", "a.png", "contentType", "image/png"), "/api/files/campaign-photo/presign")
                .andExpect(status().isForbidden());
        postAs(creator, Map.of("filename", "a.png", "contentType", "image/png"), "/api/files/transfer-proof/presign")
                .andExpect(status().isForbidden());
    }

    @Test
    void ratingIsForSignedInUsersAndSkipsCreatorsWithoutEarnings() {
        String customer = customer();
        long freshCreatorId = meId(creator());

        JsonNode top = getAs(customer, "/api/rating/top?limit=50").andExpect(status().isOk()).json();
        assertThat(top.get("creators").size()).isLessThanOrEqualTo(10);
        assertThat(top.get("updatedAt").asText()).isNotBlank();

        JsonNode page = getAs(customer, "/api/rating?page=-1&size=1000").andExpect(status().isOk()).json();
        assertThat(page.get("page").asInt()).isZero();
        assertThat(page.get("size").asInt()).isEqualTo(100);
        assertThat(page.get("totalPages").asInt()).isGreaterThanOrEqualTo(0);

        getAs(customer, "/api/rating/creators/{id}", freshCreatorId)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Креатора нет в рейтинге"));
        getAs(null, "/api/rating/top").andExpect(status().isUnauthorized());
    }

    private String presign(String token, String url, String filename, String contentType) {
        return postAs(token, Map.of("filename", filename, "contentType", contentType), url)
                .andExpect(status().isOk())
                .json().get("key").asText();
    }
}

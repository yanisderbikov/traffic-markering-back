package ru.trafficmarkering.it;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Профили креатора и заказчика и аватарка: загрузка идёт напрямую в хранилище по подписанной ссылке */
class ProfileBusinessTest extends CreatorFlowSupport {

    @Test
    void creatorFillsProfileAndTelegramSurvivesFormSave() {
        Actor creator = newCreator();
        JsonNode empty = getAs(creator.token(), "/api/profile/creator").andExpect(status().isOk()).json();
        assertThat(empty.get("userId").asLong()).isEqualTo(creator.id());
        assertThat(empty.get("name").asText()).isEqualTo("Креатор Тестов");
        assertThat(empty.get("bio").isNull()).isTrue();

        Map<String, Object> form = new HashMap<>();
        form.put("displayName", "  Аня Обзоры ");
        form.put("bio", "Снимаю обзоры гаджетов");
        form.put("telegram", "@anya");
        putAs(creator.token(), form, "/api/profile/creator").andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Аня Обзоры"))
                .andExpect(jsonPath("$.telegram").value("@anya"));

        // Форма профиля телеграм не шлёт — он не должен стереться; пустое поле — «не заполнено»
        Map<String, Object> resave = new HashMap<>();
        resave.put("displayName", "Аня");
        resave.put("bio", "   ");
        putAs(creator.token(), resave, "/api/profile/creator").andExpect(status().isOk());
        JsonNode saved = getAs(creator.token(), "/api/profile/creator").andExpect(status().isOk()).json();
        assertThat(saved.get("displayName").asText()).isEqualTo("Аня");
        assertThat(saved.get("bio").isNull()).isTrue();
        assertThat(saved.get("telegram").asText()).isEqualTo("@anya");

        putAs(creator.token(), Map.of("displayName", "x".repeat(256)), "/api/profile/creator")
                .andExpect(status().isBadRequest());
        // Кабинет заказчика креатору закрыт
        getAs(creator.token(), "/api/profile/customer").andExpect(status().isForbidden());
        putAs(creator.token(), Map.of("company", "ООО"), "/api/profile/customer").andExpect(status().isForbidden());
    }

    @Test
    void customerFillsCompanyProfile() {
        Actor customer = newCustomer();
        getAs(customer.token(), "/api/profile/customer").andExpect(status().isOk())
                .andExpect(jsonPath("$.company").doesNotExist());

        Map<String, Object> form = new HashMap<>();
        form.put("company", " ООО «Доставка» ");
        form.put("about", "Сервис доставки еды");
        form.put("telegram", "@delivery");
        form.put("website", "");
        putAs(customer.token(), form, "/api/profile/customer").andExpect(status().isOk())
                .andExpect(jsonPath("$.company").value("ООО «Доставка»"))
                .andExpect(jsonPath("$.website").doesNotExist());
        getAs(customer.token(), "/api/profile/customer").andExpect(status().isOk())
                .andExpect(jsonPath("$.about").value("Сервис доставки еды"))
                .andExpect(jsonPath("$.telegram").value("@delivery"));

        putAs(customer.token(), Map.of("website", "w".repeat(300)), "/api/profile/customer")
                .andExpect(status().isBadRequest());
        getAs(customer.token(), "/api/profile/creator").andExpect(status().isForbidden());
    }

    @Test
    void avatarUploadsThroughPresignedLinkAndCanBeRemoved() {
        Actor creator = newCreator();

        postAs(creator.token(), Map.of("filename", "me.gif", "contentType", "image/gif"), "/api/profile/avatar/presign")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Аватарка — только изображение: JPEG, PNG или WebP"));
        postAs(creator.token(), Map.of("filename", ""), "/api/profile/avatar/presign")
                .andExpect(status().isBadRequest());

        JsonNode presigned = postAs(creator.token(), Map.of("filename", "me.png", "contentType", "image/png"),
                "/api/profile/avatar/presign").andExpect(status().isOk()).json();
        String key = presigned.get("key").asText();
        assertThat(key).matches("avatars/[0-9a-f-]{36}\\.png");
        assertThat(presigned.get("uploadUrl").asText()).contains("it-bucket").contains(key);

        // Ключ не из выданных под аватарки не принимается — чужой файл так не подставить
        putAs(creator.token(), Map.of("key", "campaign-photos/secret.png"), "/api/profile/avatar")
                .andExpect(status().isBadRequest());
        putAs(creator.token(), Map.of("key", ""), "/api/profile/avatar").andExpect(status().isBadRequest());

        putAs(creator.token(), Map.of("key", key), "/api/profile/avatar").andExpect(status().isOk())
                .andExpect(jsonPath("$.avatarUrl").isNotEmpty());
        assertThat(stringColumn("select avatar_key from users where id = ?", creator.id())).isEqualTo(key);
        assertThat(getAs(creator.token(), "/api/auth/me").json().get("avatarUrl").asText()).contains(key);

        deleteAs(creator.token(), "/api/profile/avatar").andExpect(status().isOk())
                .andExpect(jsonPath("$.avatarUrl").doesNotExist());
        assertThat(stringColumn("select avatar_key from users where id = ?", creator.id())).isNull();

        // Заказчику аватарка тоже доступна
        Actor customer = newCustomer();
        postAs(customer.token(), Map.of("filename", "logo.webp", "contentType", "image/webp"),
                "/api/profile/avatar/presign").andExpect(status().isOk());
        getAs(null, "/api/profile/creator").andExpect(status().is4xxClientError());
    }
}

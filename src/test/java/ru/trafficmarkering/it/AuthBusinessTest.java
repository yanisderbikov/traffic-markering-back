package ru.trafficmarkering.it;

import org.junit.jupiter.api.Test;
import ru.trafficmarkering.model.Role;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Регистрация и вход по коду из письма */
class AuthBusinessTest extends BusinessTest {

    @Test
    void creatorRegistersAndSeesOwnCabinet() {
        String email = uniqueEmail("anya");
        String token = register(email, "Аня", Role.CREATOR, null);

        getAs(token, "/api/auth/me")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(email))
                .andExpect(jsonPath("$.role").value("CREATOR"));
    }

    @Test
    void secondRegistrationWithVerifiedEmailIsRejected() {
        String email = uniqueEmail("twice");
        register(email, "Первый", Role.CUSTOMER, null);

        call(post("/api/auth/register"), null, Map.of("email", email, "name", "Второй", "role", "CUSTOMER"))
                .andExpect(status().isConflict());
    }

    @Test
    void wrongCodeIsRejectedAndRightOneStillWorks() {
        String email = uniqueEmail("typo");
        call(post("/api/auth/register"), null, Map.of("email", email, "name", "Опечатка", "role", "CREATOR"))
                .andExpect(status().isCreated());
        String code = emails.lastCode(email);
        String wrong = code.equals("000000") ? "111111" : "000000";

        call(post("/api/auth/verify"), null, Map.of("email", email, "code", wrong))
                .andExpect(status().isBadRequest());
        String token = read(call(post("/api/auth/verify"), null, Map.of("email", email, "code", code))
                .andExpect(status().isOk())).get("token").asText();

        assertThat(token).isNotBlank();
    }

    @Test
    void serviceRolesCannotSelfRegister() {
        call(post("/api/auth/register"), null,
                Map.of("email", uniqueEmail("admin"), "name", "Хитрый", "role", "ADMIN"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownEmailCannotRequestCode() {
        call(post("/api/auth/request-code"), null, Map.of("email", uniqueEmail("ghost")))
                .andExpect(status().isNotFound());
    }

    @Test
    void cabinetRequiresToken() {
        getAs(null, "/api/auth/me").andExpect(status().is4xxClientError());
    }

    @Test
    void superAdminFromConfigCanLogIn() {
        getAs(superAdmin(), "/api/auth/me")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("SUPER_ADMIN"));
    }
}

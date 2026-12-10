package ru.trafficmarkering.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class UserEmailsTest {

    @Test
    @DisplayName("Список почт: нормализуется, пустые отбрасываются, null — пустое множество")
    void normalizeEmails() {
        assertThat(User.normalizeEmails(null)).isEmpty();
        assertThat(User.normalizeEmails(" A@X.ru, ,b@y.RU ,a@x.ru")).containsExactlyInAnyOrder("a@x.ru", "b@y.ru");
        assertThat(User.normalizeEmail(null)).isEmpty();
    }
}

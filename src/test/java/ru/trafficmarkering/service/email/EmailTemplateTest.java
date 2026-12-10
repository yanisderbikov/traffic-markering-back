package ru.trafficmarkering.service.email;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EmailTemplateTest {

    @Test
    @DisplayName("Код подставляется в шаблон письма")
    void codeInserted() {
        String html = EmailTemplate.getLoginCodeEmail("042917");

        assertThat(html).contains("042917").doesNotContain("%CODE%");
    }

    @Test
    @DisplayName("Код экранируется: HTML из кода не попадает в письмо")
    void codeEscaped() {
        String html = EmailTemplate.getLoginCodeEmail("<a href=\"x\">&</a>");

        assertThat(html).contains("&lt;a href=&quot;x&quot;&gt;&amp;&lt;/a&gt;").doesNotContain("<a href=\"x\">");
        assertThat(EmailTemplate.getLoginCodeEmail(null)).doesNotContain("%CODE%").doesNotContain("null");
    }

    @Test
    @DisplayName("Нет шаблона — понятная ошибка с путём")
    void missingTemplate() throws Exception {
        Method load = EmailTemplate.class.getDeclaredMethod("load", String.class);
        load.setAccessible(true);

        assertThatThrownBy(() -> {
            try {
                load.invoke(null, "templates/missing.html");
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }).isInstanceOf(RuntimeException.class)
                .hasMessage("Не получилось использовать шаблон письма: templates/missing.html")
                .hasCauseInstanceOf(IllegalStateException.class);
    }
}

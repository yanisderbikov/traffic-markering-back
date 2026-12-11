package ru.trafficmarkering.model.task;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.trafficmarkering.dto.email.EmailTaskPayload;
import ru.trafficmarkering.dto.notify.BroadcastPayload;
import ru.trafficmarkering.dto.notify.NotificationPayload;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TaskTypeTest {

    @Test
    @DisplayName("Тип таски определяется по классу полезной нагрузки")
    void detectsTypeByPayload() {
        assertThat(TaskType.fromObject(new EmailTaskPayload("a@x.ru", "s", "h"))).isEqualTo(TaskType.EMAIL);
        assertThat(TaskType.fromObject(NotificationPayload.builder().chatId(1L).build())).isEqualTo(TaskType.NOTIFICATION);
        assertThat(TaskType.fromObject(new BroadcastPayload(5L))).isEqualTo(TaskType.BROADCAST);
        assertThat(TaskType.BROADCAST.getPayloadClass()).isEqualTo(BroadcastPayload.class);
    }

    @Test
    @DisplayName("Пустая или незнакомая нагрузка — ошибка с именем класса")
    void rejectsUnknownPayload() {
        assertThatThrownBy(() -> TaskType.fromObject(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Payload не может быть null");
        assertThatThrownBy(() -> TaskType.fromObject("строка"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Неизвестный тип таски для класса: java.lang.String");
    }
}

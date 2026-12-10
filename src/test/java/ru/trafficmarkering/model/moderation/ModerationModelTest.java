package ru.trafficmarkering.model.moderation;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ModerationModelTest {

    @Test
    @DisplayName("Заявка у менеджера активна, пока её не закрыли; закрытие сбрасывает ожидание причины")
    void assignmentLifecycle() {
        ModerationAssignment assignment = ModerationAssignment.builder()
                .status(ModerationAssignment.Status.ACTIVE)
                .awaitingReason(true)
                .build();
        assertThat(assignment.active()).isTrue();

        Instant now = Instant.parse("2026-12-10T12:00:00Z");
        assignment.close(ModerationAssignment.Status.EXPIRED, now);

        assertThat(assignment.active()).isFalse();
        assertThat(assignment.getStatus()).isEqualTo(ModerationAssignment.Status.EXPIRED);
        assertThat(assignment.getClosedAt()).isEqualTo(now);
        assertThat(assignment.isAwaitingReason()).isFalse();
    }

    @Test
    @DisplayName("Менеджер без рабочих часов: подпись «часы не настроены»")
    void moderatorWithoutSchedule() {
        Moderator moderator = Moderator.builder().build();

        assertThat(moderator.scheduled()).isFalse();
        assertThat(moderator.scheduleLabel()).isEqualTo("часы не настроены");
    }
}

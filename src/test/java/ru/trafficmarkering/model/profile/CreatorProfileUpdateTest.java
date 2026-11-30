package ru.trafficmarkering.model.profile;

import org.hibernate.annotations.DynamicUpdate;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CreatorProfileUpdateTest {

    /**
     * Анкету креатора и его репутацию правят разные транзакции. Полный UPDATE всех колонок из анкеты,
     * прочитанной до блокировки, возвращал trust_level и trust_manual назад — блокировка тихо слетала.
     */
    @Test
    void updatesOnlyChangedColumns() {
        assertThat(CreatorProfile.class.isAnnotationPresent(DynamicUpdate.class)).isTrue();
    }
}

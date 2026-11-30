package ru.trafficmarkering.model;

import org.hibernate.annotations.DynamicUpdate;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class UserUpdateTest {

    /**
     * Аватарку и роль правят разные транзакции. Полный UPDATE всех колонок из учётки, прочитанной
     * до понижения ADMIN → CREATOR, возвращал прежнюю роль — понижение тихо откатывалось.
     */
    @Test
    void updatesOnlyChangedColumns() {
        assertThat(User.class.isAnnotationPresent(DynamicUpdate.class)).isTrue();
    }
}

package ru.trafficmarkering.service.task;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import ru.trafficmarkering.service.application.PlacementService;
import ru.trafficmarkering.service.earnings.EarningsService;
import ru.trafficmarkering.service.transfer.TransferService;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Шедулеры: зовут свой сервис, а сбой сервиса не валит поток планировщика */
class ScheduledJobsTest {

    @Test
    void earningsCreditRunsOnlyWhenEnabledAndSwallowsFailures() {
        EarningsService earnings = mock(EarningsService.class);
        EarningsCreditTask task = new EarningsCreditTask(earnings);

        ReflectionTestUtils.setField(task, "enabled", false);
        task.process();
        verify(earnings, never()).creditAccrued();

        ReflectionTestUtils.setField(task, "enabled", true);
        when(earnings.creditAccrued()).thenThrow(new IllegalStateException("база недоступна"));
        assertThatCode(task::process).doesNotThrowAnyException();
        verify(earnings).creditAccrued();
    }

    @Test
    void placementRetentionSwallowsFailures() {
        PlacementService placements = mock(PlacementService.class);
        when(placements.finalizeDue()).thenThrow(new IllegalStateException("база недоступна"));

        assertThatCode(new PlacementRetentionTask(placements)::process).doesNotThrowAnyException();
        verify(placements).finalizeDue();
    }

    @Test
    void transferExpiryLogsExpiredAndSwallowsFailures() {
        TransferService transfers = mock(TransferService.class);
        TransferExpiryTask task = new TransferExpiryTask(transfers);

        when(transfers.expireOverdue()).thenReturn(2);
        task.process();
        when(transfers.expireOverdue()).thenThrow(new IllegalStateException("база недоступна"));
        assertThatCode(task::process).doesNotThrowAnyException();
    }
}

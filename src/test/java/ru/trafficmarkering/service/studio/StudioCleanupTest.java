package ru.trafficmarkering.service.studio;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.trafficmarkering.config.StudioProperties;
import ru.trafficmarkering.model.studio.StudioJob;
import ru.trafficmarkering.model.studio.StudioJobStatus;
import ru.trafficmarkering.repository.StudioChatDraftRepository;
import ru.trafficmarkering.repository.StudioJobRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Сроки хранения видео-студии */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StudioCleanupTest {

    @Mock private StudioJobRepository jobs;
    @Mock private StudioChatDraftRepository drafts;
    @Mock private StudioService studio;
    @Mock private StudioStorage storage;

    private StudioCleanup cleanup;

    @BeforeEach
    void setUp() {
        cleanup = new StudioCleanup(jobs, drafts, studio, storage, new StudioProperties(),
                new TransactionTemplate(mock(PlatformTransactionManager.class)));
    }

    @Test
    void expiresOldResultsAndReleasesOldInputs() {
        StudioJob done = StudioJob.builder().id(UUID.randomUUID()).status(StudioJobStatus.DONE)
                .resultKey("studio/results/a.mp4").build();
        StudioJob kept = StudioJob.builder().id(UUID.randomUUID()).status(StudioJobStatus.FAILED)
                .inputsUntil(Instant.now().minusSeconds(60)).sourceKey("studio/uploads/7/a.mp4").build();
        when(jobs.findByStatusAndFinishedAtBefore(eq(StudioJobStatus.DONE), any())).thenReturn(List.of(done));
        when(jobs.findWithExpiredInputs(any())).thenReturn(List.of(kept));
        when(jobs.findById(done.getId())).thenReturn(Optional.of(done));
        when(jobs.findById(kept.getId())).thenReturn(Optional.of(kept));
        when(jobs.deleteHistoryBefore(any())).thenReturn(3);

        cleanup.run();

        verify(storage).delete("studio/results/a.mp4");
        assertThat(done.getStatus()).isEqualTo(StudioJobStatus.EXPIRED);
        assertThat(done.getResultKey()).isNull();
        assertThat(kept.getInputsUntil()).isNull();
        verify(studio).releaseInputsIfUnused(kept);
        verify(jobs).findByStatusAndFinishedAtBefore(eq(StudioJobStatus.DONE),
                argThat(t -> Duration.between(t, Instant.now()).toHours() == 48));
        verify(jobs).deleteHistoryBefore(argThat(t -> Duration.between(t, Instant.now()).toDays() == 30));
        verify(drafts).deleteOlderThan(argThat(t -> Math.abs(Duration.between(t, Instant.now()).toMinutes() - 30) <= 1));
    }

    @Test
    void nothingToCleanIsQuiet() {
        when(jobs.findByStatusAndFinishedAtBefore(any(), any())).thenReturn(List.of());
        when(jobs.findWithExpiredInputs(any())).thenReturn(List.of());

        cleanup.run();

        verify(storage, never()).delete(any());
        verify(drafts).deleteOlderThan(any());
    }

    @Test
    void databaseErrorDoesNotEscape() {
        when(jobs.findByStatusAndFinishedAtBefore(any(), any())).thenThrow(new IllegalStateException("db down"));

        cleanup.run();

        verify(drafts, never()).deleteOlderThan(any());
    }
}

package ru.trafficmarkering.service.studio;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.trafficmarkering.config.StudioProperties;
import ru.trafficmarkering.repository.StudioChatDraftRepository;
import ru.trafficmarkering.repository.StudioJobRepository;

import java.time.Instant;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StudioCleanupTest {

    private final StudioJobRepository jobs = mock(StudioJobRepository.class);
    private final StudioStorage storage = mock(StudioStorage.class);
    private final StudioCleanup cleanup = new StudioCleanup(jobs, mock(StudioChatDraftRepository.class),
            mock(StudioService.class), storage, new StudioProperties(),
            new TransactionTemplate(mock(PlatformTransactionManager.class)));

    @Test
    void forgottenUploadsAreSweptUnlessSomeJobNeedsThem() {
        // Исходник загрузили, а задачу так и не поставили — его никто не освободит; второй держит повтор
        Instant now = Instant.now();
        when(storage.listOlderThan(eq(StudioStorage.UPLOADS), eq(now.minus(StudioCleanup.ORPHAN_UPLOAD_AFTER)), any(Integer.class)))
                .thenReturn(List.of("studio/uploads/7/a.mp4", "studio/uploads/7/b.mp4"));
        when(jobs.countHolding("studio/uploads/7/a.mp4", now)).thenReturn(0L);
        when(jobs.countHolding("studio/uploads/7/b.mp4", now)).thenReturn(1L);

        cleanup.sweepUploads(now);

        verify(storage).delete("studio/uploads/7/a.mp4");
        verify(storage, never()).delete("studio/uploads/7/b.mp4");
    }
}

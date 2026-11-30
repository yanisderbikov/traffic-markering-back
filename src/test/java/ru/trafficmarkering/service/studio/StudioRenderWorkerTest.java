package ru.trafficmarkering.service.studio;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.trafficmarkering.config.StudioProperties;
import ru.trafficmarkering.model.studio.StudioJob;
import ru.trafficmarkering.model.studio.StudioJobOrigin;
import ru.trafficmarkering.model.studio.StudioJobStatus;
import ru.trafficmarkering.repository.StudioJobRepository;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.service.studio.telegram.StudioNotifier;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StudioRenderWorkerTest {

    private static final String SOURCE = "studio/uploads/7/3f1c2d4e-5a6b-4c7d-8e9f-0a1b2c3d4e5f.mp4";

    private final StudioJobRepository jobs = mock(StudioJobRepository.class);
    private final StudioService studio = mock(StudioService.class);
    private final StudioStorage storage = mock(StudioStorage.class);
    private final StudioNotifier notifier = mock(StudioNotifier.class);
    private final StudioProperties properties = new StudioProperties();
    private final StudioRenderWorker worker = new StudioRenderWorker(jobs, mock(UserRepository.class), studio, storage,
            properties, mock(StudioRendererHealth.class), notifier, new TransactionTemplate(mock(PlatformTransactionManager.class)));

    private static StudioJob running(int attempts) {
        return StudioJob.builder().id(UUID.randomUUID()).userId(7L).origin(StudioJobOrigin.WEB)
                .status(StudioJobStatus.RUNNING).filename("clip.mp4").settings("{}").sourceKey(SOURCE)
                .attempts(attempts).startedAt(Instant.now().minusSeconds(600)).createdAt(Instant.now()).build();
    }

    @Test
    void thirdCrashFailsJobAndReleasesItsInputs() {
        // Без «сохранять исходники» inputsUntil пуст, и очистка такую задачу не найдёт — освобождаем сразу
        StudioJob job = running(StudioRenderWorker.MAX_ATTEMPTS);
        when(jobs.findStale(any())).thenReturn(List.of(job));
        when(jobs.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(studio.settingsOf(any())).thenReturn(new StudioSettings());

        worker.recoverStale();

        assertThat(job.getStatus()).isEqualTo(StudioJobStatus.FAILED);
        verify(studio).releaseInputsIfUnused(job);
        verify(notifier).finished(eq(job), any(), any());
    }

    @Test
    void outdatedAttemptDropsOnlyItsOwnResult(@TempDir Path dir) throws Exception {
        // Задачу после ложного «брошена» уже собирает вторая попытка: первая не ставит DONE и не трогает её файл
        properties.setWorkDir(dir.toString());
        StudioJob job = running(1);
        StudioJob fresh = running(2);
        fresh.setId(job.getId());
        when(studio.settingsOf(any())).thenReturn(new StudioSettings());
        when(jobs.lockById(job.getId())).thenReturn(Optional.of(fresh));
        Path result = Files.writeString(dir.resolve("out.mp4"), "mp4");
        StudioRenderer renderer = mock(StudioRenderer.class);
        when(renderer.render(any(), any(), any(), any(), anyBoolean(), any(), any())).thenReturn(result);
        ReflectionTestUtils.setField(worker, "renderer", renderer);

        worker.process(job);

        String own = StudioStorage.RESULTS + "/" + job.getId() + "-1.mp4";
        verify(storage).upload(result, own, "video/mp4");
        verify(storage).delete(own);
        verify(storage, never()).delete(StudioStorage.RESULTS + "/" + job.getId() + ".mp4");
        verify(jobs, never()).save(any());
        verify(notifier, never()).finished(any(), any(), any());
        assertThat(fresh.getStatus()).isEqualTo(StudioJobStatus.RUNNING);
        verify(studio, never()).releaseInputsIfUnused(any());
    }
}

package ru.trafficmarkering.service.studio;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.trafficmarkering.config.StudioProperties;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.studio.StudioJob;
import ru.trafficmarkering.model.studio.StudioJobOrigin;
import ru.trafficmarkering.model.studio.StudioJobStatus;
import ru.trafficmarkering.repository.StudioJobRepository;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.service.studio.telegram.StudioNotifier;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Воркер рендера: очередь, пульс, брошенные задачи и обработка задачи с поддельным FFmpeg. */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StudioRenderWorkerTest {

    private static final String SOURCE = "studio/uploads/7/source.mp4";
    private static final String BANNER = "studio/assets/7/banner.png";

    @TempDir
    Path dir;

    @Mock private StudioJobRepository jobs;
    @Mock private UserRepository users;
    @Mock private StudioService studio;
    @Mock private StudioStorage storage;
    @Mock private StudioRendererHealth health;
    @Mock private StudioNotifier notifier;
    @Mock private StudioNotifier.Progress progress;

    private StudioProperties properties;
    private StudioRenderWorker worker;
    private FakeFfmpeg fake;
    /** Что «лежит в хранилище»: ключ → заголовок файла и ответ ffprobe */
    private final Map<String, String[]> stored = new ConcurrentHashMap<>();
    private final Map<UUID, StudioJob> db = new ConcurrentHashMap<>();

    @BeforeEach
    void setUp() throws IOException {
        Assumptions.assumeTrue(FakeFfmpeg.supported(), "shell-скрипты вместо FFmpeg — только на Linux/macOS");
        fake = FakeFfmpeg.create(Files.createDirectories(dir.resolve("bin")));
        properties = new StudioProperties();
        properties.setFfmpeg(fake.ffmpeg.toString());
        properties.setFfprobe(fake.ffprobe.toString());
        properties.setWorkDir(dir.resolve("work").toString());
        worker = newWorker();

        when(users.findById(7L)).thenReturn(Optional.of(User.builder().id(7L).role(Role.CREATOR).build()));
        when(studio.cuesOf(any())).thenReturn(List.of());
        when(jobs.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(jobs.findById(any())).thenAnswer(inv -> Optional.ofNullable(db.get(inv.<UUID>getArgument(0))));
        when(jobs.findStatus(any())).thenAnswer(inv -> Optional.ofNullable(db.get(inv.<UUID>getArgument(0)))
                .map(StudioJob::getStatus));
        when(notifier.started(any())).thenReturn(progress);
        when(progress.messageId()).thenReturn(77L);
        doAnswer(inv -> {
            String[] file = stored.get(inv.<String>getArgument(0));
            if (file == null) {
                throw new StudioException("Исходный файл больше недоступен. Загрузите его ещё раз.");
            }
            Path target = inv.getArgument(1);
            FakeFfmpeg.writeBytes(target, "mp4".equals(file[0]) ? FakeFfmpeg.MP4 : FakeFfmpeg.PNG);
            FakeFfmpeg.write(target.resolveSibling(target.getFileName() + ".json"), file[1]);
            return null;
        }).when(storage).download(any(), any());
        stored.put(SOURCE, new String[]{"mp4", FakeFfmpeg.probe(640, 360, 4.0, true)});
        stored.put(BANNER, new String[]{"png", FakeFfmpeg.probe(300, 100, null, false)});
    }

    @AfterEach
    void tearDown() {
        if (worker != null) {
            worker.stop();
        }
    }

    private StudioRenderWorker newWorker() {
        return new StudioRenderWorker(jobs, users, studio, storage, properties, health, notifier,
                new TransactionTemplate(mock(PlatformTransactionManager.class)));
    }

    private StudioJob job(StudioSettings settings) {
        StudioJob job = StudioJob.builder().id(UUID.randomUUID()).userId(7L).origin(StudioJobOrigin.TELEGRAM)
                .status(StudioJobStatus.RUNNING).filename("clip.mp4").settings("{}").sourceKey(SOURCE)
                .createdAt(Instant.now()).attempts(1).build();
        when(studio.settingsOf(job)).thenReturn(settings);
        db.put(job.getId(), job);
        return job;
    }

    private static StudioSettings blur() {
        StudioSettings s = new StudioSettings();
        s.setBackground("blur");
        return s;
    }

    private Path folderOf(StudioJob job) {
        return dir.resolve("work").resolve(job.getId().toString());
    }

    // ───────────────────────── обработка задачи ─────────────────────────

    @Test
    void processRendersUploadsAndNotifies() {
        StudioSettings s = blur();
        s.setMode("strip");
        StudioJob job = job(s);
        job.setBannerKey(BANNER);
        job.setPreset(null);
        ArgumentCaptor<Path> uploaded = ArgumentCaptor.forClass(Path.class);
        long[] uploadedSize = {-1};
        doAnswer(inv -> {
            uploadedSize[0] = Files.size(inv.<Path>getArgument(0));
            return null;
        }).when(storage).upload(uploaded.capture(), eq("studio/results/" + job.getId() + ".mp4"), eq("video/mp4"));

        worker.process(job);

        assertThat(uploadedSize[0]).isEqualTo(1000);
        assertThat(job.getStatus()).isEqualTo(StudioJobStatus.DONE);
        assertThat(job.getProgress()).isEqualTo(100);
        assertThat(job.getResultKey()).isEqualTo("studio/results/" + job.getId() + ".mp4");
        assertThat(job.getResultSize()).isEqualTo(1000);
        assertThat(job.getInputsUntil()).isNull();
        verify(jobs).setProgressMessage(job.getId(), 77L);
        verify(jobs).updateProgress(job.getId(), 12);
        verify(progress).update(12);
        verify(progress).update(25);
        verify(studio).releaseInputsIfUnused(job);
        verify(notifier).finished(eq(job), eq(uploaded.getValue()), eq(progress));
        verify(storage).download(eq(BANNER), any());
        assertThat(folderOf(job)).doesNotExist();
    }

    @Test
    void processWithPresetAndBackgroundKeepsSourcesForRetry() {
        fake.defaultProbe(FakeFfmpeg.probe(1080, 1920, null, false));
        StudioSettings s = new StudioSettings();
        s.setBackground("preset");
        s.setKeepSource(true);
        StudioJob job = job(s);
        job.setPreset("ocean");
        job.setProgressMessageId(77L);
        when(users.findById(7L)).thenReturn(Optional.of(User.builder().id(7L).role(Role.ADMIN).build()));

        worker.process(job);

        assertThat(job.getStatus()).isEqualTo(StudioJobStatus.DONE);
        assertThat(job.getInputsUntil()).isAfter(Instant.now().plusSeconds(23 * 3600));
        verify(jobs, never()).setProgressMessage(any(), any());
        verify(studio, never()).releaseInputsIfUnused(any());
        assertThat(String.join(" ", fake.lastArgs())).contains("jpeg_pipe");
    }

    @Test
    void backgroundFileIsDownloadedToo() {
        stored.put("studio/uploads/7/bg.mp4", new String[]{"mp4", FakeFfmpeg.probe(640, 360, 2.0, false)});
        StudioSettings s = new StudioSettings();
        s.setBackground("file");
        StudioJob job = job(s);
        job.setBackgroundKey("studio/uploads/7/bg.mp4");
        when(notifier.started(any())).thenReturn(null);
        when(users.findById(7L)).thenReturn(Optional.empty());

        worker.process(job);

        assertThat(job.getStatus()).isEqualTo(StudioJobStatus.DONE);
        verify(storage).download(eq("studio/uploads/7/bg.mp4"), any());
        verify(notifier).finished(eq(job), any(), isNull());
    }

    @Test
    void jobCancelledWhileRenderingIsNotPublished() {
        StudioJob job = job(blur());
        // Пока FFmpeg работал, пользователь отменил задачу: статус уже не RUNNING
        doAnswer(inv -> {
            job.setStatus(StudioJobStatus.CANCELLED);
            return null;
        }).when(storage).upload(any(Path.class), any(), any());

        worker.process(job);

        verify(storage).delete("studio/results/" + job.getId() + ".mp4");
        verify(notifier, never()).finished(any(), any(), any());
    }

    @Test
    void cancellationDuringRenderStopsFfmpeg() {
        StudioJob job = job(blur());
        job.setStatus(StudioJobStatus.CANCELLED);

        worker.process(job);

        verify(progress).cancelled("clip.mp4");
        verify(storage, never()).upload(any(Path.class), any(), any());
        verify(notifier, never()).finished(any(), any(), any());
        assertThat(folderOf(job)).doesNotExist();
    }

    @Test
    void abandonedJobIsLeftToAnotherInstance() {
        StudioJob job = job(blur());
        // Сервер останавливается посреди рендера: задачу уже вернули в очередь
        doAnswer(inv -> {
            ReflectionTestUtils.setField(worker, "abandoned", true);
            return null;
        }).when(progress).update(anyInt());

        worker.process(job);

        verify(storage, never()).upload(any(Path.class), any(), any());
        verify(progress, never()).cancelled(any());
        assertThat(job.getStatus()).isEqualTo(StudioJobStatus.RUNNING);
    }

    @Test
    void renderErrorFailsJobWithUserMessage() throws IOException {
        fake = FakeFfmpeg.create(Files.createDirectories(dir.resolve("bin-fail")), 1, new long[]{1000}, "");
        properties.setFfmpeg(fake.ffmpeg.toString());
        worker = newWorker();
        StudioSettings s = blur();
        s.setKeepSource(true);
        StudioJob job = job(s);

        worker.process(job);

        assertThat(job.getStatus()).isEqualTo(StudioJobStatus.FAILED);
        assertThat(job.getError()).contains("Не удалось собрать видео");
        assertThat(job.getInputsUntil()).isNotNull();
        verify(studio, never()).releaseInputsIfUnused(any());
        verify(notifier).finished(job, null, progress);
    }

    @Test
    void missingSourceFailsJobAndReleasesInputs() {
        StudioJob job = job(blur());
        job.setSourceKey("studio/uploads/7/gone.mp4");

        worker.process(job);

        assertThat(job.getStatus()).isEqualTo(StudioJobStatus.FAILED);
        assertThat(job.getError()).contains("больше недоступен");
        assertThat(job.getInputsUntil()).isNull();
        verify(studio).releaseInputsIfUnused(job);
    }

    @Test
    void unexpectedErrorGetsGenericMessage() {
        StudioJob job = job(blur());
        doThrow(new IllegalStateException("s3 down")).when(storage).download(eq(SOURCE), any());

        worker.process(job);

        assertThat(job.getError()).startsWith("Не удалось собрать видео. Попробуйте ещё раз");
    }

    @Test
    void failureOfAlreadyCancelledJobIsIgnored() {
        StudioJob job = job(blur());
        job.setSourceKey("studio/uploads/7/gone.mp4");
        job.setStatus(StudioJobStatus.CANCELLED);

        worker.process(job);

        assertThat(job.getError()).isNull();
        verify(notifier, never()).finished(any(), any(), any());
    }

    @Test
    void brokenWorkDirFailsJob() throws IOException {
        Path file = dir.resolve("not-a-dir");
        Files.writeString(file, "x");
        properties.setWorkDir(file.toString());
        worker = newWorker();
        StudioJob job = job(blur());

        worker.process(job);

        assertThat(job.getStatus()).isEqualTo(StudioJobStatus.FAILED);
        verify(storage, never()).download(any(), any());
    }

    // ───────────────────────── очередь ─────────────────────────

    @Test
    void claimTakesNextQueuedJob() {
        StudioJob job = job(blur());
        job.setStatus(StudioJobStatus.QUEUED);
        job.setProgress(40);
        when(jobs.lockNextQueued()).thenReturn(Optional.of(job));

        Optional<StudioJob> claimed = worker.claim();

        assertThat(claimed).containsSame(job);
        assertThat(job.getStatus()).isEqualTo(StudioJobStatus.RUNNING);
        assertThat(job.getAttempts()).isEqualTo(2);
        assertThat(job.getProgress()).isZero();
        assertThat(job.getStartedAt()).isNotNull();
        assertThat(job.getHeartbeatAt()).isNotNull();
    }

    @Test
    void drainProcessesQueueUntilEmpty() {
        StudioJob job = job(blur());
        job.setStatus(StudioJobStatus.QUEUED);
        when(jobs.lockNextQueued()).thenReturn(Optional.of(job), Optional.empty());

        ReflectionTestUtils.invokeMethod(worker, "drain");

        assertThat(job.getStatus()).isEqualTo(StudioJobStatus.DONE);
    }

    @Test
    void drainSurvivesDatabaseErrors() {
        when(jobs.lockNextQueued()).thenThrow(new IllegalStateException("db down"));

        ReflectionTestUtils.invokeMethod(worker, "drain");

        verify(jobs).lockNextQueued();
    }

    @Test
    void heartbeatOnlyForCurrentJob() {
        ReflectionTestUtils.invokeMethod(worker, "beat");
        verify(jobs, never()).heartbeat(any(), any());

        UUID id = UUID.randomUUID();
        ReflectionTestUtils.setField(worker, "current", id);
        ReflectionTestUtils.invokeMethod(worker, "beat");
        verify(jobs).heartbeat(eq(id), any());

        when(jobs.heartbeat(any(), any())).thenThrow(new IllegalStateException("db down"));
        ReflectionTestUtils.invokeMethod(worker, "beat");
    }

    @Test
    void staleJobsAreRequeuedThenFailed() {
        StudioJob retry = job(blur());
        retry.setAttempts(1);
        StudioSettings keep = blur();
        keep.setKeepSource(true);
        StudioJob dead = job(keep);
        dead.setAttempts(StudioRenderWorker.MAX_ATTEMPTS);
        StudioJob deadNoKeep = job(blur());
        deadNoKeep.setAttempts(StudioRenderWorker.MAX_ATTEMPTS);
        when(jobs.findStale(any())).thenReturn(List.of(retry, dead, deadNoKeep));
        when(notifier.progressOf(dead)).thenReturn(progress);

        worker.recoverStale();

        verify(jobs).requeue(retry.getId());
        assertThat(retry.getStatus()).isEqualTo(StudioJobStatus.RUNNING);
        assertThat(dead.getStatus()).isEqualTo(StudioJobStatus.FAILED);
        assertThat(dead.getError()).contains("прервалась");
        assertThat(dead.getInputsUntil()).isNotNull();
        assertThat(deadNoKeep.getInputsUntil()).isNull();
        verify(notifier).finished(dead, null, progress);
        verify(notifier).finished(deadNoKeep, null, null);
    }

    @Test
    void staleCheckSurvivesDatabaseErrors() {
        when(jobs.findStale(any())).thenThrow(new IllegalStateException("db down"));

        worker.recoverStale();

        verify(notifier, never()).finished(any(), any(), any());
    }

    // ───────────────────────── запуск и остановка ─────────────────────────

    @Test
    void disabledWorkerDoesNotStart() {
        properties.setWorkerEnabled(false);

        worker.start();

        verify(health, never()).available();
    }

    @Test
    void workerWithoutFfmpegDoesNotStart() {
        when(health.available()).thenReturn(false);

        worker.start();

        verify(health).available();
        verify(jobs, never()).lockNextQueued();
    }

    @Test
    void startedWorkerStopsCleanly() {
        when(health.available()).thenReturn(true);

        worker.start();
        worker.stop();

        assertThat((Boolean) ReflectionTestUtils.getField(worker, "stopping")).isTrue();
        worker = null;
    }

    @Test
    void stopWhenInterruptedShutsDownAtOnce() throws InterruptedException {
        // В потоке рендера идёт «сборка», а поток остановки прерван — ждать не будем
        ScheduledExecutorService executor = (ScheduledExecutorService) ReflectionTestUtils.getField(worker, "executor");
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        executor.execute(() -> {
            running.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException e) {
                finished.countDown();
            }
        });
        running.await();
        Thread.currentThread().interrupt();
        try {
            worker.stop();
            assertThat(Thread.interrupted()).isTrue();
            assertThat(finished.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(executor.isShutdown()).isTrue();
        } finally {
            Thread.interrupted();
            worker = null;
        }
    }
}

package ru.trafficmarkering.service.studio.telegram;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import ru.trafficmarkering.config.StudioProperties;
import ru.trafficmarkering.model.studio.StudioJob;
import ru.trafficmarkering.model.studio.StudioJobOrigin;
import ru.trafficmarkering.model.studio.StudioJobStatus;
import ru.trafficmarkering.model.studio.StudioProfile;
import ru.trafficmarkering.repository.StudioProfileRepository;
import ru.trafficmarkering.service.storage.FileStorage;
import ru.trafficmarkering.service.studio.StudioException;
import ru.trafficmarkering.service.studio.StudioService;
import ru.trafficmarkering.service.studio.StudioSettings;
import ru.trafficmarkering.service.studio.StudioStorage;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Доставка готовых роликов и ошибок в чат, прогресс сборки */
class StudioNotifierDeliveryTest {

    private final TelegramClient client = mock(TelegramClient.class);
    private final FileStorage fileStorage = mock(FileStorage.class);
    private final StudioStorage storage = mock(StudioStorage.class);
    private final StudioService studio = mock(StudioService.class);
    private final StudioProfileRepository profiles = mock(StudioProfileRepository.class);
    private final StudioProperties properties = new StudioProperties();
    private final StudioNotifier notifier = new StudioNotifier(client, properties, fileStorage, storage, studio, profiles);

    @BeforeEach
    void setUp() {
        when(client.enabled()).thenReturn(true);
        when(studio.settingsOf(any())).thenReturn(new StudioSettings());
        when(fileStorage.presignedUrl(anyString(), anyString(), anyBoolean())).thenReturn("https://s/x");
    }

    /** Задача из чата: ответ уходит туда же, в ответ на исходное сообщение */
    private StudioJob chatJob(StudioJobStatus status) {
        return StudioJob.builder().id(UUID.randomUUID()).userId(7L).origin(StudioJobOrigin.TELEGRAM)
                .telegramChatId(555L).telegramReplyTo(10L).status(status).filename("clip <1>.mp4")
                .resultKey("r/x.mp4").resultSize(1000L).build();
    }

    @Test
    void doneJobIsSentAsVideoFileWithPresetAndDownloadLink() {
        StudioJob job = chatJob(StudioJobStatus.DONE);
        job.setPreset("ember");
        Path file = Path.of("result.mp4");

        notifier.finished(job, file);

        ArgumentCaptor<String> caption = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object> markup = ArgumentCaptor.forClass(Object.class);
        verify(client).sendVideo(eq(555L), eq(file), eq("clip _1_-offer.mp4"), caption.capture(), markup.capture(), eq(10L));
        assertThat(caption.getValue()).contains("Готово: <b>clip &lt;1&gt;.mp4</b>", "Фон: Эмбер", "Файл хранится 48 ч.");
        assertThat(TelegramAuthBotTest.buttons(markup.getValue())).containsExactly("Скачать MP4|https://s/x");
        verify(client, never()).sendMessage(anyLong(), anyString(), any(), any());
    }

    @Test
    void rejectedFileFallsBackToLink() {
        StudioJob job = chatJob(StudioJobStatus.DONE);
        when(client.sendVideo(anyLong(), any(), anyString(), anyString(), any(), any()))
                .thenThrow(new TelegramClient.TelegramException(413, "Request Entity Too Large"));

        notifier.finished(job, Path.of("result.mp4"));

        verify(client).sendMessage(eq(555L), contains("скачайте по ссылке"), any(), eq(10L));
    }

    @Test
    void oversizedResultGoesAsLinkWithoutUpload() {
        StudioJob job = chatJob(StudioJobStatus.DONE);
        job.setResultSize(properties.telegramOutgoingLimit() + 1);

        notifier.finished(job, Path.of("result.mp4"));

        verify(client, never()).sendVideo(anyLong(), any(), anyString(), anyString(), any(), any());
        verify(client).sendMessage(eq(555L), contains("Telegram не принимает такой большой файл"), any(), eq(10L));
    }

    @Test
    void failedJobWithInputsOffersRetry() {
        StudioJob job = chatJob(StudioJobStatus.FAILED);
        job.setError("ffmpeg <упал>");
        job.setInputsUntil(Instant.now().plusSeconds(3600));

        notifier.finished(job, null);

        ArgumentCaptor<Object> markup = ArgumentCaptor.forClass(Object.class);
        verify(client).sendMessage(eq(555L), contains("Не получилось собрать <b>clip &lt;1&gt;.mp4</b>.\nffmpeg &lt;упал&gt;"),
                markup.capture(), eq(10L));
        assertThat(TelegramAuthBotTest.buttons(markup.getValue())).containsExactly("Повторить|r:" + job.getId());
    }

    @Test
    void failedJobWithoutInputsHasNoButtons() {
        StudioJob job = chatJob(StudioJobStatus.FAILED);
        job.setError("ошибка");

        notifier.finished(job, null);

        verify(client).sendMessage(eq(555L), contains("Не получилось"), isNull(), eq(10L));
    }

    @Test
    void cancelledJobOnlyClosesProgress() throws Exception {
        StudioJob job = chatJob(StudioJobStatus.CANCELLED);
        when(client.sendMessage(eq(555L), contains("Собираю"), isNull(), eq(10L)))
                .thenReturn(new ObjectMapper().readTree("{\"message_id\":42}"));
        StudioNotifier.Progress progress = notifier.started(job);

        notifier.finished(job, null, progress);

        verify(client).tryEditMessage(eq(555L), eq(42L), contains("❌ Не собрано"));
        verify(client, never()).sendVideo(anyLong(), any(), anyString(), anyString(), any(), any());
    }

    @Test
    void telegramErrorOnDeliveryIsNotThrown() {
        StudioJob job = chatJob(StudioJobStatus.FAILED);
        when(client.sendMessage(anyLong(), anyString(), any(), any()))
                .thenThrow(new TelegramClient.TelegramException(403, "Forbidden: bot was blocked by the user"));

        notifier.finished(job, null);

        verify(client).sendMessage(eq(555L), anyString(), any(), eq(10L));
    }

    @Test
    void nothingIsSentWhenBotOff() {
        when(client.enabled()).thenReturn(false);
        StudioJob job = chatJob(StudioJobStatus.DONE);
        job.setProgressMessageId(42L);

        assertThat(notifier.started(job)).isNull();
        assertThat(notifier.progressOf(job)).isNull();
        notifier.finished(job, null);

        verify(client, never()).sendMessage(anyLong(), anyString(), any(), any());
    }

    @Test
    void jobWithoutOwnerOrLinkHasNoChat() {
        StudioJob job = StudioJob.builder().id(UUID.randomUUID()).status(StudioJobStatus.DONE).filename("a.mp4").build();

        assertThat(notifier.started(job)).isNull();
        assertThat(notifier.progressOf(job)).isNull();
        verifyNoInteractions(profiles);
    }

    @Test
    void progressOfNeedsStoredMessage() {
        StudioJob job = chatJob(StudioJobStatus.RUNNING);
        assertThat(notifier.progressOf(job)).isNull();

        job.setProgressMessageId(42L);
        assertThat(notifier.progressOf(job).messageId()).isEqualTo(42L);
    }

    @Test
    void startedSendsNewMessageWhenOldOneCannotBeEdited() throws Exception {
        StudioJob job = chatJob(StudioJobStatus.RUNNING);
        job.setProgressMessageId(42L);
        when(client.tryEditMessage(eq(555L), eq(42L), anyString())).thenReturn(false);
        when(client.sendMessage(eq(555L), contains("0%"), isNull(), eq(10L)))
                .thenReturn(new ObjectMapper().readTree("{\"message_id\":43}"));

        assertThat(notifier.started(job).messageId()).isEqualTo(43L);
    }

    @Test
    void startedWithoutMessageIdOrOnErrorGivesNoProgress() throws Exception {
        StudioJob job = chatJob(StudioJobStatus.RUNNING);
        when(client.sendMessage(anyLong(), anyString(), any(), any())).thenReturn(null);
        assertThat(notifier.started(job)).isNull();

        when(client.sendMessage(anyLong(), anyString(), any(), any())).thenReturn(new ObjectMapper().readTree("{}"));
        assertThat(notifier.started(job)).isNull();

        when(client.sendMessage(anyLong(), anyString(), any(), any()))
                .thenThrow(new TelegramClient.TelegramException(403, "Forbidden"));
        assertThat(notifier.started(job)).isNull();
    }

    @Test
    void progressIsEditedOnlyOnNoticeableStepAfterPause() {
        StudioNotifier.Progress progress = new StudioNotifier.Progress(client, 555L, 42L, "a.mp4");
        // как будто прошлый показ был давно
        ReflectionTestUtils.setField(progress, "shownAt", 0L);

        progress.update(3); // сдвиг меньше 5% — не правим
        verify(client, never()).tryEditMessage(anyLong(), anyLong(), anyString());

        progress.update(30);
        verify(client).tryEditMessage(555L, 42L, StudioNotifier.progressText("a.mp4", 30));

        progress.update(60); // только что правили — ждём 3 секунды
        verify(client, never()).tryEditMessage(eq(555L), eq(42L), contains("60%"));

        progress.cancelled("a <b>.mp4");
        verify(client).tryEditMessage(eq(555L), eq(42L), eq("⏹ Сборка отменена: <b>a &lt;b&gt;.mp4</b>"));
    }

    @Test
    void progressTextIsClamped() {
        assertThat(StudioNotifier.progressText("a", -5)).contains("░░░░░░░░░░ -5%");
        assertThat(StudioNotifier.progressText("a", 140)).contains("▓▓▓▓▓▓▓▓▓▓ 140%");
    }

    // ───────── «Прислать в чат» ─────────

    @Test
    void sendExistingDownloadsSmallFileAndSendsIt() {
        StudioJob job = chatJob(StudioJobStatus.DONE);
        AtomicReference<Path> downloaded = new AtomicReference<>();
        doAnswer(inv -> {
            downloaded.set(inv.getArgument(1));
            return null;
        }).when(storage).download(eq("r/x.mp4"), any());

        notifier.sendExisting(job, 777L);

        verify(client).sendVideo(eq(777L), eq(downloaded.get()), anyString(), anyString(), any(), isNull());
        // временный файл удалён
        assertThat(Files.exists(downloaded.get())).isFalse();
    }

    @Test
    void sendExistingLargeFileGoesAsLink() {
        StudioJob job = chatJob(StudioJobStatus.DONE);
        job.setResultSize(null);

        notifier.sendExisting(job, 777L);

        verify(storage, never()).download(anyString(), any());
        verify(client).sendMessage(eq(777L), contains("скачайте по ссылке"), any(), isNull());
    }

    @Test
    void sendExistingRefusesWhenBotOffOrFileNotReady() {
        StudioJob running = chatJob(StudioJobStatus.RUNNING);
        assertThatThrownBy(() -> notifier.sendExisting(running, 777L))
                .isInstanceOf(StudioException.class).hasMessageContaining("ещё не готов");

        StudioJob expired = chatJob(StudioJobStatus.DONE);
        expired.setResultKey(null);
        assertThatThrownBy(() -> notifier.sendExisting(expired, 777L))
                .isInstanceOf(StudioException.class).hasMessageContaining("уже удалён");

        when(client.enabled()).thenReturn(false);
        assertThatThrownBy(() -> notifier.sendExisting(chatJob(StudioJobStatus.DONE), 777L))
                .isInstanceOf(StudioException.class).hasMessageContaining("не подключён");
    }

    @Test
    void linkedTelegramFoundByProfile() {
        StudioJob job = StudioJob.builder().id(UUID.randomUUID()).userId(9L).status(StudioJobStatus.DONE)
                .filename("a.mp4").resultKey("r/a.mp4").resultSize(10L).build();
        when(profiles.findById(9L)).thenReturn(Optional.of(StudioProfile.builder().userId(9L).build()));

        // профиль есть, Telegram не привязан — слать некуда
        notifier.finished(job, null);
        verify(client, never()).sendMessage(anyLong(), anyString(), any(), any());
    }
}

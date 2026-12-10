package ru.trafficmarkering.service.studio;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Сборка команды FFmpeg и разбор ffprobe без настоящего FFmpeg: вместо него — скрипты {@link FakeFfmpeg}.
 * Проверяется граф фильтров, входы, повтор под лимит размера, прогресс, отмена и ошибки.
 */
class StudioRendererCommandTest {

    @TempDir
    Path dir;

    private Path work;
    private FakeFfmpeg fake;
    private StudioRenderer renderer;
    private final List<Integer> progress = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        Assumptions.assumeTrue(FakeFfmpeg.supported(), "shell-скрипты вместо FFmpeg — только на Linux/macOS");
        work = Files.createDirectories(dir.resolve("work"));
        useFfmpeg(FakeFfmpeg.create(Files.createDirectories(dir.resolve("bin"))), 3600);
        FakeFfmpeg.video(work.resolve("video"), 640, 360, 4.0, true);
    }

    private void useFfmpeg(FakeFfmpeg ffmpeg, long timeout) {
        fake = ffmpeg;
        renderer = new StudioRenderer(fake.ffmpeg.toString(), fake.ffprobe.toString(), timeout);
    }

    private FakeFfmpeg newFake(int exitCode, long[] sizes, String tail) throws IOException {
        return FakeFfmpeg.create(Files.createDirectories(dir.resolve("bin2")), exitCode, sizes, tail);
    }

    private Path render(StudioSettings settings) {
        return render(settings, List.of(), null, false);
    }

    private Path render(StudioSettings settings, List<StudioCaptions.Cue> captions, Path preset, boolean admin) {
        return renderer.render(work, settings, captions, preset, admin, progress::add, () -> false);
    }

    private static StudioSettings settings() {
        return new StudioSettings();
    }

    // ───────────────────────── простая сборка ─────────────────────────

    @Test
    void plainRenderMovesResultAndReportsProgress() {
        StudioSettings s = settings();
        s.setFormat("vertical");

        Path out = render(s);

        assertThat(out).isEqualTo(work.resolve("offer.mp4")).exists();
        assertThat(work.resolve("render.mp4")).doesNotExist();
        assertThat(progress).containsExactly(12, 25);
        List<String> args = fake.lastArgs();
        assertThat(args).startsWith("-progress", "pipe:1", "-nostats", "-hide_banner")
                .containsSequence("-protocol_whitelist", "file", "-f", "mov")
                .containsSequence("-crf", "21", "-b:a", "128k")
                .containsSequence("-map", "[out]", "-map", "[mainaudio]")
                .doesNotContain("-ss", "-stream_loop")
                .endsWith(work.resolve("render.mp4").toString());
        assertThat(fake.lastGraph()).contains("[main]null[out]")
                .contains("[0:1]asetpts=PTS-STARTPTS,aresample=48000")
                .contains("scale=1080:1920:force_original_aspect_ratio=decrease");
        assertThat(fake.probeArgs()).containsSequence("-v", "error", "-protocol_whitelist", "file", "-f", "mov",
                "-show_streams", "-show_format", "-of", "json");
    }

    @Test
    void trimmedMutedSourceGetsSeekAndSilentTrack() {
        StudioSettings s = settings();
        s.setSourceStart(1);
        s.setSourceEnd(3.0);
        s.setSourceVolume(0);
        s.setBackground("color");
        s.setColor("#FF0000");

        render(s);

        assertThat(fake.lastArgs()).containsSequence("-ss", "1.000000").containsSequence("-t", "2.000000");
        assertThat(fake.lastGraph()).startsWith("anullsrc=r=48000:cl=stereo,atrim=duration=2.000")
                .contains("color=c=0xFF0000:s=640x360");
    }

    @Test
    void quieterSourceGetsVolumeFilter() {
        StudioSettings s = settings();
        s.setSourceVolume(50);
        s.setBackground("blur");

        render(s);

        assertThat(fake.lastGraph()).contains(",volume=0.5000[mainaudio]").contains("gblur=sigma=24");
    }

    // ───────────────────────── баннер ─────────────────────────

    @Test
    void stripBannerWithLoopedSoundIsMixedIn() {
        FakeFfmpeg.video(work.resolve("banner"), 300, 100, 3.0, true);
        StudioSettings s = settings();
        s.setMode("strip");
        s.setPlace("top");
        s.setBannerAudio(true);
        s.setBannerLoop(true);
        s.setGreen(true);
        s.setOpacity(50);

        render(s);

        assertThat(fake.lastArgs()).containsSequence("-stream_loop", "-1")
                .containsSequence("-map", "[outaudio]");
        assertThat(fake.lastGraph())
                .contains("[main]pad=640:360:0:72:color=0x1B1D1C[strip]")
                .contains("colorkey=0x00FF00:0.25:0.12")
                .contains("colorchannelmixer=aa=0.50")
                .contains("overlay=(W-w)/2:0+(72-h)/2")
                .contains("volume=0.65,adelay=0:all=1[banneraudio]")
                .contains("amix=inputs=2");
    }

    @Test
    void stripAtBottomWithSilentPicture() {
        FakeFfmpeg.png(work.resolve("banner"), 300, 100);
        StudioSettings s = settings();
        s.setMode("strip");
        s.setSize(30.0);

        render(s);

        assertThat(fake.lastGraph()).contains("[main]pad=640:360:0:0:").contains("overlay=(W-w)/2:252+(108-h)/2")
                .doesNotContain("amix");
        assertThat(fake.lastArgs()).containsSequence("-map", "[mainaudio]").containsSequence("-f", "png_pipe");
    }

    @Test
    void overlayBannerPositionDimAndDucking() {
        FakeFfmpeg.video(work.resolve("banner"), 300, 100, 3.0, true);
        StudioSettings s = settings();
        s.setMode("overlay");
        s.setAlign("left");
        s.setPlace("top");
        s.setStart(1.0);
        s.setDuration(2.0);
        s.setOverlayDim(30);
        s.setOverlayDuck(50);
        s.setBannerAudio(true);

        render(s);

        String active = "gte(t,1.00000)*lt(t,3.00000)";
        assertThat(fake.lastGraph())
                .contains(",volume=0.5000:enable='" + active + "'[mainaudio]")
                .contains("drawbox=x=0:y=0:w=iw:h=ih:color=black@0.3000:t=fill:enable='" + active + "'[dimmed]")
                .contains("tpad=stop_mode=clone:stop_duration=2.000,setpts=PTS+1.00000/TB[banner]")
                .contains("[dimmed][banner]overlay=(W-w)*0.06:(H-h)*0.06:enable='" + active + "'[out]")
                .contains("adelay=1000:all=1[banneraudio]");

        s.setAlign("right");
        s.setPlace("center");
        s.setOverlayDim(0);
        s.setOverlayDuck(0);
        s.setBannerAudio(null);
        render(s);
        assertThat(fake.lastGraph()).contains("[main][banner]overlay=(W-w)*0.94:(H-h)/2:").doesNotContain("drawbox")
                .doesNotContain("amix");

        s.setAlign("center");
        s.setPlace("bottom");
        s.setStart(null);
        s.setDuration(null);
        render(s);
        assertThat(fake.lastGraph()).contains("overlay=(W-w)/2:(H-h)*0.94:enable='gte(t,0.00000)*lt(t,4.00000)'");

        s.setBannerX(25.0);
        s.setBannerY(75.0);
        render(s);
        assertThat(fake.lastGraph()).contains("overlay='max(0,min(W-w,W*0.25000-w/2))':'max(0,min(H-h,H*0.75000-h/2))'");
    }

    @Test
    void overlayMustStartBeforeVideoEnds() {
        FakeFfmpeg.png(work.resolve("banner"), 300, 100);
        StudioSettings s = settings();
        s.setMode("overlay");
        s.setStart(4.0);

        assertThatThrownBy(() -> render(s)).isInstanceOf(StudioException.class).hasMessageContaining("до конца видео");
        assertThat(fake.calls()).isZero();
    }

    @Test
    void pauseInsertSplitsVideoInTheMiddle() {
        FakeFfmpeg.video(work.resolve("banner"), 320, 240, 3.0, true);
        StudioSettings s = settings();
        s.setMode("pause");
        s.setStart(2.0);

        render(s);

        assertThat(fake.lastGraph())
                .contains("[v1]trim=end=2.00000")
                .contains("[a2]atrim=start=2.00000")
                .contains("[first][afirst][ad][adaudio][last][alast]concat=n=3:v=1:a=1[out][outaudio]")
                .contains("[1:1]asetpts=PTS-STARTPTS");
        assertThat(fake.lastArgs()).containsSequence("-map", "[outaudio]").containsSequence("-t", "7.000");
    }

    @Test
    void pauseAtEdgesUsesTwoPartConcat() {
        FakeFfmpeg.png(work.resolve("banner"), 320, 240);
        StudioSettings s = settings();
        s.setMode("pause");
        s.setStart(0.0);

        render(s);
        // картинка без звука: пауза 5 с по умолчанию и тишина
        assertThat(fake.lastGraph()).contains("[ad][adaudio][main][mainaudio]concat=n=2")
                .contains("anullsrc=r=48000:cl=stereo,atrim=duration=5.000[adaudio]");

        s.setStart(4.0);
        render(s);
        assertThat(fake.lastGraph()).contains("[main][mainaudio][ad][adaudio]concat=n=2");

        s.setStart(null);
        s.setDuration(1.5);
        render(s);
        assertThat(fake.lastGraph()).contains("[v1]trim=end=2.00000");
        assertThat(fake.lastArgs()).containsSequence("-t", "5.500");

        s.setStart(5.0);
        assertThatThrownBy(() -> render(s)).hasMessageContaining("за пределы видео");
    }

    @Test
    void longPauseBannerIsCutForUsersButNotForAdmins() {
        FakeFfmpeg.video(work.resolve("banner"), 320, 240, 40.0, false);
        StudioSettings s = settings();
        s.setMode("pause");

        render(s);
        assertThat(fake.lastArgs()).containsSequence("-t", "34.000");

        render(s, List.of(), null, true);
        assertThat(fake.lastArgs()).containsSequence("-t", "44.000");
    }

    // ───────────────────────── фон ─────────────────────────

    @Test
    void presetBackgroundWithCircleCrop() {
        Path preset = FakeFfmpeg.media(work.resolve("preset.jpg"), FakeFfmpeg.JPEG, FakeFfmpeg.probe(1080, 1920, null, false));
        StudioSettings s = settings();
        s.setFormat("square");
        s.setQuality("720");
        s.setBackground("preset");
        s.setShape("circle");
        s.setScale(50);

        render(s, List.of(), preset, false);

        assertThat(fake.lastArgs()).containsSequence("-f", "jpeg_pipe", "-i", preset.toString())
                .doesNotContain("-stream_loop");
        assertThat(fake.lastGraph())
                .contains("[matte][fill]overlay=0:0:repeatlast=1[base]")
                .contains("color=white:s=360x360")
                .contains("[crop][mask]alphamerge[fitted]")
                .contains("[base][fitted]overlay=(W-w)/2:(H-h)/2:repeatlast=1[main]");
    }

    @Test
    void fileBackgroundIsLoopedAndCovered() {
        FakeFfmpeg.video(work.resolve("background"), 1920, 1080, 2.0, false);
        StudioSettings s = settings();
        s.setFormat("horizontal");
        s.setBackground("file");

        render(s);

        assertThat(fake.lastArgs()).containsSequence("-stream_loop", "-1", "-threads", "2");
        assertThat(fake.lastGraph()).contains("[1:0]setpts=PTS-STARTPTS,fps=30,crop=").contains("scale=1920:1080");
    }

    @Test
    void splitScreenStacksBothVideosAndCaptionsMainPart() throws IOException {
        FakeFfmpeg.video(work.resolve("background"), 640, 360, 5.0, true);
        StudioSettings s = settings();
        s.setFormat("vertical");
        s.setBackground("file");
        s.setSplitPlace("bottom");
        s.setSplitFit("fit");

        render(s, List.of(new StudioCaptions.Cue(0, 2.0, "Привет")), null, false);

        assertThat(fake.lastGraph())
                .contains(",pad=1080:1152:(ow-iw)/2:(oh-ih)/2:color=0x101111")
                .contains("[auxiliary][primary]vstack=inputs=2:shortest=1[main]")
                .contains("[out]ass=captions.ass[captioned]");
        assertThat(fake.lastArgs()).containsSequence("-map", "[captioned]");
        assertThat(Files.readString(work.resolve("captions.ass"))).contains("Dialogue: 0,0:00:00.00,0:00:02.00");

        s.setSplitPlace("top");
        s.setSplitFit("fill");
        render(s);
        assertThat(fake.lastGraph()).contains("[primary][auxiliary]vstack");
    }

    @Test
    void splitScreenNeedsSecondVideo() {
        StudioSettings s = settings();
        s.setSplitPlace("top");
        s.setBackground("blur");
        assertThatThrownBy(() -> render(s)).hasMessageContaining("второе видео");

        FakeFfmpeg.png(work.resolve("background"), 640, 360);
        s.setBackground("file");
        assertThatThrownBy(() -> render(s)).hasMessageContaining("второе видео");
    }

    @Test
    void sourceClockCaptionsAreRetimedAroundPause() throws IOException {
        FakeFfmpeg.png(work.resolve("banner"), 320, 240);
        StudioSettings s = settings();
        s.setMode("pause");
        s.setStart(1.0);
        s.setDuration(2.0);
        s.setCaptionClock("source");
        s.setSourceStart(0.5);

        render(s, List.of(new StudioCaptions.Cue(1.0, 2.0, "фраза")), null, false);

        // 1..1,5 с исходника — до паузы, 1,5..2 — после паузы в 2 с
        assertThat(Files.readString(work.resolve("captions.ass")))
                .contains("Dialogue: 0,0:00:00.50,0:00:01.00")
                .contains("Dialogue: 0,0:00:03.00,0:00:03.50");
    }

    // ───────────────────────── лимит размера и ошибки FFmpeg ─────────────────────────

    @Test
    void sizeLimitRetriesWithLowerBitrate() throws IOException {
        useFfmpeg(newFake(0, new long[]{10_000_001, 1000}, ""), 3600);
        StudioSettings s = settings();
        s.setSizeLimit(10);
        s.setBackground("blur");

        render(s);

        assertThat(fake.calls()).isEqualTo(2);
        assertThat(fake.args(1)).containsSequence("-b:v", "17936k", "-maxrate", "17936k", "-bufsize", "35872k", "-b:a", "64k");
        int retried = Integer.parseInt(fake.args(2).get(fake.args(2).indexOf("-b:v") + 1).replace("k", ""));
        assertThat(retried).isLessThan(17936).isGreaterThan(80);
        assertThat(progress).containsExactly(9, 19, 81, 84);
    }

    @Test
    void sizeLimitFailsWhenSecondAttemptIsStillTooBig() throws IOException {
        useFfmpeg(newFake(0, new long[]{25_000_001}, ""), 3600);
        StudioSettings s = settings();
        s.setSizeLimit(25);
        s.setBackground("blur");

        assertThatThrownBy(() -> render(s)).hasMessageContaining("не поместилось");
        assertThat(fake.calls()).isEqualTo(2);
        assertThat(fake.args(1)).containsSequence("-b:a", "96k");
    }

    @Test
    void sizeLimitGivesUpWhenBitrateWouldBeTooLow() throws IOException {
        useFfmpeg(newFake(0, new long[]{12_100_000}, ""), 3600);
        FakeFfmpeg.video(work.resolve("video"), 640, 360, 400.0, true);
        StudioSettings s = settings();
        s.setSizeLimit(10);
        s.setBackground("blur");

        assertThatThrownBy(() -> render(s, List.of(), null, true)).hasMessageContaining("не поместилось");
        assertThat(fake.calls()).isEqualTo(1);
    }

    @Test
    void tooLongVideoForSizeLimitIsRejectedBeforeEncoding() {
        FakeFfmpeg.video(work.resolve("video"), 640, 360, 1200.0, true);
        StudioSettings s = settings();
        s.setSizeLimit(10);
        s.setBackground("blur");

        assertThatThrownBy(() -> render(s, List.of(), null, true)).hasMessageContaining("слишком длинный");
        assertThat(fake.calls()).isZero();
    }

    @Test
    void emptyOutputIsAnError() throws IOException {
        useFfmpeg(newFake(0, new long[]{0}, ""), 3600);
        StudioSettings s = settings();
        s.setBackground("blur");

        assertThatThrownBy(() -> render(s)).hasMessageContaining("пустой файл");
        assertThat(work.resolve("render.mp4")).doesNotExist();
    }

    @Test
    void ffmpegFailureIsReported() throws IOException {
        useFfmpeg(newFake(1, new long[]{1000}, ""), 3600);
        StudioSettings s = settings();
        s.setBackground("blur");

        assertThatThrownBy(() -> render(s)).hasMessageContaining("Не удалось собрать видео");
        assertThat(work.resolve("offer.mp4")).doesNotExist();
    }

    @Test
    void usersHitRenderTimeoutAdminsDoNot() throws IOException {
        useFfmpeg(newFake(0, new long[]{1000}, ""), 0);
        StudioSettings s = settings();
        s.setBackground("blur");

        assertThatThrownBy(() -> render(s)).hasMessageContaining("слишком много времени");
        assertThat(render(s, List.of(), null, true)).exists();
    }

    @Test
    void cancellationStopsEncoding() {
        StudioSettings s = settings();
        s.setBackground("blur");

        assertThatThrownBy(() -> renderer.render(work, s, List.of(), null, false, p -> { }, () -> true))
                .isInstanceOf(StudioRenderer.CancelledException.class)
                .hasMessage("cancelled");
    }

    @Test
    void interruptedWorkerCancelsEncoding() throws IOException {
        // ffmpeg закрывает вывод и «висит»: поток воркера прерван — сборка отменяется, процесс убивается
        useFfmpeg(newFake(0, new long[]{1000}, "exec 1>&-; exec sleep 30"), 3600);
        StudioSettings s = settings();
        s.setBackground("blur");
        try {
            assertThatThrownBy(() -> renderer.render(work, s, List.of(), null, false,
                    p -> Thread.currentThread().interrupt(), () -> false))
                    .isInstanceOf(StudioRenderer.CancelledException.class);
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void hangingFfmpegIsKilledAfterTimeout() throws IOException {
        // вывод закрыт, процесс не завершается: ждём не дольше лимита (1 с) и сообщаем о таймауте
        useFfmpeg(newFake(0, new long[]{1000}, "exec 1>&-; exec sleep 30"), 1);
        StudioSettings s = settings();
        s.setBackground("blur");

        assertThatThrownBy(() -> render(s)).hasMessageContaining("слишком много времени");
    }

    @Test
    void captionsFileThatCannotBeWrittenIsInternalError() throws IOException {
        Files.createDirectories(work.resolve("captions.ass").resolve("busy"));
        StudioSettings s = settings();
        s.setBackground("blur");

        assertThatThrownBy(() -> render(s, List.of(new StudioCaptions.Cue(0, 1.0, "фраза")), null, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("captions write failed");
    }

    @Test
    void resultThatCannotBeMovedIsInternalError() throws IOException {
        Files.createDirectories(work.resolve("offer.mp4").resolve("busy"));
        StudioSettings s = settings();
        s.setBackground("blur");

        assertThatThrownBy(() -> render(s)).isInstanceOf(IllegalStateException.class).hasMessage("render move failed");
        assertThat(work.resolve("render.mp4")).doesNotExist();
    }

    // ───────────────────────── ffprobe ─────────────────────────

    @Test
    void inspectReadsStreamsAndRotation() {
        Path file = FakeFfmpeg.media(work.resolve("rotated"), FakeFfmpeg.MP4, """
                {"streams":[
                  {"index":0,"codec_type":"video","disposition":{"attached_pic":1},"width":100,"height":100},
                  {"index":1,"codec_type":"audio"},
                  {"index":2,"codec_type":"video","width":640,"height":360,
                   "side_data_list":[{"displaymatrix":"x"},{"rotation":-90}]},
                  {"index":3,"codec_type":"audio"}
                ],"format":{"duration":"3.5"}}""");

        StudioRenderer.Media media = renderer.inspect(file, true, false, true);

        assertThat(media.video()).isEqualTo(2);
        assertThat(media.audio()).isEqualTo(1);
        assertThat(media.width()).isEqualTo(360);
        assertThat(media.height()).isEqualTo(640);
        assertThat(media.seconds()).isEqualTo(3.5);
        assertThat(media.image()).isFalse();
    }

    @Test
    void inspectRecognisesPictures() {
        Path webp = FakeFfmpeg.media(work.resolve("pic.webp"), FakeFfmpeg.WEBP, FakeFfmpeg.probe(200, 100, null, false));
        StudioRenderer.Media media = renderer.inspect(webp, false, false, true);
        assertThat(media.format()).isEqualTo("webp_pipe");
        assertThat(media.image()).isTrue();
        assertThat(media.seconds()).isZero();

        assertThatThrownBy(() -> renderer.inspect(webp, true, false, true)).hasMessageContaining("Первым файлом");

        Path mkv = FakeFfmpeg.media(work.resolve("clip.mkv"), FakeFfmpeg.MKV, FakeFfmpeg.probe(200, 100, 2.0, false));
        assertThat(renderer.inspect(mkv, true, false, true).format()).isEqualTo("matroska");
    }

    @Test
    void inspectRejectsUnreadableFiles() {
        Path noProbe = FakeFfmpeg.media(work.resolve("broken"), FakeFfmpeg.MP4, null);
        assertThatThrownBy(() -> renderer.inspect(noProbe, true, false, true)).hasMessageContaining("не удалось прочитать");

        Path audioOnly = FakeFfmpeg.media(work.resolve("audio"), FakeFfmpeg.MP4,
                "{\"streams\":[{\"index\":0,\"codec_type\":\"audio\"}]}");
        assertThatThrownBy(() -> renderer.inspect(audioOnly, true, false, true)).hasMessageContaining("не удалось прочитать");

        Path noDuration = FakeFfmpeg.media(work.resolve("nodur"), FakeFfmpeg.MP4, FakeFfmpeg.probe(640, 360, null, false));
        assertThatThrownBy(() -> renderer.inspect(noDuration, true, false, true)).hasMessageContaining("не удалось прочитать");

        Path tiny = work.resolve("tiny");
        FakeFfmpeg.writeBytes(tiny, new byte[]{1, 2, 3});
        assertThatThrownBy(() -> renderer.inspect(tiny, true, false, true)).hasMessageContaining("MP4");
        assertThatThrownBy(() -> renderer.inspect(work.resolve("missing"), true, false, true)).hasMessageContaining("MP4");
    }

    @Test
    void inspectChecksFrameSizeAndDuration() {
        Path small = FakeFfmpeg.video(work.resolve("small"), 10, 360, 4.0, false);
        assertThatThrownBy(() -> renderer.inspect(small, true, false, true)).hasMessageContaining("от 16 до 4096");
        Path huge = FakeFfmpeg.video(work.resolve("huge"), 5000, 360, 4.0, false);
        assertThatThrownBy(() -> renderer.inspect(huge, true, false, true)).hasMessageContaining("от 16 до 4096");

        Path flash = FakeFfmpeg.video(work.resolve("flash"), 640, 360, 0.2, false);
        assertThatThrownBy(() -> renderer.inspect(flash, true, false, true)).hasMessageContaining("не меньше 0,5");

        Path longer = FakeFfmpeg.video(work.resolve("long"), 640, 360, 200.0, false);
        assertThatThrownBy(() -> renderer.inspect(longer, true, false, true)).hasMessageContaining("от 0,5 до 120");
        assertThat(renderer.inspect(longer, true, true, true).seconds()).isEqualTo(200.0);
        assertThat(renderer.inspect(longer, true, false, false).audio()).isNull();
    }

    @Test
    void geometryHelpers() {
        assertThat(StudioRenderer.even(1.0)).isEqualTo(2);
        assertThat(StudioRenderer.even(101.7)).isEqualTo(100);
        StudioSettings s = settings();
        s.setFormat("portrait");
        assertThat(StudioRenderer.outputSize(new StudioRenderer.Media(Path.of("x"), "mov", 0, null, 100, 100, 1), s))
                .containsExactly(1080, 1350);
        s.setFormat("horizontal");
        s.setQuality("720");
        assertThat(StudioRenderer.outputSize(new StudioRenderer.Media(Path.of("x"), "mov", 0, null, 100, 100, 1), s))
                .containsExactly(1280, 720);
        assertThatThrownBy(() -> StudioRenderer.splitGeometry(3, s)).hasMessageContaining("более высокий");
        assertThat(StudioRenderer.progressPercent("out_time=bad", 10)).isNull();
        assertThat(StudioRenderer.progressPercent("no equals sign", 10)).isNull();
        assertThat(StudioRenderer.progressPercent("out_time_us=-5", 10)).isZero();
        assertThatThrownBy(() -> StudioRenderer.sourceSegment(10, 9.8, null, false)).hasMessageContaining("0,5 секунды");
    }
}

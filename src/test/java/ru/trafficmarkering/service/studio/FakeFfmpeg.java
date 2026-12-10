package ru.trafficmarkering.service.studio;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Locale;

/**
 * Поддельные ffmpeg и ffprobe — shell-скрипты во временной папке. Настоящий FFmpeg не нужен (на CI его нет):
 * ffprobe отдаёт JSON из файла «имя.json» рядом с входным файлом, ffmpeg пишет аргументы в лог,
 * печатает строки прогресса и создаёт выходной файл заданного размера.
 */
final class FakeFfmpeg {

    /** Заголовок MP4: бокс ftyp — StudioRenderer.fileFormat примет файл за mov */
    static final byte[] MP4 = {0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'm', 'p', '4', '2', 0, 0, 0, 0};
    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D, 'I', 'H', 'D', 'R'};
    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0, 0x10, 'J', 'F', 'I', 'F', 0, 1, 1, 0, 0, 1};
    static final byte[] WEBP = {'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P', 'V', 'P', '8', ' '};
    static final byte[] MKV = {0x1A, 0x45, (byte) 0xDF, (byte) 0xA3, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};

    final Path bin;
    final Path ffmpeg;
    final Path ffprobe;

    private FakeFfmpeg(Path bin) {
        this.bin = bin;
        this.ffmpeg = bin.resolve("ffmpeg");
        this.ffprobe = bin.resolve("ffprobe");
    }

    static boolean supported() {
        return !System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /** ffmpeg с выходом 0, файл 1000 байт при каждом запуске */
    static FakeFfmpeg create(Path bin) {
        return create(bin, 0, new long[]{1000}, "");
    }

    /**
     * @param exitCode код выхода ffmpeg
     * @param sizes    размер выходного файла на первом, втором… запуске (последний — для остальных)
     * @param tail     команды shell после вывода прогресса и записи файла (до exit)
     */
    static FakeFfmpeg create(Path bin, int exitCode, long[] sizes, String tail) {
        FakeFfmpeg fake = new FakeFfmpeg(bin);
        String dir = bin.toAbsolutePath().toString();
        StringBuilder cases = new StringBuilder();
        for (int i = 0; i < sizes.length; i++) {
            cases.append(i == sizes.length - 1 ? "*" : String.valueOf(i + 1)).append(") size=").append(sizes[i]).append(";; ");
        }
        write(fake.ffmpeg, """
                #!/bin/sh
                for a; do last="$a"; done
                n=$(cat "%1$s/count" 2>/dev/null || echo 0)
                n=$((n+1))
                echo "$n" > "%1$s/count"
                printf '%%s\\n' "$@" > "%1$s/call-$n.args"
                echo "frame=1"
                echo "out_time_us=500000"
                echo "out_time=00:00:01.000000"
                echo "progress=end"
                case $n in %2$s esac
                head -c "$size" /dev/zero > "$last"
                %3$s
                exit %4$d
                """.formatted(dir, cases, tail, exitCode));
        write(fake.ffprobe, """
                #!/bin/sh
                for a; do last="$a"; done
                printf '%%s\\n' "$@" > "%1$s/ffprobe.args"
                if [ -f "$last.json" ]; then cat "$last.json"
                elif [ -f "%1$s/default.json" ]; then cat "%1$s/default.json"
                else exit 1
                fi
                """.formatted(dir));
        return fake;
    }

    /** Ответ ffprobe для файлов без своего «.json» (например, встроенного фона) */
    void defaultProbe(String json) {
        write(bin.resolve("default.json"), json);
    }

    int calls() {
        try {
            Path count = bin.resolve("count");
            return Files.exists(count) ? Integer.parseInt(Files.readString(count).strip()) : 0;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Аргументы n-го запуска ffmpeg (с 1) */
    List<String> args(int call) {
        try {
            return Files.readAllLines(bin.resolve("call-" + call + ".args"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    List<String> lastArgs() {
        return args(calls());
    }

    /** Граф фильтров последнего запуска */
    String lastGraph() {
        List<String> args = lastArgs();
        return args.get(args.indexOf("-filter_complex") + 1);
    }

    List<String> probeArgs() {
        try {
            return Files.readAllLines(bin.resolve("ffprobe.args"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ── Входные файлы ──

    /** Видео: заголовок MP4 и ответ ffprobe */
    static Path video(Path file, int width, int height, double seconds, boolean audio) {
        return media(file, MP4, probe(width, height, seconds, audio));
    }

    /** Картинка PNG */
    static Path png(Path file, int width, int height) {
        return media(file, PNG, probe(width, height, null, false));
    }

    static Path media(Path file, byte[] header, String probeJson) {
        writeBytes(file, header);
        if (probeJson != null) {
            write(file.resolveSibling(file.getFileName() + ".json"), probeJson);
        }
        return file;
    }

    /** JSON ffprobe: поток видео (index 0) и при audio — звук (index 1) */
    static String probe(int width, int height, Double seconds, boolean audio) {
        String duration = seconds == null ? "" : ",\"duration\":\"" + seconds + "\"";
        String sound = audio ? ",{\"index\":1,\"codec_type\":\"audio\"}" : "";
        return "{\"streams\":[{\"index\":0,\"codec_type\":\"video\",\"width\":" + width + ",\"height\":" + height
                + duration + "}" + sound + "],\"format\":{}}";
    }

    static void write(Path file, String text) {
        try {
            Files.writeString(file, text, StandardCharsets.UTF_8);
            if (text.startsWith("#!")) {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void writeBytes(Path file, byte[] data) {
        try {
            Files.write(file, data);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

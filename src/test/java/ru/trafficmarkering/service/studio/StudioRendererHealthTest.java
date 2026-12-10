package ru.trafficmarkering.service.studio;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.trafficmarkering.config.StudioProperties;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** Проверка FFmpeg на машине — на поддельных бинарниках, настоящий FFmpeg не нужен */
class StudioRendererHealthTest {

    @TempDir
    Path dir;

    private String binary(String name, int exitCode) {
        Path file = dir.resolve(name);
        FakeFfmpeg.write(file, "#!/bin/sh\nexit " + exitCode + "\n");
        return file.toString();
    }

    private static StudioProperties properties(String ffmpeg, String ffprobe) {
        StudioProperties properties = new StudioProperties();
        properties.setFfmpeg(ffmpeg);
        properties.setFfprobe(ffprobe);
        return properties;
    }

    @Test
    void availableWhenBothBinariesAnswerAndResultIsCached() {
        Assumptions.assumeTrue(FakeFfmpeg.supported());
        StudioProperties properties = properties(binary("ffmpeg", 0), binary("ffprobe", 0));
        StudioRendererHealth health = new StudioRendererHealth(properties);

        assertThat(health.available()).isTrue();
        properties.setFfmpeg(dir.resolve("missing").toString());
        assertThat(health.available()).isTrue();
    }

    @Test
    void unavailableWhenBinaryFails() {
        Assumptions.assumeTrue(FakeFfmpeg.supported());
        StudioRendererHealth health = new StudioRendererHealth(properties(binary("ffmpeg", 0), binary("ffprobe", 1)));

        assertThat(health.available()).isFalse();
    }

    @Test
    void unavailableWhenBinaryIsMissing() {
        StudioRendererHealth health = new StudioRendererHealth(
                properties(dir.resolve("no-ffmpeg").toString(), dir.resolve("no-ffprobe").toString()));

        assertThat(health.available()).isFalse();
        assertThat(health.available()).isFalse();
    }
}

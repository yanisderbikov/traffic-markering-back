package ru.trafficmarkering.service.storage.impl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** Подпись считается локально, в сеть не ходит */
class S3FileStorageTest {

    private final S3Presigner presigner = S3Presigner.builder()
            .region(Region.US_EAST_1)
            .endpointOverride(URI.create("http://localhost:9000"))
            .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test")))
            .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
            .build();
    private final S3FileStorage storage = storage();

    private S3FileStorage storage() {
        S3FileStorage storage = new S3FileStorage(presigner);
        ReflectionTestUtils.setField(storage, "bucket", "files");
        return storage;
    }

    @AfterEach
    void tearDown() {
        presigner.close();
    }

    @Test
    void pageUploadedAsMaterialIsNeverServedInline() {
        // Заказчик залил HTML под видом брифа и сохранил материал как PDF — креатору он скачивается, а не открывается
        String url = storage.presignedUrl("campaign-materials/3f1c2d4e.html", "Бриф", true);
        assertThat(url).contains("response-content-disposition=attachment").doesNotContain("response-content-type");

        String noExtension = storage.presignedUrl("campaign-materials/3f1c2d4e", "Бриф", true);
        assertThat(noExtension).contains("response-content-disposition=attachment");
    }

    @Test
    void inlineFileGetsSafeTypeFromItsExtension() {
        // Даже если объект лёг с Content-Type text/html, хранилище ответит application/pdf
        String url = storage.presignedUrl("campaign-materials/3f1c2d4e.pdf", "Бриф", true);
        assertThat(url).contains("response-content-disposition=inline")
                .contains("response-content-type=application%2Fpdf");

        assertThat(storage.presignedUrl("studio/results/x-1.mp4", "clip.mp4", true))
                .contains("response-content-type=video%2Fmp4");
        assertThat(storage.presignedUrl("studio/results/x-1.mp4", "clip.mp4", false))
                .contains("response-content-disposition=attachment").doesNotContain("response-content-type");
    }

    @Test
    void downloadLinkLivesRequestedTimeWithinSigV4Limit() {
        assertThat(storage.presignedUrl("studio/results/x-1.mp4", "clip.mp4", false, Duration.ofHours(48)))
                .contains("X-Amz-Expires=172800");
        assertThat(storage.presignedUrl("studio/results/x-1.mp4", "clip.mp4", false, Duration.ofDays(30)))
                .contains("X-Amz-Expires=604800");
        assertThat(storage.presignedUrl("studio/results/x-1.mp4", "clip.mp4", false))
                .contains("X-Amz-Expires=3600");
    }
}

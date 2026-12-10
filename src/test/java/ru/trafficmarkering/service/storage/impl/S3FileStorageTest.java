package ru.trafficmarkering.service.storage.impl;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import ru.trafficmarkering.service.storage.FileStorage;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** Подпись ссылок считается локально: настоящий S3Presigner с фиктивными ключами, в сеть ничего не уходит */
class S3FileStorageTest {

    private static S3Presigner presigner;
    private S3FileStorage storage;

    @BeforeAll
    static void createPresigner() {
        presigner = S3Presigner.builder()
                .region(Region.of("ru-central1"))
                .endpointOverride(URI.create("https://storage.example.test"))
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create("AKIDTEST", "secret")))
                .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build())
                .build();
    }

    @AfterAll
    static void closePresigner() {
        presigner.close();
    }

    @BeforeEach
    void setUp() {
        storage = new S3FileStorage(presigner);
        ReflectionTestUtils.setField(storage, "bucket", "files");
    }

    private static String decoded(String url) {
        return URLDecoder.decode(url, StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("Загрузка: ключ = префикс без лишних слэшей + UUID + расширение в нижнем регистре")
    void presignUploadBuildsKey() {
        FileStorage.PresignedUpload upload = storage.presignUpload("Photo.JPG", "image/jpeg", "/avatars/");

        assertThat(upload.key()).matches("avatars/[0-9a-f-]{36}\\.jpg");
        assertThat(upload.uploadUrl())
                .startsWith("https://storage.example.test/files/" + upload.key() + "?")
                .contains("X-Amz-Signature=")
                .contains("X-Amz-Expires=1800")
                .contains("content-type");
    }

    @Test
    @DisplayName("Без префикса и типа ключ лежит в корне, расширение отбрасывается, если оно странное")
    void presignUploadWithoutPrefixAndOddExtensions() {
        assertThat(storage.presignUpload("archive.tar.gz", null, null).key()).matches("[0-9a-f-]{36}\\.gz");
        assertThat(storage.presignUpload("noext", " ", "").key()).matches("[0-9a-f-]{36}");
        assertThat(storage.presignUpload("dot.", null, "x").key()).matches("x/[0-9a-f-]{36}");
        assertThat(storage.presignUpload(null, null, "x").key()).matches("x/[0-9a-f-]{36}");
        assertThat(storage.presignUpload("evil.ph p", null, "x").key()).matches("x/[0-9a-f-]{36}");
        assertThat(storage.presignUpload("long.abcdefghijk", null, "x").key()).matches("x/[0-9a-f-]{36}");
        assertThat(storage.presignUpload("file.jpg", null, "x").uploadUrl()).doesNotContain("content-type");
    }

    @Test
    @DisplayName("Ссылка на скачивание живёт час; пустой ключ — null")
    void presignedUrl() {
        assertThat(storage.presignedUrl("avatars/a.png"))
                .startsWith("https://storage.example.test/files/avatars/a.png?")
                .contains("X-Amz-Expires=3600");
        assertThat(storage.presignedUrl(null)).isNull();
        assertThat(storage.presignedUrl(" ")).isNull();
        assertThat(storage.presignedUrl(null, "a.png", true)).isNull();
        assertThat(storage.presignedUrl("", "a.png", false)).isNull();
    }

    @Test
    @DisplayName("Скачивание с именем: attachment или inline, имя в UTF-8")
    void presignedUrlWithDisposition() {
        String attachment = decoded(storage.presignedUrl("proofs/1.pdf", "Чек.pdf", false));
        assertThat(attachment).contains("response-content-disposition=attachment;")
                .contains("filename*=UTF-8''");

        String inline = decoded(storage.presignedUrl("proofs/1.pdf", null, true));
        assertThat(inline).contains("response-content-disposition=inline").doesNotContain("filename");

        String blankName = decoded(storage.presignedUrl("proofs/1.pdf", " ", true));
        assertThat(blankName).doesNotContain("filename");
    }
}

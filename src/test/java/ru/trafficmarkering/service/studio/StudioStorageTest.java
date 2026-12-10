package ru.trafficmarkering.service.studio;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Файлы студии в S3: скачивание, загрузка, head и удаление без падений */
class StudioStorageTest {

    @TempDir
    Path dir;

    private S3Client s3;
    private StudioStorage storage;

    @BeforeEach
    void setUp() {
        s3 = mock(S3Client.class);
        storage = new StudioStorage(s3);
        ReflectionTestUtils.setField(storage, "bucket", "files");
    }

    @Test
    void downloadReplacesTargetFile() throws Exception {
        Path target = dir.resolve("video");
        Files.writeString(target, "old");

        storage.download("studio/uploads/7/a.mp4", target);

        assertThat(target).doesNotExist();
        ArgumentCaptor<GetObjectRequest> request = ArgumentCaptor.forClass(GetObjectRequest.class);
        verify(s3).getObject(request.capture(), eq(target));
        assertThat(request.getValue().bucket()).isEqualTo("files");
        assertThat(request.getValue().key()).isEqualTo("studio/uploads/7/a.mp4");
    }

    @Test
    void downloadOfMissingObjectIsUserError() {
        when(s3.getObject(any(GetObjectRequest.class), any(Path.class)))
                .thenThrow(NoSuchKeyException.builder().message("no").build());

        assertThatThrownBy(() -> storage.download("gone", dir.resolve("video")))
                .isInstanceOf(StudioException.class)
                .hasMessageContaining("больше недоступен");
    }

    @Test
    void downloadIntoBusyFolderFails() throws Exception {
        Path busy = Files.createDirectories(dir.resolve("busy"));
        Files.writeString(busy.resolve("inside"), "x");

        assertThatThrownBy(() -> storage.download("key", busy))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("download failed: key");
    }

    @Test
    void uploadsFilesAndBytesWithContentType() throws Exception {
        Path file = dir.resolve("offer.mp4");
        Files.writeString(file, "video");

        storage.upload(file, "studio/results/a.mp4", "video/mp4");
        storage.upload(new byte[]{1, 2}, "studio/assets/7/a.png", "image/png");

        ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3, org.mockito.Mockito.times(2)).putObject(request.capture(), any(RequestBody.class));
        assertThat(request.getAllValues()).extracting(PutObjectRequest::key)
                .containsExactly("studio/results/a.mp4", "studio/assets/7/a.png");
        assertThat(request.getAllValues()).extracting(PutObjectRequest::contentType)
                .containsExactly("video/mp4", "image/png");
    }

    @Test
    void headReturnsEmptyForMissingObjects() {
        HeadObjectResponse found = HeadObjectResponse.builder().contentLength(5L).build();
        when(s3.headObject(any(HeadObjectRequest.class))).thenReturn(found);
        assertThat(storage.head("a")).containsSame(found);

        when(s3.headObject(any(HeadObjectRequest.class))).thenThrow(NoSuchKeyException.builder().build());
        assertThat(storage.head("b")).isEmpty();
    }

    @Test
    void headTreats404AsMissingAndRethrowsOtherErrors() {
        when(s3.headObject(any(HeadObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(404).build());
        assertThat(storage.head("a")).isEmpty();

        S3Exception denied = (S3Exception) S3Exception.builder().statusCode(403).build();
        when(s3.headObject(any(HeadObjectRequest.class))).thenThrow(denied);
        assertThatThrownBy(() -> storage.head("a")).isSameAs(denied);
    }

    @Test
    void deleteIgnoresEmptyKeysAndStorageErrors() {
        storage.delete(null);
        storage.delete(" ");
        verify(s3, never()).deleteObject(any(DeleteObjectRequest.class));

        storage.delete("studio/results/a.mp4");
        ArgumentCaptor<DeleteObjectRequest> request = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        verify(s3).deleteObject(request.capture());
        assertThat(request.getValue().key()).isEqualTo("studio/results/a.mp4");

        when(s3.deleteObject(any(DeleteObjectRequest.class))).thenThrow(new IllegalStateException("s3 down"));
        storage.delete("studio/uploads/7/a.mp4");
        verify(s3, org.mockito.Mockito.times(2)).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void keyRules() {
        assertThat(StudioStorage.ownedUpload("studio/uploads/7/3f1c2d4e-5a6b-4c7d-8e9f-0a1b2c3d4e5f.mp4", 7L)).isTrue();
        assertThat(StudioStorage.ownedUpload("studio/uploads/7/3f1c2d4e-5a6b-4c7d-8e9f-0a1b2c3d4e5f", 7L)).isTrue();
        assertThat(StudioStorage.ownedUpload(null, 7L)).isFalse();
        assertThat(StudioStorage.disposable("studio/uploads/7/a.mp4")).isTrue();
        assertThat(StudioStorage.disposable("studio/assets/7/a.png")).isFalse();
        assertThat(StudioStorage.disposable(null)).isFalse();
    }
}

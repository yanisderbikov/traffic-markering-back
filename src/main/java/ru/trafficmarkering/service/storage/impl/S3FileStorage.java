package ru.trafficmarkering.service.storage.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ContentDisposition;
import org.springframework.stereotype.Service;
import ru.trafficmarkering.service.storage.FileStorage;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
class S3FileStorage implements FileStorage {

    private static final Duration GET_PRESIGN_DURATION = Duration.ofHours(1);
    /** Предел SigV4 для presigned-ссылки */
    static final Duration MAX_GET_PRESIGN_DURATION = Duration.ofDays(7);
    private static final Duration PUT_PRESIGN_DURATION = Duration.ofMinutes(30);

    /**
     * Что можно открыть во вкладке, и с каким типом. Тип ответа задаём сами по расширению ключа, а не берём
     * сохранённый: объект, залитый с Content-Type text/html, иначе открылся бы страницей на домене хранилища.
     */
    private static final Map<String, String> INLINE_TYPES = Map.ofEntries(
            Map.entry(".pdf", "application/pdf"),
            Map.entry(".png", "image/png"),
            Map.entry(".jpg", "image/jpeg"),
            Map.entry(".jpeg", "image/jpeg"),
            Map.entry(".webp", "image/webp"),
            Map.entry(".gif", "image/gif"),
            Map.entry(".avif", "image/avif"),
            Map.entry(".heic", "image/heic"),
            Map.entry(".heif", "image/heif"),
            // Те же инертные медиа, что CampaignMaterial.opensInBrowser считает открываемыми: иначе кнопка
            // «Открыть» у материала скачивала бы файл (раньше .bmp открывался во вкладке)
            Map.entry(".bmp", "image/bmp"),
            Map.entry(".tif", "image/tiff"),
            Map.entry(".tiff", "image/tiff"),
            Map.entry(".3gp", "video/3gpp"),
            Map.entry(".flac", "audio/flac"),
            Map.entry(".aac", "audio/aac"),
            Map.entry(".mp4", "video/mp4"),
            Map.entry(".m4v", "video/mp4"),
            Map.entry(".mov", "video/quicktime"),
            Map.entry(".webm", "video/webm"),
            Map.entry(".mkv", "video/x-matroska"),
            Map.entry(".mp3", "audio/mpeg"),
            Map.entry(".m4a", "audio/mp4"),
            Map.entry(".wav", "audio/wav"),
            Map.entry(".ogg", "audio/ogg"));

    private final S3Presigner s3Presigner;

    @Value("${s3.bucket}")
    private String bucket;

    @Override
    public PresignedUpload presignUpload(String filename, String contentType, String keyPrefix) {
        String prefix = keyPrefix == null ? "" : keyPrefix.replaceAll("^/+", "").replaceAll("/+$", "");
        String key = (prefix.isEmpty() ? "" : prefix + "/") + UUID.randomUUID() + extractExtension(filename);

        PutObjectRequest.Builder request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key);
        if (contentType != null && !contentType.isBlank()) {
            request.contentType(contentType);
        }
        String uploadUrl = s3Presigner.presignPutObject(PutObjectPresignRequest.builder()
                        .signatureDuration(PUT_PRESIGN_DURATION)
                        .putObjectRequest(request.build())
                        .build())
                .url().toString();
        return new PresignedUpload(uploadUrl, key);
    }

    @Override
    public String presignedUrl(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        return presign(GetObjectRequest.builder().bucket(bucket).key(key).build());
    }

    @Override
    public String presignedUrl(String key, String downloadName, boolean inline) {
        return presignedUrl(key, downloadName, inline, GET_PRESIGN_DURATION);
    }

    @Override
    public String presignedUrl(String key, String downloadName, boolean inline, Duration ttl) {
        if (key == null || key.isBlank()) {
            return null;
        }
        String inlineType = inline ? INLINE_TYPES.get(extractExtension(key)) : null;
        ContentDisposition.Builder disposition = inlineType != null ? ContentDisposition.inline() : ContentDisposition.attachment();
        if (downloadName != null && !downloadName.isBlank()) {
            disposition.filename(downloadName, StandardCharsets.UTF_8);
        }
        GetObjectRequest.Builder request = GetObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .responseContentDisposition(disposition.build().toString());
        if (inlineType != null) {
            request.responseContentType(inlineType);
        }
        return presign(request.build(), ttl);
    }

    private String presign(GetObjectRequest getObjectRequest) {
        return presign(getObjectRequest, GET_PRESIGN_DURATION);
    }

    private String presign(GetObjectRequest getObjectRequest, Duration ttl) {
        Duration duration = ttl == null || ttl.isNegative() || ttl.isZero() ? GET_PRESIGN_DURATION
                : ttl.compareTo(MAX_GET_PRESIGN_DURATION) > 0 ? MAX_GET_PRESIGN_DURATION : ttl;
        return s3Presigner.presignGetObject(GetObjectPresignRequest.builder()
                        .getObjectRequest(getObjectRequest)
                        .signatureDuration(duration)
                        .build())
                .url().toString();
    }

    private static String extractExtension(String filename) {
        if (filename == null) {
            return "";
        }
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return "";
        }
        String ext = filename.substring(dot).toLowerCase();
        return ext.matches("\\.[a-z0-9]{1,10}") ? ext : "";
    }
}

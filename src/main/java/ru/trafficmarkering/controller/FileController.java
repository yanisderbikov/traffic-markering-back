package ru.trafficmarkering.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.dto.file.PresignUploadRequestDTO;
import ru.trafficmarkering.dto.file.PresignUploadResponseDTO;
import ru.trafficmarkering.service.storage.FileStorage;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/files")
@RequiredArgsConstructor
@Tag(name = "File", description = "Прямая загрузка файлов в хранилище по presigned-ссылкам")
public class FileController {

    public static final String CAMPAIGN_PHOTO_PREFIX = "campaign-photos";
    public static final String CAMPAIGN_MATERIAL_PREFIX = "campaign-materials";
    public static final String TRANSFER_PROOF_PREFIX = "transfer-proofs";
    public static final String PLACEMENT_PROOF_PREFIX = "placement-proofs";

    private static final Set<String> ALLOWED_IMAGE_TYPES =
            Set.of("image/jpeg", "image/png", "image/webp", "image/gif");
    private static final Set<String> ALLOWED_PROOF_TYPES =
            Set.of("image/jpeg", "image/png", "image/webp", "image/gif", "application/pdf");
    /** Скриншот профиля или запись экрана с закреплённым комментарием */
    private static final Set<String> ALLOWED_PLACEMENT_PROOF_TYPES = Set.of(
            "image/jpeg", "image/png", "image/webp", "image/heic", "image/heif",
            "video/mp4", "video/quicktime", "video/webm");
    /**
     * Материалы открывают креаторы, поэтому — только то, что браузер не исполнит как страницу:
     * документы, таблицы, презентации, архивы, шрифты, картинки (кроме SVG), видео и аудио. Остальное — в архив.
     * Типы — как их на самом деле отдают браузеры: Safari шлёт .rtf как text/rtf и .gz как application/x-gzip,
     * Linux — tar.gz как application/x-compressed-tar. Отдача и так безопасна (inline — только по расширению
     * с подменой типа, остальное — attachment), здесь отсекаем лишь разметку и скрипты.
     */
    private static final Set<String> ALLOWED_MATERIAL_TYPES = Set.of(
            "application/pdf", "text/plain", "text/csv", "text/markdown", "application/rtf", "text/rtf",
            "application/msword", "application/json", "application/epub+zip",
            "application/zip", "application/x-zip-compressed", "application/x-zip",
            "application/x-rar-compressed", "application/vnd.rar", "application/x-rar",
            "application/x-7z-compressed", "application/gzip", "application/x-gzip", "application/x-tar",
            "application/x-gtar", "application/x-compressed-tar", "application/x-compressed",
            "application/x-bzip2", "application/x-xz",
            "application/postscript", "application/illustrator", "application/x-photoshop", "application/octet-stream");
    private static final List<String> ALLOWED_MATERIAL_PREFIXES = List.of(
            "application/vnd.openxmlformats-officedocument.", "application/vnd.oasis.opendocument.",
            "application/vnd.ms-", "application/vnd.apple.", "application/x-iwork-", "application/vnd.adobe.",
            "font/", "application/x-font-", "application/font-",
            "image/", "video/", "audio/");
    /** type/subtype из символов токена RFC 7231 — без запятых и пробелов, на которых браузер прочитал бы второй тип */
    private static final Pattern MEDIA_TYPE = Pattern.compile("[a-z0-9][a-z0-9!#$&^_.+-]*/[a-z0-9][a-z0-9!#$&^_.+-]*");

    private final FileStorage fileStorage;

    @Operation(summary = "Ссылка на загрузку фото объявления",
            description = "Возвращает presigned PUT-ссылку: файл отправляется в хранилище напрямую, "
                    + "с тем же Content-Type, что в запросе. Полученный key передаётся при сохранении объявления",
            security = @SecurityRequirement(name = "Bearer"))
    @PostMapping("/campaign-photo/presign")
    public ResponseEntity<PresignUploadResponseDTO> presignCampaignPhoto(
            @Valid @RequestBody PresignUploadRequestDTO request) {
        String type = mediaType(request.getContentType());
        if (!ALLOWED_IMAGE_TYPES.contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Можно загрузить только изображение: JPEG, PNG, WebP или GIF");
        }
        FileStorage.PresignedUpload presigned = fileStorage.presignUpload(
                request.getFilename(), type, CAMPAIGN_PHOTO_PREFIX);
        return ResponseEntity.ok(new PresignUploadResponseDTO(presigned.uploadUrl(), presigned.key()));
    }

    @Operation(summary = "Ссылка на загрузку подтверждения перевода",
            description = "Presigned PUT-ссылка на скриншот или PDF перевода USDT. Заказчик прикладывает его к своей "
                    + "заявке на пополнение, менеджер финансов — к выводу заказчику или выплате креатору",
            security = @SecurityRequirement(name = "Bearer"))
    @PostMapping("/transfer-proof/presign")
    public ResponseEntity<PresignUploadResponseDTO> presignTransferProof(
            @Valid @RequestBody PresignUploadRequestDTO request) {
        String type = mediaType(request.getContentType());
        if (!ALLOWED_PROOF_TYPES.contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Можно загрузить изображение (JPEG, PNG, WebP, GIF) или PDF");
        }
        FileStorage.PresignedUpload presigned = fileStorage.presignUpload(
                request.getFilename(), type, TRANSFER_PROOF_PREFIX);
        return ResponseEntity.ok(new PresignUploadResponseDTO(presigned.uploadUrl(), presigned.key()));
    }

    @Operation(summary = "Ссылка на загрузку доказательства размещения",
            description = "Presigned PUT-ссылка для креатора: скриншот профиля с рекламной ссылкой или запись экрана "
                    + "с закреплённым комментарием и промокодом. Полученный key передаётся при подаче работы "
                    + "«ссылка и промокод» или при исправлении надбавки",
            security = @SecurityRequirement(name = "Bearer"))
    @PostMapping("/placement-proof/presign")
    public ResponseEntity<PresignUploadResponseDTO> presignPlacementProof(
            @Valid @RequestBody PresignUploadRequestDTO request) {
        String type = mediaType(request.getContentType());
        if (!ALLOWED_PLACEMENT_PROOF_TYPES.contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Можно загрузить скриншот (JPEG, PNG, WebP, HEIC) или запись экрана (MP4, MOV, WebM)");
        }
        FileStorage.PresignedUpload presigned = fileStorage.presignUpload(
                request.getFilename(), type, PLACEMENT_PROOF_PREFIX);
        return ResponseEntity.ok(new PresignUploadResponseDTO(presigned.uploadUrl(), presigned.key()));
    }

    @Operation(summary = "Ссылка на загрузку материала объявления",
            description = "Presigned PUT-ссылка на файл для креатора: бриф, баннер, референсы. "
                    + "Полученный key передаётся в materials при сохранении объявления вместе с именем, типом и размером файла",
            security = @SecurityRequirement(name = "Bearer"))
    @PostMapping("/campaign-material/presign")
    public ResponseEntity<PresignUploadResponseDTO> presignCampaignMaterial(
            @Valid @RequestBody PresignUploadRequestDTO request) {
        String type = mediaType(request.getContentType());
        if (!allowedMaterial(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Такой файл в материалы не принимается. Страницы, скрипты, SVG и редкие форматы заархивируйте в ZIP");
        }
        FileStorage.PresignedUpload presigned = fileStorage.presignUpload(
                request.getFilename(), type, CAMPAIGN_MATERIAL_PREFIX);
        return ResponseEntity.ok(new PresignUploadResponseDTO(presigned.uploadUrl(), presigned.key()));
    }

    /**
     * Тип без параметров и в нижнем регистре: «text/html; charset=utf-8» — это text/html.
     * Подписываем ровно его, поэтому в хранилище объект ляжет с тем типом, который проверили.
     */
    static String mediaType(String contentType) {
        String type = contentType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        if (!MEDIA_TYPE.matcher(type).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Некорректный тип файла");
        }
        return type;
    }

    static boolean allowedMaterial(String type) {
        if (ALLOWED_MATERIAL_TYPES.contains(type)) {
            return true;
        }
        // SVG и любой «+xml» браузер откроет как документ и исполнит в нём скрипт — даже под image/ или vnd.*
        boolean markup = type.endsWith("+xml") || type.endsWith("/xml") || type.contains("svg")
                || type.contains("html") || type.contains("javascript") || type.contains("ecmascript");
        return !markup && ALLOWED_MATERIAL_PREFIXES.stream().anyMatch(type::startsWith);
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> handleResponseStatus(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode())
                .body(Map.of("message", e.getReason() == null ? "Ошибка запроса" : e.getReason()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, String>> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getDefaultMessage())
                .distinct()
                .collect(Collectors.joining("; "));
        return ResponseEntity.badRequest()
                .body(Map.of("message", message.isBlank() ? "Некорректный запрос" : message));
    }
}

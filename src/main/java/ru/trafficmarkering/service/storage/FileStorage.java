package ru.trafficmarkering.service.storage;

import java.time.Duration;

public interface FileStorage {

    record PresignedUpload(String uploadUrl, String key) {}

    PresignedUpload presignUpload(String filename, String contentType, String keyPrefix);

    String presignedUrl(String key);

    /**
     * inline — открыть во вкладке. Откроется, только если расширение ключа — из безопасного списка
     * (картинка, видео, аудио, PDF), иначе файл скачивается: страница или скрипт не исполнятся на домене хранилища.
     */
    String presignedUrl(String key, String downloadName, boolean inline);

    /** То же со своим сроком ссылки; хранилище принимает не больше 7 суток */
    String presignedUrl(String key, String downloadName, boolean inline, Duration ttl);
}

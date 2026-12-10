package ru.trafficmarkering.it;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.studio.StudioAsset;
import ru.trafficmarkering.model.studio.StudioAssetKind;
import ru.trafficmarkering.model.studio.StudioJob;
import ru.trafficmarkering.model.studio.StudioJobOrigin;
import ru.trafficmarkering.model.studio.StudioJobStatus;
import ru.trafficmarkering.model.studio.StudioProfile;
import ru.trafficmarkering.model.studio.StudioTemplate;
import ru.trafficmarkering.repository.StudioAssetRepository;
import ru.trafficmarkering.repository.StudioJobRepository;
import ru.trafficmarkering.repository.StudioProfileRepository;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.service.studio.StudioException;
import ru.trafficmarkering.service.studio.StudioService;
import ru.trafficmarkering.service.studio.StudioSettings;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Видео-студия через HTTP: лимиты, загрузки, шаблоны, библиотека, задачи и привязка Telegram */
class StudioBusinessTest extends BusinessTest {

    @Autowired private StudioJobRepository jobs;
    @Autowired private StudioAssetRepository assets;
    @Autowired private StudioProfileRepository profiles;
    @Autowired private UserRepository users;
    @Autowired private StudioService studio;

    /** Креатор: токен и id в базе */
    private record Account(String token, Long id) {}

    private Account account(Role role) {
        String email = uniqueEmail("studio-" + role.name().toLowerCase());
        String token = register(email, "Студия", role, null);
        return new Account(token, jdbc.queryForObject("select id from users where username = ?", Long.class, email));
    }

    private Account creatorAccount() {
        return account(Role.CREATOR);
    }

    private StudioJob job(Long userId, StudioJobStatus status) {
        return StudioJob.builder()
                .id(UUID.randomUUID()).userId(userId).origin(StudioJobOrigin.WEB).status(status)
                .filename("clip.mp4").settings("{\"format\":\"vertical\"}")
                .sourceKey("studio/assets/" + userId + "/source.mp4")
                .createdAt(Instant.now())
                .build();
    }

    private StudioJob save(StudioJob job) {
        return jobs.save(job);
    }

    private StudioAsset asset(Long userId, StudioAssetKind kind, boolean shared, boolean video, String name) {
        return assets.save(StudioAsset.builder().id(UUID.randomUUID()).userId(userId).kind(kind).shared(shared)
                .name(name).storageKey("studio/assets/" + userId + "/" + UUID.randomUUID() + (video ? ".mp4" : ".png"))
                .contentType(video ? "video/mp4" : "image/png").sizeBytes(1000).video(video)
                .createdAt(Instant.now()).build());
    }

    private static Map<String, Object> template(String name, Map<String, Object> settings) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("settings", settings);
        return body;
    }

    private static long telegramId() {
        return 1_000_000_000L + ThreadLocalRandom.current().nextLong(1_000_000_000L);
    }

    // ───────────────────────── обзор и доступ ─────────────────────────

    @Test
    void creatorSeesLimitsAndBuiltInBackgrounds() {
        Account me = creatorAccount();

        getAs(me.token(), "/api/studio/overview")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.admin").value(false))
                .andExpect(jsonPath("$.dailyLimit").value(5))
                .andExpect(jsonPath("$.remaining").value(5))
                .andExpect(jsonPath("$.maxActive").value(2))
                .andExpect(jsonPath("$.active").value(0))
                .andExpect(jsonPath("$.presets.length()").value(StudioSettings.PRESETS.size()))
                .andExpect(jsonPath("$.presets[0].url").value("http://localhost:8090/api/public/studio/presets/ember.jpg"))
                .andExpect(jsonPath("$.telegram.botEnabled").value(false))
                .andExpect(jsonPath("$.telegram.linked").value(false));
    }

    @Test
    void adminHasNoLimits() {
        getAs(staff(Role.ADMIN), "/api/studio/overview")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.admin").value(true))
                .andExpect(jsonPath("$.unlimited").value(true))
                .andExpect(jsonPath("$.remaining").value(5));
    }

    @Test
    void customerCannotUseStudioButSeesTelegramStatus() {
        String token = customer();

        getAs(token, "/api/studio/overview")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Раздел доступен только для роли CREATOR"));
        getAs(token, "/api/studio/telegram/link")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.botEnabled").value(false))
                .andExpect(jsonPath("$.linked").value(false));
        getAs(null, "/api/studio/overview").andExpect(status().is4xxClientError());
    }

    @Test
    void builtInBackgroundIsServedPublicly() {
        getAs(null, "/api/public/studio/presets/ocean.jpg")
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.IMAGE_JPEG))
                .andExpect(header().string("Cache-Control", "max-age=604800, public"));
        getAs(null, "/api/public/studio/presets/rainbow.jpg").andExpect(status().isNotFound());
    }

    // ───────────────────────── загрузки ─────────────────────────

    @Test
    void presignGivesUploadLinkIntoOwnFolder() {
        Account me = creatorAccount();

        JsonNode body = read(postAs(me.token(), Map.of("filename", "clip.mp4", "contentType", "video/MP4",
                "purpose", "source", "size", 1000), "/api/studio/uploads/presign").andExpect(status().isOk()));

        assertThat(body.get("key").asText()).startsWith("studio/uploads/" + me.id() + "/").endsWith(".mp4");
        assertThat(body.get("uploadUrl").asText()).contains("it-bucket").contains("X-Amz-Signature");

        postAs(me.token(), Map.of("filename", "b.png", "contentType", "image/png", "purpose", "BANNER", "size", 10),
                "/api/studio/uploads/presign").andExpect(status().isOk());
        postAs(me.token(), Map.of("filename", "bg.webp", "contentType", "image/webp", "purpose", "BACKGROUND", "size", 10),
                "/api/studio/uploads/presign").andExpect(status().isOk());
    }

    @Test
    void presignChecksTypeAndSize() {
        Account me = creatorAccount();
        String url = "/api/studio/uploads/presign";

        postAs(me.token(), Map.of("filename", "a.png", "contentType", "image/png", "purpose", "SOURCE", "size", 10), url)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Исходник — видео MP4, MOV, WebM или MKV."));
        postAs(me.token(), Map.of("filename", "a.txt", "contentType", "text/plain", "purpose", "BANNER", "size", 10), url)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Загрузите видео MP4, MOV, WebM или MKV либо картинку PNG, JPG или WebP."));
        postAs(me.token(), Map.of("filename", "a.png", "contentType", "image/png", "purpose", "AVATAR", "size", 10), url)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Неизвестное назначение файла."));
        postAs(me.token(), Map.of("filename", "a.mp4", "contentType", "video/mp4", "purpose", "SOURCE",
                "size", 81L * 1024 * 1024), url)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Исходник больше 80 МиБ. Сожмите файл или выберите другой."));
        postAs(me.token(), Map.of("filename", "a.png", "contentType", "image/png", "purpose", "BANNER",
                "size", 51L * 1024 * 1024), url)
                .andExpect(jsonPath("$.message").value("Баннер больше 50 МиБ. Сожмите файл или выберите другой."));
        postAs(me.token(), Map.of("filename", "a.png", "contentType", "image/png", "purpose", "BACKGROUND",
                "size", 31L * 1024 * 1024), url)
                .andExpect(jsonPath("$.message").value("Фон больше 30 МиБ. Сожмите файл или выберите другой."));
        postAs(me.token(), Map.of("filename", "", "contentType", "image/png", "purpose", "BANNER", "size", 10), url)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.startsWith("filename: ")));

        // администратору размер не ограничен
        postAs(staff(Role.ADMIN), Map.of("filename", "a.mp4", "contentType", "video/mp4", "purpose", "SOURCE",
                "size", 500L * 1024 * 1024), url).andExpect(status().isOk());
    }

    @Test
    void jobNeedsOwnUploadedSource() {
        Account me = creatorAccount();
        Map<String, Object> body = Map.of("sourceKey", "studio/uploads/1/3f1c2d4e-5a6b-4c7d-8e9f-0a1b2c3d4e5f.mp4",
                "filename", "clip.mp4", "settings", Map.of("format", "vertical"));

        postAs(me.token(), body, "/api/studio/jobs")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Загрузите исходное видео ещё раз."));
        postAs(me.token(), Map.of("sourceKey", "x", "filename", "clip.mp4"), "/api/studio/jobs")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("settings")));
    }

    // ───────────────────────── шаблоны ─────────────────────────

    @Test
    void templateLifecycleWithActiveAndFavorite() {
        Account me = creatorAccount();

        JsonNode created = read(postAs(me.token(), template("  Синий фон ", Map.of("background", "color",
                "color", "#0000FF", "format", "vertical")), "/api/studio/templates")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Синий фон"))
                .andExpect(jsonPath("$.settings.color").value("#0000FF"))
                .andExpect(jsonPath("$.active").value(false)));
        String id = created.get("id").asText();

        Map<String, Object> update = template("Синий", Map.of("background", "color", "color", "#0000AA"));
        update.put("captions", "Подпись");
        putAs(me.token(), update, "/api/studio/templates/{id}", id)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Синий"))
                .andExpect(jsonPath("$.captions").value("Подпись"));

        postAs(me.token(), Map.of("templateId", id), "/api/studio/templates/active").andExpect(status().isNoContent());
        postAs(me.token(), Map.of("templateId", id, "favorite", true), "/api/studio/templates/active")
                .andExpect(status().isNoContent());
        getAs(me.token(), "/api/studio/templates")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].active").value(true))
                .andExpect(jsonPath("$[0].favorite").value(true));
        getAs(me.token(), "/api/studio/overview")
                .andExpect(jsonPath("$.activeTemplateId").value(id))
                .andExpect(jsonPath("$.favoriteTemplateId").value(id));

        Map<String, Object> off = new HashMap<>();
        off.put("templateId", null);
        postAs(me.token(), off, "/api/studio/templates/active").andExpect(status().isNoContent());
        getAs(me.token(), "/api/studio/overview").andExpect(jsonPath("$.activeTemplateId").doesNotExist());

        // чужой шаблон не виден
        Account other = creatorAccount();
        putAs(other.token(), update, "/api/studio/templates/{id}", id)
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Шаблон не найден."));
        postAs(other.token(), Map.of("templateId", id), "/api/studio/templates/active").andExpect(status().isNotFound());

        deleteAs(me.token(), "/api/studio/templates/{id}", id).andExpect(status().isNoContent());
        deleteAs(me.token(), "/api/studio/templates/{id}", id).andExpect(status().isNotFound());
        getAs(me.token(), "/api/studio/templates").andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void templateTakesBannerAndBackgroundFromLibrary() {
        Account me = creatorAccount();
        Account other = creatorAccount();
        StudioAsset banner = asset(me.id(), StudioAssetKind.BANNER, false, false, "Мой баннер");
        StudioAsset shared = asset(other.id(), StudioAssetKind.BACKGROUND, true, true, "Общий фон");
        StudioAsset foreign = asset(other.id(), StudioAssetKind.BANNER, false, false, "Чужой");

        postAs(me.token(), template("Без баннера", Map.of("mode", "strip")), "/api/studio/templates")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Для шаблона с баннером сохраните баннер в библиотеку."));
        postAs(me.token(), template("Без фона", Map.of("background", "file")), "/api/studio/templates")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Для шаблона с фоном-файлом сохраните фон в библиотеку."));
        Map<String, Object> stolen = template("Чужой", Map.of("mode", "strip"));
        stolen.put("bannerAssetId", foreign.getId());
        postAs(me.token(), stolen, "/api/studio/templates")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Файл не найден в библиотеке."));
        postAs(me.token(), template("Плохой", Map.of("mode", "rainbow")), "/api/studio/templates")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Проверьте параметры монтажа."));

        Map<String, Object> full = template("Полный", Map.of("mode", "strip", "background", "file"));
        full.put("bannerAssetId", banner.getId());
        full.put("backgroundAssetId", shared.getId());
        postAs(me.token(), full, "/api/studio/templates")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.bannerName").value("Мой баннер"))
                .andExpect(jsonPath("$.backgroundName").value("Общий фон"));

        // фон-файл выключен — ссылка на фон в шаблоне не хранится
        Map<String, Object> plain = template("Только баннер", Map.of("mode", "overlay"));
        plain.put("bannerAssetId", banner.getId());
        plain.put("backgroundAssetId", shared.getId());
        postAs(me.token(), plain, "/api/studio/templates")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.backgroundAssetId").doesNotExist());
    }

    @Test
    void templateCountIsLimited() {
        Account me = creatorAccount();
        for (int i = 0; i < StudioService.MAX_TEMPLATES; i++) {
            jdbc.update("insert into studio_template (id, user_id, name, settings, created_at, updated_at) "
                    + "values (?, ?, ?, '{}', now(), now())", UUID.randomUUID(), me.id(), "Шаблон " + i);
        }

        postAs(me.token(), template("Лишний", Map.of()), "/api/studio/templates")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Можно сохранить до 30 шаблонов."));
    }

    // ───────────────────────── библиотека ─────────────────────────

    @Test
    void libraryShowsOwnAndSharedFiles() {
        Account me = creatorAccount();
        Account other = creatorAccount();
        StudioAsset mine = asset(me.id(), StudioAssetKind.BANNER, false, false, "Мой");
        StudioAsset shared = asset(other.id(), StudioAssetKind.BACKGROUND, true, true, "Каталог");
        StudioAsset hidden = asset(other.id(), StudioAssetKind.BANNER, false, false, "Скрытый");

        JsonNode list = read(getAs(me.token(), "/api/studio/assets").andExpect(status().isOk()));

        assertThat(list.findValuesAsText("id")).contains(mine.getId().toString(), shared.getId().toString())
                .doesNotContain(hidden.getId().toString());
        for (JsonNode item : list) {
            if (item.get("id").asText().equals(mine.getId().toString())) {
                assertThat(item.get("own").asBoolean()).isTrue();
                assertThat(item.get("url").asText()).contains(mine.getStorageKey());
            }
            if (item.get("id").asText().equals(shared.getId().toString())) {
                assertThat(item.get("own").asBoolean()).isFalse();
                assertThat(item.get("video").asBoolean()).isTrue();
            }
        }

        deleteAs(me.token(), "/api/studio/assets/{id}", shared.getId())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Файл не найден."));
        deleteAs(me.token(), "/api/studio/assets/{id}", hidden.getId()).andExpect(status().isNotFound());
        deleteAs(me.token(), "/api/studio/assets/{id}", UUID.randomUUID()).andExpect(status().isNotFound());
        assertThat(assets.findById(shared.getId())).isPresent();
    }

    @Test
    void savingToLibraryChecksKindOwnerAndUpload() {
        Account me = creatorAccount();
        String key = "studio/uploads/" + me.id() + "/3f1c2d4e-5a6b-4c7d-8e9f-0a1b2c3d4e5f.png";

        postAs(me.token(), Map.of("key", key, "kind", "logo", "name", "Лого"), "/api/studio/assets")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Тип файла — BANNER или BACKGROUND."));
        postAs(me.token(), Map.of("key", key, "kind", "banner", "name", "Лого", "shared", true), "/api/studio/assets")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Общий каталог пополняет администратор."));
        postAs(me.token(), Map.of("key", "studio/uploads/1/3f1c2d4e-5a6b-4c7d-8e9f-0a1b2c3d4e5f.png",
                "kind", "banner", "name", "Лого"), "/api/studio/assets")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Загрузите файл ещё раз."));
    }

    // ───────────────────────── задачи ─────────────────────────

    @Test
    void jobsAreListedByFilterAndHiddenFromOthers() {
        Account me = creatorAccount();
        StudioJob queued = save(job(me.id(), StudioJobStatus.QUEUED));
        StudioJob done = job(me.id(), StudioJobStatus.DONE);
        done.setResultKey("studio/results/" + done.getId() + ".mp4");
        done.setResultSize(12345L);
        done.setFinishedAt(Instant.now());
        done.setPreset("ocean");
        save(done);
        StudioJob failed = job(me.id(), StudioJobStatus.FAILED);
        failed.setError("Не удалось собрать видео.");
        save(failed);

        getAs(me.token(), "/api/studio/jobs").andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3));
        getAs(me.token(), "/api/studio/jobs?filter=all&limit=1").andExpect(jsonPath("$.length()").value(1));
        getAs(me.token(), "/api/studio/jobs?filter=active")
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(queued.getId().toString()))
                .andExpect(jsonPath("$[0].queuePosition").isNumber());
        getAs(me.token(), "/api/studio/jobs?filter=done")
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].progress").value(100))
                .andExpect(jsonPath("$[0].presetName").value("Океан"))
                .andExpect(jsonPath("$[0].downloadUrl").value(org.hamcrest.Matchers.containsString("clip-offer-vertical.mp4")))
                .andExpect(jsonPath("$[0].previewUrl").isString())
                .andExpect(jsonPath("$[0].availableUntil").isString())
                .andExpect(jsonPath("$[0].canSendToTelegram").value(false));
        getAs(me.token(), "/api/studio/jobs?filter=failed")
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].error").value("Не удалось собрать видео."));
        getAs(me.token(), "/api/studio/jobs/{id}", queued.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.origin").value("WEB"));
        getAs(me.token(), "/api/studio/overview").andExpect(jsonPath("$.active").value(1))
                .andExpect(jsonPath("$.remaining").value(3));

        getAs(creator(), "/api/studio/jobs/{id}", queued.getId())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Задача не найдена."));
    }

    @Test
    void cancelAndRetry() {
        Account me = creatorAccount();
        StudioJob queued = save(job(me.id(), StudioJobStatus.QUEUED));
        StudioJob kept = job(me.id(), StudioJobStatus.QUEUED);
        kept.setSettings("{\"format\":\"vertical\",\"keepSource\":true}");
        save(kept);
        StudioJob done = job(me.id(), StudioJobStatus.DONE);
        done.setInputsUntil(Instant.now().plus(Duration.ofHours(5)));
        done.setTelegramChatId(42L);
        save(done);

        postAs(me.token(), null, "/api/studio/jobs/{id}/cancel", queued.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.retryUntil").doesNotExist());
        postAs(me.token(), null, "/api/studio/jobs/{id}/cancel", queued.getId())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Задача уже завершена."));
        postAs(me.token(), null, "/api/studio/jobs/{id}/cancel", kept.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.retryUntil").isString());

        postAs(me.token(), Map.of("quality", "480"), "/api/studio/jobs/{id}/retry", done.getId())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Качество — 720 или 1080."));
        JsonNode retried = read(postAs(me.token(), Map.of("quality", "720"), "/api/studio/jobs/{id}/retry", done.getId())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.settings.quality").value("720")));
        StudioJob copy = jobs.findById(UUID.fromString(retried.get("id").asText())).orElseThrow();
        assertThat(copy.getRetryOf()).isEqualTo(done.getId());
        assertThat(copy.getTelegramChatId()).isEqualTo(42L);
        assertThat(copy.getSourceKey()).isEqualTo(done.getSourceKey());

        // исходники перешли к новой задаче
        postAs(me.token(), null, "/api/studio/jobs/{id}/retry", done.getId())
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.message").value("Исходники уже удалены. Загрузите видео заново."));
        postAs(me.token(), null, "/api/studio/jobs/{id}/retry", copy.getId())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Задача ещё в работе."));
    }

    @Test
    void retryRespectsDailyLimit() {
        Account me = creatorAccount();
        for (int i = 0; i < 5; i++) {
            save(job(me.id(), StudioJobStatus.DONE));
        }
        StudioJob done = job(me.id(), StudioJobStatus.FAILED);
        done.setInputsUntil(Instant.now().plus(Duration.ofHours(5)));
        save(done);

        getAs(me.token(), "/api/studio/overview").andExpect(jsonPath("$.remaining").value(0));
        postAs(me.token(), null, "/api/studio/jobs/{id}/retry", done.getId())
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.message").value("Дневной лимит исчерпан. Он обновится в 00:00 UTC."));
    }

    @Test
    void retryRespectsActiveSlots() {
        Account me = creatorAccount();
        save(job(me.id(), StudioJobStatus.QUEUED));
        save(job(me.id(), StudioJobStatus.RUNNING));
        StudioJob done = job(me.id(), StudioJobStatus.DONE);
        done.setInputsUntil(Instant.now().plus(Duration.ofHours(5)));
        save(done);

        postAs(me.token(), null, "/api/studio/jobs/{id}/retry", done.getId())
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.startsWith("Одновременно можно обрабатывать до 2")));
    }

    // ───────────────────────── Telegram ─────────────────────────

    @Test
    void telegramLinkStatusAndUnlink() {
        Account me = creatorAccount();
        StudioJob done = job(me.id(), StudioJobStatus.DONE);
        done.setResultKey("studio/results/" + done.getId() + ".mp4");
        save(done);

        postAs(me.token(), null, "/api/studio/jobs/{id}/telegram", done.getId())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Сначала привяжите Telegram."));
        postAs(me.token(), null, "/api/studio/telegram/link")
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.message").value("Telegram-бот ещё не подключён."));

        StudioProfile profile = studio.profile(me.id());
        profile.setTelegramId(telegramId());
        profile.setTelegramUsername("anya_tg");
        profile.setTelegramLinkedAt(Instant.now());
        profiles.save(profile);

        getAs(me.token(), "/api/studio/telegram/link")
                .andExpect(jsonPath("$.linked").value(true))
                .andExpect(jsonPath("$.telegramUsername").value("anya_tg"));
        postAs(me.token(), null, "/api/studio/jobs/{id}/telegram", done.getId())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Telegram-бот не подключён."));

        deleteAs(me.token(), "/api/studio/telegram/link").andExpect(status().isNoContent());
        getAs(me.token(), "/api/studio/telegram/link").andExpect(jsonPath("$.linked").value(false));
    }

    @Test
    void telegramLinkCodeConfirmsAccount() {
        Account me = creatorAccount();
        StudioProfile profile = studio.profile(me.id());
        String code = "link_" + UUID.randomUUID().toString().replace("-", "");
        profile.setLinkCode(code);
        profile.setLinkCodeExpiresAt(Instant.now().plus(Duration.ofMinutes(20)));
        profiles.save(profile);
        long telegram = telegramId();

        assertThat(studio.confirmTelegramLink(code, telegram, "anya")).isEqualTo(me.id());

        getAs(me.token(), "/api/studio/telegram/link")
                .andExpect(jsonPath("$.linked").value(true))
                .andExpect(jsonPath("$.telegramUsername").value("anya"));
        assertThatThrownBy(() -> studio.confirmTelegramLink(code, telegram, "anya"))
                .isInstanceOf(StudioException.class).hasMessageContaining("устарела");
    }

    // ───────────────────────── задача по шаблону (видео из чата) ─────────────────────────

    @Test
    void chatVideoIsQueuedByTemplateWithRandomBackground() {
        Account me = creatorAccount();
        User user = users.findById(me.id()).orElseThrow();
        StudioAsset banner = asset(me.id(), StudioAssetKind.BANNER, false, false, "Баннер");
        Map<String, Object> body = template("Для чата", Map.of("mode", "overlay", "background", "preset",
                "exportProfile", "vertical_square"));
        body.put("bannerAssetId", banner.getId());
        body.put("captions", "Подпись");
        UUID templateId = UUID.fromString(read(postAs(me.token(), body, "/api/studio/templates")
                .andExpect(status().isCreated())).get("id").asText());
        StudioTemplate template = studio.template(me.id(), templateId);
        assertThat(studio.ownTemplates(me.id())).extracting(StudioTemplate::getId).containsExactly(templateId);

        List<StudioJob> created = studio.enqueueFromTemplate(user, template, "chat.mp4",
                "studio/uploads/" + me.id() + "/chat.mp4", new StudioService.Delivery(StudioJobOrigin.TELEGRAM, 100L, 5L));

        assertThat(created).hasSize(2);
        assertThat(created).extracting(StudioJob::getBannerKey).containsOnly(banner.getStorageKey());
        assertThat(created.get(0).getBatchId()).isNotNull().isEqualTo(created.get(1).getBatchId());
        assertThat(created.get(0).getPreset()).isIn(StudioSettings.PRESETS);
        assertThat(created.get(0).getCaptions()).contains("Подпись");
        assertThat(studio.profile(me.id()).getPresetQueue().split(",")).hasSize(StudioSettings.PRESETS.size() - 1);
        getAs(me.token(), "/api/studio/jobs?filter=active")
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].origin").value("TELEGRAM"));

        // пакет 9:16 + 1:1 не влезает: два места в очереди уже заняты
        assertThatThrownBy(() -> studio.enqueueFromTemplate(user, template, "chat.mp4",
                "studio/uploads/" + me.id() + "/chat2.mp4", StudioService.Delivery.web()))
                .isInstanceOf(StudioException.class)
                .hasMessageContaining("два свободных места");
    }
}

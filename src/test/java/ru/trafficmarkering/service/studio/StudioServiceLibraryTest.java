package ru.trafficmarkering.service.studio;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import ru.trafficmarkering.config.StudioProperties;
import ru.trafficmarkering.dto.studio.StudioAssetRequestDTO;
import ru.trafficmarkering.dto.studio.StudioJobRequestDTO;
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
import ru.trafficmarkering.repository.StudioTemplateRepository;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.service.auth.telegram.TelegramIdentity;
import ru.trafficmarkering.service.storage.FileStorage;
import ru.trafficmarkering.service.studio.telegram.StudioBotInfo;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** StudioService: ветки с хранилищем S3 (входные файлы задачи, библиотека), шаблоны из чата и Telegram */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StudioServiceLibraryTest {

    private static final String SOURCE = "studio/uploads/7/3f1c2d4e-5a6b-4c7d-8e9f-0a1b2c3d4e5f.mp4";
    private static final String BANNER = "studio/uploads/7/4f1c2d4e-5a6b-4c7d-8e9f-0a1b2c3d4e5f.png";
    private static final String BACKGROUND = "studio/uploads/7/5f1c2d4e-5a6b-4c7d-8e9f-0a1b2c3d4e5f.mp4";
    private static final long MIB = 1024 * 1024;

    @Mock private StudioJobRepository jobs;
    @Mock private StudioAssetRepository assets;
    @Mock private StudioTemplateRepository templates;
    @Mock private StudioProfileRepository profiles;
    @Mock private StudioStorage storage;
    @Mock private FileStorage fileStorage;
    @Mock private StudioBotInfo botInfo;
    @Mock private StudioRendererHealth health;
    @Mock private UserRepository users;

    private StudioService service;
    private User user;
    private StudioProfile profile;

    @BeforeEach
    void setUp() {
        service = new StudioService(jobs, assets, templates, profiles, storage, fileStorage, new StudioProperties(),
                botInfo, health, new ObjectMapper(), "https://back.example/", users, new TelegramIdentity(profiles, users));
        user = User.builder().id(7L).role(Role.CREATOR).name("Аня").username("anya@example.com").build();
        profile = StudioProfile.builder().userId(7L).build();
        when(users.findById(7L)).thenReturn(Optional.of(user));
        when(profiles.findById(7L)).thenReturn(Optional.of(profile));
        when(profiles.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(jobs.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(assets.save(any())).thenAnswer(inv -> inv.getArgument(0));
        head(SOURCE, 1000, "video/mp4");
    }

    private void head(String key, long size, String type) {
        when(storage.head(key)).thenReturn(Optional.of(HeadObjectResponse.builder().contentLength(size).contentType(type).build()));
    }

    private StudioJobRequestDTO request(StudioSettings settings, String bannerKey, UUID bannerAsset,
                                        String backgroundKey, UUID backgroundAsset) {
        return new StudioJobRequestDTO(SOURCE, "clip.mp4", settings, null, bannerKey, bannerAsset, backgroundKey, backgroundAsset);
    }

    private static StudioSettings settings(String mode, String background) {
        StudioSettings s = new StudioSettings();
        s.setMode(mode);
        s.setBackground(background);
        return s;
    }

    private StudioAsset asset(Long owner, StudioAssetKind kind, boolean shared, boolean video) {
        StudioAsset asset = StudioAsset.builder().id(UUID.randomUUID()).userId(owner).kind(kind).shared(shared)
                .video(video).name("Файл").storageKey("studio/assets/" + owner + "/" + UUID.randomUUID() + ".png")
                .createdAt(Instant.now()).build();
        when(assets.findById(asset.getId())).thenReturn(Optional.of(asset));
        return asset;
    }

    // ───────────────────────── входные файлы задачи ─────────────────────────

    @Test
    void oversizedSourceIsDeletedForUsersButAllowedForAdmins() {
        head(SOURCE, 81 * MIB, "video/mp4");
        StudioSettings s = settings("none", "blur");

        assertThatThrownBy(() -> service.createFromWeb(user, request(s, null, null, null, null)))
                .hasMessage("Исходник — до 80 МиБ.");
        verify(storage).delete(SOURCE);

        user.setRole(Role.ADMIN);
        assertThat(service.createFromWeb(user, request(s, null, null, null, null))).hasSize(1);
    }

    @Test
    void sourceThatNeverArrivedIsReported() {
        when(storage.head(SOURCE)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createFromWeb(user, request(settings("none", "blur"), null, null, null, null)))
                .hasMessageContaining("не загрузилось");
    }

    @Test
    void bannerAndBackgroundFromFreshUploads() {
        head(BANNER, 1000, "image/png");
        head(BACKGROUND, 1000, "video/mp4");

        var created = service.createFromWeb(user, request(settings("strip", "file"), BANNER, null, BACKGROUND, null));

        assertThat(created).hasSize(1);
        ArgumentCaptor<StudioJob> saved = ArgumentCaptor.forClass(StudioJob.class);
        verify(jobs).save(saved.capture());
        assertThat(saved.getValue().getBannerKey()).isEqualTo(BANNER);
        assertThat(saved.getValue().getBackgroundKey()).isEqualTo(BACKGROUND);
    }

    @Test
    void freshUploadsAreChecked() {
        StudioSettings strip = settings("strip", "off");
        assertThatThrownBy(() -> service.createFromWeb(user, request(strip, " ", null, null, null)))
                .hasMessage("Добавьте файл баннера.");
        assertThatThrownBy(() -> service.createFromWeb(user, request(strip, "studio/uploads/8/x.png", null, null, null)))
                .hasMessage("Загрузите файл ещё раз.");
        assertThatThrownBy(() -> service.createFromWeb(user, request(strip, BANNER, null, null, null)))
                .hasMessage("Файл не загрузился. Попробуйте ещё раз.");
        head(BANNER, 51 * MIB, "image/png");
        assertThatThrownBy(() -> service.createFromWeb(user, request(strip, BANNER, null, null, null)))
                .hasMessage("Файл больше 50 МиБ.");

        StudioSettings split = settings("none", "file");
        split.setSplitPlace("top");
        assertThatThrownBy(() -> service.createFromWeb(user, request(split, null, null, null, null)))
                .hasMessage("Добавьте второе видео.");
        assertThatThrownBy(() -> service.createFromWeb(user, request(settings("none", "file"), null, null, null, null)))
                .hasMessage("Добавьте файл фона.");
    }

    @Test
    void libraryFilesCanBeUsedAsInputs() {
        StudioAsset banner = asset(7L, StudioAssetKind.BANNER, false, false);
        StudioAsset video = asset(9L, StudioAssetKind.BANNER, true, true);

        service.createFromWeb(user, request(settings("overlay", "file"), null, banner.getId(), null, video.getId()));

        ArgumentCaptor<StudioJob> saved = ArgumentCaptor.forClass(StudioJob.class);
        verify(jobs).save(saved.capture());
        assertThat(saved.getValue().getBannerKey()).isEqualTo(banner.getStorageKey());
        // видео из библиотеки годится фоном, даже если сохранено как баннер
        assertThat(saved.getValue().getBackgroundKey()).isEqualTo(video.getStorageKey());

        StudioAsset picture = asset(7L, StudioAssetKind.BACKGROUND, false, false);
        assertThatThrownBy(() -> service.createFromWeb(user, request(settings("strip", "off"), null, picture.getId(), null, null)))
                .hasMessage("Выбран файл другого типа.");
        UUID missing = UUID.randomUUID();
        assertThatThrownBy(() -> service.createFromWeb(user, request(settings("strip", "off"), null, missing, null, null)))
                .isInstanceOfSatisfying(StudioException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void captionsAndPresetAreStoredWithJob() {
        StudioSettings s = settings("none", "preset");
        s.setPreset("ocean");
        StudioJobRequestDTO request = new StudioJobRequestDTO(SOURCE, "  ", s, "Подпись", null, null, null, null);

        var created = service.createFromWeb(user, request);

        assertThat(created.get(0).preset()).isEqualTo("ocean");
        assertThat(created.get(0).presetName()).isEqualTo("Океан");
        assertThat(created.get(0).filename()).isEqualTo("video.mp4");
        ArgumentCaptor<StudioJob> saved = ArgumentCaptor.forClass(StudioJob.class);
        verify(jobs).save(saved.capture());
        assertThat(service.cuesOf(saved.getValue())).containsExactly(new StudioCaptions.Cue(0, null, "Подпись"));
    }

    // ───────────────────────── задачи ─────────────────────────

    @Test
    void releaseKeepsSourceUsedByAnotherActiveJob() {
        StudioJob job = StudioJob.builder().id(UUID.randomUUID()).sourceKey(SOURCE).bannerKey(BANNER).build();
        when(jobs.countOtherActiveWithSource(SOURCE, job.getId())).thenReturn(1L);

        service.releaseInputsIfUnused(job);

        verify(storage, never()).delete(anyString());
    }

    @Test
    void doneJobGetsLinksAndTelegramButton() {
        UUID id = UUID.randomUUID();
        StudioJob job = StudioJob.builder().id(id).userId(7L).status(StudioJobStatus.DONE).origin(StudioJobOrigin.WEB)
                .filename(".mp4").settings("{\"format\":\"source\"}").resultKey("studio/results/" + id + ".mp4")
                .finishedAt(Instant.now()).createdAt(Instant.now()).build();
        profile.setTelegramId(555L);
        when(botInfo.enabled()).thenReturn(true);
        when(fileStorage.presignedUrl(anyString(), anyString(), anyBoolean())).thenAnswer(inv ->
                "https://files/" + inv.getArgument(1) + "?inline=" + inv.getArgument(2));

        var dto = service.toDTO(job);

        assertThat(dto.downloadUrl()).isEqualTo("https://files/offer-offer.mp4?inline=false");
        assertThat(dto.previewUrl()).endsWith("inline=true");
        assertThat(dto.canSendToTelegram()).isTrue();
        assertThat(dto.availableUntil()).isAfter(Instant.now().plus(Duration.ofHours(47)));
        assertThat(dto.queuePosition()).isNull();
    }

    @Test
    void limitsForAdminsAndRoles() {
        assertThat(StudioService.allowed(user)).isTrue();
        assertThat(StudioService.allowed(null)).isFalse();
        assertThat(StudioService.allowed(User.builder().role(Role.CUSTOMER).build())).isFalse();
        user.setRole(Role.ADMIN);
        assertThat(service.remaining(user)).isEqualTo(Integer.MAX_VALUE);
        assertThat(service.presetUrl("ice")).isEqualTo("https://back.example/api/public/studio/presets/ice.jpg");
    }

    // ───────────────────────── библиотека ─────────────────────────

    @Test
    void savesUploadIntoLibraryAsCopy() {
        head(BANNER, 2000, "IMAGE/PNG");
        doAnswer(inv -> {
            Files.writeString(inv.<Path>getArgument(1), "png");
            return null;
        }).when(storage).download(eq(BANNER), any());
        when(fileStorage.presignedUrl(anyString(), isNull(), eq(true))).thenReturn("https://files/a.png");

        var dto = service.saveAsset(user, new StudioAssetRequestDTO(BANNER, "banner", "  Лого ", false));

        assertThat(dto.name()).isEqualTo("Лого");
        assertThat(dto.kind()).isEqualTo("BANNER");
        assertThat(dto.own()).isTrue();
        assertThat(dto.video()).isFalse();
        assertThat(dto.sizeBytes()).isEqualTo(2000);
        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(storage).upload(any(Path.class), key.capture(), eq("image/png"));
        assertThat(key.getValue()).startsWith("studio/assets/7/").endsWith(".png").isEqualTo(
                "studio/assets/7/" + dto.id() + ".png");
    }

    @Test
    void adminAddsToSharedCatalogFileWithoutExtensionOrType() {
        user.setRole(Role.ADMIN);
        String key = "studio/uploads/7/6f1c2d4e-5a6b-4c7d-8e9f-0a1b2c3d4e5f";
        when(storage.head(key)).thenReturn(Optional.of(HeadObjectResponse.builder().contentLength(900 * MIB).build()));

        var dto = service.saveAsset(user, new StudioAssetRequestDTO(key, "BACKGROUND", "Фон", true));

        assertThat(dto.shared()).isTrue();
        verify(storage).upload(any(Path.class), eq("studio/assets/7/" + dto.id()), eq("application/octet-stream"));
        ArgumentCaptor<StudioAsset> saved = ArgumentCaptor.forClass(StudioAsset.class);
        verify(assets).save(saved.capture());
        assertThat(saved.getValue().getContentType()).isEqualTo("application/octet-stream");
        verify(assets, never()).countByUserIdAndSharedFalse(any());
    }

    @Test
    void libraryUploadIsChecked() {
        when(assets.countByUserIdAndSharedFalse(7L)).thenReturn((long) StudioService.MAX_OWN_ASSETS);
        assertThatThrownBy(() -> service.saveAsset(user, new StudioAssetRequestDTO(BANNER, "BANNER", "Лого", false)))
                .hasMessage("В библиотеке до 60 файлов. Удалите ненужные.");

        when(assets.countByUserIdAndSharedFalse(7L)).thenReturn(0L);
        assertThatThrownBy(() -> service.saveAsset(user, new StudioAssetRequestDTO(BANNER, "BANNER", "Лого", false)))
                .hasMessage("Файл не загрузился.");
        head(BANNER, 31 * MIB, "image/png");
        assertThatThrownBy(() -> service.saveAsset(user, new StudioAssetRequestDTO(BANNER, "BACKGROUND", "Фон", false)))
                .hasMessage("Файл больше 30 МиБ.");
    }

    @Test
    void leftoverTempFileDoesNotBreakSaving() throws Exception {
        head(BANNER, 10, "image/png");
        Path[] temp = new Path[1];
        doAnswer(inv -> {
            // временный файл превратился в папку с содержимым: удалить его не выйдет, сохранение всё равно проходит
            temp[0] = inv.getArgument(1);
            Files.delete(temp[0]);
            Files.createDirectories(temp[0].resolve("inside"));
            return null;
        }).when(storage).download(eq(BANNER), any());
        try {
            assertThat(service.saveAsset(user, new StudioAssetRequestDTO(BANNER, "BANNER", "Лого", false)).name())
                    .isEqualTo("Лого");
            assertThat(temp[0]).isDirectory();
        } finally {
            if (temp[0] != null) {
                Files.deleteIfExists(temp[0].resolve("inside"));
                Files.deleteIfExists(temp[0]);
            }
        }
    }

    @Test
    void ownerAndAdminCanDeleteLibraryFiles() {
        StudioAsset mine = asset(7L, StudioAssetKind.BANNER, false, false);
        service.deleteAsset(user, mine.getId());
        verify(assets).delete(mine);
        verify(storage).delete(mine.getStorageKey());

        StudioAsset shared = asset(9L, StudioAssetKind.BACKGROUND, true, false);
        assertThatThrownBy(() -> service.deleteAsset(user, shared.getId())).hasMessage("Файл не найден.");
        user.setRole(Role.ADMIN);
        service.deleteAsset(user, shared.getId());
        verify(storage).delete(shared.getStorageKey());
    }

    // ───────────────────────── шаблон для видео из чата ─────────────────────────

    @Test
    void templateWithRemovedLibraryFilesIsRejected() {
        StudioTemplate banner = StudioTemplate.builder().id(UUID.randomUUID()).userId(7L)
                .settings("{\"mode\":\"strip\"}").build();
        assertThatThrownBy(() -> service.enqueueFromTemplate(user, banner, "chat.mp4", SOURCE, StudioService.Delivery.web()))
                .hasMessageContaining("Баннер шаблона удалён");

        StudioTemplate background = StudioTemplate.builder().id(UUID.randomUUID()).userId(7L)
                .settings("{\"background\":\"file\"}").build();
        assertThatThrownBy(() -> service.enqueueFromTemplate(user, background, "chat.mp4", SOURCE, StudioService.Delivery.web()))
                .hasMessageContaining("Фон шаблона удалён");

        StudioAsset file = asset(7L, StudioAssetKind.BACKGROUND, false, true);
        background.setBackgroundAssetId(file.getId());
        var created = service.enqueueFromTemplate(user, background, "chat.mp4", SOURCE, StudioService.Delivery.web());
        assertThat(created.get(0).getBackgroundKey()).isEqualTo(file.getStorageKey());
    }

    // ───────────────────────── Telegram ─────────────────────────

    @Test
    void freshLinkCodeIsReusedAcrossTabs() {
        when(botInfo.username()).thenReturn("offer_bot");
        profile.setLinkCode("link_abc");
        profile.setLinkCodeExpiresAt(Instant.now().plus(Duration.ofMinutes(25)));

        var link = service.createTelegramLink(user);

        assertThat(link.url()).isEqualTo("https://t.me/offer_bot?start=link_abc");
        assertThat(link.expiresAt()).isEqualTo(profile.getLinkCodeExpiresAt());
        verify(profiles, never()).save(any());

        // осталось меньше 10 минут — новый код
        profile.setLinkCodeExpiresAt(Instant.now().plus(Duration.ofMinutes(5)));
        assertThat(service.createTelegramLink(user).url()).doesNotContain("link_abc");
    }

    @Test
    void telegramStatusShowsBotLink() {
        when(botInfo.enabled()).thenReturn(true);
        when(botInfo.username()).thenReturn("offer_bot");
        profile.setTelegramId(555L);
        profile.setTelegramUsername("anya");

        var status = service.telegramStatus(user);

        assertThat(status.botUrl()).isEqualTo("https://t.me/offer_bot");
        assertThat(status.linked()).isTrue();
        assertThat(status.telegramUsername()).isEqualTo("anya");
    }

    @Test
    void linkConfirmationChecksAccount() {
        StudioProfile orphan = StudioProfile.builder().userId(99L).linkCode("link_orphan")
                .linkCodeExpiresAt(Instant.now().plusSeconds(600)).build();
        when(profiles.findByLinkCode("link_orphan")).thenReturn(Optional.of(orphan));
        assertThatThrownBy(() -> service.confirmTelegramLink("link_orphan", 1L, null)).hasMessage("Учётка не найдена.");

        // в учётку входят только через другой Telegram — перепривязать нельзя
        User tgOnly = User.builder().id(8L).role(Role.CREATOR).username("tg:777").build();
        StudioProfile tgProfile = StudioProfile.builder().userId(8L).telegramId(777L).linkCode("link_tg")
                .linkCodeExpiresAt(Instant.now().plusSeconds(600)).build();
        when(users.findById(8L)).thenReturn(Optional.of(tgOnly));
        when(profiles.findById(8L)).thenReturn(Optional.of(tgProfile));
        when(profiles.findByLinkCode("link_tg")).thenReturn(Optional.of(tgProfile));
        assertThatThrownBy(() -> service.confirmTelegramLink("link_tg", 1L, null))
                .isInstanceOfSatisfying(StudioException.class, e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT))
                .hasMessageContaining("другой Telegram");

        assertThatThrownBy(() -> service.confirmTelegramLink("link_none", 1L, null)).hasMessageContaining("устарела");
    }

    @Test
    void unlinkClearsTelegram() {
        profile.setTelegramId(555L);
        profile.setTelegramUsername("anya");

        service.unlinkTelegram(user);

        assertThat(profile.getTelegramId()).isNull();
        assertThat(profile.getTelegramUsername()).isNull();
    }

    // ───────────────────────── JSON ─────────────────────────

    @Test
    void brokenJsonIsAnInternalError() {
        assertThatThrownBy(() -> service.read("{", StudioSettings.class)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.read("{", new TypeReference<List<StudioCaptions.Cue>>() {}))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> service.write(new Object())).isInstanceOf(IllegalStateException.class);
        assertThat(StudioService.trimName(null)).isEqualTo("video.mp4");
        assertThat(StudioService.trimName("x".repeat(200))).hasSize(160);
    }
}

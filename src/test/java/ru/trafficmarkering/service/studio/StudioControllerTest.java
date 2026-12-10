package ru.trafficmarkering.service.studio;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.controller.StudioController;
import ru.trafficmarkering.dto.studio.StudioAssetDTO;
import ru.trafficmarkering.dto.studio.StudioJobDTO;
import ru.trafficmarkering.dto.studio.StudioTelegramLinkDTO;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.studio.StudioJob;
import ru.trafficmarkering.model.studio.StudioProfile;
import ru.trafficmarkering.service.auth.CurrentUserService;
import ru.trafficmarkering.service.studio.telegram.StudioNotifier;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpStatus.UNAUTHORIZED;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Контроллер студии отдельно от приложения: ветки, которым в бизнес-тесте нужны настоящее хранилище S3
 * или подключённый Telegram-бот (создание задачи, сохранение в библиотеку, отправка в чат, ссылка привязки).
 */
class StudioControllerTest {

    private final StudioService studio = mock(StudioService.class);
    private final StudioNotifier notifier = mock(StudioNotifier.class);
    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final User user = User.builder().id(7L).role(Role.CREATOR).username("anya@example.com").build();
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new StudioController(studio, notifier, currentUser)).build();
        when(currentUser.require(Role.CREATOR)).thenReturn(user);
        when(currentUser.require()).thenReturn(user);
    }

    private static StudioJobDTO jobDTO(UUID id) {
        return new StudioJobDTO(id, "QUEUED", "WEB", "clip.mp4", 0, 0L, null, new StudioSettings(), null, null,
                null, null, null, null, null, null, false, Instant.now(), null, null);
    }

    @Test
    void createsJobs() throws Exception {
        UUID id = UUID.randomUUID();
        when(studio.createFromWeb(eq(user), any())).thenReturn(List.of(jobDTO(id)));

        mvc.perform(post("/api/studio/jobs").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("sourceKey", "studio/uploads/7/a.mp4",
                                "filename", "clip.mp4", "settings", Map.of("format", "vertical")))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$[0].id").value(id.toString()));
    }

    @Test
    void sendsReadyVideoToLinkedTelegram() throws Exception {
        UUID id = UUID.randomUUID();
        StudioJob job = StudioJob.builder().id(id).build();
        when(studio.profile(7L)).thenReturn(StudioProfile.builder().userId(7L).telegramId(555L).build());
        when(studio.own(user, id)).thenReturn(job);

        mvc.perform(post("/api/studio/jobs/{id}/telegram", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Отправлено в Telegram"));
        verify(notifier).sendExisting(job, 555L);
    }

    @Test
    void savesAndDeletesLibraryFiles() throws Exception {
        UUID id = UUID.randomUUID();
        when(studio.saveAsset(eq(user), any())).thenReturn(new StudioAssetDTO(id, "BANNER", "Лого", false, true, false,
                10, "https://files/a.png", Instant.now()));

        mvc.perform(post("/api/studio/assets").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsBytes(Map.of("key", "studio/uploads/7/a.png", "kind", "BANNER",
                                "name", "Лого"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Лого"));
        mvc.perform(delete("/api/studio/assets/{id}", id)).andExpect(status().isNoContent());
        verify(studio).deleteAsset(user, id);
    }

    @Test
    void createsTelegramLink() throws Exception {
        when(studio.createTelegramLink(user)).thenReturn(new StudioTelegramLinkDTO("https://t.me/bot?start=link_1",
                Instant.parse("2026-01-01T00:00:00Z")));

        mvc.perform(post("/api/studio/telegram/link"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.url").value("https://t.me/bot?start=link_1"));
    }

    @Test
    void retryWithoutBodyKeepsQuality() throws Exception {
        UUID id = UUID.randomUUID();
        when(studio.retry(user, id, null)).thenReturn(jobDTO(id));

        mvc.perform(post("/api/studio/jobs/{id}/retry", id)).andExpect(status().isOk());
        verify(studio).retry(user, id, null);
    }

    @Test
    void statusErrorsWithoutReasonGetGenericMessage() throws Exception {
        when(currentUser.require(Role.CREATOR)).thenThrow(new ResponseStatusException(UNAUTHORIZED));

        mvc.perform(get("/api/studio/assets"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Ошибка запроса"));
    }
}

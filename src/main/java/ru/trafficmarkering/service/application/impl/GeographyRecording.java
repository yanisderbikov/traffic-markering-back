package ru.trafficmarkering.service.application.impl;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.annotation.Transactional;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.repository.GetterApplication;
import ru.trafficmarkering.service.auth.CurrentUserService;
import ru.trafficmarkering.service.storage.FileStorage;

@RestController
@RequestMapping("/api/files/geography-proof")
@RequiredArgsConstructor
public class GeographyRecording {
    private final FileStorage storage;
    private final CurrentUserService current;
    private final GetterApplication applications;
    private static final Map<String,String> TYPES = Map.of(
            "video/mp4","mp4","video/quicktime","mov","video/webm","webm");

    public record Upload(String contentType, long size) {}

    private static String prefix(User creator) {
        return "geography-proofs/" + creator.getId();
    }

    @PostMapping("/presign")
    public FileStorage.PresignedUpload presign(@RequestBody Upload input) {
        User creator = current.require(Role.CREATOR);
        String mime = input.contentType() == null ? "" : input.contentType().toLowerCase(Locale.ROOT);
        if (!TYPES.containsKey(mime) || input.size() <= 0 || input.size() > 200L * 1024 * 1024) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Нужна запись MP4, MOV или WebM до 200 МБ");
        }
        return storage.presignUpload("geography." + TYPES.get(mime), mime, prefix(creator));
    }

    static void attach(Application application, String key) {
        if (application.getCampaign().viewRegion().isWorld()) return;
        String path = prefix(application.getCreator()) + "/";
        if (key == null || !key.startsWith(path) || key.length() > 1024
                || !key.substring(path.length()).matches("[a-zA-Z0-9_-]+[.](mp4|mov|webm)")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Приложите запись географии аудитории");
        }
        application.setGeographyProofKey(key);
    }

    @GetMapping("/{id}")
    @Transactional(readOnly = true)
    public Map<String,String> review(@PathVariable("id") UUID id) {
        Role role = current.require().getRole();
        if (role != Role.SUPER_ADMIN && role != Role.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        Application row = applications.getById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (row.getGeographyProofKey() == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return Map.of("url", storage.presignedUrl(row.getGeographyProofKey()));
    }
}

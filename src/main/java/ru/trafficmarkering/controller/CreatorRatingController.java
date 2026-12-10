package ru.trafficmarkering.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.dto.rating.CreatorRatingDetailDTO;
import ru.trafficmarkering.dto.rating.CreatorRatingPageDTO;
import ru.trafficmarkering.dto.rating.CreatorRatingTopDTO;
import ru.trafficmarkering.service.rating.CreatorRatingService;

import java.util.Map;

@RestController
@RequestMapping("/api/rating")
@RequiredArgsConstructor
@Tag(name = "CreatorRating", description = "Рейтинг креаторов по заработку за просмотры; сводка кешируется на час")
public class CreatorRatingController {

    private final CreatorRatingService creatorRatingService;

    @Operation(summary = "Топ креаторов",
            description = "Первые места рейтинга для плашки на главной; limit от 1 до 10, суммы в копейках",
            security = @SecurityRequirement(name = "Bearer"))
    @GetMapping("/top")
    public ResponseEntity<CreatorRatingTopDTO> ratingTop(@RequestParam(name = "limit", defaultValue = "3") int limit) {
        return ResponseEntity.ok(creatorRatingService.top(limit));
    }

    @Operation(summary = "Рейтинг креаторов",
            description = "Постранично, по убыванию заработка; page с нуля, size от 1 до 100",
            security = @SecurityRequirement(name = "Bearer"))
    @GetMapping
    public ResponseEntity<CreatorRatingPageDTO> ratingPage(@RequestParam(name = "page", defaultValue = "0") int page,
                                                           @RequestParam(name = "size", defaultValue = "20") int size) {
        return ResponseEntity.ok(creatorRatingService.page(page, size));
    }

    @Operation(summary = "Креатор в рейтинге",
            description = "Место и сколько креатор получил по каждому объявлению; 404 — начислений у него нет",
            security = @SecurityRequirement(name = "Bearer"))
    @GetMapping("/creators/{userId}")
    public ResponseEntity<CreatorRatingDetailDTO> ratingCreator(@PathVariable("userId") Long userId) {
        return ResponseEntity.ok(creatorRatingService.creator(userId));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> handleResponseStatus(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode())
                .body(Map.of("message", e.getReason() == null ? "Ошибка запроса" : e.getReason()));
    }
}

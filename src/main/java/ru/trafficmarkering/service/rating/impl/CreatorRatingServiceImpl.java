package ru.trafficmarkering.service.rating.impl;

import com.google.common.base.Ticker;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.util.concurrent.UncheckedExecutionException;
import lombok.extern.log4j.Log4j2;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.dto.rating.CreatorCampaignEarningDTO;
import ru.trafficmarkering.dto.rating.CreatorRatingDetailDTO;
import ru.trafficmarkering.dto.rating.CreatorRatingPageDTO;
import ru.trafficmarkering.dto.rating.CreatorRatingRowDTO;
import ru.trafficmarkering.dto.rating.CreatorRatingTopDTO;
import ru.trafficmarkering.service.rating.CreatorRatingService;
import ru.trafficmarkering.service.rating.CreatorRatingSnapshot;
import ru.trafficmarkering.service.rating.CreatorRatingSnapshot.CreatorStanding;
import ru.trafficmarkering.service.rating.CreatorRatingSource;

import java.time.Duration;
import java.util.List;

/**
 * Рейтинг через Guava {@link LoadingCache}: сводка живёт {@code rating.cache-ttl} (по умолчанию час).
 * Пока она свежая, плашка на главной, страница рейтинга и страница креатора читают её
 * без единого запроса в базу. Пересчитывает её фоновая задача {@link #warm()} — чаще, чем истекает
 * срок, поэтому пользовательский запрос на пересчёт не попадает: пока идёт пересчёт, все получают
 * прежнюю сводку. Считать на запросе приходится, только если задача ещё не успела отработать
 * после старта или пересчёт подряд падал до истечения срока; тогда считает один запрос из пришедших.
 */
@Service
@Log4j2
class CreatorRatingServiceImpl implements CreatorRatingService {

    static final int MAX_TOP = 10;
    static final int MAX_PAGE_SIZE = 100;

    /** Сводка одна на всех, ключ кеша — просто константа */
    private static final String SNAPSHOT = "creator-rating";

    private final LoadingCache<String, CreatorRatingSnapshot> cache;

    @Autowired
    CreatorRatingServiceImpl(CreatorRatingSource source,
                             @Value("${rating.cache-ttl:PT1H}") Duration ttl) {
        this(source, ttl, Ticker.systemTicker());
    }

    /** Ticker подменяют тесты, чтобы проверить срок жизни кеша без ожидания */
    CreatorRatingServiceImpl(CreatorRatingSource source, Duration ttl, Ticker ticker) {
        this.cache = CacheBuilder.newBuilder()
                .maximumSize(1)
                .ticker(ticker)
                .expireAfterWrite(ttl)
                .build(CacheLoader.from(() -> {
                    long started = System.nanoTime();
                    CreatorRatingSnapshot snapshot = source.load();
                    log.info("Рейтинг креаторов пересчитан: {} креаторов за {} мс", snapshot.size(),
                            Duration.ofNanos(System.nanoTime() - started).toMillis());
                    return snapshot;
                }));
    }

    @Override
    public CreatorRatingTopDTO top(int limit) {
        CreatorRatingSnapshot snapshot = snapshot();
        int count = Math.min(clamp(limit, 1, MAX_TOP), snapshot.size());
        return new CreatorRatingTopDTO(rows(snapshot.standings().subList(0, count)), snapshot.size(),
                snapshot.calculatedAt().toString());
    }

    @Override
    public CreatorRatingPageDTO page(int page, int size) {
        CreatorRatingSnapshot snapshot = snapshot();
        int pageSize = clamp(size, 1, MAX_PAGE_SIZE);
        int total = snapshot.size();
        int totalPages = total == 0 ? 0 : (total + pageSize - 1) / pageSize;
        int pageNumber = Math.max(page, 0);
        long from = Math.min((long) pageNumber * pageSize, total);
        int to = (int) Math.min(from + pageSize, total);
        return new CreatorRatingPageDTO(rows(snapshot.standings().subList((int) from, to)), pageNumber, pageSize,
                total, totalPages, snapshot.calculatedAt().toString());
    }

    @Override
    public CreatorRatingDetailDTO creator(Long userId) {
        CreatorRatingSnapshot snapshot = snapshot();
        CreatorStanding standing = (userId == null ? null : snapshot.find(userId).orElse(null));
        if (standing == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Креатора нет в рейтинге");
        }
        return new CreatorRatingDetailDTO(standing.place(), standing.userId(), standing.name(),
                standing.earnedKopecks(), snapshot.size(),
                standing.lastEarningAt() != null ? standing.lastEarningAt().toString() : null,
                standing.campaigns().stream().map(CreatorCampaignEarningDTO::from).toList(),
                snapshot.calculatedAt().toString());
    }

    /**
     * Пересчёт по расписанию. Guava {@code refresh} отдаёт старую сводку, пока считает новую,
     * а при ошибке оставляет старую — её срок не продлевается, и при долгой поломке рейтинг
     * дойдёт до ошибки на запросе, а не будет вечно показывать устаревшие места.
     */
    @Scheduled(fixedDelayString = "${rating.refresh-ms:1800000}",
            initialDelayString = "${rating.refresh-initial-delay-ms:20000}")
    void warm() {
        cache.refresh(SNAPSHOT);
    }

    private CreatorRatingSnapshot snapshot() {
        try {
            return cache.getUnchecked(SNAPSHOT);
        } catch (UncheckedExecutionException e) {
            // Неудачный пересчёт в кеш не попадает: следующий запрос попробует снова
            log.error("Не удалось посчитать рейтинг креаторов", e.getCause());
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Рейтинг временно недоступен");
        }
    }

    private static List<CreatorRatingRowDTO> rows(List<CreatorStanding> standings) {
        return standings.stream().map(CreatorRatingRowDTO::from).toList();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}

package ru.trafficmarkering.service.rating.impl;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.service.auth.CurrentUserService;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/rating/leaderboards")
public class OfferLeaderboardController {
    private final CurrentUserService current;
    private final JdbcTemplate db;

    public record Input(String title, Instant start, Instant end, String terms, String prizes) {}
    public record Score(String nick, long views) {}
    public record Board(UUID id, String title, Instant start, Instant end, String terms,
                        String prizes, List<Score> rows) {}

    private static final String TOP = """
            WITH latest AS (
                SELECT DISTINCT ON (application_id) application_id,creator_id,approved_at,score
                FROM offer_leader_event
                WHERE submitted_at >= ? AND submitted_at < ? AND recorded_at < ?
                ORDER BY application_id,seq DESC
            ), totals AS (
                SELECT creator_id, sum(score)::bigint AS views
                FROM latest WHERE score > 0 AND approved_at < ?
                GROUP BY creator_id
            )
            SELECT t.creator_id,t.views,p.display_name,u.name,u.username
            FROM totals t JOIN users u ON u.id=t.creator_id
            LEFT JOIN creator_profile p ON p.user_id=t.creator_id
            ORDER BY t.views DESC,t.creator_id ASC LIMIT 30
            """;

    private Board standings(Board period) {
        Timestamp end = Timestamp.from(period.end());
        List<Score> rows = db.query(TOP, (rs, i) -> new Score(
                LedgerCreatorRatingSource.publicName(rs.getLong("creator_id"), rs.getString("display_name"),
                        rs.getString("name"), rs.getString("username")),
                rs.getLong("views")), Timestamp.from(period.start()), end, end, end);
        return new Board(period.id(), period.title(), period.start(), period.end(),
                period.terms(), period.prizes(), rows);
    }

    @GetMapping
    @Transactional(readOnly = true)
    public List<Board> list() {
        if (current.require().getRole() == Role.SERVICE) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        List<Board> periods = db.query("""
            SELECT id,title,starts_at,ends_at,terms,prizes FROM offer_leaderboard
            ORDER BY CASE WHEN now() >= starts_at AND now() < ends_at THEN 0
                          WHEN starts_at > now() THEN 1 ELSE 2 END,
                     CASE WHEN starts_at > now() THEN starts_at END ASC, ends_at DESC, id
            """, (rs, i) -> new Board(rs.getObject("id", UUID.class), rs.getString("title"),
                rs.getTimestamp("starts_at").toInstant(), rs.getTimestamp("ends_at").toInstant(),
                rs.getString("terms"), rs.getString("prizes"), List.of()));
        return periods.stream().map(this::standings).toList();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Board create(@RequestBody Input input) {
        User actor = current.require();
        if (actor.getRole() != Role.SUPER_ADMIN) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if (input.title() == null || input.title().isBlank() || input.title().length() > 100
                || input.start() == null || input.end() == null || !input.end().isAfter(input.start())
                || input.terms() == null || input.terms().isBlank() || input.terms().length() > 5000
                || (input.prizes() != null && input.prizes().length() > 3000)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Проверьте название, период и условия");
        }
        Board created = new Board(UUID.randomUUID(), input.title().strip(), input.start(), input.end(),
                input.terms().strip(), input.prizes() == null ? "" : input.prizes().strip(), List.of());
        db.update("""
                INSERT INTO offer_leaderboard(id,title,starts_at,ends_at,terms,prizes,created_by)
                VALUES (?,?,?,?,?,?,?)
                """, created.id(), created.title(), Timestamp.from(created.start()), Timestamp.from(created.end()),
                created.terms(), created.prizes(), actor.getId());
        return standings(created);
    }
}

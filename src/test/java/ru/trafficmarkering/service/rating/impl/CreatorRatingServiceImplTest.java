package ru.trafficmarkering.service.rating.impl;

import com.google.common.base.Ticker;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.dto.rating.CreatorRatingDetailDTO;
import ru.trafficmarkering.dto.rating.CreatorRatingPageDTO;
import ru.trafficmarkering.dto.rating.CreatorRatingRowDTO;
import ru.trafficmarkering.dto.rating.CreatorRatingTopDTO;
import ru.trafficmarkering.service.rating.CreatorRatingSnapshot;
import ru.trafficmarkering.service.rating.CreatorRatingSnapshot.CampaignEarning;
import ru.trafficmarkering.service.rating.CreatorRatingSnapshot.CreatorStanding;
import ru.trafficmarkering.service.rating.CreatorRatingSource;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CreatorRatingServiceImplTest {

    private static final Instant AT = Instant.parse("2026-12-10T12:00:00Z");

    private final CreatorRatingSource source = mock(CreatorRatingSource.class);
    private final AtomicLong nanos = new AtomicLong();
    private final Ticker ticker = new Ticker() {
        @Override
        public long read() {
            return nanos.get();
        }
    };
    private final CreatorRatingServiceImpl service =
            new CreatorRatingServiceImpl(source, Duration.ofHours(1), ticker);

    @Test
    void readsLedgerOncePerTtlForAllEndpoints() {
        when(source.load()).thenReturn(snapshot(5));

        service.top(3);
        service.page(0, 20);
        service.creator(2L);
        nanos.addAndGet(Duration.ofMinutes(59).toNanos());
        service.top(3);
        verify(source, times(1)).load();

        nanos.addAndGet(Duration.ofMinutes(2).toNanos());
        service.top(3);
        verify(source, times(2)).load();
    }

    @Test
    void topIsClampedAndCountsEveryone() {
        when(source.load()).thenReturn(snapshot(25));

        CreatorRatingTopDTO top = service.top(3);
        assertThat(top.creators()).extracting(CreatorRatingRowDTO::place).containsExactly(1, 2, 3);
        assertThat(top.totalCreators()).isEqualTo(25);
        assertThat(service.top(1000).creators()).hasSize(CreatorRatingServiceImpl.MAX_TOP);
        assertThat(service.top(0).creators()).hasSize(1);
    }

    @Test
    void pagesThroughRating() {
        when(source.load()).thenReturn(snapshot(45));

        CreatorRatingPageDTO last = service.page(2, 20);
        assertThat(last.items()).extracting(CreatorRatingRowDTO::place).containsExactly(41, 42, 43, 44, 45);
        assertThat(last.totalItems()).isEqualTo(45);
        assertThat(last.totalPages()).isEqualTo(3);
        assertThat(service.page(9, 20).items()).isEmpty();
        assertThat(service.page(-1, 100_000).size()).isEqualTo(CreatorRatingServiceImpl.MAX_PAGE_SIZE);
    }

    @Test
    void creatorDetailOr404() {
        when(source.load()).thenReturn(snapshot(3));

        CreatorRatingDetailDTO detail = service.creator(2L);
        assertThat(detail.place()).isEqualTo(2);
        assertThat(detail.totalCreators()).isEqualTo(3);
        assertThat(detail.campaigns()).singleElement()
                .satisfies(row -> assertThat(row.campaignPublicId()).isEqualTo("C2"));

        assertThatThrownBy(() -> service.creator(99L))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void failedLoadIsNotCachedAndAnswers503() {
        when(source.load()).thenThrow(new RuntimeException("Database exception")).thenReturn(snapshot(1));

        assertThatThrownBy(() -> service.top(3))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        assertThat(service.top(3).creators()).hasSize(1);
    }

    private static CreatorRatingSnapshot snapshot(int creators) {
        List<CreatorStanding> standings = IntStream.rangeClosed(1, creators)
                .mapToObj(place -> new CreatorStanding(place, (long) place, "Креатор " + place,
                        (creators - place + 1) * 100L,
                        List.of(new CampaignEarning("C" + place, "Объявление " + place,
                                (creators - place + 1) * 100L, 1, AT)), AT))
                .toList();
        return new CreatorRatingSnapshot(standings, AT);
    }
}

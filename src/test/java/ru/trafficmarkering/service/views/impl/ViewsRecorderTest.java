package ru.trafficmarkering.service.views.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.application.ApplicationViewSnapshot;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.application.ViewSource;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.repository.GetterApplication;
import ru.trafficmarkering.repository.SaverApplication;
import ru.trafficmarkering.repository.SaverViewSnapshot;
import ru.trafficmarkering.service.fraud.FraudCheckService;
import ru.trafficmarkering.service.views.VideoMetrics;
import ru.trafficmarkering.service.views.ViewCount;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Запись замера: снимок в историю, просмотры не убывают, деньги пересчитываются только когда есть что */
class ViewsRecorderTest {

    private static final Instant NOW = Instant.parse("2026-12-01T12:00:00Z");

    private final GetterApplication getter = mock(GetterApplication.class);
    private final SaverApplication saver = mock(SaverApplication.class);
    private final SaverViewSnapshot snapshots = mock(SaverViewSnapshot.class);
    private final FraudCheckService fraud = mock(FraudCheckService.class);
    private final ViewsRecorder recorder = new ViewsRecorder(getter, saver, snapshots, fraud);

    private final Campaign campaign = Campaign.builder().id(UUID.randomUUID()).build();

    @BeforeEach
    void setUp() {
        when(snapshots.save(any(ApplicationViewSnapshot.class))).thenAnswer(inv -> inv.getArgument(0));
        when(saver.save(any(Application.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private Application application(long views) {
        Application application = Application.builder().id(UUID.randomUUID()).campaign(campaign)
                .platform(Platform.YOUTUBE_SHORTS).videoUrl("https://youtu.be/a").views(views).build();
        when(getter.getByIdForUpdate(application.getId())).thenReturn(Optional.of(application));
        return application;
    }

    @Test
    void snapshotKeepsAllMetricsAndFirstPublicationDateIsTaken() {
        Application application = application(100L);
        Instant published = Instant.parse("2026-11-20T08:00:00Z");
        VideoMetrics metrics = new VideoMetrics(published, 10L, 2L, 3L, 4L, 500L, 60L, 5.5, 40.0,
                Map.of("SHORTS", 200L));
        ViewCount fresh = ViewCount.withCountries(250L, Map.of("ru", 200L, "KZ", 50L)).withMetrics(metrics);

        ViewsRecorder.Recorded recorded = recorder.record(application.getId(), fresh, ViewSource.YOUTUBE_API, NOW)
                .orElseThrow();

        ApplicationViewSnapshot snapshot = recorded.snapshot();
        assertThat(snapshot.getViews()).isEqualTo(250L);
        assertThat(snapshot.getCapturedAt()).isEqualTo(NOW);
        assertThat(snapshot.getCountryViews()).isEqualTo(Map.of("RU", 200L, "KZ", 50L));
        assertThat(snapshot.getLikes()).isEqualTo(10L);
        assertThat(snapshot.getReach()).isEqualTo(500L);
        assertThat(snapshot.getEngagedViews()).isEqualTo(60L);
        assertThat(snapshot.getAvgWatchSeconds()).isEqualTo(5.5);
        assertThat(snapshot.getTrafficSources()).containsEntry("SHORTS", 200L);
        assertThat(application.getVideoPublishedAt()).isEqualTo(published);
        assertThat(application.getCountryViews()).isEqualTo(Map.of("RU", 200L, "KZ", 50L));
        assertThat(application.getViewsSyncedAt()).isEqualTo(NOW);
        assertThat(recorded.campaignId()).isEqualTo(campaign.getId());
        assertThat(recorded.accrualAffected()).isTrue();
        verify(saver).save(application);
    }

    @Test
    void viewsNeverGoDownAndKnownPublicationDateStays() {
        Application application = application(1000L);
        Instant known = Instant.parse("2026-01-01T00:00:00Z");
        application.setVideoPublishedAt(known);

        ViewsRecorder.Recorded recorded = recorder.record(application.getId(),
                ViewCount.total(900L).withMetrics(VideoMetrics.empty().withPublishedAt(NOW)),
                ViewSource.TIKTOK_API, NOW).orElseThrow();

        assertThat(application.getViews()).isEqualTo(1000L);
        assertThat(application.getVideoPublishedAt()).isEqualTo(known);
        assertThat(recorded.snapshot().getViews()).isEqualTo(900L);
        assertThat(recorded.accrualAffected()).isFalse();
    }

    @Test
    void sameViewsButChangedGeographyAffectsMoney() {
        Application application = application(100L);
        application.setCountryViews(Map.of("RU", 100L));

        boolean affected = recorder.record(application.getId(),
                ViewCount.withCountries(100L, Map.of("KZ", 100L)), ViewSource.YOUTUBE_API, NOW)
                .orElseThrow().accrualAffected();

        assertThat(affected).isTrue();
        assertThat(application.getCountryViews()).isEqualTo(Map.of("KZ", 100L));
    }

    @Test
    void sameViewsAndGeographyDoNotAffectMoneyUnlessFraudChanged() {
        Application application = application(100L);
        application.setCountryViews(Map.of("RU", 100L));
        ViewCount same = ViewCount.withCountries(100L, Map.of("RU", 100L));

        assertThat(recorder.record(application.getId(), same, ViewSource.YOUTUBE_API, NOW)
                .orElseThrow().accrualAffected()).isFalse();

        when(fraud.check(application)).thenReturn(true);
        assertThat(recorder.record(application.getId(), same, ViewSource.YOUTUBE_API, NOW)
                .orElseThrow().accrualAffected()).isTrue();
    }

    @Test
    void workSubmittedBySnapshotIgnoresNewViewsForMoney() {
        Application application = application(100L);
        application.setSubmittedAt(NOW.minusSeconds(3600));
        application.setBillingViews(100L);

        ViewsRecorder.Recorded recorded = recorder.record(application.getId(), ViewCount.total(5000L),
                ViewSource.SCRAPE_CREATORS, NOW).orElseThrow();

        assertThat(application.getViews()).isEqualTo(5000L);
        assertThat(recorded.accrualAffected()).isFalse();
        ArgumentCaptor<ApplicationViewSnapshot> snapshot = ArgumentCaptor.forClass(ApplicationViewSnapshot.class);
        verify(snapshots).save(snapshot.capture());
        assertThat(snapshot.getValue().getSource()).isEqualTo(ViewSource.SCRAPE_CREATORS);
        assertThat(snapshot.getValue().getCountryViews()).isNull();
    }

    @Test
    void deletedApplicationRecordsNothing() {
        UUID gone = UUID.randomUUID();
        when(getter.getByIdForUpdate(gone)).thenReturn(Optional.empty());

        assertThat(recorder.record(gone, ViewCount.total(1L), ViewSource.YOUTUBE_API, NOW)).isEmpty();
    }
}

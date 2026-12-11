package ru.trafficmarkering.service.rating.impl;

import org.junit.jupiter.api.Test;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.profile.CreatorProfile;
import ru.trafficmarkering.repository.CreatorEarningTotal;
import ru.trafficmarkering.repository.GetterCreatorProfile;
import ru.trafficmarkering.repository.GetterWalletTransaction;
import ru.trafficmarkering.service.rating.CreatorRatingSnapshot;
import ru.trafficmarkering.service.rating.CreatorRatingSnapshot.CreatorStanding;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LedgerCreatorRatingSourceTest {

    private final GetterWalletTransaction getterWalletTransaction = mock(GetterWalletTransaction.class);
    private final GetterCreatorProfile getterCreatorProfile = mock(GetterCreatorProfile.class);
    private final LedgerCreatorRatingSource source =
            new LedgerCreatorRatingSource(getterWalletTransaction, getterCreatorProfile);

    @Test
    void sumsCampaignTotalsPerCreatorAndSortsByTotal() {
        when(getterWalletTransaction.getCreatorEarningTotals()).thenReturn(List.of(
                total(1L, "Аня", "AAA111", "Кроссовки", 150_00L, 2, "2026-12-03T10:00:00Z"),
                total(1L, "Аня", "BBB222", "Кофе", 20_00L, 1, "2026-12-02T10:00:00Z"),
                total(2L, "Борис", "BBB222", "Кофе", 500_00L, 1, "2026-12-04T10:00:00Z")));
        when(getterCreatorProfile.getAllByUserIds(any())).thenReturn(List.of(
                CreatorProfile.builder().user(user(2L)).displayName("  Boris Shorts ").build(),
                CreatorProfile.builder().user(user(1L)).displayName(" ").build()));

        CreatorRatingSnapshot snapshot = source.load();

        assertThat(snapshot.standings()).extracting(CreatorStanding::place, CreatorStanding::name,
                        CreatorStanding::earnedKopecks)
                .containsExactly(
                        tuple(1, "Boris Shorts", 500_00L),
                        tuple(2, "Аня", 170_00L));
        CreatorStanding annaStanding = snapshot.find(1L).orElseThrow();
        assertThat(annaStanding.lastEarningAt()).isEqualTo(Instant.parse("2026-12-03T10:00:00Z"));
        assertThat(annaStanding.campaigns()).hasSize(2);
        assertThat(annaStanding.campaigns().get(0).campaignPublicId()).isEqualTo("AAA111");
        assertThat(annaStanding.campaigns().get(0).earnedKopecks()).isEqualTo(150_00L);
        assertThat(annaStanding.campaigns().get(0).accruals()).isEqualTo(2);
        assertThat(annaStanding.campaigns().get(1).earnedKopecks()).isEqualTo(20_00L);
    }

    @Test
    void deletedCampaignKeepsItsMoneyUnderPlaceholderTitle() {
        when(getterWalletTransaction.getCreatorEarningTotals()).thenReturn(List.of(
                total(1L, "Аня", null, null, 30_00L, 1, "2026-12-01T10:00:00Z")));

        CreatorStanding standing = source.load().standings().get(0);

        assertThat(standing.earnedKopecks()).isEqualTo(30_00L);
        assertThat(standing.campaigns().get(0).campaignPublicId()).isNull();
        assertThat(standing.campaigns().get(0).campaignTitle()).isEqualTo("Объявление удалено");
    }

    @Test
    void neverShowsEmailAsName() {
        when(getterWalletTransaction.getCreatorEarningTotals()).thenReturn(List.of(
                total(7L, "danya@gmail.com", "AAA111", "Кроссовки", 200_00L, 1, "2026-12-01T10:00:00Z"),
                total(8L, "Даня", "AAA111", "Кроссовки", 100_00L, 1, "2026-12-01T10:00:00Z")));
        when(getterCreatorProfile.getAllByUserIds(any())).thenReturn(List.of(
                CreatorProfile.builder().user(user(8L)).displayName("Даня (dan@ya.ru)").build()));

        assertThat(source.load().standings()).extracting(CreatorStanding::name)
                .containsExactly("Креатор #7", "Даня");
    }

    @Test
    void publicNameKeepsOrdinaryNamesAndFallsBackToNumber() {
        assertThat(LedgerCreatorRatingSource.publicName(1L, " Boris ", "Борис", "b@x.ru")).isEqualTo("Boris");
        assertThat(LedgerCreatorRatingSource.publicName(1L, null, "@boris_shorts", "b@x.ru")).isEqualTo("@boris_shorts");
        assertThat(LedgerCreatorRatingSource.publicName(1L, "a@b.co", "ANNA@MAIL.RU", "anna@mail.ru"))
                .isEqualTo("Креатор #1");
        assertThat(LedgerCreatorRatingSource.publicName(2L, " ", null, null)).isEqualTo("Креатор #2");
        assertThat(LedgerCreatorRatingSource.publicName(3L, null, "Иван", "tg:12345")).isEqualTo("Иван");
    }

    @Test
    void hidesAccountNameTakenFromEmailButKeepsProfileName() {
        assertThat(LedgerCreatorRatingSource.publicName(5L, null, "ivan.petrov1987", "Ivan.Petrov1987@mail.ru"))
                .isEqualTo("Креатор #5");
        assertThat(LedgerCreatorRatingSource.publicName(5L, " ", " ivan.petrov1987 ", "ivan.petrov1987@mail.ru"))
                .isEqualTo("Креатор #5");
        assertThat(LedgerCreatorRatingSource.publicName(5L, "Иван Шортс", "ivan.petrov1987", "ivan.petrov1987@mail.ru"))
                .isEqualTo("Иван Шортс");
        assertThat(LedgerCreatorRatingSource.publicName(5L, null, "ivan", "ivan.petrov1987@mail.ru"))
                .isEqualTo("ivan");
    }

    @Test
    void creatorWithRoleFromSuperAdminDoesNotLeakEmailIntoRating() {
        when(getterWalletTransaction.getCreatorEarningTotals()).thenReturn(List.of(new CreatorEarningTotal(
                9L, "ivan.petrov1987", "ivan.petrov1987@mail.ru", "AAA111", "Кроссовки",
                100_00L, 1L, Instant.parse("2026-12-01T10:00:00Z"))));

        assertThat(source.load().standings()).extracting(CreatorStanding::name).containsExactly("Креатор #9");
    }

    @Test
    void emptyLedgerGivesEmptyRatingWithoutProfileLookup() {
        when(getterWalletTransaction.getCreatorEarningTotals()).thenReturn(List.of());

        assertThat(source.load().standings()).isEmpty();
        verify(getterCreatorProfile, never()).getAllByUserIds(any());
    }

    private static User user(Long id) {
        return User.builder().id(id).build();
    }

    private static CreatorEarningTotal total(Long userId, String name, String publicId, String title,
                                             long earned, long accruals, String lastAt) {
        return new CreatorEarningTotal(userId, name, "user" + userId + "@traffic.ru", publicId, title,
                earned, accruals, Instant.parse(lastAt));
    }
}

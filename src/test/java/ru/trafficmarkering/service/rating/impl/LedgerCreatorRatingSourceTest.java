package ru.trafficmarkering.service.rating.impl;

import org.junit.jupiter.api.Test;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.profile.CreatorProfile;
import ru.trafficmarkering.model.wallet.Wallet;
import ru.trafficmarkering.model.wallet.WalletTransaction;
import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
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
import static org.mockito.Mockito.when;

class LedgerCreatorRatingSourceTest {

    private final GetterWalletTransaction getterWalletTransaction = mock(GetterWalletTransaction.class);
    private final GetterCreatorProfile getterCreatorProfile = mock(GetterCreatorProfile.class);
    private final LedgerCreatorRatingSource source =
            new LedgerCreatorRatingSource(getterWalletTransaction, getterCreatorProfile);

    private final User anna = user(1L, "Аня", Role.CREATOR);
    private final User boris = user(2L, "Борис", Role.CREATOR);
    private final User customer = user(3L, "Заказчик", Role.CUSTOMER);
    private final Campaign shoes = campaign("AAA111", "Кроссовки");
    private final Campaign coffee = campaign("BBB222", "Кофе");

    @Test
    void sumsEarningsPerCreatorAndCampaignAndSortsByTotal() {
        when(getterWalletTransaction.getByType(WalletTransactionType.EARNING)).thenReturn(List.of(
                earning(anna, shoes, 100_00L, "2026-12-01T10:00:00Z"),
                earning(anna, shoes, 50_00L, "2026-12-03T10:00:00Z"),
                earning(anna, coffee, 20_00L, "2026-12-02T10:00:00Z"),
                earning(boris, coffee, 500_00L, "2026-12-04T10:00:00Z")));
        when(getterCreatorProfile.getAllByUserIds(any())).thenReturn(List.of(
                CreatorProfile.builder().user(boris).displayName("  Boris Shorts ").build(),
                CreatorProfile.builder().user(anna).displayName(" ").build()));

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
    void skipsNonCreatorsCancelledAndDeletedCampaignsKeepTheirMoney() {
        WalletTransaction rejected = earning(anna, shoes, 999_00L, "2026-12-01T10:00:00Z");
        rejected.setStatus(WalletTransactionStatus.REJECTED);
        when(getterWalletTransaction.getByType(WalletTransactionType.EARNING)).thenReturn(List.of(
                rejected,
                earning(customer, shoes, 1_000_00L, "2026-12-01T10:00:00Z"),
                earning(anna, null, 30_00L, "2026-12-01T10:00:00Z")));

        CreatorRatingSnapshot snapshot = source.load();

        assertThat(snapshot.standings()).hasSize(1);
        CreatorStanding standing = snapshot.standings().get(0);
        assertThat(standing.userId()).isEqualTo(1L);
        assertThat(standing.earnedKopecks()).isEqualTo(30_00L);
        assertThat(standing.campaigns().get(0).campaignPublicId()).isNull();
        assertThat(standing.campaigns().get(0).campaignTitle()).isEqualTo("Объявление удалено");
    }

    @Test
    void neverShowsEmailAsName() {
        User emailNamed = user(7L, "danya@gmail.com", Role.CREATOR);
        User profileWithEmail = user(8L, "Даня", Role.CREATOR);
        when(getterWalletTransaction.getByType(WalletTransactionType.EARNING)).thenReturn(List.of(
                earning(emailNamed, shoes, 200_00L, "2026-12-01T10:00:00Z"),
                earning(profileWithEmail, shoes, 100_00L, "2026-12-01T10:00:00Z")));
        when(getterCreatorProfile.getAllByUserIds(any())).thenReturn(List.of(
                CreatorProfile.builder().user(profileWithEmail).displayName("Даня (dan@ya.ru)").build()));

        assertThat(source.load().standings()).extracting(CreatorStanding::name)
                .containsExactly("Креатор #7", "Даня");
    }

    @Test
    void publicNameKeepsOrdinaryNamesAndFallsBackToNumber() {
        assertThat(LedgerCreatorRatingSource.publicName(1L, " Boris ", "Борис")).isEqualTo("Boris");
        assertThat(LedgerCreatorRatingSource.publicName(1L, null, "@boris_shorts")).isEqualTo("@boris_shorts");
        assertThat(LedgerCreatorRatingSource.publicName(1L, "a@b.co", "ANNA@MAIL.RU")).isEqualTo("Креатор #1");
        assertThat(LedgerCreatorRatingSource.publicName(2L, " ", null)).isEqualTo("Креатор #2");
    }

    @Test
    void emptyLedgerGivesEmptyRatingWithoutProfileLookup() {
        when(getterWalletTransaction.getByType(WalletTransactionType.EARNING)).thenReturn(List.of());

        assertThat(source.load().standings()).isEmpty();
    }

    private static User user(Long id, String name, Role role) {
        return User.builder().id(id).username("user" + id + "@traffic.ru").name(name).role(role).build();
    }

    private static Campaign campaign(String publicId, String title) {
        Campaign campaign = new Campaign();
        campaign.setPublicId(publicId);
        campaign.setTitle(title);
        return campaign;
    }

    private static WalletTransaction earning(User owner, Campaign campaign, long amount, String at) {
        return WalletTransaction.builder()
                .wallet(Wallet.builder().id(owner.getId() * 10).user(owner).build())
                .type(WalletTransactionType.EARNING)
                .amountKopecks(amount)
                .balanceAfterKopecks(amount)
                .campaign(campaign)
                .createdAt(Instant.parse(at))
                .build();
    }
}

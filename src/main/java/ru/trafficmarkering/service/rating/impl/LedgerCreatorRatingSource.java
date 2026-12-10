package ru.trafficmarkering.service.rating.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.wallet.WalletTransaction;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
import ru.trafficmarkering.repository.GetterCreatorProfile;
import ru.trafficmarkering.repository.GetterWalletTransaction;
import ru.trafficmarkering.service.rating.CreatorRatingSnapshot;
import ru.trafficmarkering.service.rating.CreatorRatingSnapshot.CampaignEarning;
import ru.trafficmarkering.service.rating.CreatorRatingSnapshot.CreatorStanding;
import ru.trafficmarkering.service.rating.CreatorRatingSource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Рейтинг из журнала кошельков: заработок креатора — это его проводки EARNING,
 * те же, что он видит у себя в «Финансах». Схему не трогаем и своих запросов не заводим —
 * только существующие {@link GetterWalletTransaction#getByType} и {@link GetterCreatorProfile#getAllByUserIds}.
 */
@Component
@RequiredArgsConstructor
class LedgerCreatorRatingSource implements CreatorRatingSource {

    private static final String DELETED_CAMPAIGN_TITLE = "Объявление удалено";

    /** Что-то@что-то.что-то где угодно в строке: «ivan@mail.ru», «Иван (ivan@mail.ru)» */
    private static final Pattern EMAIL = Pattern.compile("[^\\s@]+@[^\\s@]+\\.[^\\s@]+");

    private static final Comparator<Tally> BY_EARNED = Comparator
            .comparingLong(Tally::earned).reversed()
            .thenComparing(Tally::userId);

    private final GetterWalletTransaction getterWalletTransaction;
    private final GetterCreatorProfile getterCreatorProfile;

    @Override
    @Transactional(readOnly = true)
    public CreatorRatingSnapshot load() {
        Map<Long, Tally> tallies = new HashMap<>();
        for (WalletTransaction transaction : getterWalletTransaction.getByType(WalletTransactionType.EARNING)) {
            User owner = transaction.getWallet() != null ? transaction.getWallet().getUser() : null;
            if (owner == null || owner.getRole() != Role.CREATOR
                    || !transaction.getStatus().countsTowardBalance() || transaction.amount() <= 0) {
                continue;
            }
            tallies.computeIfAbsent(owner.getId(), id -> new Tally(id, owner.getName())).add(transaction);
        }
        Instant now = Instant.now();
        if (tallies.isEmpty()) {
            return CreatorRatingSnapshot.empty(now);
        }
        Map<Long, String> displayNames = displayNames(tallies.keySet());
        List<Tally> ordered = tallies.values().stream().sorted(BY_EARNED).toList();
        List<CreatorStanding> standings = new ArrayList<>(ordered.size());
        for (int i = 0; i < ordered.size(); i++) {
            Tally tally = ordered.get(i);
            String name = publicName(tally.userId(), displayNames.get(tally.userId()), tally.accountName());
            standings.add(new CreatorStanding(i + 1, tally.userId(), name, tally.earned(),
                    tally.campaigns(), tally.lastEarningAt()));
        }
        return new CreatorRatingSnapshot(standings, now);
    }

    /**
     * Имя для рейтинга: из профиля, иначе из учётной записи. Имя с почтой внутри не показываем —
     * некоторые при регистрации пишут адрес вместо имени, а рейтинг видят все вошедшие.
     */
    static String publicName(Long userId, String displayName, String accountName) {
        for (String candidate : new String[]{displayName, accountName}) {
            if (hasText(candidate) && !EMAIL.matcher(candidate).find()) {
                return candidate.trim();
            }
        }
        return "Креатор #" + userId;
    }

    /** Отображаемое имя из профиля креатора — там, где он его заполнил. */
    private Map<Long, String> displayNames(Collection<Long> userIds) {
        return getterCreatorProfile.getAllByUserIds(userIds).stream()
                .filter(profile -> profile.getUser() != null && hasText(profile.getDisplayName()))
                .collect(Collectors.toMap(profile -> profile.getUser().getId(),
                        profile -> profile.getDisplayName().trim(), (first, second) -> first));
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /** Накопитель по одному креатору, пока идём по журналу. */
    private static final class Tally {

        private final Long userId;
        private final String accountName;
        private final Map<String, CampaignTally> byCampaign = new LinkedHashMap<>();
        private long earned;
        private Instant lastEarningAt;

        private Tally(Long userId, String accountName) {
            this.userId = userId;
            this.accountName = accountName;
        }

        void add(WalletTransaction transaction) {
            long amount = transaction.amount();
            earned += amount;
            lastEarningAt = latest(lastEarningAt, transaction.getCreatedAt());
            Campaign campaign = transaction.getCampaign();
            String key = campaign != null ? campaign.getPublicId() : null;
            byCampaign.computeIfAbsent(key, k -> new CampaignTally(campaign)).add(amount, transaction.getCreatedAt());
        }

        Long userId() {
            return userId;
        }

        String accountName() {
            return accountName;
        }

        long earned() {
            return earned;
        }

        Instant lastEarningAt() {
            return lastEarningAt;
        }

        List<CampaignEarning> campaigns() {
            return byCampaign.values().stream()
                    .map(CampaignTally::toEarning)
                    .sorted(Comparator.comparingLong(CampaignEarning::earnedKopecks).reversed()
                            .thenComparing(CampaignEarning::lastEarningAt,
                                    Comparator.nullsLast(Comparator.reverseOrder())))
                    .toList();
        }
    }

    private static final class CampaignTally {

        private final String publicId;
        private final String title;
        private long earned;
        private int accruals;
        private Instant lastEarningAt;

        private CampaignTally(Campaign campaign) {
            this.publicId = campaign != null ? campaign.getPublicId() : null;
            this.title = campaign != null && hasText(campaign.getTitle()) ? campaign.getTitle() : DELETED_CAMPAIGN_TITLE;
        }

        void add(long amount, Instant at) {
            earned += amount;
            accruals++;
            lastEarningAt = latest(lastEarningAt, at);
        }

        CampaignEarning toEarning() {
            return new CampaignEarning(publicId, title, earned, accruals, lastEarningAt);
        }
    }

    private static Instant latest(Instant current, Instant candidate) {
        if (candidate == null) {
            return current;
        }
        return current == null || candidate.isAfter(current) ? candidate : current;
    }
}

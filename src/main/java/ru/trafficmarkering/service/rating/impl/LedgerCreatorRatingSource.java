package ru.trafficmarkering.service.rating.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import ru.trafficmarkering.repository.CreatorEarningTotal;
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
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Рейтинг из журнала кошельков: заработок креатора — это его проводки EARNING,
 * те же, что он видит у себя в «Финансах». База сама складывает их по креатору и объявлению
 * ({@link GetterWalletTransaction#getCreatorEarningTotals}), так что в память приходят итоги,
 * а не весь журнал; имена из профилей — {@link GetterCreatorProfile#getAllByUserIds}.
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

    private static final Comparator<CampaignEarning> CAMPAIGN_ORDER = Comparator
            .comparingLong(CampaignEarning::earnedKopecks).reversed()
            .thenComparing(CampaignEarning::lastEarningAt, Comparator.nullsLast(Comparator.reverseOrder()));

    private final GetterWalletTransaction getterWalletTransaction;
    private final GetterCreatorProfile getterCreatorProfile;

    @Override
    @Transactional(readOnly = true)
    public CreatorRatingSnapshot load() {
        Map<Long, Tally> tallies = new HashMap<>();
        for (CreatorEarningTotal total : getterWalletTransaction.getCreatorEarningTotals()) {
            tallies.computeIfAbsent(total.userId(), id -> new Tally(id, total.accountName(), total.login()))
                    .add(total);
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
            String name = publicName(tally.userId(), displayNames.get(tally.userId()),
                    tally.accountName(), tally.login());
            standings.add(new CreatorStanding(i + 1, tally.userId(), name, tally.earned(),
                    tally.campaigns(), tally.lastEarningAt()));
        }
        return new CreatorRatingSnapshot(standings, now);
    }

    /**
     * Имя для рейтинга: из профиля, иначе из учётной записи. Имя с почтой внутри не показываем —
     * некоторые при регистрации пишут адрес вместо имени, а рейтинг видят все вошедшие.
     * Имя учётной записи, совпадающее с началом почты, тоже прячем: супер-админ, выдавая роль
     * без имени, ставит именно его (ivan.petrov1987 из ivan.petrov1987@mail.ru).
     */
    static String publicName(Long userId, String displayName, String accountName, String login) {
        if (isPublishable(displayName)) {
            return displayName.trim();
        }
        if (isPublishable(accountName) && !accountName.trim().equalsIgnoreCase(emailLocalPart(login))) {
            return accountName.trim();
        }
        return "Креатор #" + userId;
    }

    private static boolean isPublishable(String name) {
        return hasText(name) && !EMAIL.matcher(name).find();
    }

    /** Часть почты до @, если логин — почта; иначе null (у входа через Telegram логин tg:<id>). */
    private static String emailLocalPart(String login) {
        if (login == null) {
            return null;
        }
        int at = login.indexOf('@');
        return at > 0 ? login.substring(0, at).trim() : null;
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

    /** Накопитель по одному креатору: его итоги по объявлениям из агрегирующего запроса. */
    private static final class Tally {

        private final Long userId;
        private final String accountName;
        private final String login;
        private final List<CampaignEarning> campaigns = new ArrayList<>();
        private long earned;
        private Instant lastEarningAt;

        private Tally(Long userId, String accountName, String login) {
            this.userId = userId;
            this.accountName = accountName;
            this.login = login;
        }

        void add(CreatorEarningTotal total) {
            long amount = total.earnedKopecks() != null ? total.earnedKopecks() : 0L;
            earned += amount;
            lastEarningAt = latest(lastEarningAt, total.lastEarningAt());
            boolean deleted = total.campaignPublicId() == null;
            String title = !deleted && hasText(total.campaignTitle()) ? total.campaignTitle() : DELETED_CAMPAIGN_TITLE;
            int accruals = total.accruals() != null ? Math.toIntExact(total.accruals()) : 0;
            campaigns.add(new CampaignEarning(total.campaignPublicId(), title, amount, accruals, total.lastEarningAt()));
        }

        Long userId() {
            return userId;
        }

        String accountName() {
            return accountName;
        }

        String login() {
            return login;
        }

        long earned() {
            return earned;
        }

        Instant lastEarningAt() {
            return lastEarningAt;
        }

        List<CampaignEarning> campaigns() {
            return campaigns.stream().sorted(CAMPAIGN_ORDER).toList();
        }
    }

    private static Instant latest(Instant current, Instant candidate) {
        if (candidate == null) {
            return current;
        }
        return current == null || candidate.isAfter(current) ? candidate : current;
    }
}

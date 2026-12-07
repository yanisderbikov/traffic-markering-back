package ru.trafficmarkering.util;

import ru.trafficmarkering.model.application.PlacementKind;
import ru.trafficmarkering.model.application.RateParts;

import java.util.EnumMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Расчёт работы «ссылка и промокод» по снимку просмотров при подаче.
 * Просмотры округляются вниз до сотен (как в TopGift), деньги — вниз до копейки, как у обычного
 * начисления в {@link PayoutCalculator}. Суммы надбавок считаются нарастающим итогом, поэтому база
 * и надбавки в сумме всегда дают ровно общую сумму, без потерянной или лишней копейки.
 */
public final class SnapshotPayout {

    /** Шаг округления оплачиваемых просмотров вниз */
    public static final long VIEWS_STEP = 100L;

    private SnapshotPayout() {
    }

    /**
     * Оплачиваемые просмотры работы: потолок (новичку антифрод режет просмотры одного ролика),
     * затем округление вниз до сотен.
     *
     * @param cap потолок просмотров; null — без потолка
     */
    public static long billableViews(long payableViews, Long cap) {
        long views = Math.max(0L, payableViews);
        if (cap != null) {
            views = Math.min(views, cap);
        }
        return views / VIEWS_STEP * VIEWS_STEP;
    }

    /**
     * Сумма за работу по ставке, обрезанная потолком на один ролик.
     *
     * @param maxPerVideoKopecks потолок вознаграждения за ролик; null — без потолка
     */
    public static long reward(long billableViews, long ratePerThousandKopecks, Long maxPerVideoKopecks) {
        long amount = PayoutCalculator.accrual(billableViews, ratePerThousandKopecks, Long.MAX_VALUE);
        return maxPerVideoKopecks != null ? Math.min(amount, maxPerVideoKopecks) : amount;
    }

    /** База и выбранные надбавки по отдельности; невыбранная надбавка — 0. */
    public static Breakdown breakdown(long billableViews, RateParts rates, boolean withLink, boolean withPromo) {
        return breakdown(billableViews, rates, kind -> kind == PlacementKind.LINK ? withLink
                : kind == PlacementKind.PROMO && withPromo);
    }

    /**
     * База и выбранные надбавки по отдельности, нарастающим итогом в порядке {@link PlacementKind}:
     * каждая надбавка — прирост суммы, поэтому всё вместе равно сумме по полной ставке до копейки.
     */
    public static Breakdown breakdown(long billableViews, RateParts rates, Predicate<PlacementKind> selected) {
        long base = PayoutCalculator.accrual(billableViews, rates.base(), Long.MAX_VALUE);
        Map<PlacementKind, Long> bonuses = new EnumMap<>(PlacementKind.class);
        long rate = rates.base();
        long total = base;
        for (PlacementKind kind : PlacementKind.values()) {
            if (!selected.test(kind)) {
                bonuses.put(kind, 0L);
                continue;
            }
            rate += rates.bonus(kind);
            long next = PayoutCalculator.accrual(billableViews, rate, Long.MAX_VALUE);
            bonuses.put(kind, next - total);
            total = next;
        }
        return new Breakdown(base, bonuses.get(PlacementKind.LINK), bonuses.get(PlacementKind.PROMO),
                bonuses.get(PlacementKind.DESCRIPTION), bonuses.get(PlacementKind.COMMENT), total);
    }

    /** Суммы в копейках; gross = base + все надбавки, до потолка на ролик и остатка бюджета. */
    public record Breakdown(long base, long link, long promo, long description, long comment, long gross) {

        public Breakdown(long base, long link, long promo, long gross) {
            this(base, link, promo, 0L, 0L, gross);
        }
    }
}

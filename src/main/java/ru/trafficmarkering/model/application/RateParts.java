package ru.trafficmarkering.model.application;

import java.util.function.Predicate;

/**
 * Состав ставки за 1000 просмотров, в копейках: база платится за сам рекламный ролик, надбавки — за ссылку
 * в профиле, промокод в закрепе, ссылку в описании ролика и в комментарии, каждая независимо от других.
 */
public record RateParts(long base, long link, long promo, long description, long comment) {

    /** Ставка «ссылки и промокода» без надбавок за ссылку под роликом. */
    public RateParts(long base, long link, long promo) {
        this(base, link, promo, 0L, 0L);
    }

    public long bonus(PlacementKind kind) {
        return switch (kind) {
            case LINK -> link;
            case PROMO -> promo;
            case DESCRIPTION -> description;
            case COMMENT -> comment;
        };
    }

    public long rate(boolean withLink, boolean withPromo) {
        return base + (withLink ? link : 0L) + (withPromo ? promo : 0L);
    }

    /** База и те надбавки, что отобраны условием. */
    public long rate(Predicate<PlacementKind> included) {
        long rate = base;
        for (PlacementKind kind : PlacementKind.values()) {
            if (included.test(kind)) {
                rate += bonus(kind);
            }
        }
        return rate;
    }

    public long full() {
        return base + link + promo + description + comment;
    }
}

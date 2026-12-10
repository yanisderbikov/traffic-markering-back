package ru.trafficmarkering.model.application;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.trafficmarkering.model.campaign.ViewRegion;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ApplicationModelGapsTest {

    @Test
    @DisplayName("Надбавка из пути ручки: link/promo в любом регистре, прочее — null")
    void placementKindFromPath() {
        assertThat(PlacementKind.fromPath(" Link ")).isEqualTo(PlacementKind.LINK);
        assertThat(PlacementKind.fromPath("PROMO")).isEqualTo(PlacementKind.PROMO);
        assertThat(PlacementKind.fromPath("bonus")).isNull();
        assertThat(PlacementKind.fromPath(null)).isNull();
    }

    @Test
    @DisplayName("Снимок просмотров: без географии регион СНГ не посчитать, с географией — только СНГ")
    void snapshotPayableViewsByRegion() {
        ApplicationViewSnapshot unknown = ApplicationViewSnapshot.builder().views(1_000L).build();
        assertThat(unknown.payableViews(ViewRegion.WORLD)).isEqualTo(PayableViews.of(1_000L));
        assertThat(unknown.payableViews(null)).isEqualTo(PayableViews.of(1_000L));
        assertThat(unknown.payableViews(ViewRegion.CIS)).isEqualTo(PayableViews.withoutGeography());

        ApplicationViewSnapshot known = ApplicationViewSnapshot.builder().views(1_000L)
                .countryViews(Map.of("RU", 600L, "US", 300L, "KZ", 500L)).build();
        // По странам набралось больше, чем всего просмотров, — платим не больше общего числа
        assertThat(known.payableViews(ViewRegion.CIS)).isEqualTo(PayableViews.of(1_000L));
        ApplicationViewSnapshot partial = ApplicationViewSnapshot.builder().views(1_000L)
                .countryViews(Map.of("RU", 400L, "US", 600L)).build();
        assertThat(partial.payableViews(ViewRegion.CIS)).isEqualTo(PayableViews.of(400L));
    }

    @Test
    @DisplayName("Промокод-надбавка создаётся лениво и снимается выбором")
    void promoPlacementLazyAndDeselect() {
        Application application = Application.builder().build();
        Placement promo = application.promo();
        assertThat(promo).isSameAs(application.placement(PlacementKind.PROMO));
        assertThat(promo.state()).isEqualTo(PlacementState.NOT_SELECTED);

        promo.resubmit("placement-proofs/1.png", "https://t.me/x");
        assertThat(promo.state()).isEqualTo(PlacementState.PENDING);
        promo.deselect();
        assertThat(promo.state()).isEqualTo(PlacementState.NOT_SELECTED);
        assertThat(application.geographyKnown()).isFalse();
    }

    @Test
    @DisplayName("Битая колонка просмотров по странам — понятная ошибка")
    void brokenCountryViewsJson() {
        assertThatThrownBy(() -> new CountryViewsConverter().convertToEntityAttribute("[1,2"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Не удалось прочитать просмотры по странам: [1,2");
    }
}

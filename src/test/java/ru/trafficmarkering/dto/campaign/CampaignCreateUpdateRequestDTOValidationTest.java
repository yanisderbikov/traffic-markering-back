package ru.trafficmarkering.dto.campaign;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.campaign.MaterialKind;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.trafficmarkering.dto.campaign.CampaignCreateUpdateRequestDTO.MAX_AMOUNT_KOPECKS;
import static ru.trafficmarkering.dto.campaign.CampaignCreateUpdateRequestDTO.MAX_RATE_PER_THOUSAND_KOPECKS;

class CampaignCreateUpdateRequestDTOValidationTest {

    private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();
    private static final Validator VALIDATOR = FACTORY.getValidator();

    @AfterAll
    static void close() {
        FACTORY.close();
    }

    @Test
    void realisticRequestPasses() {
        CampaignCreateUpdateRequestDTO request = request(r -> {
            r.setContentRates(List.of(new CampaignContentRateDTO("Игры", 115_00L, null)));
            r.setMaterials(List.of(CampaignMaterialRequestDTO.builder()
                    .kind(MaterialKind.LINK).url("https://disk.yandex.ru/d/abc").build()));
        });

        assertThat(VALIDATOR.validate(request)).isEmpty();
    }

    @Test
    void ratesAndBonusesUpToCeilingPass() {
        CampaignCreateUpdateRequestDTO request = request(r -> {
            r.setRatePerThousandKopecks(MAX_RATE_PER_THOUSAND_KOPECKS);
            r.setLinkBonusPerThousandKopecks(MAX_RATE_PER_THOUSAND_KOPECKS);
            r.setPromoBonusPerThousandKopecks(MAX_RATE_PER_THOUSAND_KOPECKS);
            r.setBudgetKopecks(MAX_AMOUNT_KOPECKS);
            r.setMinPayoutKopecks(MAX_AMOUNT_KOPECKS);
            r.setMaxRewardPerVideoKopecks(MAX_AMOUNT_KOPECKS);
            r.setContentRates(List.of(new CampaignContentRateDTO("Игры", MAX_RATE_PER_THOUSAND_KOPECKS, null)));
        });

        assertThat(VALIDATOR.validate(request)).isEmpty();
    }

    /** Ставка Long.MAX_VALUE переполняла views × ставка / 1000 и роняла пересчёт объявления. */
    @Test
    void moneyAboveCeilingIsRejected() {
        assertThat(violations(r -> r.setRatePerThousandKopecks(Long.MAX_VALUE)))
                .containsExactly("ratePerThousandKopecks");
        assertThat(violations(r -> r.setLinkBonusPerThousandKopecks(MAX_RATE_PER_THOUSAND_KOPECKS + 1)))
                .containsExactly("linkBonusPerThousandKopecks");
        assertThat(violations(r -> r.setPromoBonusPerThousandKopecks(Long.MAX_VALUE - 5)))
                .containsExactly("promoBonusPerThousandKopecks");
        assertThat(violations(r -> r.setBudgetKopecks(MAX_AMOUNT_KOPECKS + 1)))
                .containsExactly("budgetKopecks");
        assertThat(violations(r -> r.setMinPayoutKopecks(Long.MAX_VALUE)))
                .containsExactly("minPayoutKopecks");
        assertThat(violations(r -> r.setMaxRewardPerVideoKopecks(Long.MAX_VALUE)))
                .containsExactly("maxRewardPerVideoKopecks");
        assertThat(violations(r -> r.setContentRates(List.of(new CampaignContentRateDTO("Игры", Long.MAX_VALUE, null)))))
                .containsExactly("contentRates[0].ratePerThousandKopecks");
    }

    @Test
    void ceilingMessageIsInRussian() {
        Set<ConstraintViolation<CampaignCreateUpdateRequestDTO>> violations =
                VALIDATOR.validate(request(r -> r.setRatePerThousandKopecks(Long.MAX_VALUE)));

        assertThat(violations).extracting(ConstraintViolation::getMessage)
                .containsExactly("Ставка — не больше 1 000 000 ₽ за 1000 просмотров");
    }

    /** [null] в списке проходил @Valid и падал в сервисе с NullPointerException — 500 вместо 400. */
    @Test
    void nullElementsInListsAreRejected() {
        Set<Platform> platforms = new HashSet<>(Arrays.asList(Platform.TIKTOK, null));
        List<CampaignContentRateDTO> rates = new ArrayList<>();
        rates.add(null);
        List<CampaignMaterialRequestDTO> materials = new ArrayList<>();
        materials.add(null);

        assertThat(messages(r -> r.setPlatforms(platforms))).containsExactly("Пустая площадка в списке");
        assertThat(messages(r -> r.setContentRates(rates))).containsExactly("Пустая тематика в списке ставок");
        assertThat(messages(r -> r.setMaterials(materials))).containsExactly("Пустой материал в списке");
    }

    @Test
    void listElementsAreStillValidatedInside() {
        assertThat(violations(r -> r.setMaterials(List.of(new CampaignMaterialRequestDTO()))))
                .containsExactly("materials[0].kind");
        assertThat(violations(r -> r.setContentRates(List.of(new CampaignContentRateDTO(" ", 100_00L, null)))))
                .containsExactly("contentRates[0].name");
    }

    private static List<String> violations(Consumer<CampaignCreateUpdateRequestDTO> change) {
        return VALIDATOR.validate(request(change)).stream()
                .map(violation -> violation.getPropertyPath().toString())
                .toList();
    }

    private static List<String> messages(Consumer<CampaignCreateUpdateRequestDTO> change) {
        return VALIDATOR.validate(request(change)).stream()
                .map(ConstraintViolation::getMessage)
                .toList();
    }

    private static CampaignCreateUpdateRequestDTO request(Consumer<CampaignCreateUpdateRequestDTO> change) {
        CampaignCreateUpdateRequestDTO request = CampaignCreateUpdateRequestDTO.builder()
                .title("Обзор приложения")
                .ratePerThousandKopecks(350_00L)
                .budgetKopecks(50_000_00L)
                .minPayoutKopecks(3_000_00L)
                .platforms(Set.of(Platform.TIKTOK, Platform.YOUTUBE_SHORTS))
                .linkBonusPerThousandKopecks(300_00L)
                .promoBonusPerThousandKopecks(200_00L)
                .maxRewardPerVideoKopecks(10_000_00L)
                .build();
        change.accept(request);
        return request;
    }
}

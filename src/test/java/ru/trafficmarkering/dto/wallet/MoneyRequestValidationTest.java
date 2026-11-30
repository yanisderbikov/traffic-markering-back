package ru.trafficmarkering.dto.wallet;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import ru.trafficmarkering.dto.earnings.PayoutCreateRequestDTO;
import ru.trafficmarkering.dto.transfer.TransferSentRequestDTO;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class MoneyRequestValidationTest {

    private static final String TRON = "TQn9Y2khEsLJW1ChVWFMSMeRDow5KcbLSE";
    private static final List<String> NULL_KEY = Arrays.asList("transfer-proofs/1.png", null);

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void createValidator() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        factory.close();
    }

    private static List<String> invalidPaths(Object request) {
        Set<ConstraintViolation<Object>> violations = validator.validate(request);
        return violations.stream().map(violation -> violation.getPropertyPath().toString()).toList();
    }

    @Test
    void topUpAmountStaysWithinLimits() {
        assertThat(invalidPaths(TopUpCreateRequestDTO.builder().amountKopecks(9_000_000_000_000_000_000L).build()))
                .containsExactly("amountKopecks");
        assertThat(invalidPaths(TopUpCreateRequestDTO.builder().amountKopecks(AmountLimits.MIN_KOPECKS - 1).build()))
                .containsExactly("amountKopecks");
        assertThat(invalidPaths(TopUpCreateRequestDTO.builder().amountKopecks(AmountLimits.MIN_KOPECKS).build())).isEmpty();
        assertThat(invalidPaths(TopUpCreateRequestDTO.builder().amountKopecks(AmountLimits.MAX_KOPECKS).build())).isEmpty();
    }

    @Test
    void payoutAmountStaysWithinLimits() {
        assertThat(invalidPaths(PayoutCreateRequestDTO.builder().amountKopecks(AmountLimits.MAX_KOPECKS + 1)
                .tronAddress(TRON).build())).containsExactly("amountKopecks");
        assertThat(invalidPaths(PayoutCreateRequestDTO.builder().amountKopecks(1L).tronAddress(TRON).build()))
                .containsExactly("amountKopecks");
        assertThat(invalidPaths(PayoutCreateRequestDTO.builder().amountKopecks(1_00L).tronAddress(TRON).build())).isEmpty();
    }

    @Test
    void financeWithdrawalHasOnlyUpperLimit() {
        WalletOperationRequestDTO.WalletOperationRequestDTOBuilder withdrawal = WalletOperationRequestDTO.builder()
                .txId("abc").proofKeys(List.of("transfer-proofs/1.png"));

        assertThat(invalidPaths(withdrawal.amountKopecks(AmountLimits.MAX_KOPECKS + 1).build()))
                .containsExactly("amountKopecks");
        assertThat(invalidPaths(withdrawal.amountKopecks(1L).build())).isEmpty();
    }

    @Test
    void nullProofKeyIsInvalidInsteadOfServerError() {
        assertThat(invalidPaths(TopUpPaidRequestDTO.builder().proofKeys(NULL_KEY).build()))
                .containsExactly("proofKeys[1].<list element>");
        assertThat(invalidPaths(TransferSentRequestDTO.builder().txId("abc").proofKeys(NULL_KEY).build()))
                .containsExactly("proofKeys[1].<list element>");
        assertThat(invalidPaths(WalletOperationRequestDTO.builder().amountKopecks(100_00L).txId("abc")
                .proofKeys(NULL_KEY).build())).containsExactly("proofKeys[1].<list element>");
    }
}

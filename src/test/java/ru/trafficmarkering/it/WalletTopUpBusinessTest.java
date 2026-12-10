package ru.trafficmarkering.it;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.service.transfer.TransferService;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Пополнение кошелька заказчиком: заявка, оплата, проверка финансистом, отмена, отклонение и просрочка */
class WalletTopUpBusinessTest extends CustomerMoneySupport {

    @Autowired
    private TransferService transferService;

    @Test
    void customerTopsUpAndFinanceConfirmsReceipt() {
        String customer = customer();
        long customerId = meId(customer);
        String finance = staff(Role.FINANCE_MANAGER);

        JsonNode wallet = wallet(customer);
        assertThat(wallet.get("balanceKopecks").asLong()).isZero();
        assertThat(wallet.get("userId").asLong()).isEqualTo(customerId);
        assertThat(wallet.get("topUpTronAddress").asText()).isEqualTo("TTestTronAddressForBusinessTests12");

        // Заявка на 1000 ₽: комиссия 10% сверху, курс USDT фиксирован тестовой конфигурацией
        JsonNode created = postAs(customer, Map.of("amountKopecks", 100_000L), "/api/wallet/top-ups")
                .andExpect(status().isCreated())
                .json();
        String publicId = created.at("/transaction/publicId").asText();
        assertThat(created.at("/transaction/type").asText()).isEqualTo("TOP_UP");
        assertThat(created.at("/transaction/status").asText()).isEqualTo("PENDING");
        assertThat(created.at("/transaction/amountKopecks").asLong()).isEqualTo(100_000L);
        assertThat(created.at("/transaction/source/kind").asText()).isEqualTo("EXTERNAL");
        assertThat(created.at("/transaction/destination/kind").asText()).isEqualTo("CUSTOMER_WALLET");
        assertThat(created.at("/transfer/tronAddress").asText()).isEqualTo("TTestTronAddressForBusinessTests12");
        assertThat(created.at("/transfer/usdtRate").decimalValue()).isEqualByComparingTo("100");
        assertThat(created.at("/transfer/commissionKopecks").asLong()).isEqualTo(10_000L);
        assertThat(created.at("/transfer/transferKopecks").asLong()).isEqualTo(110_000L);
        assertThat(created.at("/transfer/expiresAt").isNull()).isFalse();
        // Пока финансист не подтвердил, баланс не меняется
        assertThat(balance(customer)).isZero();

        JsonNode paid = postAs(customer, Map.of("txId", " tx-top-up-1 ", "proofKeys", List.of(PROOF_KEY)),
                "/api/wallet/top-ups/{id}/paid", publicId)
                .andExpect(status().isOk())
                .json();
        assertThat(paid.at("/transaction/status").asText()).isEqualTo("SENT");
        assertThat(paid.at("/transfer/txId").asText()).isEqualTo("tx-top-up-1");
        assertThat(paid.at("/transfer/proofs/0/key").asText()).isEqualTo(PROOF_KEY);
        assertThat(paid.at("/transfer/proofs/0/url").asText()).isNotBlank();

        // Финансист видит заявку среди открытых
        JsonNode topUps = getAs(finance, "/api/finance/top-ups").andExpect(status().isOk()).json();
        JsonNode row = find(topUps, "publicId", publicId);
        assertThat(row).isNotNull();
        assertThat(row.get("status").asText()).isEqualTo("SENT");
        assertThat(row.get("amountKopecks").asLong()).isEqualTo(100_000L);

        JsonNode confirmed = postAs(finance, null, "/api/finance/top-ups/{id}/confirm", publicId)
                .andExpect(status().isOk())
                .json();
        assertThat(confirmed.at("/transaction/status").asText()).isEqualTo("CONFIRMED");
        assertThat(confirmed.at("/transaction/balanceAfterKopecks").asLong()).isEqualTo(100_000L);
        assertThat(confirmed.at("/transfer/processedByName").asText()).isEqualTo("Сотрудник");
        assertThat(confirmed.at("/transfer/confirmedAt").isNull()).isFalse();

        assertThat(balance(customer)).isEqualTo(100_000L);
        List<JsonNode> operations = operations(customer);
        assertThat(operations).hasSize(1);
        assertThat(operations.get(0).get("publicId").asText()).isEqualTo(publicId);
        assertThat(operations.get(0).get("status").asText()).isEqualTo("CONFIRMED");
        getAs(customer, "/api/wallet/operations/{id}", publicId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transaction.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.transfer.ownerId").value(customerId));

        // Повторно не зачислить: заявка закрыта
        postAs(finance, null, "/api/finance/top-ups/{id}/confirm", publicId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("уже закрыта")));
        assertThat(balance(customer)).isEqualTo(100_000L);
    }

    @Test
    void unpaidTopUpCanBeCancelledOnlyOnce() {
        String customer = customer();
        String publicId = requestTopUp(customer, 50_000L);

        postAs(customer, null, "/api/wallet/top-ups/{id}/cancel", publicId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transaction.status").value("CANCELLED"))
                .andExpect(jsonPath("$.transfer.closedAt").isNotEmpty());

        postAs(customer, null, "/api/wallet/top-ups/{id}/cancel", publicId)
                .andExpect(status().isConflict());
        postAs(customer, Map.of("proofKeys", List.of(PROOF_KEY)), "/api/wallet/top-ups/{id}/paid", publicId)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message", containsString("отменена")));
        assertThat(balance(customer)).isZero();
    }

    @Test
    void financeRejectsPaidTopUpAndNothingIsCredited() {
        String customer = customer();
        String finance = staff(Role.FINANCE_MANAGER);
        String publicId = requestTopUp(customer, 70_000L);
        postAs(customer, Map.of("proofKeys", List.of(PROOF_KEY)), "/api/wallet/top-ups/{id}/paid", publicId)
                .andExpect(status().isOk());

        postAs(finance, Map.of("reason", " "), "/api/finance/operations/{id}/reject", publicId)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Укажите причину отклонения"));

        postAs(finance, Map.of("reason", " Деньги не пришли "), "/api/finance/operations/{id}/reject", publicId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transaction.status").value("REJECTED"))
                .andExpect(jsonPath("$.transfer.rejectReason").value("Деньги не пришли"));

        // Отклонённую заявку не подтвердить и не отклонить второй раз
        postAs(finance, Map.of("reason", "Ещё раз"), "/api/finance/operations/{id}/reject", publicId)
                .andExpect(status().isConflict());
        postAs(finance, null, "/api/finance/top-ups/{id}/confirm", publicId)
                .andExpect(status().isConflict());
        assertThat(balance(customer)).isZero();
        getAs(customer, "/api/wallet/operations/{id}", publicId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transfer.rejectReason").value("Деньги не пришли"));
    }

    @Test
    void topUpRequestsAreValidated() {
        String customer = customer();

        postAs(customer, Map.of("amountKopecks", 0), "/api/wallet/top-ups")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Сумма должна быть больше нуля"));

        String publicId = requestTopUp(customer, 10_000L);
        postAs(customer, Map.of("proofKeys", List.of()), "/api/wallet/top-ups/{id}/paid", publicId)
                .andExpect(status().isBadRequest());
        postAs(customer, Map.of("proofKeys", List.of("campaign-photos/fake.png")), "/api/wallet/top-ups/{id}/paid", publicId)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("не из загрузки подтверждений")));
        postAs(customer, Map.of("proofKeys", List.of("transfer-proofs/../secret")), "/api/wallet/top-ups/{id}/paid", publicId)
                .andExpect(status().isBadRequest());

        // Чужую заявку не видно: ни оплатить, ни отменить, ни открыть
        String stranger = customer();
        postAs(stranger, Map.of("proofKeys", List.of(PROOF_KEY)), "/api/wallet/top-ups/{id}/paid", publicId)
                .andExpect(status().isNotFound());
        postAs(stranger, null, "/api/wallet/top-ups/{id}/cancel", publicId)
                .andExpect(status().isNotFound());
        getAs(stranger, "/api/wallet/operations/{id}", publicId)
                .andExpect(status().isNotFound());
        getAs(customer, "/api/wallet/operations/{id}", "NO-SUCH-OP")
                .andExpect(status().isNotFound());

        // Пополнение — не вывод: подтверждать его заказчику нечего
        postAs(customer, null, "/api/wallet/operations/{id}/confirm", publicId)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Подтверждают только вывод"));
        assertThat(balance(customer)).isZero();
    }

    @Test
    void overdueTopUpExpiresButFinanceCanStillConfirmIt() {
        String customer = customer();
        String finance = staff(Role.FINANCE_MANAGER);
        String publicId = requestTopUp(customer, 30_000L);
        expireTransferOf(publicId);

        // Время на оплату вышло — отметить оплату уже нельзя
        postAs(customer, Map.of("proofKeys", List.of(PROOF_KEY)), "/api/wallet/top-ups/{id}/paid", publicId)
                .andExpect(status().isConflict());

        transferService.expireOverdue();
        getAs(customer, "/api/wallet/operations/{id}", publicId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transaction.status").value("EXPIRED"));
        // Просроченная заявка не отменяется заказчиком
        postAs(customer, null, "/api/wallet/top-ups/{id}/cancel", publicId)
                .andExpect(status().isConflict());

        // Деньги всё-таки пришли — финансист зачисляет просроченную заявку
        postAs(finance, null, "/api/finance/top-ups/{id}/confirm", publicId)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transaction.status").value("CONFIRMED"));
        assertThat(balance(customer)).isEqualTo(30_000L);
    }

    @Test
    void missingUsdtRateIsFilledFromCurrentRate() {
        String customer = customer();
        String publicId = requestTopUp(customer, 20_000L);
        jdbc.update("update transfer set usdt_rate = null where transaction_id = "
                + "(select id from wallet_transaction where public_id = ?)", publicId);

        assertThat(transferService.fixMissingUsdtRates()).isPositive();

        JsonNode detail = getAs(customer, "/api/wallet/operations/{id}", publicId).andExpect(status().isOk()).json();
        assertThat(detail.at("/transfer/usdtRate").decimalValue()).isEqualByComparingTo("100");
    }

    private String requestTopUp(String customer, long amountKopecks) {
        return postAs(customer, Map.of("amountKopecks", amountKopecks), "/api/wallet/top-ups")
                .andExpect(status().isCreated())
                .json().at("/transaction/publicId").asText();
    }

    private void expireTransferOf(String publicId) {
        jdbc.update("update transfer set expires_at = now() - interval '1 minute' where transaction_id = "
                + "(select id from wallet_transaction where public_id = ?)", publicId);
    }
}

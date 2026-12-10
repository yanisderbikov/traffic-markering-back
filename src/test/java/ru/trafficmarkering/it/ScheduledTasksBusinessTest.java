package ru.trafficmarkering.it;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import ru.trafficmarkering.dto.email.EmailTaskPayload;
import ru.trafficmarkering.service.task.TaskAdder;
import ru.trafficmarkering.service.task.TransferExpiryTask;
import ru.trafficmarkering.service.task.runner.AbstractRunnableTask;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Фоновые задачи, которые в тестах не запускаются сами: очередь писем и просрочка заявок */
class ScheduledTasksBusinessTest extends CreatorFlowSupport {

    @Autowired
    private TaskAdder taskAdder;

    @Autowired
    private List<AbstractRunnableTask> runners;

    @Autowired
    private TransferExpiryTask transferExpiryTask;

    @Test
    void queuedEmailIsSentAndBrokenOneIsMarkedFailed() {
        String to = uniqueEmail("letter");
        taskAdder.addTask(new EmailTaskPayload(to, "Ваш код 123456", "<p>Привет</p>"));
        String brokenId = UUID.randomUUID().toString();
        jdbc.update("insert into task (id, type, payload, status, created_at) values (?::uuid, 'EMAIL', ?, 'NEW', now())",
                brokenId, "{not json");
        // Неизвестный тип полезной нагрузки в очередь не попадает и не роняет вызывающего
        taskAdder.addTask("просто строка");

        AbstractRunnableTask emailRunner = runners.stream()
                .filter(runner -> runner.getClass().getSimpleName().startsWith("EmailTaskRunner"))
                .findFirst()
                .orElseThrow();
        for (int i = 0; i < 20 && pending(to, brokenId) > 0; i++) {
            emailRunner.runBatch();
        }

        assertThat(emails.sentTo(to)).isTrue();
        assertThat(emails.lastCode(to)).isEqualTo("123456");
        assertThat(stringColumn("select status from task where payload like ?", "%" + to + "%")).isEqualTo("DONE");
        assertThat(stringColumn("select status from task where id = ?::uuid", brokenId)).isEqualTo("FAILED");
        assertThat(stringColumn("select comment from task where id = ?::uuid", brokenId)).isNotBlank();
    }

    @Test
    void unpaidTopUpExpiresWhenItsTimeIsUp() {
        Actor customer = newCustomer();
        String fresh = postAs(customer.token(), Map.of("amountKopecks", 500_000L), "/api/wallet/top-ups")
                .andExpect(status().isCreated()).json().at("/transaction/publicId").asText();
        String overdue = postAs(customer.token(), Map.of("amountKopecks", 700_000L), "/api/wallet/top-ups")
                .andExpect(status().isCreated()).json().at("/transaction/publicId").asText();
        jdbc.update("update transfer set expires_at = ? where transaction_id = "
                + "(select id from wallet_transaction where public_id = ?)", ago(Duration.ofMinutes(1)), overdue);

        transferExpiryTask.process();

        getAs(customer.token(), "/api/wallet/operations/{id}", overdue).andExpect(status().isOk())
                .andExpect(jsonPath("$.transaction.status").value("EXPIRED"));
        getAs(customer.token(), "/api/wallet/operations/{id}", fresh).andExpect(status().isOk())
                .andExpect(jsonPath("$.transaction.status").value("PENDING"));
    }

    private long pending(String to, String brokenId) {
        return longColumn("select count(*) from task where status = 'NEW' and (payload like ? or id = ?::uuid)",
                "%" + to + "%", brokenId);
    }
}

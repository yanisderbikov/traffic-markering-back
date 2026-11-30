package ru.trafficmarkering.service.task.runner;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import ru.trafficmarkering.dto.email.EmailTaskPayload;
import ru.trafficmarkering.model.task.Task;
import ru.trafficmarkering.model.task.TaskType;
import ru.trafficmarkering.service.email.EmailSendException;
import ru.trafficmarkering.service.email.EmailService;
import ru.trafficmarkering.service.task.TaskQueue;

@Component
class EmailTaskRunner extends AbstractRunnableTask {

    private final EmailService emailService;
    private final ObjectMapper objectMapper;

    EmailTaskRunner(TaskQueue queue, EmailService emailService, ObjectMapper objectMapper) {
        super(queue);
        this.emailService = emailService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected TaskType type() {
        return TaskType.EMAIL;
    }

    @Override
    protected void process(Task task) throws Exception {
        EmailTaskPayload payload = objectMapper.readValue(task.getPayload(), EmailTaskPayload.class);
        emailService.sendEmail(payload.getTo(), payload.getSubject(), payload.getHtml());
    }

    @Override
    protected boolean temporary(Exception e) {
        return EmailSendException.temporary(e);
    }
}

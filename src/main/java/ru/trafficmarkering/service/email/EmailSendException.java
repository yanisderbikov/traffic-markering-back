package ru.trafficmarkering.service.email;

import org.springframework.web.client.ResourceAccessException;

/** Почтовый сервис не принял письмо; status — HTTP-код его ответа */
public class EmailSendException extends RuntimeException {

    private final int status;

    public EmailSendException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int getStatus() {
        return status;
    }

    /** Сбой сети или на стороне сервиса (таймаут, 5xx, 429) — письмо стоит отправить ещё раз позже; 4xx — нет */
    public static boolean temporary(Throwable e) {
        if (e instanceof ResourceAccessException) {
            return true;
        }
        return e instanceof EmailSendException send && (send.status >= 500 || send.status == 429);
    }
}

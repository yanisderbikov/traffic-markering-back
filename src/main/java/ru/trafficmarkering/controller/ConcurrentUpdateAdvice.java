package ru.trafficmarkering.controller;

import lombok.extern.log4j.Log4j2;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.sql.SQLException;
import java.util.Locale;
import java.util.Map;

@Log4j2
@RestControllerAdvice
public class ConcurrentUpdateAdvice {

    /** SQLSTATE unique_violation в PostgreSQL. */
    static final String UNIQUE_VIOLATION = "23505";

    static final String DUPLICATE_MESSAGE = "Такая запись уже есть — обновите страницу и повторите";

    /** Уникальные индексы, нарушение которых пользователь может объяснить себе сам. */
    private static final Map<String, String> DUPLICATE_MESSAGES = Map.of(
            "uq_application_video_key", "Этот ролик уже подан — обновите страницу");

    @ExceptionHandler(OptimisticLockingFailureException.class)
    public ResponseEntity<Map<String, String>> handleConcurrentUpdate(OptimisticLockingFailureException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("message", "Данные успели измениться — обновите страницу и повторите"));
    }

    /**
     * Проверки «нет ли уже такой записи» идут без блокировки, и при гонке двух запросов последней защитой
     * остаётся уникальный индекс. Это не сбой сервера, а конфликт — 409 с понятным текстом. Менеджеры
     * репозиториев заворачивают ошибку в RuntimeException("Database exception"), но Spring ищет обработчик
     * и по причинам, так что сюда доходит и она.
     * <p>
     * Остальные нарушения целостности (CHECK, NOT NULL, внешний ключ) — это ошибки в коде, а не гонка:
     * пробрасываем исключение дальше, Spring обработает его как раньше — 500 со стектрейсом в логе.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, String>> handleDataIntegrity(DataIntegrityViolationException e) {
        if (!isUniqueViolation(e)) {
            throw e;
        }
        String constraint = constraintName(e);
        log.warn("Нарушена уникальность {}: отвечаем 409", constraint);
        String message = constraint != null
                ? DUPLICATE_MESSAGES.getOrDefault(constraint.toLowerCase(Locale.ROOT), DUPLICATE_MESSAGE)
                : DUPLICATE_MESSAGE;
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", message));
    }

    static boolean isUniqueViolation(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof DuplicateKeyException) {
                return true;
            }
            if (cause instanceof SQLException sql && UNIQUE_VIOLATION.equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private static String constraintName(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof org.hibernate.exception.ConstraintViolationException violation) {
                return violation.getConstraintName();
            }
        }
        return null;
    }
}

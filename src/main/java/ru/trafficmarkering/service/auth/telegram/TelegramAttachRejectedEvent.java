package ru.trafficmarkering.service.auth.telegram;

/**
 * Telegram не привязан после входа по почте: к учётке уже привязан другой (ответ 409 на /telegram/attach).
 * Публикуется до отката транзакции, слушать — в фазе AFTER_ROLLBACK.
 * Данных учётки нет намеренно: ссылку на сайт мог прислать посторонний, и сообщение уйдёт в его Telegram.
 */
public record TelegramAttachRejectedEvent(long telegramId) {
}

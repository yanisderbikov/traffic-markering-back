package ru.trafficmarkering.service.rating;

/**
 * Откуда берётся рейтинг. Считает с нуля при каждом вызове — кешировать
 * результат задача того, кто его вызывает ({@link CreatorRatingService}).
 */
public interface CreatorRatingSource {

    CreatorRatingSnapshot load();
}

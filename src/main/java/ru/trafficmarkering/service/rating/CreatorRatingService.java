package ru.trafficmarkering.service.rating;

import ru.trafficmarkering.dto.rating.CreatorRatingDetailDTO;
import ru.trafficmarkering.dto.rating.CreatorRatingPageDTO;
import ru.trafficmarkering.dto.rating.CreatorRatingTopDTO;

/**
 * Рейтинг креаторов по заработку. Все методы читают одну закешированную сводку,
 * поэтому плашка на главной не пересчитывает начисления на каждый заход.
 */
public interface CreatorRatingService {

    /** Первые {@code limit} мест — для плашки на главной. */
    CreatorRatingTopDTO top(int limit);

    /** Страница рейтинга, нумерация страниц с нуля. */
    CreatorRatingPageDTO page(int page, int size);

    /** Место креатора и его заработок по объявлениям; 404, если креатора в рейтинге нет. */
    CreatorRatingDetailDTO creator(Long userId);
}

-- Новый набор базовых тематик под ролики, которые реально заказывают. Старые базовые убираем из подсказок:
-- неиспользуемые удаляем, а те, что уже выбраны в объявлениях, прячем — ссылки на них должны остаться.
ALTER TABLE campaign_topic
    -- Снятая базовая тематика: в подсказках и поиске её нет, объявления, где она выбрана, её сохраняют
    ADD COLUMN archived BOOLEAN NOT NULL DEFAULT false,
    -- Порядок базовых тематик в подсказках; у добавленных заказчиками — null
    ADD COLUMN position INT;

DELETE
FROM campaign_topic t
WHERE t.code IN ('ENTERTAINMENT', 'GAMING', 'LIFESTYLE', 'FOOD', 'BEAUTY_FASHION', 'SPORT_HEALTH', 'TRAVEL',
                 'APPS', 'TECH', 'EDUCATION', 'AUTO', 'REAL_ESTATE', 'FINANCE', 'OTHER')
  AND NOT EXISTS (SELECT 1 FROM campaign c WHERE c.topic = t.code)
  AND NOT EXISTS (SELECT 1 FROM campaign_content_rate r WHERE r.topic_code = t.code);

UPDATE campaign_topic
SET archived = true
WHERE code IN ('ENTERTAINMENT', 'GAMING', 'LIFESTYLE', 'FOOD', 'BEAUTY_FASHION', 'SPORT_HEALTH', 'TRAVEL',
               'APPS', 'TECH', 'EDUCATION', 'AUTO', 'REAL_ESTATE', 'FINANCE', 'OTHER');

-- Средняя ставка — оценка по ближайшей прежней тематике (игры — 100 ₽, развлечения — 80 ₽, приложения — 180 ₽,
-- «Другое» — 150 ₽); после трёх запущенных объявлений её заменяет средняя по ставкам заказчиков.
-- Если заказчик уже завёл тематику с таким названием, она становится базовой.
INSERT INTO campaign_topic (code, name, normalized_name, average_rate_per_thousand_kopecks, position)
VALUES ('TELEGRAM_GIFTS', 'Телеграм и подарки', 'телеграм и подарки', 15000, 1),
       ('CLIPS', 'Нарезки (сериалы и прочее)', 'нарезки (сериалы и прочее)', 8000, 2),
       ('GAMES_CS_DOTA', 'Игры (кс, дота2)', 'игры (кс, дота2)', 10000, 3),
       ('GAMES_ROBLOX_MINECRAFT', 'Игры (роблокс, майнкрафт и др.)', 'игры (роблокс, майнкрафт и др.)', 10000, 4),
       ('AI_SERIES', 'Нейро-сериалы', 'нейро-сериалы', 8000, 5),
       ('GAME_SERIES', 'Игровые сериалы', 'игровые сериалы', 10000, 6),
       ('PRODUCT_CONTENT', 'Контент по твоему продукту', 'контент по твоему продукту', 18000, 7),
       ('CREATIVES', 'Креативы', 'креативы', 15000, 8),
       ('STREAMERS', 'Контент со стримерами', 'контент со стримерами', 10000, 9)
ON CONFLICT (normalized_name) DO UPDATE
    SET name                              = EXCLUDED.name,
        average_rate_per_thousand_kopecks = EXCLUDED.average_rate_per_thousand_kopecks,
        position                          = EXCLUDED.position,
        created_by                        = NULL;

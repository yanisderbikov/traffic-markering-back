-- Ключ ролика Instagram раньше строился по адресу ссылки (хост без www и путь), поэтому один и тот же пост
-- под /reel/…, /p/…, /reels/…, /tv/…, /<ник>/reel/… или m.instagram.com получал разные ключи: повторную подачу
-- не ловили ни проверка в коде, ни уникальный индекс uq_application_video_key (V6). Теперь ключ —
-- 'INSTAGRAM:' || shortcode поста (VideoUrls.instagramShortcode, шаблон тот же). Пересчитываем ключи
-- уже приложенных роликов, чтобы новые подачи того же поста упирались в них.
--
-- Индекс уникален только среди не отклонённых откликов (WHERE status <> 'REJECTED'). Если один пост уже лежит
-- в нескольких таких откликах под разными ссылками, новый ключ получает самый ранний из поданных, а черновик
-- IN_PROGRESS — только если поданных по посту нет. Иначе ключ мог достаться черновику: оплаченный отклик остался бы
-- со старым ключом, черновик прошёл бы проверку на повтор по собственному ключу и был бы оплачен второй раз,
-- а после удаления черновика ключ освободился бы для третьей подачи. Теперь черновик при следующем расчёте
-- упирается в ключ поданного отклика (409). Остальные отклики остаются со старым ключом, чтобы миграция
-- не упала на индексе. Поданные среди них — повторные подачи одного ролика, их нужно разобрать вручную.
-- Найти их можно так:
--
--   SELECT id, public_id, campaign_id, creator_id, status, created_at, video_url, video_key
--   FROM application
--   WHERE platform = 'INSTAGRAM' AND status <> 'REJECTED'
--     AND video_key IS DISTINCT FROM 'INSTAGRAM:' || substring(video_url from
--         '^(?:[A-Za-z][A-Za-z0-9+.-]*://)?[^/?#]+/(?!share/|stories/)(?:[A-Za-z0-9._]+/)?(?:p|reels?|tv)/([A-Za-z0-9_-]{5,64})(?:[/?#]|$)')
--     AND substring(video_url from
--         '^(?:[A-Za-z][A-Za-z0-9+.-]*://)?[^/?#]+/(?!share/|stories/)(?:[A-Za-z0-9._]+/)?(?:p|reels?|tv)/([A-Za-z0-9_-]{5,64})(?:[/?#]|$)')
--         IS NOT NULL
--   ORDER BY video_url, created_at;
--
-- Ссылки, из которых shortcode не достать (профиль, share-редирект), не трогаем: новые такие ссылки код
-- больше не принимает. Регистр не меняем: shortcode к нему чувствителен.

WITH parsed AS (
    SELECT id,
           status,
           created_at,
           'INSTAGRAM:' || substring(video_url from
               '^(?:[A-Za-z][A-Za-z0-9+.-]*://)?[^/?#]+/(?!share/|stories/)(?:[A-Za-z0-9._]+/)?(?:p|reels?|tv)/([A-Za-z0-9_-]{5,64})(?:[/?#]|$)'
           ) AS new_key
    FROM application
    WHERE platform = 'INSTAGRAM'
      AND status <> 'REJECTED'
      AND video_url IS NOT NULL
),
first_per_post AS (
    SELECT id, new_key
    FROM (SELECT id,
                 new_key,
                 -- false < true: поданные отклики раньше черновиков
                 row_number() OVER (PARTITION BY new_key ORDER BY (status = 'IN_PROGRESS'), created_at, id) AS rn
          FROM parsed
          WHERE new_key IS NOT NULL) ranked
    WHERE rn = 1
)
UPDATE application a
SET video_key = f.new_key
FROM first_per_post f
WHERE a.id = f.id
  AND a.video_key IS DISTINCT FROM f.new_key
  AND NOT EXISTS (SELECT 1
                  FROM application other
                  WHERE other.video_key = f.new_key
                    AND other.status <> 'REJECTED'
                    AND other.id <> f.id);

-- Отклонённые отклики индекс не ограничивает: им новый ключ ставим всегда, без разбора дублей
UPDATE application
SET video_key = 'INSTAGRAM:' || substring(video_url from
        '^(?:[A-Za-z][A-Za-z0-9+.-]*://)?[^/?#]+/(?!share/|stories/)(?:[A-Za-z0-9._]+/)?(?:p|reels?|tv)/([A-Za-z0-9_-]{5,64})(?:[/?#]|$)')
WHERE platform = 'INSTAGRAM'
  AND status = 'REJECTED'
  AND substring(video_url from
        '^(?:[A-Za-z][A-Za-z0-9+.-]*://)?[^/?#]+/(?!share/|stories/)(?:[A-Za-z0-9._]+/)?(?:p|reels?|tv)/([A-Za-z0-9_-]{5,64})(?:[/?#]|$)')
      IS NOT NULL;

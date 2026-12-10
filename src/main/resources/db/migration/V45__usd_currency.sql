-- Платформа переходит с рублей на доллары США. Колонки *_kopecks сохраняют имена, но теперь хранят центы.
-- Уже накопленные суммы пересчитываются по курсу 86,98 ₽ за 1 USDT (Rapira, 10.12.2026); 1 USDT = 1 USD.
-- Ненулевая сумма остаётся ненулевой (не меньше цента): иначе сломаются CHECK (> 0) и (<> 0).
-- Все колонки одной таблицы меняются одним UPDATE, чтобы межколоночные проверки (порог вывода ≤ бюджета и т. п.)
-- не видели промежуточного состояния. Округление монотонное, поэтому соотношения «≤» между суммами сохраняются.
DO
$$
    DECLARE
        tbl  record;
        rate CONSTANT numeric := 86.98;
    BEGIN
        FOR tbl IN
            SELECT c.table_name,
                   string_agg(format('%1$I = CASE WHEN %1$I IS NULL OR %1$I = 0 THEN %1$I '
                                         || 'ELSE (sign(%1$I) * greatest(1, round(abs(%1$I) / %2$s)))::bigint END',
                                     c.column_name, rate), ', ') AS assignments
            FROM information_schema.columns c
                     JOIN information_schema.tables t
                          ON t.table_schema = c.table_schema AND t.table_name = c.table_name
            WHERE c.table_schema = current_schema()
              AND t.table_type = 'BASE TABLE'
              AND c.column_name LIKE '%\_kopecks'
              AND c.data_type = 'bigint'
            GROUP BY c.table_name
            LOOP
                EXECUTE format('UPDATE %I SET %s', tbl.table_name, tbl.assignments);
            END LOOP;
    END
$$;

-- Курс фиксировался как рублей за 1 USDT; суммы заявок теперь в долларах, а доллар и USDT идут 1:1
UPDATE transfer
SET usdt_rate = 1
WHERE usdt_rate IS NOT NULL;

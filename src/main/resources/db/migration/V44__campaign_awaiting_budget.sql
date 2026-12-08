-- Объявление «Ждёт бюджета»: заполнено, но бюджет нулевой — например, админ собрал оффер для заказчика
-- и передал ему; запускается само, как только владелец выделит бюджет из кошелька
DO $$
DECLARE
    status_check TEXT;
BEGIN
    SELECT conname
    INTO status_check
    FROM pg_constraint
    WHERE conrelid = 'campaign'::regclass
      AND contype = 'c'
      -- Со словом status есть и проверка заполненности не-черновика (V17) — её не трогаем,
      -- ищем именно список статусов
      AND pg_get_constraintdef(oid) LIKE '%status%'
      AND pg_get_constraintdef(oid) LIKE '%''PAUSED''%';
    IF status_check IS NOT NULL THEN
        EXECUTE format('ALTER TABLE campaign DROP CONSTRAINT %I', status_check);
    END IF;
END $$;

ALTER TABLE campaign
    ADD CONSTRAINT campaign_status_check
        CHECK (status IN ('DRAFT', 'AWAITING_BUDGET', 'ACTIVE', 'PAUSED', 'COMPLETED'));

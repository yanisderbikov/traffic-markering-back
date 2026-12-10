-- Надбавки за рекламную ссылку под роликом — в описании и в комментарии. Есть у объявлений обоих способов
-- оплаты: креатор отмечает их при подаче, ссылку в описании находит автопроверка, обе подтверждает менеджер.
ALTER TABLE campaign
    ADD COLUMN description_bonus_per_thousand_kopecks BIGINT,
    ADD COLUMN comment_bonus_per_thousand_kopecks     BIGINT;

ALTER TABLE campaign
    ADD CONSTRAINT chk_campaign_description_bonus CHECK (description_bonus_per_thousand_kopecks IS NULL OR description_bonus_per_thousand_kopecks >= 0),
    ADD CONSTRAINT chk_campaign_comment_bonus CHECK (comment_bonus_per_thousand_kopecks IS NULL OR comment_bonus_per_thousand_kopecks >= 0);

-- Ставки надбавок фиксируются в отклике, состояние каждой — своими колонками, как у link_* и promo_*
ALTER TABLE application
    ADD COLUMN description_bonus_kopecks  BIGINT,
    ADD COLUMN comment_bonus_kopecks      BIGINT,

    ADD COLUMN description_state          VARCHAR(32) NOT NULL DEFAULT 'NOT_SELECTED',
    ADD COLUMN description_proof_key      VARCHAR(512),
    ADD COLUMN description_proof_url      VARCHAR(1024),
    ADD COLUMN description_check_state    VARCHAR(32),
    ADD COLUMN description_check_detail   TEXT,
    ADD COLUMN description_checked_at     TIMESTAMP(6) WITH TIME ZONE,
    ADD COLUMN description_note           TEXT,
    ADD COLUMN description_decided_at     TIMESTAMP(6) WITH TIME ZONE,
    ADD COLUMN description_decided_by     BIGINT REFERENCES users (id) ON DELETE SET NULL,

    ADD COLUMN comment_link_state         VARCHAR(32) NOT NULL DEFAULT 'NOT_SELECTED',
    ADD COLUMN comment_link_proof_key     VARCHAR(512),
    ADD COLUMN comment_link_proof_url     VARCHAR(1024),
    ADD COLUMN comment_link_check_state   VARCHAR(32),
    ADD COLUMN comment_link_check_detail  TEXT,
    ADD COLUMN comment_link_checked_at    TIMESTAMP(6) WITH TIME ZONE,
    ADD COLUMN comment_link_note          TEXT,
    ADD COLUMN comment_link_decided_at    TIMESTAMP(6) WITH TIME ZONE,
    ADD COLUMN comment_link_decided_by    BIGINT REFERENCES users (id) ON DELETE SET NULL;

ALTER TABLE application
    ADD CONSTRAINT chk_application_description_state
        CHECK (description_state IN ('NOT_SELECTED', 'PENDING', 'VERIFIED', 'EARNED', 'REJECTED')),
    ADD CONSTRAINT chk_application_comment_link_state
        CHECK (comment_link_state IN ('NOT_SELECTED', 'PENDING', 'VERIFIED', 'EARNED', 'REJECTED'));

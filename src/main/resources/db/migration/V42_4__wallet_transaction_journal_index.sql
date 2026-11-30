-- Журнал финансиста (/api/finance/operations) отдаётся страницами «новые сверху» по (created_at, id):
-- без фильтров база идёт по этому индексу и читает только нужную страницу, а не весь журнал с сортировкой
CREATE INDEX IF NOT EXISTS idx_wallet_transaction_created_id
    ON wallet_transaction (created_at DESC, id DESC);

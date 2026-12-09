ALTER TABLE wallet_transaction DROP CONSTRAINT IF EXISTS wallet_transaction_type_check;
ALTER TABLE wallet_transaction
    ADD CONSTRAINT wallet_transaction_type_check
        CHECK (type IN ('TOP_UP', 'WITHDRAWAL', 'ALLOCATION', 'RELEASE', 'EARNING', 'PAYOUT', 'REFERRAL_REWARD',
                        'ADMIN_CREDIT'));

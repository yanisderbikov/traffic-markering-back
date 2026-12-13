ALTER TABLE application ADD COLUMN geography_proof_key varchar(1024);
ALTER TABLE application ADD COLUMN leader_eligible bigint CHECK (leader_eligible >= 0);
CREATE UNIQUE INDEX application_geo_one_use ON application (geography_proof_key) WHERE geography_proof_key IS NOT NULL;

CREATE TABLE offer_leaderboard (
    id uuid PRIMARY KEY,
    title varchar(100) NOT NULL,
    starts_at timestamptz NOT NULL,
    ends_at timestamptz NOT NULL CHECK (ends_at > starts_at),
    terms varchar(5000) NOT NULL,
    prizes varchar(3000) NOT NULL,
    created_by bigint NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

-- Store eligibility transitions to reconstruct the standings at the finish.
CREATE TABLE offer_leader_event (
    seq bigserial PRIMARY KEY,
    application_id uuid NOT NULL,
    creator_id bigint NOT NULL,
    submitted_at timestamptz NOT NULL,
    approved_at timestamptz,
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    score bigint NOT NULL
);
CREATE INDEX offer_event_period ON offer_leader_event (submitted_at, application_id, seq DESC);

CREATE FUNCTION offer_record_score() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE points bigint := 0;
BEGIN
    IF NEW.submitted_at IS NULL THEN RETURN NEW; END IF;
    IF NEW.status IN ('APPROVED','COMPLETED') AND NEW.moderated_at IS NOT NULL
       AND NEW.fraud_status IN ('CLEAN','VERIFIED') AND NEW.accrued_kopecks > 0 THEN
        points := coalesce(NEW.leader_eligible, 0);
    END IF;
    IF TG_OP = 'UPDATE' THEN
        IF (NEW.status, NEW.moderated_at, NEW.fraud_status, NEW.leader_eligible, NEW.accrued_kopecks > 0)
           IS NOT DISTINCT FROM
           (OLD.status, OLD.moderated_at, OLD.fraud_status, OLD.leader_eligible, OLD.accrued_kopecks > 0)
           THEN RETURN NEW; END IF;
    END IF;
    INSERT INTO offer_leader_event(application_id, creator_id, submitted_at, approved_at, score)
    VALUES (NEW.id, NEW.creator_id, NEW.submitted_at, NEW.moderated_at, points);
    RETURN NEW;
END $$;
CREATE TRIGGER offer_leader_update AFTER INSERT OR UPDATE ON application
FOR EACH ROW EXECUTE FUNCTION offer_record_score();

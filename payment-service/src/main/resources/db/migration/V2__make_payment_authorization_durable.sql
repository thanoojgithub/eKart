ALTER TABLE payment_attempts
    DROP CONSTRAINT payment_attempts_status_check;

ALTER TABLE payment_attempts
    ADD CONSTRAINT payment_attempts_status_check
        CHECK (status IN ('PENDING', 'PROCESSING', 'AUTHORIZED', 'DECLINED')),
    ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    ADD COLUMN next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN lease_token UUID,
    ADD COLUMN lease_until TIMESTAMPTZ,
    ADD COLUMN last_error VARCHAR(2000);

CREATE INDEX payment_attempts_pending_idx
    ON payment_attempts (next_attempt_at, created_at)
    WHERE status IN ('PENDING', 'PROCESSING');

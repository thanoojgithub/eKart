ALTER TABLE notification_log
    DROP CONSTRAINT notification_log_delivery_status_check;

ALTER TABLE notification_log
    ADD CONSTRAINT notification_log_delivery_status_check
        CHECK (delivery_status IN ('QUEUED', 'PROCESSING', 'SENT', 'SIMULATED', 'FAILED')),
    ADD COLUMN attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    ADD COLUMN next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN lease_token UUID,
    ADD COLUMN lease_until TIMESTAMPTZ,
    ADD COLUMN last_error VARCHAR(2000);

CREATE INDEX notification_log_pending_idx
    ON notification_log (next_attempt_at, created_at)
    WHERE delivery_status IN ('QUEUED', 'PROCESSING');

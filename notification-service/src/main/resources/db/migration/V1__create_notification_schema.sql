CREATE TABLE notification_log (
    event_id UUID PRIMARY KEY,
    order_id UUID NOT NULL,
    recipient VARCHAR(254) NOT NULL,
    template VARCHAR(32) NOT NULL CHECK (template IN ('ORDER_CONFIRMED', 'ORDER_FAILED')),
    delivery_status VARCHAR(16) NOT NULL CHECK (delivery_status IN ('QUEUED', 'SENT', 'FAILED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX notification_log_order_idx ON notification_log (order_id, created_at);

CREATE TABLE outbox_events (
    event_id UUID PRIMARY KEY,
    topic VARCHAR(200) NOT NULL,
    aggregate_key VARCHAR(200) NOT NULL,
    payload TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    lease_until TIMESTAMPTZ,
    last_error VARCHAR(2000)
);

CREATE INDEX outbox_events_pending_idx
    ON outbox_events (next_attempt_at, created_at)
    WHERE published_at IS NULL;

CREATE TABLE inbox_events (
    event_id UUID NOT NULL,
    consumer_name VARCHAR(100) NOT NULL,
    received_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (event_id, consumer_name)
);

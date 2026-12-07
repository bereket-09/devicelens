-- Real-time event push to partners (banks: SIM swap; fraud platforms: SIM box, IoT theft ...).
CREATE TABLE event_subscription (
    id            text PRIMARY KEY,
    tenant        text NOT NULL,
    name          text NOT NULL,
    url           text NOT NULL,
    secret        text NOT NULL,                 -- HMAC key for X-DeviceLens-Signature (shown once)
    event_types   text[] NOT NULL,
    min_severity  text NOT NULL DEFAULT 'INFO',
    include_imei  boolean NOT NULL DEFAULT false,
    enabled       boolean NOT NULL DEFAULT true,
    created_by    text,
    created_at    timestamptz NOT NULL DEFAULT now(),
    delivered     bigint NOT NULL DEFAULT 0,
    failed        bigint NOT NULL DEFAULT 0,
    last_status   int,
    last_delivery timestamptz,
    last_error    text
);

-- Outbox: events waiting for delivery (retried with backoff, dropped after max attempts).
CREATE TABLE event_outbox (
    id            bigserial PRIMARY KEY,
    subscription  text NOT NULL REFERENCES event_subscription(id) ON DELETE CASCADE,
    payload       jsonb NOT NULL,
    attempts      int NOT NULL DEFAULT 0,
    next_at       timestamptz NOT NULL DEFAULT now(),
    created_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX event_outbox_due ON event_outbox (next_at);

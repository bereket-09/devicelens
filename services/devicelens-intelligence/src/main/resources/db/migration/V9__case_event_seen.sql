-- Event ids already counted into cases: a replayed Kafka batch must not inflate event counts.
CREATE TABLE IF NOT EXISTS case_event_seen (
    tenant   text NOT NULL,
    event_id text NOT NULL,
    seen_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant, event_id)
);
CREATE INDEX IF NOT EXISTS case_event_seen_at ON case_event_seen (seen_at);

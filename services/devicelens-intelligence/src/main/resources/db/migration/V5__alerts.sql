-- Alerting: rules over named metrics, incidents with open/ack/resolve lifecycle.
CREATE TABLE alert_rule (
    id            text PRIMARY KEY,
    tenant        text NOT NULL,
    name          text NOT NULL,
    metric        text NOT NULL,              -- key in the metric library (AlertMetrics)
    arg           text,                       -- optional metric argument (e.g. event type)
    comparator    text NOT NULL,              -- ABOVE | BELOW
    threshold     double precision NOT NULL,
    window_min    int  NOT NULL DEFAULT 60,
    severity      text NOT NULL DEFAULT 'HIGH',
    webhook_url   text,
    cooldown_min  int  NOT NULL DEFAULT 30,   -- minimum time between notifications for the same rule
    enabled       boolean NOT NULL DEFAULT true,
    created_by    text,
    created_at    timestamptz NOT NULL DEFAULT now(),
    last_value    double precision,
    last_eval     timestamptz,
    last_notified timestamptz
);

CREATE TABLE alert_incident (
    id          text PRIMARY KEY,
    tenant      text NOT NULL,
    rule_id     text NOT NULL REFERENCES alert_rule(id) ON DELETE CASCADE,
    status      text NOT NULL DEFAULT 'OPEN',  -- OPEN | ACKNOWLEDGED | RESOLVED
    opened_at   timestamptz NOT NULL DEFAULT now(),
    resolved_at timestamptz,
    peak_value  double precision,
    last_value  double precision,
    ack_by      text,
    note        text
);
CREATE UNIQUE INDEX alert_incident_open ON alert_incident (rule_id) WHERE status IN ('OPEN', 'ACKNOWLEDGED');
CREATE INDEX alert_incident_recent ON alert_incident (tenant, opened_at DESC);

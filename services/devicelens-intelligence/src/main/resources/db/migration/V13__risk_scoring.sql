-- Fraud cases open from risk that builds up per subject over a few days (CaseScoring), not from single events.
CREATE TABLE risk_signal (
    tenant   text NOT NULL,
    subject  text NOT NULL,          -- IMSI, or IMEI for device-keyed signals
    event_id text NOT NULL,
    type     text NOT NULL,
    severity text NOT NULL,
    at       timestamptz NOT NULL,
    msisdn   text,
    PRIMARY KEY (tenant, subject, event_id)
);
CREATE INDEX risk_signal_subject_at ON risk_signal (tenant, subject, at DESC);
CREATE INDEX risk_signal_at ON risk_signal (tenant, at);

ALTER TABLE case_file ADD COLUMN score int;
ALTER TABLE case_file ADD COLUMN signals jsonb;

-- one-off jobs (rescoring of cases opened under the old one-event-one-case behaviour)
CREATE TABLE IF NOT EXISTS case_job_done (name text PRIMARY KEY, done_at timestamptz NOT NULL DEFAULT now(), detail text);

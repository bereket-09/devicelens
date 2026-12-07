-- Reports: schedules and run history (results kept gzip-compressed for download).
CREATE TABLE report_schedule (
    id          text PRIMARY KEY,
    tenant      text NOT NULL,
    report_id   text NOT NULL,
    name        text NOT NULL,
    params      jsonb NOT NULL DEFAULT '{}'::jsonb,
    every       text NOT NULL,              -- DAILY | WEEKLY | MONTHLY
    at_hour     int  NOT NULL DEFAULT 6,    -- local hour
    webhook_url text,                       -- optional delivery (signed POST with the CSV)
    enabled     boolean NOT NULL DEFAULT true,
    created_by  text,
    next_run    timestamptz NOT NULL,
    last_run    timestamptz,
    created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE report_run (
    id          text PRIMARY KEY,
    tenant      text NOT NULL,
    report_id   text NOT NULL,
    schedule_id text,
    params      jsonb NOT NULL DEFAULT '{}'::jsonb,
    status      text NOT NULL,              -- RUNNING | DONE | FAILED
    started_at  timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    row_count   int,
    error       text,
    requested_by text,
    result_gz   bytea                       -- JSON {columns, rows, summary}
);
CREATE INDEX report_run_recent ON report_run (tenant, started_at DESC);

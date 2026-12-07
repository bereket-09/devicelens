-- Scheduled reports: a failed run is retried (with backoff) before the period is skipped.
ALTER TABLE report_schedule ADD COLUMN IF NOT EXISTS failures int NOT NULL DEFAULT 0;
ALTER TABLE report_schedule ADD COLUMN IF NOT EXISTS last_error text;

-- Per-incident notification state: OPENED/RESOLVED are retried until the receiver acknowledges (2xx).
ALTER TABLE alert_incident ADD COLUMN notified_open boolean NOT NULL DEFAULT false;
ALTER TABLE alert_incident ADD COLUMN notified_resolve boolean NOT NULL DEFAULT false;

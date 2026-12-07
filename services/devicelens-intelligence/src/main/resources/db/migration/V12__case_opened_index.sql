-- Fraud desk trend (cases opened per day) without scanning the case table.
CREATE INDEX CONCURRENTLY IF NOT EXISTS case_opened ON case_file (tenant, opened_at DESC);

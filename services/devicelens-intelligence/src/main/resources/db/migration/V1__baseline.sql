-- Device Intelligence schema baseline. Tables arrive with their phase (see PLAN.md).
CREATE TABLE IF NOT EXISTS schema_info (service text PRIMARY KEY, created_at timestamptz NOT NULL DEFAULT now());
INSERT INTO schema_info(service) VALUES ('devicelens-intelligence') ON CONFLICT DO NOTHING;

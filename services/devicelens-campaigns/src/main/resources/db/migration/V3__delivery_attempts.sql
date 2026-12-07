-- Webhook-channel deliveries are retried a few times before they fail.
ALTER TABLE delivery ADD COLUMN IF NOT EXISTS attempts int NOT NULL DEFAULT 0;

-- Campaign funnels (counts per status and failure reason) read from this index alone instead of every
-- delivery row. CONCURRENTLY: deliveries keep flowing while it builds.
CREATE INDEX CONCURRENTLY IF NOT EXISTS delivery_status ON delivery (campaign_id, status, reason);

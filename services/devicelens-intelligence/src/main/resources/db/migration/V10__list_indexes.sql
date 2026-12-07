-- Indexes for the paginated lists (subscriber directory, catalog browse). CONCURRENTLY so a 50M-row
-- subscriber table keeps taking writes while they build; Flyway runs these statements outside a transaction.

-- Subscriber directory: most recently seen first, keyset pagination on (last_seen, imsi).
CREATE INDEX CONCURRENTLY IF NOT EXISTS subscriber_recent ON subscriber (tenant, last_seen DESC, imsi DESC);

-- Catalog browse: newest models first without sorting the whole GSMA catalog per page.
CREATE INDEX CONCURRENTLY IF NOT EXISTS catalog_device_recent ON catalog_device (release_year DESC NULLS LAST, tac);

-- Brand filter on the directory resolves brand -> TACs through this.
CREATE INDEX CONCURRENTLY IF NOT EXISTS catalog_device_brand ON catalog_device (lower(brand));

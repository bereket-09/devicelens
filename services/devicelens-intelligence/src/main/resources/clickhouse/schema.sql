-- DeviceLens analytics store. Idempotent; applied by Device Intelligence at startup.
CREATE TABLE IF NOT EXISTS events (
    tenant LowCardinality(String), id String, version UInt32,
    event_time DateTime64(3), detected_at DateTime64(3),
    type LowCardinality(String), subkind LowCardinality(String), severity LowCardinality(String),
    imsi String, msisdn String, imei14 String, tac String,
    prev_imsi String, prev_msisdn String, prev_imei14 String, prev_tac String, prev_since DateTime64(3),
    confidence Float32, roaming UInt8, rule_id LowCardinality(String), shadow UInt8,
    adapter LowCardinality(String), node String, interface LowCardinality(String),
    details Map(String, String)
) ENGINE = ReplacingMergeTree(version)
PARTITION BY toYYYYMM(event_time)
ORDER BY (tenant, type, toDate(event_time), id)
TTL toDateTime(event_time) + INTERVAL 400 DAY;

CREATE TABLE IF NOT EXISTS changes (
    tenant LowCardinality(String), id String, at DateTime64(3), imsi String,
    field LowCardinality(String), old_value String, new_value String,
    adapter LowCardinality(String), node String
) ENGINE = MergeTree
PARTITION BY toYYYYMM(at)
ORDER BY (tenant, imsi, at)
TTL toDateTime(at) + INTERVAL 400 DAY;

CREATE TABLE IF NOT EXISTS subscriber_latest (
    tenant LowCardinality(String), imsi String, msisdn String, imei14 String, tac String,
    rat_mask UInt32, last_rat LowCardinality(String), roaming UInt8, iot UInt8,
    binding_state LowCardinality(String), area String,
    first_seen DateTime64(3), last_seen DateTime64(3)
) ENGINE = ReplacingMergeTree(last_seen)
ORDER BY (tenant, imsi);

CREATE TABLE IF NOT EXISTS subscriber_daily (
    date Date, tenant LowCardinality(String), imsi String, tac String, rat_mask UInt32, roaming UInt8, area String
) ENGINE = ReplacingMergeTree
PARTITION BY toYYYYMM(date)
ORDER BY (tenant, date, imsi)
TTL date + INTERVAL 400 DAY;

CREATE TABLE IF NOT EXISTS collector_stats (
    window_start DateTime64(3), collector_id LowCardinality(String), site LowCardinality(String),
    adapter LowCardinality(String), link String, node String, window_ms UInt32,
    received UInt64, published UInt64, deduplicated UInt64, errors UInt64,
    with_imsi UInt64, with_msisdn UInt64, with_imei UInt64,
    eir_white UInt64, eir_grey UInt64, eir_black UInt64, p99_answer_ms Float32
) ENGINE = MergeTree
ORDER BY (collector_id, adapter, window_start)
TTL toDateTime(window_start) + INTERVAL 30 DAY;

CREATE TABLE IF NOT EXISTS catalog (
    tac String, model_id String, brand LowCardinality(String), name String,
    device_type LowCardinality(String), os LowCardinality(String), release_year UInt16,
    net_4g Nullable(UInt8), net_5g Nullable(UInt8), volte Nullable(UInt8), vonr Nullable(UInt8), vowifi Nullable(UInt8), esim Nullable(UInt8),
    supports_our_nr Nullable(UInt8), evidence LowCardinality(String), version UInt64
) ENGINE = ReplacingMergeTree(version)
ORDER BY tac;

-- Capabilities are tri-state: NULL = unknown (never counted as "no").
ALTER TABLE catalog MODIFY COLUMN IF EXISTS net_4g Nullable(UInt8);
ALTER TABLE catalog MODIFY COLUMN IF EXISTS net_5g Nullable(UInt8);
ALTER TABLE catalog MODIFY COLUMN IF EXISTS volte Nullable(UInt8);
ALTER TABLE catalog MODIFY COLUMN IF EXISTS vonr Nullable(UInt8);
ALTER TABLE catalog MODIFY COLUMN IF EXISTS vowifi Nullable(UInt8);
ALTER TABLE catalog MODIFY COLUMN IF EXISTS esim Nullable(UInt8);
ALTER TABLE catalog MODIFY COLUMN IF EXISTS supports_our_nr Nullable(UInt8);

-- Point lookups (one subscriber, one device, one number) skip granules with bloom filters.
ALTER TABLE events ADD INDEX IF NOT EXISTS ix_imsi imsi TYPE bloom_filter(0.01) GRANULARITY 2;
ALTER TABLE events ADD INDEX IF NOT EXISTS ix_msisdn msisdn TYPE bloom_filter(0.01) GRANULARITY 2;
ALTER TABLE events ADD INDEX IF NOT EXISTS ix_imei imei14 TYPE bloom_filter(0.01) GRANULARITY 2;
ALTER TABLE events ADD INDEX IF NOT EXISTS ix_tac tac TYPE bloom_filter(0.01) GRANULARITY 2;
ALTER TABLE changes ADD INDEX IF NOT EXISTS ix_new new_value TYPE bloom_filter(0.01) GRANULARITY 2;
ALTER TABLE subscriber_daily ADD INDEX IF NOT EXISTS ix_imsi imsi TYPE bloom_filter(0.01) GRANULARITY 2;
ALTER TABLE subscriber_daily ADD INDEX IF NOT EXISTS ix_tac tac TYPE bloom_filter(0.01) GRANULARITY 2;

-- Kafka is at-least-once: a batch retried after a failed commit is inserted again with the same
-- insert_deduplication_token (derived from its offsets) and dropped by ClickHouse. Idempotent ALTER,
-- so existing deployments pick it up on the next start without a table rebuild.
ALTER TABLE changes MODIFY SETTING non_replicated_deduplication_window = 10000;
ALTER TABLE collector_stats MODIFY SETTING non_replicated_deduplication_window = 10000;


-- Subject-ordered copies for profile pages. `events` is sorted by (type, day) for dashboards and reports,
-- so "every event of one subscriber" would scan every granule; this copy is sorted by IMSI and filled by a
-- materialized view on every insert, so a profile reads a few granules. Same for "which SIMs used this
-- IMEI" on the change history. Backfilled once at startup (ClickHouse.backfill).
CREATE TABLE IF NOT EXISTS events_by_subject AS events
ENGINE = ReplacingMergeTree(version)
PARTITION BY toYYYYMM(event_time)
ORDER BY (tenant, imsi, event_time, id)
TTL toDateTime(event_time) + INTERVAL 400 DAY;

CREATE MATERIALIZED VIEW IF NOT EXISTS events_by_subject_mv TO events_by_subject AS SELECT * FROM events;

CREATE TABLE IF NOT EXISTS changes_by_imei (
    tenant LowCardinality(String), imei14 String, imsi String, at DateTime64(3)
) ENGINE = MergeTree
PARTITION BY toYYYYMM(at)
ORDER BY (tenant, imei14, imsi, at)
TTL toDateTime(at) + INTERVAL 400 DAY;

CREATE MATERIALIZED VIEW IF NOT EXISTS changes_by_imei_mv TO changes_by_imei
AS SELECT tenant, new_value AS imei14, imsi, at FROM changes WHERE field = 'IMEI';

CREATE TABLE IF NOT EXISTS schema_backfill (name String, at DateTime DEFAULT now()) ENGINE = ReplacingMergeTree ORDER BY name;

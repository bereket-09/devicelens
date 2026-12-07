CREATE EXTENSION IF NOT EXISTS pg_trgm;

-- Device catalog by TAC (CATALOG.md). One row per TAC; overrides kept apart so re-imports never lose them.
CREATE TABLE catalog_device (
    tac           text PRIMARY KEY,
    model_id      text,
    brand         text,
    name          text,
    model_code    text,
    device_type   text,
    os            text,
    release_year  int,
    image_url     text,
    net_2g boolean, net_3g boolean, net_4g boolean, net_5g boolean,
    volte boolean, vonr boolean, vowifi boolean, esim boolean, nfc boolean, dual_sim boolean,
    wifi          text,
    nr_bands      text[] NOT NULL DEFAULT '{}',
    lte_bands     int[]  NOT NULL DEFAULT '{}',
    tags          text[] NOT NULL DEFAULT '{}',
    evidence      text   NOT NULL DEFAULT 'unknown',   -- confirmed | observed | inferred | unknown
    origin        text   NOT NULL DEFAULT 'lab',       -- gsma | lab | manual
    sources       jsonb  NOT NULL DEFAULT '{}'::jsonb,
    override      jsonb,
    updated_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX catalog_device_model ON catalog_device (model_id);
CREATE INDEX catalog_search ON catalog_device USING gin ((lower(coalesce(brand,'') || ' ' || coalesce(name,'') || ' ' || coalesce(model_code,''))) gin_trgm_ops);

CREATE TABLE catalog_model (
    model_id   text PRIMARY KEY,
    category   text,
    brand      text,
    name       text,
    specs      jsonb NOT NULL DEFAULT '{}'::jsonb,
    updated_at timestamptz NOT NULL DEFAULT now()
);

-- Latest state per subscriber (from dmc.state) for point lookups by IMSI / MSISDN / IMEI.
CREATE TABLE subscriber (
    tenant             text NOT NULL,
    imsi               text NOT NULL,
    msisdn             text,
    binding_state      text,
    imei14             text,
    sv                 text,
    tac                text,
    first_seen         timestamptz,
    last_seen          timestamptz,
    device_since       timestamptz,
    msisdn_since       timestamptz,
    rat_mask           int,
    last_rat           text,
    area               text,
    cell               text,
    roaming            boolean,
    iot                boolean,
    device_changes_12m int,
    last_source        jsonb,
    baseline           jsonb,
    PRIMARY KEY (tenant, imsi)
);
CREATE INDEX subscriber_msisdn ON subscriber (tenant, msisdn) WHERE msisdn IS NOT NULL AND msisdn <> '';
CREATE INDEX subscriber_imei ON subscriber (tenant, imei14) WHERE imei14 IS NOT NULL AND imei14 <> '';

-- Fraud cases opened from events (RULES.md mode CASE; HIGH and CRITICAL by default).
CREATE TABLE case_file (
    id           text PRIMARY KEY,
    tenant       text NOT NULL,
    type         text NOT NULL,
    severity     text NOT NULL,
    subject      text NOT NULL,          -- IMSI, or IMEI for device-keyed rules
    msisdn       text,
    status       text NOT NULL DEFAULT 'OPEN',   -- OPEN | INVESTIGATING | CONFIRMED | DISMISSED | CLOSED
    opened_at    timestamptz NOT NULL,
    updated_at   timestamptz NOT NULL,
    event_count  int NOT NULL DEFAULT 1,
    last_event   text,
    assignee     text,
    note         text
);
CREATE UNIQUE INDEX case_open ON case_file (tenant, type, subject) WHERE status IN ('OPEN', 'INVESTIGATING');
CREATE INDEX case_status ON case_file (tenant, status, updated_at DESC);

-- Own EIR lists; mirrored to dmc.eir.policy for the EIR Gateway.
CREATE TABLE eir_entry (
    id          bigserial PRIMARY KEY,
    tenant      text NOT NULL,
    kind        text NOT NULL,          -- IMEI | TAC | IMEI_RANGE
    value       text NOT NULL,
    list        text NOT NULL,          -- WHITE | GREY | BLACK
    origin      text NOT NULL DEFAULT 'OWN',
    reason      text,
    expires_at  timestamptz,
    changed_by  text,
    created_at  timestamptz NOT NULL DEFAULT now(),
    UNIQUE (tenant, kind, value)
);

-- Device Data API clients (CONTRACTS.md §4).
CREATE TABLE api_client (
    id          text PRIMARY KEY,
    tenant      text NOT NULL,
    name        text NOT NULL,
    key_hash    text NOT NULL,
    scopes      text[] NOT NULL DEFAULT '{}',
    rate_per_s  int NOT NULL DEFAULT 50,
    enabled     boolean NOT NULL DEFAULT true,
    created_at  timestamptz NOT NULL DEFAULT now()
);

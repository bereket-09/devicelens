-- Segments: saved filters over the device base (SPEC §6). The filter is JSON, compiled to ClickHouse SQL.
CREATE TABLE segment (
    id          text PRIMARY KEY,
    tenant      text NOT NULL,
    name        text NOT NULL,
    description text,
    filter      jsonb NOT NULL,
    last_count  bigint,
    counted_at  timestamptz,
    created_by  text,
    created_at  timestamptz NOT NULL DEFAULT now(),
    updated_at  timestamptz NOT NULL DEFAULT now()
);

-- Device settings profiles rendered to OMA CP (APN, proxy, MMSC).
CREATE TABLE settings_profile (
    id          text PRIMARY KEY,
    tenant      text NOT NULL,
    name        text NOT NULL,
    kind        text NOT NULL DEFAULT 'APN',     -- APN | MMS
    settings    jsonb NOT NULL,                  -- {apn, username, password, authType, proxy, proxyPort, mmsc, ...}
    pin_mode    text NOT NULL DEFAULT 'NETWPIN', -- NETWPIN (IMSI-keyed) | USERPIN | NONE
    user_pin    text,
    created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE campaign (
    id                 text PRIMARY KEY,
    tenant             text NOT NULL,
    name               text NOT NULL,
    kind               text NOT NULL DEFAULT 'ONE_OFF',   -- ONE_OFF | TRIGGERED
    channel            text NOT NULL DEFAULT 'SMS',       -- SMS | OTA | WEBHOOK | USSD
    segment_id         text REFERENCES segment(id),
    filter             jsonb,                             -- inline filter (or narrows the segment)
    message            text,                              -- template: {brand} {model} {msisdn} {name}
    sender             text,
    profile_id         text REFERENCES settings_profile(id),
    webhook_url        text,
    trigger_type       text,                              -- e.g. DEVICE_CHANGE
    trigger_subkind    text,                              -- e.g. UPGRADE
    throttle_per_sec   int  NOT NULL DEFAULT 50,
    quiet_from_hour    int  NOT NULL DEFAULT 21,
    quiet_to_hour      int  NOT NULL DEFAULT 8,
    frequency_cap_days int  NOT NULL DEFAULT 7,
    start_at           timestamptz,
    end_at             timestamptz,
    status             text NOT NULL DEFAULT 'DRAFT',     -- DRAFT | PENDING_APPROVAL | APPROVED | RUNNING | PAUSED | COMPLETED | STOPPED
    created_by         text,
    approved_by        text,
    approved_at        timestamptz,
    audience_built_at  timestamptz,
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE delivery (
    campaign_id  text NOT NULL REFERENCES campaign(id) ON DELETE CASCADE,
    imsi         text NOT NULL,
    msisdn       text,
    status       text NOT NULL,          -- QUEUED | SENT | DELIVERED | FAILED | SKIPPED
    reason       text,
    message_id   text,
    parts        int,
    queued_at    timestamptz NOT NULL DEFAULT now(),
    sent_at      timestamptz,
    done_at      timestamptz,
    context      jsonb,
    PRIMARY KEY (campaign_id, imsi)
);
CREATE INDEX delivery_queue ON delivery (campaign_id, queued_at) WHERE status = 'QUEUED';
CREATE INDEX delivery_msgid ON delivery (message_id) WHERE message_id IS NOT NULL;
CREATE INDEX delivery_msisdn_recent ON delivery (msisdn, sent_at DESC) WHERE status IN ('SENT', 'DELIVERED');

-- Consent: opt-outs and DND are a hard gate for every channel that reaches a person.
CREATE TABLE opt_out (
    tenant     text NOT NULL,
    msisdn     text NOT NULL,
    source     text NOT NULL,           -- STOP_SMS | API | DND_LIST | CONSOLE
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant, msisdn)
);

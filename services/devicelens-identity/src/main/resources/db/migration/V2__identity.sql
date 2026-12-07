-- Time-bound identity graph (IDENTITY.md §3). One row per binding period; never overwritten, only closed.
CREATE TABLE binding (
    id              bigserial PRIMARY KEY,
    tenant          text        NOT NULL,
    imsi            text        NOT NULL,
    msisdn          text        NOT NULL,
    iccid           text        NOT NULL DEFAULT '',
    valid_from      timestamptz NOT NULL,
    valid_to        timestamptz,              -- NULL while current
    first_seen      timestamptz NOT NULL,
    last_confirmed  timestamptz NOT NULL,
    state           text        NOT NULL DEFAULT 'CONFIRMED',   -- CONFIRMED | CONFLICT | NO_MSISDN
    confidence      real        NOT NULL DEFAULT 1.0,
    sources         jsonb       NOT NULL DEFAULT '{}'::jsonb,   -- {"S6A_ULA":{"count":3,"last":1731800000000}}
    closed_reason   text
);
-- At most one open binding per IMSI.
CREATE UNIQUE INDEX binding_open_imsi ON binding (tenant, imsi) WHERE valid_to IS NULL;
CREATE INDEX binding_open_msisdn ON binding (tenant, msisdn) WHERE valid_to IS NULL;
CREATE INDEX binding_imsi_hist ON binding (tenant, imsi, valid_from DESC);
CREATE INDEX binding_msisdn_hist ON binding (tenant, msisdn, valid_from DESC);
CREATE INDEX binding_iccid ON binding (tenant, iccid) WHERE iccid <> '';

-- Pseudonymisation vault: keyed tokens with the clear value encrypted (AES-GCM).
CREATE TABLE token (
    token       text PRIMARY KEY,
    tenant      text        NOT NULL,
    kind        text        NOT NULL,          -- IMSI | MSISDN | IMEI | ICCID
    value_enc   bytea       NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now()
);

-- Every reveal and on-demand lookup is audited.
CREATE TABLE audit (
    id          bigserial PRIMARY KEY,
    at          timestamptz NOT NULL DEFAULT now(),
    tenant      text NOT NULL,
    actor       text NOT NULL,
    action      text NOT NULL,                 -- REVEAL | LOOKUP | LOOKUP_ENQUEUE
    subject     text NOT NULL,
    detail      text
);
CREATE INDEX audit_at ON audit (at DESC);

-- On-demand HLR/HSS lookup queue (IDENTITY.md §5 step 4; decision ID2).
CREATE TABLE lookup_request (
    tenant      text        NOT NULL,
    imsi        text        NOT NULL,
    status      text        NOT NULL DEFAULT 'QUEUED',   -- QUEUED | DONE | NO_ANSWER | UNKNOWN | ERROR
    enqueued_at timestamptz NOT NULL DEFAULT now(),
    next_at     timestamptz NOT NULL DEFAULT now(),
    attempts    int         NOT NULL DEFAULT 0,
    method      text,
    msisdn      text,
    last_error  text,
    done_at     timestamptz,
    PRIMARY KEY (tenant, imsi)
);
CREATE INDEX lookup_due ON lookup_request (next_at) WHERE status = 'QUEUED';

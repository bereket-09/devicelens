CREATE TABLE app_user (
    username      text PRIMARY KEY,
    display_name  text NOT NULL,
    password_hash text NOT NULL,
    roles         text[] NOT NULL,          -- admin | fraud | marketing | viewer (+ identity:reveal)
    tenant        text NOT NULL,
    email         text,
    enabled       boolean NOT NULL DEFAULT true,
    last_login    timestamptz,
    created_at    timestamptz NOT NULL DEFAULT now()
);

-- Immutable audit trail of every change made through the console or API.
CREATE TABLE audit (
    id          bigserial PRIMARY KEY,
    at          timestamptz NOT NULL DEFAULT now(),
    tenant      text NOT NULL,
    username    text NOT NULL,
    role        text,
    action      text NOT NULL,
    target_type text,
    target_id   text,
    details     text,
    diff        jsonb
);
CREATE INDEX audit_at ON audit (tenant, at DESC);
CREATE RULE audit_no_update AS ON UPDATE TO audit DO INSTEAD NOTHING;
CREATE RULE audit_no_delete AS ON DELETE TO audit DO INSTEAD NOTHING;

-- Settings set through the console (layer "console"; startup values come from files/env).
CREATE TABLE setting_value (
    tenant      text NOT NULL,
    key         text NOT NULL,
    value       jsonb NOT NULL,
    updated_by  text NOT NULL,
    updated_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant, key)
);

-- Detection rule set per tenant (RULES.md), versioned; the current one is published on dmc.rules.
CREATE TABLE rule_set (
    tenant      text NOT NULL,
    version     int  NOT NULL,
    body        jsonb NOT NULL,
    meta        jsonb NOT NULL DEFAULT '{}'::jsonb,   -- per-rule console fields (names, actions, suppression, updatedBy)
    updated_by  text NOT NULL,
    updated_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant, version)
);

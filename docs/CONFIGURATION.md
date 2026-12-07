# DeviceLens — Configuration Design

Status: **implemented** (v1.0, 2026-11-17). Principle: **everything that can differ between operators is a setting,
not code** — changeable at startup (files / environment / Helm) or in the console, with clear
names, one-line help, safe defaults and an audit trail.

## 1. One settings model, three ways to set it

Every setting is defined once in a **settings registry** with:

| Field | Example |
|---|---|
| key | `identity.freshness.campaigns` |
| label (plain words) | "How old a number binding can be for campaigns" |
| help (one line) | "Older bindings are skipped so messages do not reach a number that moved." |
| type + validation | duration, 1 day – 365 days |
| default | 30 days |
| scope | global · tenant · scope override (region, IMSI range, TAC…) |
| applies | **live** (hot reload) or **needs restart** (shown as a badge) |
| who can change | role (admin, fraud, marketing…) |

Layers, lowest to highest priority:

```
built-in defaults ─► startup settings (file / env / Helm values) ─► console (global) ─► tenant ─► scope override
```

- **Startup settings** cover what must exist before the UI runs: ports, Kafka, databases, secrets
  references, collector link definitions, feature licences. Format: one YAML file per service plus
  environment variables (`DEVICELENS_<SECTION>_<KEY>`), mapped 1:1 to Helm values.
- **Console settings** cover everything operational: sources, identity, rules, lists, EIR, campaigns,
  connectors, catalog, privacy, tenants, users.
- A startup value can be **locked** (the console shows it read-only with "set by deployment").
- The console always shows the **effective value and where it came from**.

**Config as code:** any section can be exported and imported as YAML (with secrets replaced by
references), diffed against the running version, and kept in Git for GitOps. Import runs the same
validation as the console.

## 2. Console layout: Configure area

Each section opens as a window with **tabs**; tabs hold **grouped sub-settings**; one save bar per
window shows pending changes, a diff and "applies live / needs restart". Search across all settings.

| Section | Tabs (sub-settings) |
|---|---|
| **Data sources** | Collectors (status, links) · Add source (wizard) · De-dup & heartbeat · Completeness report |
| **Identity** | Sources (enabled binding sources, required minimum) · Lookups (SLh / Sh / SRI-for-LCS on/off, rate cap, quiet hours) · Freshness (per use: APIs, campaigns, fraud; default 30 days) · No-number SIMs (analytics, fraud, webhook campaigns) · Readiness (live resolution rates) |
| **Detection rules** | Templates (parameters per rule) · Custom rules (builder) · Lists (allow / block) · Backtest · Versions & approvals |
| **EIR Gateway** | Role per site (observer / pre-filter / full) · Lists & imports (own, CEIR, GSMA) · Safety (latency budget, auto-bypass, kill switches) · Shadow comparison |
| **Campaigns** | Channels (SMPP, OTA settings profiles, USSD, webhook) · Consent & opt-out · Limits (rates, quiet hours, frequency caps) · Approvals |
| **Connectors** | Device Data API (clients, keys, scopes) · NAP · Webhooks · Exports (BI, SIEM) |
| **Device catalog** | Sources (Osmocom, GSMA) · Import · Overrides (edit a TAC) · Device-type rules |
| **Privacy & retention** | Tokenisation · Who can reveal identifiers · Retention per data type · Erasure requests |
| **Tenants** | Tenants · IMSI / MSISDN ranges per tenant · Edition per tenant · Quotas |
| **Users & access** | Users · Roles & permissions · Sign-in (SSO) · Audit log |
| **System** | Storage (Kafka retention, ClickHouse TTL) · Performance profiles · Licences · Health |

## 3. Wizards (for multi-step jobs)

| Wizard | Steps |
|---|---|
| **First-run setup** | Organisation & first tenant → edition (MNO / MVNO) → first data source → identity minimum (provisioning sync or two-way mirror) → privacy defaults → admin users → summary & start |
| **Add data source** | Type (MAP mirror, Diameter mirror/DRA, OCS feed, files, provisioning, probe) → connection (links, peers, folders, credentials) → identity contribution → test (live sample observations) → enable |
| **Connect identity source** | Pick source → map fields (CSV/LDAP columns to ICCID/IMSI/MSISDN) → initial load preview → schedule deltas |
| **New detection rule** | Template or builder → parameters → scope & exceptions → backtest → shadow → go live |
| **EIR role change** | Site → role → lists → shadow comparison report → approval → activate |
| **New campaign** | Segment → audience analysis → channel & message → consent and caps → approval → schedule |
| **Add connector** | Type (Device Data API client, NAP, webhook, export) → credentials/scopes → test call → enable |

Every wizard can be saved as a draft and resumed; the last step always shows a plain-language
summary of what will change.

## 4. Writing settings for people

- Labels say what the setting does ("Maximum SIMs one device may use in a day"), not internal keys.
- Each setting shows its default and a one-line consequence ("Lower values find more SIM boxes and
  more false alarms").
- Units are always shown (hours, days, messages per second).
- Dangerous settings (enforcement, retention, privacy) need confirmation and, where defined, a
  second approver.
- No setting needs a restart unless its badge says so.

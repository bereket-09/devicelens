# DeviceLens — Administrator Guide

For the people who install, configure and run DeviceLens at an operator. Product design is in
[SPEC.md](SPEC.md) and [ARCHITECTURE.md](ARCHITECTURE.md); connector details in
[INTEGRATIONS.md](INTEGRATIONS.md); measured capacity in [PERFORMANCE.md](PERFORMANCE.md) and
[SIZING.md](SIZING.md).

## 1. What runs where

| Component | Placement | State | Scale |
|---|---|---|---|
| Signal Collector | VMs in the signalling DMZ (kernel SCTP) | none (edge de-dup cache in memory) | one or more per site; add per link |
| EIR Gateway (optional, inline) | VMs, active-active per site, own release cycle | local copy of the lists | ≥ 2 per site |
| Detection Engine | containers / StatefulSet | RocksDB per partition (rebuildable from Kafka) | instances × threads over partitions |
| Identity Service | containers | Postgres schema `identity` | 2+ |
| Device Intelligence | containers | Postgres schema `intelligence`, ClickHouse | 2+ |
| Campaign Engine | containers | Postgres schema `campaigns` | 1–2 (rows are claimed, so 2 is safe) |
| Control Center + console | containers behind HTTPS | Postgres schema `control` | 2+ |
| Kafka (or Redpanda), Postgres, ClickHouse | platform team | — | see SIZING.md |

Packaging: `deploy/docker/Dockerfile` (one image per service), `deploy/compose/` (single host),
`deploy/helm/devicelens` (Kubernetes; the edge normally on VMs).

## 2. Configuration

Every service reads `application.yml` defaults overridden by environment variables. The ones you must set:

| Variable | Used by | Notes |
|---|---|---|
| `KAFKA_BOOTSTRAP` | all | brokers |
| `PG_URL`, `PG_USER`, `PG_PASSWORD` | identity, intelligence, campaigns, control | each service owns its schema (Flyway migrates on start) |
| `CH_URL`, `CH_USER`, `CH_PASSWORD` | intelligence, campaigns, control | ClickHouse HTTP |
| `DEVICELENS_TENANT` | all | tenant id |
| `DEVICELENS_SERVICE_KEY` | all | shared key between the Control Center and services |
| `DEVICELENS_JWT_SECRET` | control | ≥ 16 random characters |
| `DEVICELENS_TOKEN_KEY` | identity | pseudonymisation key (changing it changes every token) |
| `DEVICELENS_INGEST_KEY` (`devicelens.collector.ingest-key`) | collector | for HTTP feeds |
| `DEVICELENS_ALLOWED_PEERS` | collector, EIR | DRA/STP/MME addresses or CIDRs allowed to connect |
| `DEVICELENS_NR_BANDS` | intelligence | your 5G bands, e.g. `n78,n41` |
| `DEVICELENS_TIMEZONE` (`devicelens.timezone`) | campaigns, intelligence | operator's zone (e.g. `Africa/Addis_Ababa`): campaign quiet hours and report schedule hours; the server zone is used (with a warning) if unset |
| `DEVICELENS_COUNTRY_CODE` | collector, campaigns | e.g. `999`: national-format numbers from any source and STOP senders (`0911…`, `911…`) become `999911…` |
| `DEVICELENS_SMPP_*` | campaigns | SMSC bind |
| `DEVICELENS_CH_QUERY_MEMORY`, `DEVICELENS_CH_QUERY_SECONDS`, `DEVICELENS_CH_QUERY_THREADS` | intelligence, campaigns, control | per-query ClickHouse limits for reads (default 4 GB, 55 s, server threads); large GROUP BY/ORDER BY spill to disk at half the memory cap |

**Secrets are enforced.** A service refuses to start with a blank secret or one of the published lab
defaults. Only a lab sets `DEVICELENS_ALLOW_DEFAULT_SECRETS=true` (and
`DEVICELENS_ALLOW_PRIVATE_WEBHOOKS=true` for local webhook receivers). Generate secrets with
`openssl rand -hex 24` and keep them in your secret store (Kubernetes Secret `devicelens-secrets`).

Runtime settings (freshness windows, rule thresholds, EIR role, campaign limits, 5G bands …) are in
Configure. Each setting shows whether it **applies live** (rule set via Kafka) or **needs a restart**
(exported per service with `GET /api/v1/settings/export?service=…` for your deployment tooling).

## 3. First start

1. Create the database and an owner user; give ClickHouse a database `devicelens`.
2. Start Kafka/Postgres/ClickHouse, then the services (any order; they wait for dependencies).
3. Create the first admin: set `DEVICELENS_SEED_USERS="admin:Administrator:admin+identity:reveal:<password>"`
   for the first start only (seeded only into an empty user table), then remove it.
4. Import the device catalog: Configure → Device catalog → Import (GSMA export), or server-side
   `POST /api/v1/catalog/import-local?format=gsma&file=<name>` from `DEVICELENS_CATALOG_DIR`.
5. Connect the identity minimum and device sources (INTEGRATIONS.md §1.3, §2), check Configure → Data
   sources and Identity → Readiness.
6. Review detection rules (IoT ranges, thresholds), alerts (webhook to the NOC), EIR role (start as
   observer).

## 4. Users and access

Roles: `admin` (everything), `fraud` (cases, rules, EIR lists, lookups), `marketing` (segments,
campaigns, device settings, report schedules), `viewer` (read-only), plus `identity:reveal` (see full
IMEIs and reveal tokens; every reveal needs a reason and is audited). Disabling a user or changing roles
takes effect within 30 seconds. Five failed sign-ins lock the username and the client address for 15
minutes. The audit trail is append-only in the database (`GET /api/v1/audit`).

## 5. Monitoring

- Health: `/actuator/health/liveness` and `/readiness` on every service. The EIR reports `LOADING` (and
  answers white) until its lists are loaded.
- Metrics: `/actuator/prometheus`; Grafana dashboards *DeviceLens — Platform*, *Business & integrations* and *Lab load* in
  `deploy/compose/observability/grafana/dashboards`.
- Key signals: consumer lag per group (detector, intelligence-state/events/changes, identity-bindings),
  `devicelens_eir_answers_total{fail_open="true"}`, `devicelens_collector_observations_without_imsi_total`,
  `device_data_api_unavailable_total`, `devicelens_event_webhook_dropped_total`, open alert incidents.
- Built-in alerts (Operate → Alerts) cover fraud surges, ingest stops, completeness drops, EIR fail-open,
  decode errors and case backlog; point them at your NOC webhook.

## 6. Failure behaviour (what happens when …)

| Failure | Behaviour |
|---|---|
| Kafka unavailable | collectors buffer briefly then drop with counters; EIR answers white (fail-open) once its policy is older than `max-policy-age-seconds`; detection pauses and resumes from committed offsets |
| ClickHouse or Postgres unavailable | consumers retry the same batch with backoff for up to an hour (lag grows, alerts fire); Device Data API answers 503 rather than a false "no change" |
| SMSC down | campaign sends stay queued; an unanswered submit is marked failed and **not** resent (no duplicate SMS) |
| Detector instance lost | its partitions move to the others; state restores from changelog topics (standby replicas make it fast) |
| EIR Gateway slow (GC, CPU) | decisions over the latency budget answer white; watch the fail-open counter |

## 7. Backup and retention

- Postgres: regular base backups + WAL (schemas `identity`, `intelligence`, `campaigns`, `control`). The
  identity graph and audit trail are the records to protect.
- ClickHouse: events/changes/daily tables have a 400-day TTL by default; back up with your ClickHouse
  tooling or rebuild from Kafka retention for recent days.
- Kafka: `dmc.obs.raw` 24 h, events/changes 7 days, compacted topics (state, identity, rules, catalog, EIR
  policy) kept forever; these compacted topics are what a new Detection Engine or EIR rebuilds from.

## 8. Upgrades

Rolling, one service at a time. Database migrations are forward-only (Flyway) and run on start; take a
Postgres backup first. Kafka contracts (Protobuf) only add fields. Upgrade EIR Gateways one per site at a
time; each loads its lists before reporting ready.

## 9. Troubleshooting

| Symptom | Check |
|---|---|
| Subscriber shows no number | Identity → Readiness: is a binding source connected? Is it a data-only/IoT SIM (`NO_MSISDN`)? |
| Many "unknown device" | Catalog coverage on the Overview; import the latest GSMA file |
| No events at all | detector consumer lag and health; `dmc.obs.raw` receiving (Data quality page) |
| Campaign stuck in RUNNING | quiet hours (operator time zone), SMPP bound (`/api/v1/campaigns/channels/status`), deliveries in SENDING |
| Partner says no SIM-swap data | Device Data API 503s (`device_data_api_unavailable_total`); event webhook `lastError` in Connectors |
| EIR answers white for a listed device | `/eir/state` (policy loaded, sizes), role (OBSERVER answers white), list kill switches, entry expiry |

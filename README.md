# DeviceLens — Device Management Center

**Device intelligence for mobile operators, built from the signalling they already have.**

DeviceLens watches the signalling an operator already has (MAP, Diameter, OCS feeds, provisioning, records). For every subscriber it keeps which SIM is in which device on which number. From that it:
- detects device changes and SIM swaps;
- finds fraud: SIM boxes, SIM hopping, cloned IMEIs and stolen IoT SIMs;
- enforces EIR lists;
- explains the device base: 5G readiness, models and trends;
- runs device-aware campaigns over SMS, OTA settings and webhooks.

It is a standalone platform. A network API platform (NAP), a network API gateway (NAG), CRM and BI connect to it as optional connectors.

![Subscriber view: SIM, number and device bindings, current device capabilities and next best action](docs/screenshots/subscriber.png)

> Screenshots are from the console's mock mode (`npm run dev`), so every subscriber, number and IMEI shown is generated sample data.

---

## Features

- **Subscriber 360**:
  - time-bound IMSI–MSISDN–ICCID–IMEI bindings with confidence and sources;
  - the current device's capabilities (2G/3G/LTE/5G, VoLTE, VoWiFi, eSIM…);
  - a lifeline of changes, risk signals and a "next best action".
- **Live signalling activity**: a real-time stream of events evaluated by the detection core over incoming SS7 MAP and Diameter S6a/S13 frames.
- **Detection engine**: Kafka Streams over device/SIM/number triplets and per-subscriber baselines, with 14 rule types. Examples: `DEVICE_CHANGE`, `SIM_SWAP`, `SIM_HOPPING`, `SIM_BOX_SUSPECT`, `IMEI_SHARED`, `NUMBER_RECYCLED`.
  - Every rule has scope, exceptions, modes (`OFF` / `SHADOW` / `ALERT` / `CASE` / `ENFORCE`), suppression and versioning.
  - See [docs/RULES.md](docs/RULES.md).
- **Fraud and EIR**:
  - a case desk for investigations;
  - grey and black lists;
  - an inline EIR gateway that answers S13 and MAP CheckIMEI, and fails open.
- **Device intelligence**:
  - a device catalog (GSMA importer or an open-data lab catalog);
  - model and TAC pages;
  - network readiness: devices that *can* use 4G/5G/VoLTE/eSIM vs. subscribers that *do*;
  - trends, data quality and reports.
- **Campaigns**: segments, one-off and event-triggered campaigns over SMPP SMS, OMA CP (OTA settings) and webhooks, with consent rules and SMSC rate limits.
- **Control Center**: sign-in, roles, settings, rules, audit, the API gateway (HAL links and HAL-FORMS, paging everywhere), and the console itself.
- **Signalling codecs written in-house**: MAP/TCAP/SCCP/M3UA, Diameter and SMPP, with no external stack.

## Screenshots

| Live signalling activity | Fraud & EIR case desk |
|---|---|
| ![Live activity](docs/screenshots/live-activity.png) | ![Fraud and EIR](docs/screenshots/fraud-eir.png) |

| Network readiness | Campaigns |
|---|---|
| ![Network readiness](docs/screenshots/network-readiness.png) | ![Campaigns](docs/screenshots/campaigns.png) |

## Modules

| Path | What it is |
|---|---|
| `platform/devicelens-proto` | Protobuf contracts on every Kafka topic |
| `platform/devicelens-core` | IMEI handling, topic specs, keys, serdes |
| `platform/devicelens-signalling` | MAP/TCAP/SCCP/M3UA, Diameter and SMPP codecs (no external stack) |
| `services/devicelens-collector` | Signal Collector: HTTP feeds, file drops, Diameter and M3UA mirror listeners, edge de-dup |
| `services/devicelens-detector` | Detection Engine (Kafka Streams): triplets, baselines, 14 rule types |
| `services/devicelens-identity` | Identity Service: time-bound IMSI–MSISDN–ICCID bindings, lookups, token vault |
| `services/devicelens-intelligence` | Device Intelligence: catalog, read models, insights, cases, EIR lists, Device Data API |
| `services/devicelens-eir` | EIR Gateway: inline S13 and MAP CheckIMEI answers, fail-open |
| `services/devicelens-campaigns` | Campaign Engine: segments, one-off and triggered campaigns, SMPP, OMA CP, webhooks |
| `services/devicelens-control` | Control Center: sign-in, roles, settings, rules, audit, API gateway, serves the console |
| `console` | Operator console (React + TypeScript + Vite) |
| `lab/devicelens-labgen` | Lab traffic generator (population, behaviours, fraud actors, all feed types) |
| `lab/devicelens-smppsim` | Lab SMSC simulator with delivery receipts |
| `tools/catalog-builder` | Device catalog builders (GSMA importer, open-data lab catalog) |
| `deploy` | Compose files, Dockerfile, lab script, Grafana dashboards, Helm manifests |
| `docs` | Spec, architecture, contracts, rules, run guide, sizing, performance, OpenAPI, diagrams |

Design and decisions: [docs/SPEC.md](docs/SPEC.md), [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/CONTRACTS.md](docs/CONTRACTS.md), [docs/IDENTITY.md](docs/IDENTITY.md), [docs/RULES.md](docs/RULES.md), [docs/CONFIGURATION.md](docs/CONFIGURATION.md), [docs/SIZING.md](docs/SIZING.md). Work tracker: [docs/BACKLOG.md](docs/BACKLOG.md).
How to run it: [docs/RUN.md](docs/RUN.md). Measured performance: [docs/PERFORMANCE.md](docs/PERFORMANCE.md).

## Tech stack

- **Backend**: Java 21, Spring Boot 3.3, Kafka Streams (Redpanda in the lab), PostgreSQL, ClickHouse, Protobuf.
- **Monitoring**: Prometheus and Grafana.
- **Console**: React 18, TypeScript and Vite, with TanStack Query and Radix UI.
- **Build and deployment**: a Maven multi-module build; Docker Compose and Helm for deployment.

## Prerequisites

- JDK 21 and Maven 3.9+
- Node.js 18+ and npm (console only)
- Docker (lab infrastructure and the Testcontainers-backed tests)
- Python 3 (lab helper scripts under `deploy/lab/`)

The full lab (Redpanda, PostgreSQL, ClickHouse and all services) needs a fair amount of memory. On a 16 GB laptop, close other Docker stacks first. If you only want to see the UI, use console mock mode.

## Setup on a new machine

```bash
git clone git@github.com:bereket-09/devicelens.git && cd devicelens
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home   # adjust to your JDK 21 path
mvn install -DskipTests
(cd console && npm ci && npm run build)
cp deploy/lab/lab.env.example deploy/lab/lab.env      # optional, to change lab settings
deploy/lab/lab.sh up && deploy/lab/lab.sh seed
```

Console: http://localhost:8470 (lab users are in `deploy/lab/lab.env.example`). Full run guide: [docs/RUN.md](docs/RUN.md).

### Console only (mock mode)

```bash
cd console && npm ci && npm run dev     # http://localhost:5173
```

In dev, the console uses mock data under `console/src/mocks` and needs no backend. Set `VITE_MOCK=0` (and `VITE_API_BASE` if needed) to talk to a real Control Center instead.

## Configuration

All settings are environment variables. The lab file `deploy/lab/lab.env.example` lists them (only the names matter here):
`KAFKA_BOOTSTRAP`, `PG_URL`, `PG_USER`, `PG_PASSWORD`, `CH_URL`, `CH_PASSWORD`, `DEVICELENS_TENANT`, `DEVICELENS_SERVICE_KEY`, `DEVICELENS_JWT_SECRET`, `DEVICELENS_TOKEN_KEY`, `DEVICELENS_DEVICE_DATA_LAB_KEY`, `DEVICELENS_SEED_USERS`, `DEVICELENS_LOOKUP_URL`, `DEVICELENS_CATALOG_DIR`, `DEVICELENS_CONSOLE_DIR`, `DEVICELENS_COUNTRY_CODE`, `DEVICELENS_TIMEZONE` and more.

The values in the example file are lab defaults only; set real secrets for anything beyond a laptop. Reference: [docs/CONFIGURATION.md](docs/CONFIGURATION.md).

## Not in this repository

`external/` is git-ignored on purpose. It holds downloaded catalog source data. Rebuild it with the catalog tools if you need the device catalog builders (`tools/catalog-builder`) or the `lab.sh seed` catalog import. `target/`, `node_modules/` and `dist/` are build output.

## Build

```bash
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
mvn install
```

Tests need Docker (Testcontainers for the Postgres-backed services).

## Deployment

- **Containers**: after `mvn install -DskipTests` and building the console, run:
  ```bash
  docker compose -f deploy/compose/infra.yml -f deploy/compose/services.yml up -d --build
  ```
- **Kubernetes**: manifests live in `deploy/helm`.
- **Production shape and sizing**: [docs/RUN.md](docs/RUN.md), [docs/SIZING.md](docs/SIZING.md).

## Status

DeviceLens is a working, lab-grade platform (about 55 commits). The vertical slice runs end to end: traffic, collector, Kafka, detection, stores, APIs, console and campaign SMS. It has been load-tested in the local lab.

Known gaps in console mock mode:
- The Overview traffic chart's time axis shows "Invalid Date".
- Device analytics shows "Analytics unavailable".

Both were seen in mock mode; they have not been checked against the lab stack.

Open work is tracked in [docs/BACKLOG.md](docs/BACKLOG.md) (items not marked `done`), and review notes are in [docs/REVIEW.md](docs/REVIEW.md).

## License

Apache License 2.0, see [LICENSE](LICENSE). Catalog data sources keep their own licences; see [NOTICE](NOTICE) and [docs/CATALOG.md](docs/CATALOG.md).

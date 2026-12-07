# DeviceLens DMC — Build Plan (draft for review)

Status: **delivery plan (historical): every phase below is built; progress is tracked in BACKLOG.md.** Design: [ARCHITECTURE.md](ARCHITECTURE.md), product:
[SPEC.md](SPEC.md), review findings and their resolution: [REVIEW.md](REVIEW.md).

## 1. Decisions so far

| # | Decision | Date |
|---|---|---|
| D1 | Both editions (MNO + MVNO/aggregator) on one core; editions = collector configurations | 2026-11-16 |
| D2 | Every RAT: MAP, Diameter S6a/S13/Gx/Gy, OCS feed, files, probes in v1; 5G SBI + IMS SIP in v2; SIM OTA later | 2026-11-16 |
| D3 | Passive tap is the default; mirrored copies supported; inline EIR built carefully as its own service | 2026-11-16 |
| D4 | Seven services: Signal Collector, EIR Gateway, Detection Engine, Identity Service, Device Intelligence, Campaign Engine, Control Center (Identity Service added after review, D10) | 2026-11-16 |
| D5 | Every observation and event carries source attribution (collector, site, adapter, mode, link, peer, node) | 2026-11-16 |
| D6 | Postgres for hot state + config; ClickHouse for history, analytics and fraud analysis; cold tier later | 2026-11-16 |
| D7 | DeviceLens is standalone; a network API platform (NAP), CRM, BI and others are optional connectors (Device Data API, webhooks, exports) | 2026-11-16 |
| D8 | Lab traffic: extend the MAP and Diameter traffic simulators with originating modes | 2026-11-16 |
| D14 | AI layer (fraud risk score, anomaly alerts, next best offer, upgrade/churn signals, plain-language questions) after v1, on the detection history | 2026-11-16 |
| D15 | Identity resolution per IDENTITY.md: time-bound identity graph; MNO minimum = provisioning sync or two-way mirroring; authorised IMSI lookups rate-capped; freshness 30 days configurable; number-less SIMs in analytics, fraud and webhook campaigns | 2026-11-16 |
| D16 | Rules engine per RULES.md: every template parameter, scope, exception, severity, mode and action configurable; custom rules via a no-code builder stored as CEL; lifecycle draft → backtest → shadow → live with versioning, four-eyes for ENFORCE and hot reload | 2026-11-16 |
| D17 | Highly configurable platform per CONFIGURATION.md: one settings registry (label, help, default, scope, live/restart), startup files/env/Helm and console share it; tabbed settings windows, wizards for multi-step jobs, config-as-code export/import | 2026-11-16 |
| D18 | Device catalog per CATALOG.md: MoazEb TAC file + Osmocom as seed, Wikidata/Commons for photos and OS, operator GSMA file authoritative; capability evidence levels; no scraped GSMArena data or photos | 2026-11-16 |
| D9 | VM-first deployment: SS7/SCTP edge always on VMs (kernel SCTP, multi-homing, fixed IPs and point codes); other tiers on VMs by default or Kubernetes where available; same artifact via Ansible/Podman or Helm (amended 2026-11-16, see SIZING.md) | 2026-11-16 |
| D19 | Design target: 30 M active subscribers per day (~50 k msg/s average, ~125 k peak decoded at the edge; ~2.5 k/s into detection after de-dup) | 2026-11-16 |
| D13 | Build for every customer: all sources, EIR roles (observer / pre-filter / full EIR), SIM-swap modes (provisioning or signalling with confidence), multi-tenancy and privacy settings are platform capabilities selected per deployment | 2026-11-16 |
| D10 | Seventh service: Identity Service (IMSI↔MSISDN bindings, pseudonymisation vault, fast lookups) | 2026-11-16 |
| D11 | Provisioning feed adapter is the authoritative SIM-swap/recycling source; signalling corroborates | 2026-11-16 |
| D12 | Passive MAP uses a decode-only path with its own TCAP correlator; jSS7 endpoint only for the EIR | 2026-11-16 |

## 2. Deployment model

> **Superseded in part by [SIZING.md](SIZING.md):** VM-first; the SS7 edge never runs in Kubernetes. The table below applies when an operator runs the non-SS7 tiers on Kubernetes.

### 2.1 Per service

| Service | K8s kind | State | Scaling | Networking | Notes |
|---|---|---|---|---|---|
| **Signal Collector** — feed/file/probe adapters | Deployment | none (Kafka is the buffer) | HPA on CPU / input lag | ClusterIP for HTTP feeds | stateless; any pod can take any feed |
| **Signal Collector** — MAP / Diameter link adapters | StatefulSet (stable pod identity per link set) | none persistent; link config per ordinal | one pod per link group, add pods to add links | SCTP/TCP to STP/DRA: hostNetwork or Multus secondary interface + static IPs (point codes, Diameter identities are per pod) | a pod owns its associations; restart re-establishes them |
| **EIR Gateway** | StatefulSet, ≥2 replicas, anti-affinity across nodes/zones | blocklist cached in memory (rebuilt from compacted Kafka topic on start) | fixed active-active pair per site; add pairs per site | same as MAP/Diameter links; PodDisruptionBudget minAvailable 1 | readiness only after the blocklist is loaded; fail open |
| **Identity Service** | Deployment | none in pods (Postgres + in-memory cache) | HPA on CPU / latency | ClusterIP; reached by Device Intelligence, Campaign Engine, Control Center | holds the token key reference (KMS/Vault) |
| **Detection Engine** | StatefulSet with PVC (RocksDB state) | Kafka Streams local state; changelog topics in Kafka are the source of truth | replicas ≤ partitions; `num.standby.replicas=1` for fast failover | ClusterIP (metrics only) | a lost PVC rebuilds from changelogs; static membership avoids rebalance storms |
| **Device Intelligence** | Deployment | none (Postgres / ClickHouse) | HPA on CPU / latency | ClusterIP; Device Data API exposed to NAP via internal ingress | stateless |
| **Campaign Engine** | Deployment | none in pods; schedules and delivery state in Postgres; send queue in Kafka | HPA on queue lag; leader election (K8s Lease) for the scheduler | ClusterIP; SMPP out to SMSC | send workers stateless; one active scheduler |
| **Control Center** | Deployment (API) + Deployment (static UI via nginx) | none (sessions as signed tokens) | HPA | Ingress (TLS) — the operator entry point | stateless |
| **Kafka** | StatefulSet via operator (Strimzi) or managed | yes | brokers | internal | lab: single Redpanda |
| **Postgres** | StatefulSet via operator (CloudNativePG) or managed | yes | primary + replicas | internal | |
| **ClickHouse** | StatefulSet via operator (Altinity) or managed | yes | shards × replicas | internal | ingests Kafka directly |

### 2.2 Communication between services

| From → To | How | Why |
|---|---|---|
| Collectors / EIR → Detection Engine | Kafka `dmc.obs.raw` (Protobuf) | decoupled, buffered, replayable, ordered per IMSI |
| Detection Engine → everyone | Kafka `dmc.events`, `dmc.changes`, `dmc.state`, `dmc.identity` | fan-out without coupling |
| Device Intelligence → EIR Gateway | Kafka compacted `dmc.eir.policy` | EIR never calls another service in the answer path |
| Collectors / EIR → Control Center | Kafka `dmc.collector.stats` | no push dependency on the UI side |
| Control Center → Device Intelligence, Campaign Engine | internal REST (JSON) with service tokens; Control Center is the only operator-facing API and proxies by path | one front door, independent back ends |
| NAP → Device Intelligence | internal REST (Device Data API) with its own credential | NAP owns partners, OAuth, billing |
| Campaign Engine → SMSC | SMPP | standard operator interface |

Rules: no service shares a database schema with another (each owns its tables; others read
through Kafka or an API); every call has a timeout and a circuit breaker; all config via env /
ConfigMap, secrets via Secret/Vault; every pod has liveness, readiness and startup probes and
graceful shutdown (drain links, commit offsets).

### 2.3 Clusters and sites

- **Single cluster, single site** for the first customers (MVNO edition).
- **Multi-site (MNO):** collectors and EIR Gateways run in each site next to the STP/DRA; Kafka
  per site with MirrorMaker 2 (or Redpanda remote replicas) into a central analytics cluster;
  Detection Engine runs centrally (one owner per IMSI partition); EIR policy topic replicated to
  every site.
- **Multi-tenant (aggregators serving several MVNOs):** tenant id on every observation and row,
  per-tenant topics optional, row-level security in Postgres, per-tenant ClickHouse row policies.
  Built in from v1; a single operator is one tenant.
- Delivery: Helm chart per service + an umbrella chart; images built by CI; GitOps (Argo CD /
  Flux) friendly; lab runs the same images with Docker Compose.

## 3. Phases and acceptance criteria

| Phase | Scope | Done when |
|---|---|---|
| **P0 Foundations** | Repo layout, parent build (Java 21 for our services; collector/EIR on the jSS7-compatible JDK), Protobuf model + topic contracts, shared libs (config, metrics, Kafka client, health), Helm skeleton, Compose lab infra (Redpanda, Postgres, ClickHouse) | `mvn verify` green; infra comes up under 2 GB; contracts reviewed |
| **P1 Simulators** | Build the jSS7 / jDiameter dependencies; add originating modes to the MAP traffic simulator (CheckIMEI, UL, UGL, ISD) and the Diameter traffic simulator (S6a ULR, S13 ECR, Gx/Gy CCR); virtual population with scripted behaviours; TPS control | both simulators drive a test peer at target TPS; scenarios reproducible |
| **P2 Signal Collector** | Adapter SDK; `map`, `diameter`, `ocs-feed`, `files`, `probe` adapters; edge de-dup; source attribution; stats topic | real MAP and Diameter from the simulators land on `dmc.obs.raw`; de-dup ratio measured |
| **P3 Detection Engine** | Normalizer, identity resolution, IMSI/IMEI/MSISDN topologies, rules engine (templates with every parameter configurable, scopes, exceptions, CEL custom rules, backtest, shadow, hot reload), state + changes + events, Postgres writer | rule tests (TopologyTestDriver) for every event incl. false-positive cases; replay of a scenario gives identical events |
| **P4 Storage + Device Intelligence** | ClickHouse schemas + Kafka engines; TAC catalog (Osmocom seed, GSMA importer); insights; fraud cases; blocklist + EIR policy; Device Data API | insights match a known synthetic population exactly |
| **P5 EIR Gateway** | Inline CheckIMEI + S13; policy cache; fail-open; monitor/grey/black; audit | chaos tests: kill policy source, slow Kafka, bad policy → always answers within budget, white on failure |
| **P6 Campaign Engine** | Segments, audience analysis, one-off + triggered, SMS / OTA settings / USSD / webhook, caps, opt-outs, approvals, delivery reports | triggered campaign on a simulated device change delivers through an SMPP sink end to end |
| **P7 Control Center** | Console (product grade: Operate / Insights / Engage / Configure / Help), settings registry with tabbed windows and wizards (CONFIGURATION.md), config-as-code, auth, roles, audit, collector registry, built-in guides | walkthrough of every operator job without the API |
| **P8 Connectors** | Device Data API; webhooks and exports; NAP / CAMARA connector (SIM Swap first) | an external system receives events and answers from DeviceLens |
| **P9 Scale & hardening** | Load tests per service, `PERFORMANCE.md`, Helm on a local cluster (kind/k3d), security review, docs | measured throughput/memory per service recorded; stack stopped after tests |

## 4. Risks

| Risk | Mitigation |
|---|---|
| Newer jSS7 / jDiameter builds do not build cleanly on the current JDK | P1 first; fall back to open-source jSS7 8.3 for the lab only if blocked |
| SCTP inside Kubernetes (CNI support, multi-homing) | hostNetwork / Multus for link pods; TCP transport in the lab |
| Passive decoding of real probe traffic differs from simulator traffic | probe adapter consumes decoded feeds (CNA) first; raw PCAP decoding later with real captures |
| OTA settings do not apply on many modern phones (iOS ignores OMA CP) | targeted by OS/brand in segments; measured by delivery and follow-up data usage |
| TAC data without capability/OS until GSMA licence | honest *unknown*; observed capability fills the gap |
| Host memory in the lab (16 GB Mac) | lean profiles, stop stacks after each test, load tests in short bursts |

## 5. Open items

None blocking. Connectors (including NAP) are optional (D7); everything else is a per-deployment capability (D13).

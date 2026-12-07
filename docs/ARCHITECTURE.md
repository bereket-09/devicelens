# DeviceLens DMC — Architecture

Status: **implemented** (v1.0, 2026-11-17; lab-verified, see PERFORMANCE.md). Agreed design (2026-11-16): both editions (MNO and MVNO/aggregator), every
RAT, passive tap as default, mirrored copies, inline EIR built carefully, one detection core fed by
many pluggable collectors, full build with no shortcuts, and **memory and CPU efficiency as a
first-class requirement** because signalling volume is high.

## 1. Principles

1. **One device-detection core, many collectors.** Every source becomes the same *triplet
   observation*. Adding a source = adding a collector adapter; nothing downstream changes.
2. **Every RAT.** MAP (2G/3G CS+PS), Diameter S6a/S13 (4G, incl. data-only LTE routers/MiFi),
   Gx/Gy (every data session), OCS feed, record files, probes; 5G SBI and IMS SIP next;
   SIM OTA later.
3. **Passive by default, inline only by choice.** Inline EIR is a separate, hardened deployment
   that fails open.
4. **Every observation knows where it came from.** Collector, site, adapter, mode, link, peer and
   network node travel with every observation and every event — for analytics (traffic per
   source/link/node/region, data quality) and for fraud (e.g. signalling from an unexpected peer).
5. **Reduce early, write changes, keep history.** Repeats are dropped at the edge; the core writes
   triplet changes and events; the full change and event history is kept for fraud analysis.
6. **Seven services with clear jobs, clean modules inside.** Separate processes only where scaling, failure
   isolation or placement differ. Everything else is a module inside a service.
7. **Standalone, with optional connectors.** DeviceLens works on its own; a network API platform (NAP), a network API gateway (NAG), CRM and
   BI are optional connectors. Where useful it reuses existing telecom stacks (jSS7, jDiameter, DRA/Signaling
   Gateway mirroring, the OCS feed, CNA ingestion, SMSC).
8. **AI later.** The detection history with source and context is the base for an AI layer after v1
   (fraud risk scoring, anomaly alerts, next best offer, upgrade/churn signals, plain-language questions).

## 2. Services (7 application services + 3 infrastructure)

Every service is its own image, named `devicelens-<name>`.

| # | Service | Image | What it does | Why it is separate | Runtime |
|---|---|---|---|---|---|
| 1 | **Signal Collector** | `devicelens-collector` | Taps and mirrored copies: adapters `map`, `diameter`, `ocs-feed`, `files`, `probe` (later `sbi`, `sip`, `ota`); edge de-dup; publishes observations | Sits at the network edge; scaled per link and feed | plain Java |
| 2 | **EIR Gateway** | `devicelens-eir` | Inline equipment checks: answers MAP CheckIMEI and S13 (later 5G-EIR) from a local blocklist, fails open, publishes the observation too | In the live call path: needs its own HA, release cycle and hardening | plain Java, same adapter code as the collector |
| 3 | **Detection Engine** | `devicelens-detector` | Normalizes (IMEI checks, TAC, IMSI↔MSISDN resolution), detects changes and fraud patterns per IMSI / IMEI / MSISDN, keeps current state | The high-volume path; scales with Kafka partitions | plain Java, Kafka Streams + RocksDB |
| 4 | **Identity Service** | `devicelens-identity` | IMSI ↔ MSISDN bindings with source, confidence and age (§2.2); pseudonymisation vault (identifiers become keyed tokens in analytics; reveal only by role, always audited); fast lookups for the Device Data API, campaigns and the console | Privacy boundary: the only service that holds clear identifiers next to their tokens; latency-sensitive lookups | plain Java or Spring Boot, Postgres-backed with an in-memory cache |
| 5 | **Device Intelligence** | `devicelens-intelligence` | Device catalog (TAC), market and network insights, fraud cases, blocklist and EIR policy, and the **Device Data API** that NAP calls (see §2.3) | Analytical reads over ClickHouse; no part of the hot path | Spring Boot |
| 6 | **Campaign Engine** | `devicelens-campaigns` | Audience analysis, segments, one-off and triggered campaigns, SMS / OTA settings / USSD push / webhook delivery, delivery reports; later device-specific bundles | Bursty sends with their own scheduling and scaling | Spring Boot |
| 7 | **Control Center** | `devicelens-control` | Operator console (web UI) and its admin API: sign-in, users and roles, audit, detection rules, collector registry, settings; the single entry point that routes to the other services | Operator-facing front door | Spring Boot + static UI behind nginx |

Infrastructure: **Kafka** (Redpanda in the lab), **Postgres** (hot state + config), **ClickHouse**
(history + analytics; reads Kafka topics directly, so no separate writer service).

### 2.1 Signal Collector and EIR Gateway

One shared adapter library; the Signal Collector and the EIR Gateway are two separate deployables built on it. Adapters are enabled by configuration. Each instance has an identity:
`collectorId`, `site`, `mode` (`PASSIVE` | `MIRROR` | `INLINE`), and per adapter its `links`
(SCTP association / Diameter peer / feed / folder). Every observation carries
`collectorId, site, adapter, mode, link, peer` (calling GT or Origin-Host/Realm) and `node`
(VLR/SGSN/MME/PGW identity).
Every observation also records its **completeness** (which of IMSI, IMEI, MSISDN it really carried),
measured per source and per link, because real networks omit optional fields (IMSI in CheckIMEI,
ADD-Info in UpdateLocation, User-Equipment-Info in Gy) and some operators disable CheckIMEI.

| Adapter | Interfaces | Modes | Release |
|---|---|---|---|
| `map` | CheckIMEI, UpdateLocation / UpdateGprsLocation (ADD-Info IMEISV), InsertSubscriberData (IMSI↔MSISDN), SRI-SM / SRI, MO/MT-FSM, CAP IDP, USSD | passive and mirror via a **decode-only path with its own TCAP dialog correlator**; inline via the EIR Gateway's jSS7 endpoint | v1 |
| `diameter` | S6a ULR/ULA (Terminal-Information, MSISDN), S13 ECR, Gx and Gy CCR (User-Equipment-Info, Subscription-Id, RAT-Type) | passive (probe/pcap feed; not possible on TLS links), mirror via a **copy hook in the DRA** (to build — DRAs do not mirror by default); inline S13 via the EIR Gateway | v1 |
| `ocs-feed` | OCS Gy context (MVNO edition's main source) | feed | v1 |
| `files` | MSC / SGW / PGW / SMF records, partner xDR (CSV first, ASN.1 later) | batch | v1 |
| `provisioning` | HLR/HSS, BSS/CRM and SIM-inventory change feeds (SIM replaced, number assigned/ported/recycled) — the **authoritative** source for SIM swap and recycling | feed / batch | v1 |
| `probe` | Decoded probe / CNA ingestion feeds | feed | v1 |
| `sbi`, `sip` | 5G N5g-eir / Nudm UECM / N40 (PEI); IMS REGISTER `urn:gsma:imei` | passive, mirror, inline 5G-EIR | v2 |
| `ota` | SIM applet reports | feed | later |

Editions = collector configurations: **MNO** (map + diameter + files, later sbi/sip) and
**MVNO/aggregator** (ocs-feed + diameter Gx/Gy + files + map via our MAP gateway where available).

**EIR Gateway safety.** Its own deployment, never mixed with passive collectors; active-active; answers from a local
blocklist pushed over a compacted Kafka topic (no remote call in the answer path); fail open on any
error or stale policy; monitor → grey → black per list; per-list kill switch; every non-white
answer audited.

### 2.2 Identity resolution (layers that carry no MSISDN)

Full design: **[IDENTITY.md](IDENTITY.md)** (time-bound identity graph, binding states, resolution
pipeline, minimum identity contract per deployment). Summary:

CheckIMEI, S13, UpdateLocation, S6a ULR and most 5G messages carry IMSI (+ IMEI) but **no MSISDN**.
The Detection Engine keeps a **binding table IMSI ↔ MSISDN** with, per binding, its source,
confidence, first seen and last confirmed. Bindings are learned in this order of preference:

| # | Source | How | Confidence | Volume |
|---|---|---|---|---|
| 1 | **Same dialog / transaction** | MAP InsertSubscriberData (HLR→VLR/SGSN, inside the UpdateLocation dialog); S6a ULA / IDR Subscription-Data (answer to the ULR); Gx/Gy CCR Subscription-Id (both E.164 and IMSI) | authoritative | every attach / location update / data session |
| 2 | **Other signalling seen by the taps** | MAP SRI-SM / SRI answers (HLR maps MSISDN→IMSI for every MT SMS and call); MO/MT-ForwardSM (sender MSISDN + IMSI); CAP InitialDP (IMSI + calling MSISDN on MO calls); USSD (MSISDN + IMSI); IMS registration (IMPU tel: URI + IMSI-based IMPI) | authoritative (network answers) | very high — MT SMS alone covers most active subscribers daily |
| 3 | **Provisioning** | HLR/HSS export, BSS/CRM dump, OCS subscriber table, MVNO SIM inventory (ICCID–IMSI–MSISDN) | authoritative but may be stale | batch |
| 4 | **On-demand lookup** | by IMSI, where the operator authorises it: Diameter **SLh** RIR/RIA and **Sh** UDR, MAP **SRI-for-LCS** (e.g. through a network API gateway); rate-limited, cached | authoritative | only for misses, capped per second |
| 5 | **Not yet known** | device detection still runs keyed by IMSI; events flagged `msisdnPending`; resolved later and back-filled | — | — |

Rules: a newer authoritative binding replaces an older one (and is itself a `MSISDN_CHANGE` /
`SIM_SWAP` / `NUMBER_RECYCLED` signal); conflicting sources raise a data-quality alert instead of
flapping; campaigns and Network APIs only use bindings confirmed within a configurable age.
In the MVNO edition, sources 1 (Gy/Gx) and 3 (OCS + SIM inventory) cover the whole base.

### 2.2.1 Everything else each layer tells us (context, not just the triplet)

Every observation carries the triplet **plus a typed context block** with whatever the layer
offers. Nothing useful is thrown away; each field is optional.

| Layer | Extra context captured |
|---|---|
| MAP mobility (UL, UGL, CheckIMEI, ISD, PurgeMS, CancelLocation) | serving VLR / MSC / SGSN number (→ region, home vs roaming PLMN), LMSI, ADD-Info IMEISV (software version), VLR/SGSN capability (supported CAMEL phases, LTE/EPS info in UGL, used RAT type), subscriber status, ODB/barring, purge (device off / detached) |
| MAP SMS / call / USSD (SRI-SM, MO/MT-FSM, SRI, CAP IDP, PSSR) | serving MSC, SMSC address, call/SMS activity timestamps (activity level), location number / cell (CAP IDP Location-Information: CGI/LAI, age of location), USSD codes dialled |
| Diameter S6a / S13 | Visited-PLMN-Id (roaming), MME/SGSN identity and realm, RAT-Type, UE-SRVCC-Capability, ULR-Flags (initial attach vs update), Terminal-Information (IMEI + Software-Version), subscribed APNs / AMBR (plan class), equipment status answered |
| Diameter Gx / Gy (and the OCS feed) | **UE IP address** (Framed-IP / PDP address), APN, **3GPP-User-Location-Info** (CGI / SAI / TAI / ECGI), SGSN/SGW/PGW addresses, 3GPP-SGSN-MCC-MNC (roaming), RAT-Type (2G/3G/LTE/NR via secondary RAT), MS-TimeZone, charging characteristics, QoS class, rating group (service used), used volume |
| 5G SBI (v2) | AMF / SMF identity, PEI, NCGI / TAI, DNN, S-NSSAI (slice), PDU session IP, access type (3GPP / non-3GPP / Wi-Fi) |
| IMS SIP (v2) | `+sip.instance` IMEI, User-Agent (device / firmware string), P-Access-Network-Info (cell / Wi-Fi), VoLTE / VoNR / VoWiFi in use |
| Records / probes | cell, duration, bytes, call/SMS counts, termination causes |

What this enables beyond device detection:
- **Location & mobility**: cell / tracking-area → site → region (with a cell-site table import);
  home vs roaming (inbound and outbound); device-swap or SIM-swap *at an unusual location* is a
  stronger fraud signal; regional device mix for campaigns.
- **Usage profile**: data-only (routers, IoT) vs voice users, activity level, APN used, rate groups.
- **IP address**: IP ↔ subscriber at a time, for NAP Number Verification support and fraud cases.
- **Network quality hints**: RAT actually used per area, 5G/LTE coverage gaps vs device capability.

**Privacy.** IMSI, IMEI, MSISDN, location and IP are personal data. Context is stored with the
same controls as the triplet: role-based access, audited lookups, pseudonymised identifiers in
analytics tables, location kept at cell/region granularity by default and retained for a
configurable period.

### 2.3 Connectors (optional outputs; a CAMARA network API platform is one of them)

DeviceLens is a **standalone platform**: it needs only copies of the operator's signalling and data
feeds. It does not depend on a network API platform, gateway or any other external system to detect, store,
enforce, analyse or run campaigns. **Connectors** share selected results with other systems when a
deployment wants that:

- **Device Data API** — authorised lookups by any system (SIM change, device change, recycling, device identifier).
- **Webhooks and exports** — events pushed to CRM, BI or SIEM tools; scheduled extracts.
- **NAP / CAMARA connector** — lets NAP offer DeviceLens results to banks and apps as CAMARA APIs:

| CAMARA API | NAP today | With the DeviceLens connector |
|---|---|---|
| **SIM Swap** | Answered from each operator's BSS through an *operator connector* (declarative HTTP definition in `http-interpreter`); needs the operator to expose a BSS API | DeviceLens exposes a BSS-shaped endpoint built from signalling. NAP registers it as one more operator connector — **no NAP code change**. Works for operators and MVNOs that have no usable BSS API, and reflects the SIM change the network actually saw |
| **Device Swap** | not offered | New NAP product; backend = DeviceLens (latest IMEI change per number) |
| **Number Recycling** | not offered | New NAP product; backend = DeviceLens (number moved to a new IMSI after a silent gap) |
| **Device Identifier** | not offered | New NAP product; backend = DeviceLens (TAC, brand, model, device type; full IMEI only where permitted) |
| KYC, Number Verification, Location | offered (BSS, TS.43 / NAG, GMLC) | unchanged |

**Device Data API** (inside Device Intelligence, internal network only, credential per NAP
gateway): `GET /device-data/v1/sim-change?msisdn=` → latest SIM change time; `.../device-change` →
latest device change time; `.../recycling?msisdn=&since=` → recycled yes/no; `.../device?msisdn=` →
device identifier fields. Response shapes are designed to fit NAP's operator-connector definition
format so SIM Swap plugs in through configuration; the three new products are added to NAP's
service-api-gw as products of their own.

## 3. Data flow (Kafka topics, Protobuf values)

```
Signal Collector ─┐
EIR Gateway ──────┴─► dmc.obs.raw ─► Detection Engine ─┬─► dmc.events  ─► ClickHouse, Device Intelligence (cases), Campaign Engine (triggers)
                                                        ├─► dmc.changes ─► ClickHouse (triplet change history)
                                                        ├─► dmc.state   ─► Postgres (hot state, compacted topic)
                                                        └─► dmc.identity  (IMSI↔MSISDN, compacted)
Signal Collector, EIR Gateway ─► dmc.collector.stats ─► ClickHouse, Control Center  (counters per collector/adapter/link/node, every 10 s)
Device Intelligence ─► dmc.eir.policy (compacted) ─► EIR Gateway
NAP ─► Device Data API (Device Intelligence); Campaign Engine, Device Intelligence ─► read Postgres (hot state) and ClickHouse (history)
```

## 4. Storage

| Tier | Holds | Technology |
|---|---|---|
| **Hot** | Current state per IMSI and per IMEI (for console lookups, CAMARA APIs, campaign targeting) | Postgres (batched upserts on change only). ScyllaDB at tens of millions of subscribers |
| **History & analytics** | Every triplet change, every event (with source attribution), collector stats, daily device snapshots | **ClickHouse** — append-only, columnar, ~10× compression, fast scans across millions of subscribers; feeds insights *and* fraud analysis |
| **Config** | Catalog, segments, campaigns, cases, users, API clients, rules, usage | Postgres |
| **Cold** (later) | Aged history | ClickHouse TTL → object storage (S3/MinIO) |

ClickHouse vs Postgres: Postgres is right for point lookups, transactions and config; ClickHouse
is right for "scan two million subscribers' history and group by brand/RAT/week" and for fraud
queries over months of events. Each does its own job; neither replaces the other.

## 5. Efficiency by design

- **Binary on the wire:** Protobuf on all topics (≈5× smaller than JSON), lz4 compression, producer
  batching.
- **Edge de-dup:** each collector drops observations identical to one it sent for the same IMSI in
  the last N minutes (bounded, allocation-light cache). Typical signalling repeats the same triplet,
  so most volume never leaves the collector.
- **Hot path without Spring:** collector and stream are plain Java with small heaps; Kafka Streams
  state in RocksDB with a bounded, shared block cache — millions of subscribers on disk, not heap.
- **Write on change:** Postgres sees state changes plus a coarse `lastSeen` heartbeat, not traffic.
- **ClickHouse ingests Kafka directly** (Kafka table engine + materialized views): no sink service.
- **Lean lab:** Redpanda 1 core/512 MB, ClickHouse capped with system logs off, small heaps;
  stacks are stopped after every test.
- **Measured, not assumed:** a load generator drives the pipeline; throughput and memory per service
  are recorded in `docs/PERFORMANCE.md`.

## 6. Device catalog and capability

GSMA-shaped TAC catalog (brand, model, OS, device type, 2G/3G/LTE/VoLTE/5G NSA/5G SA, year). Seed:
Osmocom TAC DB (CC-BY-SA, ~22.5k TACs, brand + model). Safe interim rules only (Apple → iOS; known
IoT-module/router vendors → device type); otherwise *unknown* until GSMA data. **Observed
capability** from where a device was seen (S6a → LTE, AMF → 5G SA, IMS → VoLTE, MAP-only → 2G/3G);
insights show *catalog says* vs *seen using*.

## 7. Campaign Engine

- **Audience analysis:** size and composition of any segment before sending (brand, OS, RAT,
  region, recent events), overlap between segments, expected reach after caps and opt-outs.
- **Segments** on device facts: OS ("Android only"), brand, model/TAC, device type, capability
  ("5G-capable"), observed RAT ("5G-capable, never on 5G"), events ("new device in last 7 days"),
  IoT vs handset, region (serving node), last seen.
- **Campaigns:** one-off and event-triggered; approval before send; throttle, quiet hours,
  frequency caps, opt-outs; A/B variants.
- **Channels:** SMS (SMPP → SMSC), OTA device settings (APN/MMS via WAP-push SMS), USSD push
  (our MAP gateway), webhook (CRM).
- **Later:** device-specific bundles provisioned in the OCS/charging system per segment.

## 8. Insights

Device-type and OS mix; brand/model share and trend (which brand to focus on); RAT readiness
(capable vs using LTE / VoLTE / 5G); 2G/3G-only base for sunset planning; upgrade/downgrade flows
between brands; IoT vs handset; traffic and data quality per collector/link/node; fraud trends.

## 9. Detection rules

As in [SPEC.md §4](SPEC.md); thresholds editable at runtime. Source attribution allows extra rules
later (e.g. CheckIMEI or ULR from a peer outside the expected list).

## 10. Deployment

**VM-first.** The SS7 edge (MAP collectors and EIR Gateways) always runs on VMs with kernel SCTP,
multi-homing, fixed IPs and point codes; Diameter edge, core and product services run on VMs by
default or on Kubernetes where the operator has it. Same images either way (Ansible + Podman/systemd,
or Helm). Design target: **30 M active subscribers per day**. Volumes, sizing and bottlenecks:
[SIZING.md](SIZING.md).

## 11. Lab simulators

The lab drives DeviceLens with MAP and Diameter traffic simulators that originate the messages it
listens for:

| Need | Simulator | Notes |
|---|---|---|
| MAP CheckIMEI towards our EIR / collector | jSS7-based MAP client | CheckIMEI request and response |
| MAP UpdateLocation / UGL with ADD-Info, ISD, SRI-SM traffic at TPS | MAP traffic simulator | originating mobility modes (D8) |
| Diameter S6a ULR, S13 ECR, Gx/Gy CCR | Diameter traffic simulator | MME/PGW originating modes (D8) |
| 5G triplet (SUPI, GPSI, PEI) | HTTP/2 SBA traffic simulator | reuse for the v2 SBI collector |

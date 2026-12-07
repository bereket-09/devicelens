# DeviceLens — Integration Guide

One section per connector: what DeviceLens needs from the operator, the exact protocol and data
contract, ports, security, sizing hints and the go-live check. Every connector is optional except the
**identity minimum** (§1.3): DeviceLens stands alone and each source only adds coverage.

| # | Connector | Direction | Protocol | Gives DeviceLens | Edition |
|---|---|---|---|---|---|
| 2.1 | STP mirror (MAP) | in | M3UA/SCTP (TCP in labs) | IMEI/IMEISV, IMSI↔MSISDN, location, 2G/3G | MNO |
| 2.2 | DRA copy hook (Diameter) | in | Diameter over SCTP/TCP | 4G/5G-NSA IMEISV, MSISDN, RAT, PLMN, APN, ULI | MNO |
| 2.3 | Passive probe / TAP | in | HTTP (raw Diameter, TCAP hex) | same as 2.1/2.2 without touching the core | MNO |
| 2.4 | OCS / charging feed | in | HTTP JSON | IMSI↔MSISDN↔IMEI per data session, RAT, ULI | MNO, MVNO |
| 2.5 | Provisioning sync | in | CSV drop folder or HTTP JSON | authoritative bindings, SIM swaps, number assignment | MNO, MVNO |
| 2.6 | Call/data records | in | CSV drop folder | daily full triplets (back-fill, audit) | MNO |
| 2.7 | On-demand HLR/HSS lookup | out→in | HTTP bridge to SLh / Sh / SRI-for-LCS | MSISDN for pending IMSIs | MNO |
| 3.1 | EIR Gateway (S13) | inline | Diameter S13 | equipment checks answered, observations | MNO |
| 3.2 | EIR Gateway (MAP) | inline | MAP CheckIMEI over M3UA | same for 2G/3G | MNO |
| 4.1 | Device Data API (CAMARA-style; NAP) | out | HTTPS JSON, API key | SIM swap / device swap / recycling / device facts | all |
| 4.2 | SMSC | out | SMPP 3.4 transceiver | campaign SMS + delivery receipts + STOP replies | all |
| 4.3 | OTA device settings | out | SMPP binary SMS (OMA CP WAP push) | APN/MMS settings to handsets | all |
| 4.4 | Webhooks (campaigns, reports) | out | HTTPS POST, HMAC-SHA256 signed | recipients / report CSV to any system | all |
| 4.5 | Kafka topics (data lake, BI, SIEM) | out | Kafka (Protobuf) | every event, state change, binding | all |
| 4.8 | Event webhooks (real-time push) | out | HTTPS POST, signed, retried | SIM swaps, fraud events, device changes as they happen | all |
| 4.9 | Alert notifications | out | HTTPS POST, signed | NOC / fraud desk incidents (open, resolve) | all |
| 4.6 | GSMA TAC database, CEIR lists | in | file import | authoritative device catalog, national blocklists | all |
| 4.7 | Monitoring | out | Prometheus, logs, audit API | health, rates, latency, audit trail | all |

![Where DeviceLens sits: copies from the operator network reach the Signal Collector, equipment checks reach the EIR Gateway, both publish to Kafka inside the platform](diagrams/integration-placement.svg)

Copies flow one way into the collector; only the EIR answers the network, and it answers from a local
copy of the lists without calling any other DeviceLens service.

## 1. Before any connector

### 1.1 Deployment facts the operator provides
- Home PLMN(s) (MCC-MNC) and IMSI ranges per tenant (MVNO: its own ranges inside the host's).
- IoT/M2M IMSI ranges (feeds the IoT-SIM-in-handset rule and IoT analytics).
- The operator's 5G NR bands (e.g. n78, n41, n28): devices supporting them are "5G-ready for us".
- Time zone, quiet hours for campaigns, sender IDs.

### 1.2 Network placement
SS7/SCTP-facing parts (Signal Collector mirror listeners, EIR Gateway) run on VMs with kernel SCTP in
the signalling DMZ. Everything else runs anywhere that reaches Kafka, Postgres and ClickHouse.

| Port | Service | Who connects |
|---|---|---|
| 2905/sctp | Collector M3UA mirror | STP copy port |
| 3868/sctp,tcp | Collector Diameter mirror | DRA copy hook |
| 8420/tcp | Collector HTTP feeds | probes, OCS, provisioning systems |
| 3869/sctp,tcp | EIR S13 | MMEs (via DRA) |
| 2906/sctp | EIR MAP | STP (EIR GT routes) |
| 8470/tcp (HTTPS behind a proxy) | Console + API gateway | operators' browsers, Device Data API clients |
| 2775/tcp | (outbound) SMSC | Campaign Engine → SMSC |

### 1.3 Identity minimum (decision ID1)
Numbers attach to SIMs only from authoritative sources. Go-live needs **one of**:
(a) provisioning sync (§2.5), or (b) both directions of UL/ISD and ULR/ULA mirrored (§2.1 + §2.2).
MVNO: SIM inventory (§2.5) + OCS feed (§2.4). Readiness is visible in Configure → Identity → Readiness
(`GET /api/v1/identity/readiness`).

## 2. Inbound sources

### 2.1 STP mirror (MAP over M3UA)
**Operator configures** a copy (mirror/monitoring) port on the STP that forwards MAP traffic for these
operations to DeviceLens as an M3UA ASP: UpdateLocation (2), UpdateGprsLocation (23),
InsertSubscriberData (7) **both directions of the dialog**, CheckIMEI (43), SRI-for-SM (45) and its result,
MO/MT-ForwardSM (46/44), ProcessUSSD (59), PurgeMS (67).

| Item | Value |
|---|---|
| Association | SCTP to collector:2905 (`COLLECTOR_M3UA_TRANSPORT=sctp`, PPID 3; TCP framing in labs); DeviceLens acks ASPUP/ASPAC/BEAT; it never sends traffic back |
| Segmented messages | XUDT/LUDT segments (long ISD, SRI with CAMEL data) are reassembled per OPC + calling address + local reference, in any arrival order, within 20 s; `devicelens_collector_sccp_reassembly_pending` / `_dropped` |
| Link affinity | both directions of a dialog (TC-BEGIN and its CONTINUE/END) must be mirrored to the **same** collector: the dialog join is in that collector's memory |
| Routing context / NA | any; ignored (copies only) |
| Point codes / GT | DeviceLens needs none of its own on a pure copy port |
| What is decoded | TCAP dialogs joined by otid/dtid: UL/UGL (IMSI, IMEISV in ADD-Info, VLR/SGSN, usedRAT) ↔ ISD (MSISDN); SRI-SM (MSISDN) ↔ result (IMSI) |
| Volume (30M subs) | ~3–8K MAP messages/s busy hour; the collector de-duplicates at the edge (typically 60–90% dropped as repeats) |
| Security | copy-only port in the signalling DMZ; no SCCP responses are ever sent |

**Go-live check:** Configure → Data sources shows the link with `with IMEI` > 80% and `with number`
growing as ISD copies arrive; `m3ua:<peer>` appears in Data quality.

### 2.2 DRA copy hook (Diameter)
**Operator configures** the DRA to copy S6a ULR/ULA, S13 ECR, Gx CCR and Gy CCR to a
DeviceLens peer. DRAs do not mirror by default: the copy hook (a DRA extension) sends each message
once to the collector without waiting for an answer.

| Item | Value |
|---|---|
| Peer | collector:3868, Origin-Host `dmc.<realm>`; CER advertises S6a (16777251), S13 (16777252), Gx (16777238), Gy (4) |
| Answers | only CEA, DWA, DPA; copied requests/answers are never answered |
| Decoded | ULR: User-Name (IMSI), Terminal-Information (IMEI, Software-Version), RAT-Type, Visited-PLMN-Id; ULA: Subscription-Data/MSISDN (joined to the ULR by Session-Id); ECR: IMEI; Gx/Gy: Subscription-Id (IMSI, MSISDN), User-Equipment-Info, 3GPP-RAT-Type, 3GPP-User-Location-Info, APN |
| TLS | if the DRA link is TLS, terminate on the DRA side; the copy hook sends clear text inside the DMZ |
| Volume | ~1–3 ULR/s per 10K subscribers busy hour; Gy CCR-U adds ~1 per data session per quota period |
| Transport | `COLLECTOR_DIAMETER_TRANSPORT=sctp` (kernel SCTP, PPID 46) or `tcp` |
| Link affinity | a ULR and its ULA must reach the **same** collector (the Session-Id join is in its memory, 60 s). With several collectors, have the DRA hash copies on Session-Id or send both directions of a peer to one collector. Answers that miss their request are counted in `devicelens_collector_diameter_unjoined_answers` (should stay near 0) |

**Go-live check:** `diameter:<peer>` in Data quality, `with IMEI` > 95% for S6a; unjoined answers flat.

### 2.3 Passive probe / TAP
For operators with a probe system (or a TAP) instead of mirror ports. The probe exports what it decodes:

```http
POST /ingest/diameter?link=probe-site-a      Content-Type: application/octet-stream   (back-to-back Diameter frames)
POST /ingest/tcap?link=probe-site-a          Content-Type: text/plain                 (one TCAP message as hex per line)
POST /ingest/observations?feed=probe         Content-Type: application/json           (already-decoded records, §2.4 format)
X-Ingest-Key: <deployment ingest key>
```
Batches of 500–5,000 records per request; HTTP keep-alive. TLS links cannot be decoded by a probe.

### 2.4 OCS / charging feed (MVNO edition)
The OCS posts the context it already extracts from each Gy CCR (CcrContextExtractor):

```json
POST /ingest/ocs?link=ocs-1
[{"sessionId":"pgw1;123;456","msisdn":"999911000001","imsi":"001010000000001","imei":"3512345678901201",
  "ratType":"6 LTE-4G","apn":"internet","userLocationInfo":"8200f1100001...","sgsnAddress":"10.0.0.1",
  "sgsnMccMnc":"00101","requestType":"INITIAL","at":"2026-11-17T01:00:00Z"}]
```
Send on CCR-I and on CCR-U when RAT or ULI changes; CCR-T is not needed.

### 2.5 Provisioning sync (authoritative identity)
Initial full export, then a change feed (preferred) or a daily delta. CSV into the collector's
provisioning folder (`/data/provisioning`, processed files move to `done/`) or the HTTP feed:

```csv
ts,change,imsi,msisdn,iccid
2026-11-17T01:00:00Z,,001010000000001,999911000001,8999901000000000001        # full export row
2026-11-17T09:12:00Z,SIM_REPLACED,001010000000777,999911000001,8999901000000000777
```
`change`: SIM_REPLACED, NUMBER_ASSIGNED, NUMBER_RELEASED, PORTED_IN, PORTED_OUT, SUBSCRIPTION_CREATED,
SUBSCRIPTION_TERMINATED, or empty. Columns are matched by header name; extra columns are ignored.
SIM_REPLACED gives SIM swaps confidence 1.0 (signalling-derived swaps carry lower confidence and a time window).

### 2.6 Call / data records
CSV into `/data/records`: `ts,imsi,msisdn,imei,rat,node,area,cell`. Used for back-fill and audit;
daily batches are fine.

### 2.7 On-demand HLR/HSS lookups (decision ID2: off by default)
Only where the operator authorises DeviceLens as a GMLC/AS. The Identity Service queues PENDING home
IMSIs and calls a lookup bridge (a network API gateway can expose SLh / Sh / SRI-for-LCS over REST):

```http
POST <DEVICELENS_LOOKUP_URL>   {"imsi":"001010000000001","method":"SLH"}
200 {"msisdn":"999911000001"}    404 = no number (data-only SIM)    other = retry later
```
Rate cap (default 20/s), quiet hours (default 00–06), give-up after 7 days. Every lookup is audited.

## 3. Inline: EIR Gateway

The EIR Gateway answers equipment checks from a local copy of the lists (compacted Kafka topic
`dmc.eir.policy`); no remote call is in the answer path. It fails open (answers white) on stale policy,
errors, a slow decision (>2 ms budget) or the kill switch.

| Role | Black-listed device gets | Use |
|---|---|---|
| OBSERVER | white (decision only counted and audited) | shadow period, compare with the current EIR |
| PRE_FILTER | grey | network may restrict, never block |
| FULL | black / grey as listed | production enforcement |

### 3.1 S13 (4G)
MMEs reach the EIR through the DRA: route S13 (application 16777252) realm `eir.<realm>` to the
gateways (active-active, two per site). ECA carries Equipment-Status 0 white, 1 black, 2 grey.

### 3.2 MAP CheckIMEI (2G/3G)
STP routes the EIR GT/SSN 9 to the gateways' M3UA ASPs. The lab answerer covers CheckIMEI without a
TCAP dialogue portion; production MAP inline runs on a full jSS7 stack (BACKLOG E6-4, B7).

**Lists:** own lists in Fraud & EIR (IMEI, TAC, IMEI range; expiry), CEIR and GSMA imports with their
origin kept. Every change is audited and published within a second.

## 4. Outbound

### 4.1 Device Data API (CAMARA-style; NAP / CAMARA connector)
For banks, NAP (CAMARA SIM Swap / Device Swap), fraud platforms.

```http
GET /device-data/v1/sim-change?msisdn=999911000001      X-Api-Key: dl_…
200 {"msisdn":"999911000001","known":true,"latestSimChange":"2026-11-10T09:12:00Z","source":"provisioning","confidence":1.0}

GET /device-data/v1/device-change?msisdn=…   → {"latestDeviceChange": "...", "confidence": 0.9}
GET /device-data/v1/recycling?msisdn=…&since=2026-01-01T00:00:00Z → {"recycled": false}
GET /device-data/v1/device?msisdn=…          → {"tac","brand","model","deviceType","capabilities"[, "imei" with scope device:imei]}
```
- Clients are created in Configure → Connectors (key shown once, stored hashed), scopes per client
  (`sim-change`, `device-change`, `recycling`, `device`, `device:imei`), rate cap per client.
- Unknown numbers return `known:false` with nulls: never a false "no change".
- CAMARA mapping (NAP): `check` (SIM Swap, maxAge) = `latestSimChange` within maxAge; `retrieve-date` = `latestSimChange`;
  Device Swap likewise with `latestDeviceChange`.

### 4.2 SMSC (SMPP 3.4)
| Item | Value |
|---|---|
| Bind | transceiver, system_id/password from the SMSC team, one bind per Campaign Engine instance |
| Window | 64 in-flight submits (configurable); the engine slows down when the SMSC does |
| Throughput | per campaign throttle (default 50/s), quiet hours, frequency cap |
| Receipts | registered_delivery on the last part; DELIVRD/UNDELIV/EXPIRED update deliveries |
| MO | "STOP" (and Amharic ቁም) replies to the sender ID add an opt-out |
| Encoding | GSM 7-bit when possible, UCS-2 otherwise; concatenation UDH for long texts |

### 4.3 OTA device settings (OMA CP)
Binary SMS through the same SMPP bind: WAP push to port 2948, WBXML provisioning document (NAPDEF,
proxy, MMS application), NETWPIN (IMSI-keyed HMAC) or USERPIN authentication. iOS ignores OMA CP and
many Android builds need NETWPIN; OTA reach is shown separately in segment previews.

### 4.4 Webhooks
Campaign webhook channel (recipients by IMSI/MSISDN/device, includes number-less IoT SIMs) and report
schedules (CSV). Both are signed:

```
X-DeviceLens-Signature: sha256=<hex HMAC-SHA256 of the raw body with the shared secret>
```
Verify before trusting the body; reject if the signature does not match.

Campaign recipients carry a `deliveryId` (`<campaign>:<imsi>`). A non-2xx answer or a timeout puts the
recipients back in the queue with backoff (30 s, 60 s, …) for up to five attempts, so the receiver must
treat a repeated `deliveryId` as the same recipient. Scheduled report deliveries retry three times
(5, 10, 20 minutes) before the period is skipped; the schedule shows `lastError`.

### 4.5 Kafka topics (data lake, BI, SIEM)
Consumers read with their own group; values are Protobuf (`platform/devicelens-proto`), keys `tenant|subject`.

| Topic | Content | Retention |
|---|---|---|
| `dmc.events` | DeviceEvent (14 types + custom rules) | 7 days |
| `dmc.changes` | TripletChange (IMEI, MSISDN, IMSI, IMEISV, RAT, location, roaming) | 7 days |
| `dmc.state` | SubscriberState (compacted: latest per IMSI) | compacted |
| `dmc.identity` | Binding (compacted) | compacted |
| `dmc.collector.stats` | per-link counters every 10 s | 3 days |

### 4.6 GSMA TAC database and CEIR
- GSMA Device Database export (CSV, pipe or tab; any column naming): Configure → Device catalog → Import,
  or `POST /api/v1/catalog/import?format=gsma` (multipart). GSMA rows are authoritative and never
  overwritten by open data; manual overrides survive re-imports.
- CEIR / national blocklists: Fraud & EIR → import, kept with origin `CEIR`.

### 4.7 Monitoring and audit
Every service exposes `/actuator/health` (liveness/readiness) and `/actuator/prometheus`. Grafana
dashboards: DeviceLens — Platform, DeviceLens — Lab load. The audit trail (sign-ins, settings, rules,
lists, reveals, lookups, all API writes) is append-only: `GET /api/v1/audit`.

### 4.8 Event webhooks (real-time push)
For partners that must react within seconds (a bank holding a transfer after a SIM swap, a fraud
platform blocking a SIM box). Configure → Connectors → Event webhooks, or:

```http
POST /api/v1/connectors/event-webhooks
{"name":"Bank X SIM swap","url":"https://bank.example/hooks/simswap","eventTypes":["SIM_SWAP","NUMBER_RECYCLED"],"minSeverity":"INFO","includeImei":false}
→ {"id":"whk_…","secret":"…"}   (secret shown once)
```
Delivery: `POST url` with `{"events":[DeviceEvent…]}` (up to 100 per call, shape as in CONTRACTS.md),
headers `X-DeviceLens-Signature: sha256=<HMAC of body with the secret>` and `X-DeviceLens-Delivery`
(unique per call). Answer 2xx to acknowledge. Failures are retried with exponential backoff (5 s
doubling to 1 h, 12 attempts, about 6 hours) from a durable outbox, then dropped and counted. IMEIs
are removed unless the subscription is allowed to receive them. Typical latency from signalling to
delivery: 1–3 s.

### 4.9 Alert notifications
Operate → Alerts: rules on fraud volumes (per event type), SIM-swap surges, ingest rate, number and
IMEI completeness, EIR fail-open share, decode errors, fraud case backlog and catalog coverage.
Incidents open when a rule breaches and resolve when it recovers; each rule may notify a webhook
(`{"event":"OPENED|RESOLVED","incident","rule","severity","metric","value","threshold"}`, same
signature header) with a cooldown. Evaluated every minute.

## 5. Go-live checklist

| Step | MNO | MVNO |
|---|---|---|
| Identity minimum active, readiness > 99% of home subscribers | provisioning sync or two-way mirror | SIM inventory + OCS feed |
| At least one device source (IMEI) | STP mirror and/or DRA copy | OCS feed (User-Equipment-Info) |
| Catalog | GSMA import | GSMA import |
| Rules reviewed, IoT ranges and 5G bands set | ✓ | ✓ |
| Fraud cases routed (roles, assignees) | ✓ | ✓ |
| EIR: observer for 2 weeks, shadow report reviewed, then pre-filter/full | optional | n/a |
| SMSC bind tested with a 10-number campaign, receipts flowing | ✓ | ✓ |
| Device Data API clients created, scopes reviewed | ✓ | ✓ |
| Dashboards and alerts wired to NOC | ✓ | ✓ |

## 6. Failure behaviour per connector

| Connector | If the source or link fails | What DeviceLens does | What you see |
|---|---|---|---|
| STP mirror / DRA copy | association drops | the peer reconnects; nothing is answered on a copy port, so the network is unaffected | `Data quality`: link silent; *Ingest stopped* alert |
| Probe / OCS / provisioning HTTP | 5xx or timeout from the collector | the sender retries the batch; a whole batch is rejected on the first invalid record (400 names it) | collector `errors` per link |
| Provisioning files | partial file still being written | only files unchanged for 10 s are read (upload as `.tmp` and rename); unreadable files move to `failed/` | collector log, files in `failed/` |
| Kafka unavailable | brokers down | the producer buffers and retries, then failed sends count as link errors; EIR answers from its local lists and fails open after `max-policy-age-seconds` | `errors` per link in Data quality, EIR `fail_open` |
| EIR Gateway | instance lost or slow | the DRA/STP routes to the other instance; over-budget decisions answer white | `devicelens_eir_answers_total{fail_open="true"}` |
| HLR/HSS lookup bridge | non-2xx | the IMSI stays PENDING and is retried later; gives up after 7 days | Identity → Readiness pending count |
| SMSC | bind lost or submits unanswered | campaign rows stay queued; an unanswered submit is marked failed and **never resent** | `devicelens_smpp_bound`, campaign `failed` counts |
| Webhook / event webhook / alert receivers | non-2xx or timeout | per-row retries with backoff; other subscriptions keep flowing | Connectors → `lastError`, `devicelens_event_webhook_dropped_total` |
| Device Data API clients | DeviceLens analytics store down | 503 with a retry hint, never a false "no change" | `device_data_api_unavailable_total` |

## 7. Operator intake questionnaire

Send this before the integration workshop; every answer maps to a setting or a connector above.

| # | Question | Used for |
|---|---|---|
| 1 | Home PLMN(s), IMSI ranges per brand/tenant, IoT/M2M IMSI ranges | tenant setup, IoT rules (§1.1) |
| 2 | Which identity source exists: provisioning change feed, full export only, or neither | identity minimum (§1.3, §2.5) |
| 3 | STP vendor, can it copy MAP to an M3UA ASP; which operations; both dialog directions | §2.1 |
| 4 | DRA vendor, copy/mirror capability (or a probe); which applications | §2.2, §2.3 |
| 5 | Is an EIR in service today; vendor; do we replace it, sit beside it (observer), or not at all | §3, EIR role |
| 6 | National CEIR or GSMA device registry obligations; list exchange format and frequency | §4.6 |
| 7 | 5G bands in service and planned; 2G/3G sunset dates per area | readiness and sunset reports |
| 8 | SMSC vendor, SMPP account (system id, TON/NPI, throughput), sender IDs, quiet hours | §4.2, campaigns |
| 9 | Consent model for marketing SMS (opt-in source, STOP keyword) | campaigns |
| 10 | Partners for SIM-swap / device-swap checks (banks, wallets) and expected request volume | §4.1 |
| 11 | NOC and fraud-desk endpoints for alerts and events; SIEM or data-lake topics wanted | §4.5, §4.8, §4.9 |
| 12 | Data protection rules: who may see full IMEIs/numbers, retention period, data residency | roles, retention (ADMIN.md) |
| 13 | Busy-hour subscriber count and attach/data-session rates | sizing (SIZING.md) |
| 14 | Deployment target: Kubernetes, VMs, or both; HA sites; backup policy | ADMIN.md §1, §7 |


# DeviceLens DMC — Product Specification

> **DeviceLens** is a Device Management Center (DMC) for mobile operators, MVNOs and SMS/API
> aggregators. A Roha Labs product.

## 1. What it does

DeviceLens watches the signalling an operator's network already produces (SS7 MAP, and later
Diameter) and keeps, for every subscriber, the **triplet** of identities over time:

| Identity | What it identifies | Where we see it |
|---|---|---|
| **IMSI** | the SIM card | every mobility message |
| **MSISDN** | the phone number | InsertSubscriberData, OCS/Gy, CDRs, provisioning feed |
| **IMEI / IMEISV** | the handset (TAC = first 8 digits = model) | CheckIMEI, UpdateLocation ADD-Info (IMEISV), S6a/S13, Gy |

Every change in the triplet is an **event**. Events drive four product areas:

1. **Device intelligence** — what devices the network serves: brands, models, device types,
   2G/3G/LTE/VoLTE/5G capability (catalog) versus what we actually see them use (observed RAT).
2. **Fraud & security** — SIM swap, number recycling, cloned/shared IMEIs, SIM boxes, IoT SIMs
   stolen into handsets, invalid/counterfeit IMEIs; EIR-style blocking through CheckIMEI answers.
3. **Engagement** — segments and campaigns driven by device facts and events (new 5G phone →
   5G bundle offer; LTE phone on 3G-only usage → upgrade nudge), SMS and **OTA device settings**
   (OMA Client Provisioning: APN / MMS settings pushed as WAP-push SMS).
4. **Connectors** — optional sharing of results with other systems (Device Data API, webhooks,
   exports, and a NAP / CAMARA connector for CAMARA APIs).

## 2. Architecture

See [ARCHITECTURE.md](ARCHITECTURE.md): modular services, one detection core fed by pluggable
collectors for every RAT (MAP, Diameter S6a/S13/Gx/Gy, OCS feed, files, probes; 5G SBI and IMS SIP
next), passive by default, mirrored copies, and an optional inline EIR.

## 3. Device catalog (TAC)

See **[CATALOG.md](CATALOG.md)**. Seed: MoazEb TAC file (275,864 TACs; lab/dev until provenance is
confirmed) + Osmocom TAC DB (CC-BY-SA); photos and OS from Wikidata/Commons (free licences); the
operator's own GSMA file as the authoritative source in production. Every capability carries an
evidence level: Confirmed, Observed, Inferred or Unknown.

## 4. Detection rules (defaults; every parameter, scope, exception and action is configurable — see [RULES.md](RULES.md))

**Identity rules first.** The device key is the **14-digit IMEI body** (TAC + serial). The check
digit and software version (IMEISV) are attributes. Luhn is checked only on sources that guarantee
a check digit (S6a Terminal-Information, Gy, files) — never on MAP, which sends a spare digit.
Each IMSI has a **learned device baseline** (the IMEIs it normally uses, including dual-SIM
co-active pairs), and rules compare against that baseline, not against "the last IMEI".
Roamers are tagged (foreign VLR/MME, Visited-PLMN-Id) and excluded from swap rules unless home-side
evidence exists. All rules run on event time with an allowed lateness window, and event ids are
deterministic so replays never duplicate events or cases.

| Event | Trigger | Severity |
|---|---|---|
| `NEW_SUBSCRIBER` | IMSI never seen before | INFO |
| `DEVICE_CHANGE` | IMSI seen on an IMEI outside its baseline. Sub-kind from TAC: `SAME_MODEL`, `UPGRADE`, `DOWNGRADE`, `TYPE_CHANGE`, `UNKNOWN` | INFO |
| `SOFTWARE_UPDATE` | same IMEI, different software version | INFO |
| `NEW_SIM_IN_DEVICE` | IMEI seen with an IMSI outside its baseline | INFO |
| `MSISDN_CHANGE` | IMSI bound to a different MSISDN (from an authoritative binding) | LOW |
| `SIM_SWAP` | **Provisioning mode:** the provisioning/BSS feed reports a SIM replacement for the MSISDN. **Signalling mode:** the MSISDN is bound to a new IMSI and the old IMSI goes silent within `swapSilenceHours`, with a confidence level and a detection-time window | HIGH |
| `NUMBER_RECYCLED` | Provisioning feed reports reassignment, or (signalling mode) the MSISDN appears on a new IMSI after the old IMSI was silent for ≥ `recycleGapDays` (90) | MEDIUM |
| `SIM_HOPPING` | one IMSI on ≥ `simHoppingImeis` (3) IMEIs outside its baseline within `windowHours` (24) | HIGH |
| `IMEI_SHARED` | one IMEI with ≥ 2 IMSIs outside the dual-SIM baseline within `windowHours`; TAC/known-clone priors applied; **no fraud case by default** | MEDIUM |
| `SIM_BOX_SUSPECT` | one IMEI with ≥ `simBoxImsis` (5) distinct IMSIs within `windowHours` | CRITICAL |
| `IOT_SIM_IN_HANDSET` | IMSI in an IoT range used in a TAC whose type is a phone/tablet | CRITICAL |
| `INVALID_IMEI` | malformed, test/zero patterns, or Luhn failure on a source that carries a check digit | HIGH |
| `UNKNOWN_TAC` | TAC not in catalog | LOW |
| `BLOCKED_DEVICE` | TAC or IMEI on the blocklist (own, CEIR or GSMA lists) seen on the network | HIGH |

Events at or above the configured case severity (default HIGH) open a **fraud case** (one open case
per subject per type; later events attach). New rules can run in **shadow** (replayed over recent
raw observations into a shadow output) before they go live.

## 5. Enforcement (EIR Gateway)

The EIR Gateway answers MAP CheckIMEI and S13 (5G-EIR later). Role per site: **observer** (never
answers; analysis only), **pre-filter** (answers for listed devices, forwards the rest to the
incumbent EIR) or **full EIR**. It answers from a local blocklist kept current from a compacted
Kafka policy topic — no remote call in the answer path — and **always answers** (white on any
internal error or stale policy). Every role starts in **shadow mode** compared with the incumbent
EIR. Lists: own black/grey lists, national CEIR and GSMA blacklist imports. p99 latency target with
automatic bypass. Blocking is a separately licensed feature.

## 6. Engagement

- **Segments**: saved filters over the current device base (OS, brand, model/TAC, device type,
  capability, observed RAT, region, events within N days, IoT flag, last seen). Live count preview.
- **Audience analysis**: size and composition before sending, overlap between segments, reach
  after consent, opt-outs, DND and frequency caps, and **OTA-capable reach** (iOS ignores OMA CP and
  many Android phones need PIN-authenticated pushes, so OTA reach is shown separately).
- **Campaigns**: one-off or **triggered** (on an event, optionally filtered — e.g. `DEVICE_CHANGE`
  to a 5G-capable model). Channels: SMS, OTA settings (OMA CP WAP push), USSD push (needs
  network-initiated USSD in our MAP gateway), webhook. Approval before send, throttle per tenant
  with SMSC backpressure, quiet hours, frequency caps; **consent / opt-out / DND is a hard gate**.
- **Device settings profiles**: APN, auth, proxy, MMSC — rendered to OMA CP (WBXML) and sent as
  binary SMS via SMPP (UDH port 2948, WSP push), with network-PIN authentication.

## 7. Connectors (optional)

DeviceLens works on its own. Connectors share selected results with other systems: the Device Data
API for authorised lookups, webhooks and exports for CRM/BI/SIEM, and a NAP / CAMARA connector so NAP
can offer SIM Swap, Device Swap, Number Recycling and Device Identifier as CAMARA APIs. See
[ARCHITECTURE.md §2.3](ARCHITECTURE.md).

## 7.1 AI layer (after v1)

Fraud risk score per SIM and device, anomaly alerts, next best offer per device, upgrade and churn
signals, plain-language questions over insights, campaign tuning — built on the detection history.

## 8. Console (product-grade)

Sidebar grouped by operator job:
- **Operate**: Overview, Live activity, Subscriber view (search by MSISDN / IMSI / IMEI / ICCID), Device view (IMEI / TAC with photo), Fraud & security
- **Insights**: Device landscape, Network readiness, Trends
- **Engage**: Segments, Campaigns, Device settings
- **Configure**: Data sources, Detection rules, Device catalog, EIR policy, Tenants, Privacy & retention, Users & access
- **Help**: Product brief, Installation guide, Admin guide, API reference, Release notes

## 9. Lab

MAP and Diameter traffic simulators are extended to **originate** traffic
(MSC/VLR/SGSN: CheckIMEI, UpdateLocation, UpdateGprsLocation, InsertSubscriberData, SRI-SM; MME/PGW:
S6a ULR, S13 ECR, Gx/Gy CCR) with a virtual population and scripted behaviours (upgrades, dual-SIM,
SIM swaps, recycled numbers, SIM boxes, stolen IoT SIMs, counterfeit IMEIs, roamers). An SMPP sink
records campaign SMS; a high-volume feed mode writes observations straight to Kafka for load tests.
Before detection rules are frozen they are also run against anonymised real captures and chaos
inputs (out-of-order, duplicated, truncated, multi-homed).

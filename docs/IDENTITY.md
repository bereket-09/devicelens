# DeviceLens — Identity Resolution Design

Status: **implemented** (v1.0, 2026-11-17). Owner service: Identity Service
(`devicelens-identity`). Related: [ARCHITECTURE.md §2.2](ARCHITECTURE.md), [SPEC.md](SPEC.md).

## 1. The problem, stated precisely

Many of the messages that reveal the device carry the SIM but not the number:

| Message | IMSI | IMEI | MSISDN |
|---|---|---|---|
| MAP CheckIMEI (MSC/SGSN → EIR) | sometimes (MAP v3, optional) | yes | **no** |
| MAP UpdateLocation / UpdateGprsLocation | yes | IMEISV if ADD-Info sent | **no** |
| Diameter S13 ME-Identity-Check | yes (User-Name) | yes | **no** |
| Diameter S6a ULR | yes | yes (Terminal-Information) | **no** (it is in the *answer*, ULA) |
| 5G N5g-eir Equipment Identity Check | SUPI optional | PEI | GPSI optional |

No 3GPP procedure adds the MSISDN to these messages, and we cannot ask operators to change their
MSCs, MMEs or EIR interfaces. So the MSISDN must come from **somewhere else**. The standards provide
several places; the job of the Identity Service is to use every one available, know how reliable
each is, and say honestly when a number is not known.

## 2. Industry facts we build on

The number is always known to the **HLR / HSS / UDM** (the subscriber database). Every place it leaks
into signalling or records is a binding source:

| # | Source | Standard | Carries | Notes |
|---|---|---|---|---|
| A | **InsertSubscriberData** (HLR → VLR/SGSN), sent inside the UpdateLocation dialog | MAP, TS 29.002 | IMSI (dialog) + **MSISDN** | Seen only if both directions of the UL dialog are mirrored; our TCAP correlator joins them |
| B | **S6a ULA / IDR** Subscription-Data (HSS → MME) | Diameter, TS 29.272 | User-Name (IMSI) + **MSISDN** AVP | The answer to the very ULR that carried the IMEI; mirror both directions |
| C | **Gx / Gy CCR** Subscription-Id | Diameter, TS 29.212 / 32.299 | **E.164 and IMSI** together, plus IMEISV | Already parsed by the OCS; the MVNO's main source |
| D | **SRI-SM / SRI answers** (HLR → SMSC / GMSC) | MAP | MSISDN (request) + **IMSI** (answer) | Every incoming SMS and call; covers most active subscribers daily |
| E | **MO-ForwardSM, CAP InitialDP, USSD** | MAP / CAP | **MSISDN + IMSI** | MO SMS, MO calls (CAMEL), USSD sessions |
| F | **IMS REGISTER / Cx** | SIP / Diameter | IMSI-derived IMPI + **tel: IMPU** | VoLTE subscribers (v2) |
| G | **Nudm SDM / UECM** | 5G SBI, TS 29.503 | SUPI + **GPSI** (MSISDN) | 5G SA (v2) |
| G2 | **SMSF UE SMS context** (AMF → SMSF, Nsmsf_SMService Activate) | 5G SBI, TS 29.540 | SUPI + **GPSI** + **PEI** — a full 5G triplet in one message | 5G SA SMS (v2); an SMSF module and an SBA traffic simulator exist that emits it |
| H | **Call and data records** (MSC, SGW/PGW, SMF CDRs) | TS 32.2xx | servedIMSI + **servedMSISDN** + servedIMEI(SV) | The full triplet in one row; batch latency (minutes to a day) |
| I | **Provisioning** — HLR/HSS export, provisioning change log, BSS/CRM, SIM inventory | operator systems | ICCID + IMSI + **MSISDN** | Authoritative for ownership, swaps, ports and recycling |
| J | **On-demand lookup by IMSI** | MAP SRI-for-LCS (TS 29.002), Diameter **SLh** RIR/RIA (TS 29.173), Diameter **Sh** UDR with Data-Reference MSISDN (TS 29.328) | IMSI in → **MSISDN** out | Needs the operator to authorise us (as a GMLC / AS) at the HLR/HSS; rate-limited. network API gateways and simulators commonly implement SLh and Sh |

Conclusion: **we do not need operators to add the MSISDN to every message.** We need at least one
binding source from §5 to be enabled per deployment. With it, IMSI-only events resolve within
milliseconds to hours, depending on the source.

## 3. The model: a time-bound identity graph

Bindings change over time (swaps, ports, recycling), so a single "IMSI → MSISDN" row is not enough.

**Nodes:** `IMSI`, `MSISDN`, `IMEI` (14-digit body), `ICCID` (when provisioning gives it),
`IP session` (UE IP + APN + time, from Gx/Gy).

**Edges** (each one is a fact, never overwritten):

| Field | Meaning |
|---|---|
| `a`, `b` | the two identifiers (e.g. IMSI, MSISDN) |
| `validFrom`, `validTo` | when the binding held; `validTo` open while current |
| `firstSeen`, `lastConfirmed` | when we first and last saw evidence |
| `sources[]` | which sources (A–J) confirmed it, with counts |
| `confidence` | derived from source class and recency (§4) |
| `tenant` | owning tenant |

Rules:
- **Events resolve against the binding valid at the event's time**, not today's binding. An event
  from March for a number recycled in October still names the March owner.
- One MSISDN can map to **several IMSIs at once** legitimately: multi-IMSI SIMs (one ICCID, IMSI
  switched per country), eSIM companion devices, dual-IMSI roaming SIMs. ICCID ties them together
  where provisioning provides it; otherwise the pattern is learned and labelled, not flagged as fraud.
- One IMSI can have **no MSISDN at all**: data-only and IoT SIMs are often MSISDN-less. That is a
  valid state (`NO_MSISDN`), not a failure.
- **Inbound roamers** (foreign IMSIs) usually never resolve to an MSISDN through our HLR; they keep
  IMSI-only identity and are tagged `ROAMER`.

## 4. Confidence and states

**Source classes**
- **Authoritative network answer** (A, B, C, D, E, F, G, J): the subscriber database's own answer.
- **Authoritative record** (H, I): operator records; authoritative but can lag.
- **Never inferred.** We do not guess an MSISDN from patterns (e.g. "this IMEI used number X before").
  Such links may be shown to analysts as *candidates*, never used for APIs, campaigns or fraud cases.

**Binding states**

| State | Meaning | Usable by |
|---|---|---|
| `CONFIRMED` | authoritative evidence within the freshness window (default **30 days**, configurable per tenant and per use: APIs, campaigns, fraud) | everything |
| `STALE` | last authoritative evidence older than the window | console, analytics; APIs answer with a staleness flag; campaigns skip by default |
| `CONFLICT` | two authoritative sources disagree for overlapping time | nothing automated; data-quality alert, analyst review |
| `PENDING` | observation has no binding yet; resolution in progress | detection on IMSI/IMEI only |
| `NO_MSISDN` | provisioning says the subscription has no number | detection, analytics |
| `UNKNOWN` | no source can answer (e.g. roamer) | detection on IMSI/IMEI only |

**Conflict handling:** a newer authoritative binding closes the older one (`validTo` set) and
produces `MSISDN_CHANGE`, `SIM_SWAP` or `NUMBER_RECYCLED` depending on evidence. Disagreement at the
same time produces `CONFLICT`, never a silent flip.

## 5. Resolution pipeline (per observation)

```
observation (IMSI, IMEI, no MSISDN)
  1. Graph lookup at event time ──────────── found CONFIRMED/STALE → enrich, continue
  2. Join window (default 5 s): wait for ISD / ULA from the same dialog or session
                                             (mirrored traffic) ── arrives → bind, enrich
  3. Emit as PENDING (IMSI-keyed). Detection runs on IMSI + IMEI immediately.
  4. Resolution queue (bounded, rate-limited per tenant):
       on-demand lookup (J) if authorised  → SLh RIR / SRI-for-LCS / Sh UDR by IMSI
       otherwise wait for D/E/H/I sources (next SMS, call, CDR batch, provisioning sync)
  5. Binding arrives → back-fill: the PENDING event is re-emitted enriched
     (same deterministic event id, version+1) so consumers update, not duplicate.
  6. No binding after the give-up horizon (default 7 days, configurable) → UNKNOWN; re-tried on any new evidence.
```

Detection never waits for the number: device change, SIM hopping, SIM box, cloned IMEI and IoT-SIM
theft all work on IMSI + IMEI. Only number-facing products (SIM swap by number, campaigns,
CAMARA lookups) need a `CONFIRMED` binding.

## 6. Minimum identity contract per deployment

What an operator must enable so number resolution works. The Control Center shows which are active
and the live **resolution rate** per source.

| Tier | Operator provides | Typical resolution | Good for |
|---|---|---|---|
| **Required (one of)** | (a) **Provisioning sync**: initial HLR/HSS or SIM-inventory export + change feed (or daily delta); or (b) **mirroring of both directions** of UL/ISD and S6a ULR/ULA | > 99% of home subscribers | any production deployment |
| **Recommended** | SRI-SM / MO-SMS / CAP copies (sources D, E); Gx/Gy or OCS feed (C) | near real time for active subscribers | MNO edition |
| **Optional** | Authorisation for on-demand lookups (SLh, SRI-for-LCS or Sh) | seconds, for gaps | swap-sensitive APIs |
| **Batch** | Call/data records (H) | daily full triplets | back-fill, audit, analytics |

**MVNO edition:** the MVNO provisions its own SIMs, so its **SIM inventory** (ICCID–IMSI–MSISDN) plus
the **OCS Gy feed** resolve its whole base. No access to the host network's HLR is needed.

**MNO edition:** HLR/HSS export + change feed, plus two-way mirroring of UL/ISD and ULR/ULA.

## 7. Operations and quality

- **Identity readiness** screen (Control Center → Data sources): enabled sources, resolution rate,
  PENDING backlog and age, CONFLICT count, top unresolved IMSI ranges, recommended next source.
- Metrics: `identity_resolution_ratio{source}`, `identity_pending_age_seconds`,
  `identity_conflicts_total`, `identity_lookup_rate{method}`, lookup error codes.
- Lookups (J) obey per-tenant rate caps and quiet hours so they never load the HLR/HSS.
- **Privacy:** clear identifiers live only in the Identity Service; every other store holds keyed
  tokens. Reveals and lookups are role-gated and audited.

## 8. Decisions (2026-11-16)

| # | Question | Decision |
|---|---|---|
| ID1 | MNO minimum identity source before go-live | **Either** a provisioning sync (HLR/HSS or SIM-inventory export + change feed or daily delta) **or** two-way mirroring of UL/ISD and S6a ULR/ULA. MVNOs: SIM inventory + OCS Gy feed. |
| ID2 | On-demand HLR/HSS lookups by IMSI (SLh, Sh, SRI-for-LCS) | **Allowed where the operator authorises it**: pending bindings only, per-tenant rate cap and quiet hours, off by default per deployment. |
| ID3 | Freshness window before a binding is STALE | **30 days by default, configurable** per tenant and per use (APIs, campaigns, fraud can each have their own window). |
| ID4 | SIMs with no MSISDN (data-only, IoT) | **Both**: included in device analytics and fraud, **and** targetable by webhook-channel campaigns keyed by IMSI or ICCID (e.g. to an IoT platform). SMS channels skip them. |

Still to learn from the first operators: export formats they can provide (CSV, LDAP, vendor
provisioning logs), and whether their STP/DRA mirror can include both directions.

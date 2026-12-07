# DeviceLens — Rules Engine Design

Status: **implemented** (v1.0, 2026-11-17). Runs inside the Detection Engine; configured in the Control Center
(Configure → Detection rules). Goal: every detection is configurable without code — thresholds,
windows, scopes, exceptions, severity and actions — and operators can add their own rules safely.

## 1. What a rule is

| Part | What it controls | Example |
|---|---|---|
| **Template or custom** | Built-in template (§3) or a custom rule (§4) | `SIM_BOX_SUSPECT` |
| **Parameters** | Thresholds and windows of the template | distinct SIMs ≥ **5** within **24 h** |
| **Scope** | Where it applies: tenant, IMSI / MSISDN ranges, TAC lists, device types, OS, region / serving node / cell, home vs roaming, RAT, segment | only IoT IMSI range `0010199…`, only region "Addis" |
| **Exceptions** | Allowlists that never trigger: test SIMs, corporate multi-SIM accounts, known dual-SIM TACs, MiFi/CPE TACs, lab IMEIs; each entry can expire | TAC `35xxxxxx` (dual-SIM model) excluded from `IMEI_SHARED` |
| **Mode** | `OFF` · `SHADOW` (evaluate, record, no actions) · `ALERT` · `CASE` (open fraud case) · `ENFORCE` (also add to the EIR list) | start in `SHADOW` |
| **Severity** | INFO · LOW · MEDIUM · HIGH · CRITICAL (per rule, overridable per scope) | HIGH |
| **Actions** | emit event (always), open/attach case, notify (email / SMS / webhook / SIEM), add to grey or black list (with expiry), trigger a campaign, call a connector | webhook to SOC + grey-list for 48 h |
| **Suppression** | cooldown per subject, max alerts per hour, de-dup key | one alert per IMEI per 24 h |
| **Schedule** | active hours / days, maintenance windows | off during network maintenance |
| **Version & owner** | every change is a new version with author, reason, approval | v7 by fraud-team, approved by admin |

Configuration layers inherit: **global defaults → tenant → scope override** (e.g. a stricter SIM-box
threshold for one region or one IMSI range). The effective value and where it came from are shown
in the console.

## 2. Lifecycle (no rule reaches production untested)

```
Draft ─► Validate ─► Backtest ─► Shadow ─► Live ─► (Rollback to any earlier version)
         syntax,     replay N days   runs on live   actions on;
         scope,      of history;     traffic, no    ENFORCE needs
         cost check  hit counts,     actions;       second approver
                     sample subjects compare hits
```

- **Backtest:** replays recent history (raw observations in Kafka, changes and events in ClickHouse)
  through the new version; shows how many subjects would hit, a sample, and the difference with the
  current version. This is how "5 SIMs" vs "4 SIMs" is decided with evidence.
- **Shadow:** live evaluation without actions, side by side with the current version.
- **Approval:** `ENFORCE` mode and any change to an `ENFORCE` rule need a second approver
  (four-eyes). All changes are audited.
- **Hot reload:** rule sets are published to a compacted Kafka topic (`dmc.rules`); Detection Engine
  instances apply a new version without restart, at a recorded switch-over time, so results are
  reproducible.

## 3. Built-in templates and their knobs

| Template | Configurable parameters (defaults) |
|---|---|
| `NEW_SUBSCRIBER` | ignore ranges (test IMSIs); first-seen grace period |
| `DEVICE_CHANGE` | baseline learning period (14 d), baseline size (2 IMEIs, dual-SIM aware), sub-kinds to emit (same model / upgrade / downgrade / type change), minimum dwell on new device before emitting (0 min), `dualSimSerialGap` (2: a new IMEI with the same TAC and a serial at most this far from the current one is the handset's other SIM slot, joins the baseline and is neither an event nor counted; 0 turns it off). `deviceChanges12m` (custom rules, subscriber state) is a rolling 365-day count |
| `SOFTWARE_UPDATE` | on/off; emit only for listed TACs or OS |
| `NEW_SIM_IN_DEVICE` | baseline per IMEI (2 IMSIs), ignore MiFi/CPE device types |
| `MSISDN_CHANGE` | sources that count (authoritative only), minimum confidence |
| `SIM_SWAP` | mode (provisioning / signalling / both), old-SIM silence (24 h), require provisioning confirmation for CASE, roaming exclusion |
| `NUMBER_RECYCLED` | silence gap (90 d), provisioning-only flag |
| `SIM_HOPPING` | distinct IMEIs (3) outside baseline, window (24 h), exclude device types |
| `IMEI_SHARED` | distinct IMSIs (2) outside dual-SIM baseline, window (24 h), require different serving areas at the same time, known-clone TAC list, opens case (no) |
| `SIM_BOX_SUSPECT` | distinct IMSIs per IMEI (**5**), window (24 h), minimum calls/SMS per SIM, same-cell requirement, device types, IMSI ranges |
| `IOT_SIM_IN_HANDSET` | IoT IMSI ranges / APNs / plans that define "IoT", device types counted as handset |
| `INVALID_IMEI` | patterns (zeros, repeated digits, test TACs), Luhn only on sources with a check digit |
| `UNKNOWN_TAC` | alert after N subscribers on the same unknown TAC (to prioritise catalog updates) |
| `BLOCKED_DEVICE` | list sources (own, CEIR, GSMA), grey vs black handling |

## 3a. When a case opens (case engine)

Detections produce **signals**; they do not open cases one by one. One SIM swap is ordinary customer life
(a lost phone); an analyst's time is for **risk that builds up around one SIM or one device over a few days**.

| Setting | Default | Meaning |
|---|---|---|
| `windowDays` | 3 | Signals older than this (counted back from the newest signal) no longer add up |
| `threshold` | 80 | A case opens when the subject's score reaches it |
| `maxPerType` | 3 | Repeats counted per signal; the first counts in full, each repeat adds half |
| `points` | SIM swap 40 · SIM hopping 50 · IoT SIM in handset 70 · IMEI shared 45 · SIM box 100 · blocked device 100 · invalid IMEI 30 · number change 20 · recycled 15 · device change 15 · new SIM in device 10 · custom rule 50 | Weight per signal; CRITICAL events weigh ×1.5; 0 ignores the signal |
| `combos` | SIM swap + device change +30 · SIM swap + number change +25 · invalid IMEI + hopping +30 · IoT SIM + hopping +30 | Patterns worth more than their parts |

Summary patterns replace their parts (SIM hopping already contains its device changes; a SIM box its IMEI
sharing), so the same behaviour is never counted twice. Device-keyed signals (IMEI shared, SIM box) score per
IMEI; everything else per IMSI. One open case per subject carries all of its signals, its score and the
reasons, shown to the analyst as "Why this case".

Worked examples with the defaults: one SIM swap = 40 (watched, no case); SIM swap then a new phone = 85 (case);
three SIM swaps = 80 (case); SIM hopping alone = 50 (watched); a black-listed device = 100 (case).

The settings live in the rule set (`caseScoring`), are edited under **Configure → Detection rules**, reach
intelligence live on `dmc.rules`, and are audited (`CASE_SCORING_UPDATE`). The rule engine's preview
(`POST /api/v1/cases/scoring/preview`) estimates cases per day on the last 14 days of real events before
anything is published. Implementation: `platform/devicelens-core/.../CaseScoring.java` (one implementation of
the maths, unit-tested), `services/devicelens-intelligence/.../cases/CaseService.java`.

## 4. Custom rules (no code)

A **rule builder** in the console composes conditions over a documented **fact model**:

- **Subjects:** IMSI, MSISDN, IMEI, TAC, ICCID, serving node, cell, tenant.
- **Facts per event:** identifiers, device catalog fields (brand, model, OS, type, capabilities),
  RAT, roaming flag, source, collector/link/peer, location, APN, time.
- **Aggregates over windows:** count, distinct count, first/last seen, time since last change,
  number of changes, distinct locations, per subject.
- **Conditions:** comparisons, ranges, list membership, prefix match, time-of-day.

Under the builder, conditions are stored as **CEL** (Common Expression Language) expressions — a
safe, sandboxed, non-Turing-complete language with a mature Java implementation, so custom rules
cannot loop, call out or exhaust memory. Example:

```
subject: IMEI   window: 6h
condition: distinct(imsi) >= 3
       && device.type == "SMARTPHONE"
       && all(imsi, imsi.startsWith("0010199"))      // IoT SIMs rotating in one phone
severity: CRITICAL   mode: SHADOW   action: case + webhook(SOC)
```

Guards: each custom rule declares its subject and window; the engine estimates state size and
evaluation cost at validation and rejects rules over the tenant's budget; per-rule metrics
(evaluations, hits, latency, state size) are visible in the console.

## 5. Lists (used by rules and the EIR Gateway)

Allowlists and blocklists of IMSI, MSISDN, IMEI, TAC and ranges, with owner, reason and expiry;
CSV import/export; imports from CEIR and GSMA; every list change is versioned and audited, and
every rule shows which lists it uses.

## 6. Where it lives

| Concern | Service |
|---|---|
| Rule and list editing, backtest UI, approvals, audit | Control Center |
| Rule storage and versions | Postgres (config), published to `dmc.rules` (compacted) |
| Evaluation (templates + CEL) | Detection Engine (Kafka Streams state per subject/window) |
| Backtest runner | Detection Engine in replay mode against history |
| Lists for enforcement | `dmc.eir.policy` → EIR Gateway |


## 5. Custom rules (operator-defined)

Configure → Detection rules → Custom rules, or `POST /api/v1/rules/custom`. A rule is data, never code:

```json
{"name": "IoT range on a smartphone", "mode": "SHADOW", "severity": "HIGH", "trigger": "CHANGE",
 "when": {"all": [{"field": "imsi", "op": "prefix", "value": "001019"},
                  {"field": "deviceType", "op": "eq", "value": "SMARTPHONE"}]}}
```

- Facts: imsi, msisdn, imei, tac, brand, model, deviceType, releaseYear, nr, lte, rat, roaming, iot, area,
  cell, visitedPlmn, apn, source (observation type), events (built-in events raised in the same step),
  deviceChanges12m, hour (UTC).
- Operators: eq, ne, in, notIn, prefix, gt, gte, lt, lte, contains, exists; combine with all / any / not
  (depth ≤ 8, ≤ 40 conditions, ≤ 100 rules).
- Trigger: EVENT (only when a built-in event was raised), CHANGE (state or triplet changed), ANY (every
  observation; use sparingly).
- Output: a CUSTOM_RULE event with the rule id and name, at most once per subscriber per day; SHADOW marks
  events as shadow (not acted on); CASE feeds the case engine (section 3a), which opens a case only when a subject's score reaches the threshold.
- Every change is versioned in the rule set, audited, and applied by every Detection Engine instance within
  seconds. `POST /api/v1/rules/custom/test` evaluates a rule against example facts without side effects.

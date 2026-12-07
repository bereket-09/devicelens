# DeviceLens — Backlog (working tracker)

Single source of truth for the build. Status: `todo` · `doing` · `done` · `blocked` · `cut`.
Priority: P1 = needed for an end-to-end working product, P2 = completes the product, P3 = later.
Every decision taken while building is logged at the bottom (B-decisions) with its reason.

Order of work: get one **vertical slice** running end to end (traffic → collector → Kafka → detection →
stores → APIs → console → campaign SMS) and load-tested at 50K–200K subscribers, then widen.

## E1 Foundations
| ID | Story | P | Status | Notes |
|---|---|---|---|---|
| E1-1 | Parent build, module layout, Java 21, Spring Boot 3.3 | P1 | done | commit 189fe63 |
| E1-2 | Protobuf contracts (observation, events, state, identity, policy, stats) | P1 | done | `platform/devicelens-proto` |
| E1-3 | Core library: IMEI normalisation, topics, keys, deterministic ids, Protobuf serde | P1 | done | 6 tests |
| E1-4 | Seven service skeletons with actuator, Prometheus, graceful shutdown, Flyway | P1 | done | |
| E1-5 | CONTRACTS.md: topics, keys, REST APIs, ports, env | P1 | done | docs/CONTRACTS.md |
| E1-6 | Lab infra compose: Redpanda, Postgres, ClickHouse, Prometheus, Grafana, SMPP sim | P1 | done | infra.yml + lab.sh (infra in Docker, services as host JVMs) |
| E1-7 | Dockerfiles (one per service, JRE 21, non-root) + build script | P1 | done | deploy/docker/Dockerfile + compose/services.yml |

## E2 Detection Engine (devicelens-detector)
| ID | Story | P | Status | Notes |
|---|---|---|---|---|
| E2-1 | Kafka Streams topology keyed by tenant\|IMSI: normalise, merge, state store (RocksDB) | done | 14 TopologyTestDriver tests | |
| E2-2 | Device baseline (dual-SIM aware), DEVICE_CHANGE with TAC sub-kinds | P1 | done | 14 TopologyTestDriver tests |
| E2-3 | SOFTWARE_UPDATE, NEW_SUBSCRIBER, INVALID_IMEI, UNKNOWN_TAC, BLOCKED_DEVICE | P1 | done | 14 TopologyTestDriver tests |
| E2-4 | IMEI view: NEW_SIM_IN_DEVICE, IMEI_SHARED, SIM_BOX_SUSPECT (windowed distinct, bounded) | P1 | done | 14 TopologyTestDriver tests |
| E2-5 | MSISDN view: SIM_SWAP (provisioning + signalling with confidence), NUMBER_RECYCLED, MSISDN_CHANGE | P1 | done | 14 TopologyTestDriver tests |
| E2-6 | SIM_HOPPING, IOT_SIM_IN_HANDSET, roaming guard | P1 | done | 14 TopologyTestDriver tests |
| E2-7 | Identity join: bindings from ISD/ULA/Gy/provisioning; PENDING + back-fill with event version | P1 | doing | bindings emitted to dmc.identity; back-fill done at read time (B2) |
| E2-8 | Write-on-change: dmc.state, dmc.changes, dmc.events; heartbeat collapse | P1 | done | 14 TopologyTestDriver tests |
| E2-9 | Rules config: all thresholds/scopes/exceptions/modes from dmc.rules, hot reload | P1 | done | RuleSet JSON on dmc.rules (global store), defaults, scope/except lists, modes, hot reload |
| E2-10 | Custom rules: condition language (all/any/not over 21 facts), live via dmc.rules, console builder with dry-run test | P2 | done | core Conditions; verified live (59 events) |
| E2-11 | Shadow mode + replay/backtest runner | P2 | todo | |
| E2-12 | Postgres state writer (batched upserts) | P1 | cut | moved to Device Intelligence (B3) |
| E2-13 | TopologyTestDriver tests per rule incl. dual-SIM, replay idempotence | P1 | done | 14 TopologyTestDriver tests |

## E3 Signal Collector (devicelens-collector)
| ID | Story | P | Status | Notes |
|---|---|---|---|---|
| E3-1 | Adapter SPI, source attribution, completeness, publisher (batching, lz4) | P1 | done | commit 522833d; 4 adapter tests |
| E3-2 | Edge de-dup (bounded LRU, per-key heartbeat) | P1 | done | commit 522833d; 4 adapter tests |
| E3-3 | HTTP feed adapter (JSON/Protobuf) — probes, NAG callbacks, API | P1 | done | commit 522833d; 4 adapter tests |
| E3-4 | OCS feed adapter (OCS Gy context) | P1 | done | commit 522833d; 4 adapter tests |
| E3-5 | Files adapter (CSV records, drop folder) | P1 | done | commit 522833d; 4 adapter tests |
| E3-6 | Provisioning adapter (HLR/SIM-inventory export + change feed CSV) | P1 | done | commit 522833d; 4 adapter tests |
| E3-7 | Diameter passive decoder (S6a ULR/ULA, S13, Gx/Gy CCR) from mirrored bytes | P1 | done | commit 522833d; 4 adapter tests |
| E3-8 | MAP passive decoder (CheckIMEI, UL, UGL, ISD, SRI-SM, MO/MT-FSM) + TCAP correlator | P1 | done | commit 522833d; 4 adapter tests |
| E3-9 | Mirror listeners: Diameter TCP/SCTP peer for DRA copy hook; M3UA sink for STP copies | P2 | done | Diameter mirror (CER/DWR/DPR, ULA↔ULR join) + M3UA sink over TCP; SCTP on VM edge = same handlers (B8) |
| E3-10 | Collector stats to dmc.collector.stats | P1 | done | commit 522833d; 4 adapter tests |
| E3-11 | SBI (5G) and IMS SIP adapters | P3 | todo | v2 |
| E3-12 | Mirror listeners: peer allow-list, connection cap, mutual TLS for feeds | P2 | todo | from review R25 |

## E4 Identity Service
| ID | Story | P | Status | Notes |
|---|---|---|---|---|
| E4-1 | Bindings store (time-bound), consume dmc.identity, conflict detection | P1 | done | commit 4b497a9; Testcontainers tests |
| E4-2 | Lookup API (by MSISDN / IMSI / ICCID, at time T), cache | P1 | done |  |
| E4-3 | Tokenisation (keyed HMAC), role-gated reveal with audit | P2 | done | HMAC tokens + AES-GCM vault, audited reveal |
| E4-4 | On-demand lookup connector (NAG SLh / Sh / SRI-for-LCS), rate caps | P2 | done | HTTP lookup bridge (NAG); rate cap + quiet hours |

## E5 Device Intelligence
| ID | Story | P | Status | Notes |
|---|---|---|---|---|
| E5-1 | Device catalog store + import (GSMA importer, lab catalog JSONL), overrides, evidence | P1 | done | commit 981d5e1 |
| E5-2 | Catalog lookup published for detector (TAC → type/brand/caps) | P1 | done | commit 981d5e1 |
| E5-3 | ClickHouse schemas + ingestion of events, changes, state snapshots, stats | P1 | done | commit 981d5e1 |
| E5-4 | Insights APIs: landscape, readiness, trends, data quality | P1 | done | commit 981d5e1 |
| E5-5 | Subscriber view API, device view API (model + IMEI) | P1 | done | commit 981d5e1 |
| E5-6 | Fraud cases from events; case workflow | P1 | done | commit 981d5e1 |
| E5-7 | Blocklist + EIR policy publication (dmc.eir.policy), CEIR/GSMA imports | P1 | done | commit 981d5e1 |
| E5-8 | Device Data API (connectors): SIM change, device change, recycling, device identifier | P1 | done | commit 981d5e1 |
| E5-9 | Webhook/export connectors; NAP operator-connector definition | P2 | todo | webhook/export connectors; NAP uses the Device Data API today |
| E5-10 | Network bands per operator, `supports-our-5g` tag | P1 | done | commit 981d5e1 |

## E6 EIR Gateway
| ID | Story | P | Status | Notes |
|---|---|---|---|---|
| E6-1 | Policy cache from dmc.eir.policy, decision engine, fail-open, latency budget, kill switch | P1 | done | commit 7d418bd |
| E6-2 | Roles: observer / pre-filter / full; shadow comparison | P1 | done | roles + per-list kill switches; shadow = observer counts |
| E6-3 | Diameter S13 server (CER/CEA, DWR, ECR/ECA) | P2 | done |  |
| E6-5 | Interval index for EIR ranges (CEIR imports with many overlapping ranges) | P2 | done | review R43 |
| E6-4 | MAP CheckIMEI inline via jSS7 | P3 | doing | lab-grade M3UA CheckIMEI answerer done; production dialogue handling on jSS7 (B7) |

## E7 Campaign Engine
| ID | Story | P | Status | Notes |
|---|---|---|---|---|
| E7-1 | Segments (filter model → SQL), audience analysis, preview | P1 | done | commit 0811759 |
| E7-2 | Campaigns: one-off + triggered (dmc.events), schedule, approval | P1 | done | maker-checker approval |
| E7-3 | Delivery: SMPP client with throttle/backpressure, DLRs; consent/opt-out/DND gate; caps | P1 | done | SMPP 3.4 client, window, DLR, STOP |
| E7-4 | OTA settings profiles (OMA CP WBXML over WAP push) | P2 | done | WBXML + NETWPIN/USERPIN MAC |
| E7-5 | Webhook channel; USSD push stub | P2 | doing | webhook done; USSD push needs NI-USSD in the MAP gateway |

## E8 Control Center (API + console)
| ID | Story | P | Status | Notes |
|---|---|---|---|---|
| E8-1 | Auth (users, roles, JWT), audit log | P1 | done | commit 32e617c |
| E8-2 | Settings registry (CONFIGURATION.md): registry, layers, YAML export/import | P1 | done | registry JSON, layers, per-service export; YAML import todo |
| E8-3 | BFF gateway routes to services | P1 | done |  |
| E8-4 | Console app (React + TS + Vite): shell, ⌘K, subscriber, device, insights, cases, segments, campaigns, configure | P1 | done | antigrav1 draft (commit 1e13849) + adapters to the real API |
| E8-5 | Wizards: first-run, add source, rule, campaign, connector | P2 | doing | wizards exist in the console UI; backend steps partly wired |
| E8-6 | Built-in guides | P2 | done | console/public/guides |

## E9 Lab, load and observability
| ID | Story | P | Status | Notes |
|---|---|---|---|---|
| E9-1 | Lab traffic generator: population (50K–200K), behaviours (upgrades, dual-SIM, swaps, SIM box, IoT theft, roamers), feeds via Kafka/HTTP/files/Diameter bytes | P1 | done | Kafka/HTTP/Diameter/M3UA/EIR feeds; planted fraud actors; lookup stub |
| E9-2 | SMPP simulator with DLRs | P1 | done |  |
| E9-3 | Prometheus + Grafana dashboards (pipeline, detection, EIR, campaigns, JVM) | P1 | done | 2 dashboards: platform, lab load |
| E9-4 | Load runs at 50K and 200K subscribers; record in PERFORMANCE.md | P1 | todo | |
| E9-5 | MAP/Diameter simulator originating modes | P3 | todo | D8, needs a newer jSS7 build |

## E12 Reports and analytics (added overnight)
| ID | Story | P | Status | Notes |
|---|---|---|---|---|
| E12-1 | Report library (market, network, fraud, operations): 19 reports | P1 | done | ReportCatalog |
| E13-3 | Idempotent ClickHouse inserts for changes and collector stats | P2 | done | review R59 |
| E13-4 | Campaign webhook retries, send-time binding freshness, case replay dedupe | P2 | done | review R60 |
| E14-1 | Location churn: area from the ULI, location-only updates rate-limited | P2 | done | review R72 |
| E14-2 | MSISDN normalisation at the collector | P2 | done | review R73 |
| E14-3 | Detector lookups cached; RocksDB bloom filters | P2 | done | review R74 |
| E14-4 | XUDT reassembly; kernel SCTP for mirror listeners; shared ULR/ULA join across collectors | P2 | done | XUDT/LUDT segments reassembled in any order (SccpReassembler, 20 s, bounded); `transport: sctp` for M3UA (PPID 3) and Diameter (PPID 46) mirrors on jdk.sctp, image has lksctp; cross-collector join = link affinity (documented, B18) + unjoined-answer metric. SCTP path not run here (macOS has no kernel SCTP): verify on the Linux VM |
| E14-5 | Rule edge cases: configurable baseline size, rolling 12-month device-change count, dual-SIM slot swaps | P3 | done | `deviceChanges12m` is a rolling 365-day count (`device_change_at_ms`, max 32, pruned on every observation); slot swap = same TAC and serial within `dualSimSerialGap` (default 2) joins the baseline, no event, not counted |
| E12-9 | 12 more reports: device age, upgrade candidates, OS mix, new devices, area profile, eSIM, fraud by area/model, rule performance, dormant SIMs, event types, binding quality | P1 | done | docs/REPORTS.md generated from the live catalog |
| E12-2 | Custom report builder (dimensions × measures over the active base) | P1 | done | |
| E12-3 | CSV (formula-safe) and printable HTML output; run history | P1 | done | |
| E12-4 | Schedules (daily/weekly/monthly) with signed webhook delivery | P1 | done | |
| E12-5 | Console Reports page (library, parameters, chart, table, history, schedules) | P1 | done | |
| E12-6 | Email delivery of scheduled reports | P2 | todo | needs the operator's SMTP relay |

## E13 Quality gates (added overnight)
| ID | Story | P | Status | Notes |
|---|---|---|---|---|
| E13-1 | End-to-end acceptance script (roles, investigation, reports, rules, EIR, Device Data API, campaign with receipts, audit) | P1 | done | deploy/lab/e2e_check.py |
| E13-2 | Load-test driver with lag/drain/CPU/heap capture | P1 | done | deploy/lab/loadtest.py |
| E13-3 | Integration guide per connector | P1 | done | docs/INTEGRATIONS.md |

## E10 Deployment
| ID | Story | P | Status | Notes |
|---|---|---|---|---|
| E10-1 | Docker Compose: lab and production-like profiles | P1 | done | infra.yml + services.yml |
| E10-2 | Helm umbrella chart (Deployment/StatefulSet per service, hostNetwork edge) | P2 | done | deploy/helm/devicelens |
| E10-3 | Ansible roles for VM installs (systemd + Podman) | P2 | todo | |

## E11 Documentation
| ID | Story | P | Status | Notes |
|---|---|---|---|---|
| E11-1 | README, RUN.md (start, load, demo script) | P1 | done | |
| E11-2 | Admin guide, API reference (OpenAPI) | P2 | done | docs/ADMIN.md, docs/openapi (91 paths) |

## Bugs and findings
| ID | Found | Description | Status |
|---|---|---|---|
| R1 | independent review | Role guards bypassable with percent-encoded paths | fixed: canonical path filter, guards on decoded path |
| R2 | independent review | Default/blank secrets accepted; internal auth failed open when blank | fixed: Secrets.require at startup (lab opts in), constant-time checks |
| R3 | independent review | M3UA zero-length parameter → infinite loop (could pin virtual-thread carriers) | fixed + test |
| R4 | independent review | TCAP dialogs keyed by TID only → cross-VLR wrong IMSI↔MSISDN joins | fixed: key = originator GT + TID; test |
| R5 | independent review | Device Data API said "no swap, confidence 1.0" when ClickHouse failed | fixed: 503 |
| R6 | independent review | Kafka listener batch dropped after ~10 instant retries on a store blip | fixed: exponential backoff up to 1 h |
| R7 | independent review | Any user could bulk-resolve IMSI→MSISDN via /identity/resolve | fixed: service-only at the gateway |
| R8 | independent review | STOP after audience build still received the SMS | fixed: consent re-checked at send |
| R9 | independent review | Webhook campaigns skipped identity/opt-out gates | fixed |
| R10 | independent review | POST /campaigns not role-guarded | fixed |
| R11 | independent review | Identity CONFLICT evidence dropped and state stuck forever | fixed: conflict_msisdn/at, clears after window; test |
| R12 | independent review | Stale evidence could take a number back from its current SIM | fixed: superseded history; test |
| R13 | independent review | SMPP session thread died on a malformed PDU or listener error | fixed |
| R14 | independent review | One bad MAP message closed the EIR association; PC-routed peers unanswerable | fixed: per-message isolation, SSN-routed replies |
| R15 | independent review | Early delivery receipts lost (message_id written after the batch) | fixed: id persisted on submit_resp |
| R16 | independent review | Half-open SMPP link undetected; failed bind never retried | fixed: read timeout, reconnect |
| R17 | independent review | Duplicate SMS: resend after timeout, multi-instance double send | fixed: atomic claim, NO_ANSWER not resent, stale SENDING reaped |
| R18 | independent review | Quiet hours in server time zone | fixed: devicelens.timezone |
| R19 | independent review | EIR list in DB but not on the policy topic on errors | fixed: validate first, commit after Kafka ack |
| R20 | independent review | Overlapping EIR ranges missed; staleness never detected; tombstones survived reconnect | fixed + test |
| R21 | independent review | Collector de-dup remembered failed sends | fixed: forget on send failure |
| R22 | independent review | File drops read files mid-upload; partial publish then duplicates | fixed: stable files, validate first, unique done names; test |
| R23 | independent review | Disabled users kept access for 10 h; no login throttling; tokens in query strings | fixed: session re-check (30 s), lockout, query token only for SSE |
| R24 | independent review | SSRF via user-set webhook URLs | fixed: UrlGuard (internal addresses refused outside the lab) |
| R25 | independent review | Smaller: BER depth, odd GT filler, EIR mgmt endpoints open, event IMEIs unmasked, OCS '+', feed partial 500, stats cardinality | fixed (listener allow-lists and connection caps: see E3-12) |
| R26 | own lab run | EIR Kafka misconfig killed S13 connections (telemetry in the answer path) | fixed + test |
| R27 | own lab run | 2 ms EIR budget tripped by GC pauses | budget 5 ms, low-pause GC for the EIR |
| R28 | review round 2 | Backend service-key filter bypassable with `//` or `;` paths | fixed: allow-list filter on decoded path |
| R29 | review round 2 | Identifier reports (SIM swap log, SIM box, offenders, recycling) open to any user; full IMEIs | fixed: fraud/admin only, IMEIs masked without reveal, PII schedules need reveal to leave the platform |
| R30 | review round 2 | Webhook outbox dropped fresh events with old ones; double delivery across instances; random delivery ids | fixed: per-row attempts, leased claims, stable delivery id |
| R31 | review round 2 | One bad event subscription stalled all webhooks and the consumer | fixed: per-row parsing, input validation |
| R32 | review round 2 | SSRF via DNS rebinding; 100.64/10, 198.18/15, NAT64 not blocked | fixed: re-check at send, ranges added |
| R33 | review round 2 | Single scheduler thread starved webhooks/alerts | fixed: pool of 4 |
| R34 | review round 2 | Alert notifications lost on failure, suppressed on flaps, duplicated on races | fixed: per-incident acknowledged/retried notifications |
| R35 | review round 2 | Report/alert/campaign webhook secrets fell back to lab defaults | fixed: Secrets.require |
| R36 | review round 2 | INVALID_IMEI details.raw leaked full IMEI | fixed: masked/stripped |
| R37 | review round 2 | Custom rules cascaded and fired on every observation | fixed: built-in snapshot, once-per-day marker in state; test |
| R38 | review round 2 | Campaign rows stranded as SENDING on errors then failed unsent | fixed: return unsent claims to the queue, per-row heartbeat, 30 min reaper |
| R39 | review round 2 | Login lockout as DoS; tokens survived password reset; last admin removable | fixed |
| R40 | review round 2 | EIR expiry could delete a renewed entry | fixed |
| R41 | review round 2 | Settings partially applied on a bad key | fixed: validate all first |
| R42 | own browser check | ClickHouse alias shadowing (readiness, activity) | fixed systemically: prefer_column_name_to_alias=1 on every query |
| R44 | own lab run | Generator sent SV "01" on wire feeds and fraud ops while the Kafka path used a stable SV: false SOFTWARE_UPDATE events | fixed: one stable SV per IMEI on every path |
| R43 | review round 2 | EIR range lookup O(n) with many overlapping ranges | fixed: elementary-segment interval index, rebuilt on the policy thread; 20K overlapping ranges answer in microseconds (test) |
| R45 | review round 3 | SMS campaign without a message sent the text "null"; sender, hours, throttle, cap unvalidated | fixed: validated at save, null-safe render |
| R46 | review round 3 | STOP replies and receipts acknowledged before being stored; "Stop." and national-format numbers missed | fixed: store then ack (refused for redelivery on error), keyword and MSISDN normalisation |
| R47 | review round 3 | Triggered campaigns fired once per subscriber ever; backlog replays messaged old events | fixed: re-armed after the frequency cap, events older than 6 h ignored |
| R48 | review round 3 | One-off audience left partial after a failed or interrupted build | fixed: dispatch rebuilds any running campaign without a finished audience (idempotent) |
| R49 | review round 3 | Segment filters with a wrong type or unknown key were ignored: whole active base targeted | fixed: strict validation; campaigns without conditions need "allActive": true |
| R50 | review round 3 | Edit could reset a running campaign to draft; null approver skipped maker-checker; racing transitions | fixed: conditional UPDATEs |
| R51 | review round 3 | Analytics outage shown as "low risk", zero dashboards | fixed: subscriber view says "not assessed", insights answer 503 |
| R52 | review round 3 | rat_mask lifetime-cumulative used as per-day; never-observed counted as "not on 5G"/"legacy only" | fixed: per-day mask in state (proto 25/26) for daily rows; observed-only gaps |
| R53 | review round 3 / lab | Unbounded ClickHouse queries (lab ran out of memory) | fixed: per-query memory, spill, time, thread caps, cancel on disconnect, skip indexes with FINAL |
| R54 | review round 3 | Campaign sends sequential (window unused); a DB error after submit could resend | fixed: concurrent submits inside the window, rows marked handled at submit |
| R55 | review round 3 | Related-devices and by-IMEI views returned full IMEIs; by-IMEI unbounded | fixed: masked without reveal, LIMIT 200 |
| R56 | review round 3 | Scheduled reports ran on every instance; a failure skipped the period; hours in server zone | fixed: leased claim, 3 retries with backoff, operator time zone, lastError shown |
| R57 | review round 3 | Report headline summed distinct counts | fixed: "count" column format, not totalled; model-trends honours its row limit |
| R58 | review round 3 | USERPIN OTA profile accepted without a PIN; trends used a different fraud type list | fixed |
| R59 | review round 3 | `changes` and `collector_stats` not idempotent under Kafka redelivery | fixed: ClickHouse insert de-duplication (window 10,000) with a token from the batch offsets; in-place ALTER, no rebuild |
| R60 | review round 3 | Webhook-channel campaign rows fail without retry; binding freshness not re-checked at send; case replay dedupe | webhook retries fixed (5 attempts, backoff, stable deliveryId); case counts replay-safe (seen-event ids, one transaction); binding re-checked at send (skipped if the number changed) |
| R61 | review round 4 | Unknown roaming read as "home": roamers flipped per source, SIM-swap roamer exemption and lookup filter broken | fixed: proto3 optional roaming, only sources that know it change it |
| R62 | review round 4 | Detector state never expired (roamers, churned SIMs) | fixed: sliced wall-clock sweeper (subscribers 400 d, roamers 30 d, devices 90 d, numbers 400 d) with changelog tombstones |
| R63 | review round 4 | Edge de-dup cache 500K string entries: evicts constantly at tens of millions of IMSIs | fixed: 32-bit fingerprints (~100 B per IMSI), default 2M, sizing note |
| R64 | review round 4 | One future-dated timestamp blinded a subscriber for hours | fixed: clamped to wall clock + 5 min; test |
| R65 | review round 4 | Out-of-order input within 1 h rewrote the triplet backwards | fixed: older than state by > 30 s never rewrites; test |
| R66 | review round 4 | IMEI/MSISDN keep-alive equal to the 24 h activity window (SIM-box misses) | fixed: keep-alive every 8 h |
| R67 | review round 4 | MAP dialogs without a GT joined on bare transaction ids across nodes | fixed: keyed by GT or point code + SSN, probe feed by link; never joined without a node; test |
| R68 | review round 4 | Binding conflict could become permanent; parallel takeovers of one number | fixed: promotion after the window; advisory lock; test |
| R69 | review round 4 | FileDrop loaded whole files into memory | fixed: two streaming passes (validate, publish) |
| R70 | review round 4 | Random TripletChange ids duplicated on replay | fixed: deterministic ids (+ ClickHouse insert de-dup, R59) |
| R71 | review round 4 | HLR lookups unclaimed across replicas; result marked done before Kafka ack | fixed: SKIP LOCKED lease, acknowledged publish |
| R72 | review round 4 | Location-only changes emit full state; OCS feed used the whole ULI (with cell) as area | fixed: area-only moves emit at most every 15 min (folded), OCS area = LAI/TAI from the ULI; test |
| R73 | review round 4 | MSISDN nature-of-address ignored (national format → false number change) | fixed: every observation's number normalised at the collector (DEVICELENS_COUNTRY_CODE); test |
| R74 | review round 4 | Per-observation rule/catalog JSON parsing and no RocksDB bloom filter | fixed: rules re-checked once a second, parsed catalog LRU (50K, 5 min), bloom filters; 200K at 10K ops/s peak lag 13.6K → 10.7K |
| R75 | review round 4 | XUDT segments not reassembled; SCTP transport not implemented (TCP only); ULA joins per collector instance | fixed (E14-4); join stays per collector by design (B18) |
| R76 | review round 4 | baselineSize 4 caps SIM-hopping distinctImeis; deviceChanges12m is lifetime; dual-SIM slot swap as SAME_MODEL change | baseline now sized to the hopping threshold; rolling 12-month count and dual-SIM slot swaps fixed (E14-5) |

## B-decisions (taken while building)
| ID | Decision | Reason |
|---|---|---|
| B1 | All services Spring Boot 3.3 / Java 21, Tomcat, virtual threads | user preference; runtime cost negligible; one operating model (D20) |
| B2 | PENDING events are resolved at read time by joining the binding valid at event time, instead of re-emitting events | simpler, no extra state; APIs and campaigns always see the latest binding |
| B3 | Hot state is written to Postgres by Device Intelligence (consumer of dmc.state), not by the Detection Engine | keeps the detector a pure stream processor with no database dependency |
| B4 | Repo moved to its own repository | user request |
| B5 | Console built by Antigravity (antigrav1, Gemini 3.8) in edit-only mode against CONTRACTS.md; I run the build | user asked to use Antigravity; full auto-approve was blocked by the permission system |
| B6 | Testcontainers BOM pinned to 1.21.3 and Ryuk disabled in tests | Docker 29 (OrbStack) rejects the client API of Boot 3.3's Testcontainers; the Ryuk image could not be pulled |
| B7 | MAP inline EIR answers with lab-grade TCAP (no dialogue portion); production MAP inline on a full jSS7 stack | correct dialogue handling (AARQ/AARE, application context negotiation) belongs in a real stack; S13 is complete |
| B8 | Mirror listeners: TCP framing or kernel SCTP (`transport`), both feeding the same frame handlers | lab and DRA copy hooks are TCP; kernel SCTP only on Linux VMs (ARCHITECTURE §10) |
| B9 | Each service owns a Postgres schema and sets currentSchema in its JDBC URL | Flyway schemas were not on the runtime search_path (found while wiring the Control Center) |
| B10 | ClickHouse over its HTTP interface (JSONEachRow, gzip) instead of a JDBC driver | no driver dependency; append-mostly writes and few queries; schema owned by Device Intelligence |
| B11 | Console shape differences handled by an adapter layer in the console (src/api/adapters.ts) | keeps CONTRACTS.md the backend contract; the agy-written pages stay unchanged |
| B12 | Settings: rules.* apply live via dmc.rules; other keys stored, audited and exported per service for restart | honest "applies live / needs restart" badges; no hidden config bus |
| B13 | Lab runs services as host JVMs (small heaps, SerialGC) and infra in Docker | stays inside the 6 GB OrbStack budget; the full container set (services.yml) is for VM/server use |
| B14 | Cases open for HIGH+ events of fraud types (configurable), one open case per type and subject | RULES.md mode CASE without carrying mode on events |
| B15 | Internal service APIs require the deployment service key; only the Control Center faces users | found in review: intelligence/campaigns trusted the network |
| B16 | Triggered campaigns match events in batches (one ClickHouse query per campaign per poll) | per-event queries would not scale to busy DEVICE_CHANGE rates |
| B17 | Catalog capabilities are tri-state in analytics (NULL = unknown) and TAC gaps are filled from model specs (evidence inferred) | treating unknown as "no" made 16,665 phones look like they lack our 5G bands |
| B18 | Dialog joins (TCAP begin↔end, ULR↔ULA) stay in each collector's memory; the STP/DRA must send both directions of a dialog to one collector | a shared join store would add a network hop per message at 10K+/s; link affinity is how STP/DRA mirroring is configured anyway; misses are counted |


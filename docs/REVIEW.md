# DeviceLens DMC — Architecture review log

Independent review of ARCHITECTURE.md + SPEC.md on 2026-11-16 (before any code). Each finding,
its severity and how the design changes. Status: **Adopted** = already in the docs,
**Planned** = goes into the build contracts, **Decision needed** = waiting on the product owner.

| # | Finding | Sev | Resolution | Status |
|---|---|---|---|---|
| 1 | Rules assume 1 IMSI = 1 IMEI. Dual-SIM phones (2 IMEIs), multi-SIM users, MiFi/router data SIMs and eSIM swaps cause false DEVICE_CHANGE / SIM_HOPPING / IMEI_SHARED. MAP sends a 15-digit IMEI whose last digit is a spare (often 0), so Luhn must not be applied to it, and the same device can look like 3 different IMEIs across sources | Blocker | **Canonical key = 14-digit IMEI body** (TAC + serial); check digit and software version kept as attributes; Luhn only where the source guarantees a check digit. Rules use a **learned baseline** per IMSI (its usual set of IMEIs, co-active dual-SIM pairs) instead of "different IMEI = event". IMEI_SHARED uses TAC/population priors and known-clone lists and does **not** open fraud cases by default | Planned |
| 2 | CheckIMEI often has no IMSI (optional from MAP v3, absent before), fires only on some attaches, and some operators disable it; ADD-Info IMEISV in UL/UGL is optional | Blocker | Every observation records **completeness**; a per-source "what we really get" matrix is filled from lab captures and pilots before rules are sized. CheckIMEI is treated as IMEI(+maybe IMSI), never as a full triplet | Adopted (§2.1) |
| 3 | A jSS7 endpoint stack terminates dialogs; it is not a passive decoder. Passive taps need TCAP dialog correlation in both directions, SCCP segmentation, duplicates and out-of-order copies from STP pairs | Blocker | Passive/mirror MAP uses a **decode-only path with its own bounded TCAP correlator** (by OTID/DTID, TTL), separate from the EIR's jSS7 endpoint. Mirror via STP only where it can deliver to a sink ASP; otherwise pcap/probe feed | Adopted (§2.1) |
| 4 | DRAs do not mirror Diameter by default; TLS links cannot be tapped; Gy fields depend on the PGW; MVNOs never see the host's MAP/S6a | High | Build a **copy hook in the DRA**; probe/pcap for others; TLS links out of scope for passive. MVNO edition scope stated honestly: Gy/Gx + provisioning only, no CheckIMEI/HLR events | Adopted (§2.1); MVNO scope text Planned |
| 5 | SIM_SWAP rule is semantically wrong: after a real swap the old IMSI goes silent; swap vs recycle vs MNP vs eSIM download are ambiguous by gap alone; signalling sees the new binding only at the next attach | High | Add the **`provisioning` adapter** (HLR/HSS/BSS/SIM-inventory change feed) as the authoritative SIM-swap and recycling source; signalling corroborates. Timestamps carry uncertainty; APIs answer **"unknown"** for numbers never observed instead of "no swap" | Adopted (§2.1); rule rewrite Planned |
| 6 | Stream processing under-specified: 3× re-keying amplification, windowed distinct sets per IMEI, late/out-of-order sources, duplicate events on replay, unbounded de-dup caches, two hot stores | High | Input keyed by IMSI; IMEI and MSISDN views as separate aggregations with changelogs; **event time + allowed lateness + deterministic event IDs**; bounded sets/HyperLogLog with TTL punctuators; bounded LRU de-dup with periodic per-key heartbeat; one hot read model behind the Identity Service / lookup API so the store can change later without touching consumers | Planned |
| 7 | Inline EIR thinly specified: silence is not fail-open on every MSC; active-active behind one GT needs STP load-sharing; national CEIR / incumbent EIR; liability for wrongful blocks | High | EIR **always answers** (degraded answer = white); STP GT load-sharing + M3UA failover + multi-homing tested; role per customer = observer / pre-filter / EIR; CEIR and GSMA blacklist ingestion; **mandatory shadow mode** compared with the incumbent EIR before enforcement; p99 latency SLO with auto-bypass; separately licensed feature | Planned |
| 8 | Privacy and multi-tenancy missing; no service-to-service auth | High | **Identity Service** added (7th service): keyed-hash tokens for identifiers in ClickHouse, clear identifiers only in the identity vault, reveal by role with audit, retention per table, erasure via token key removal. **Tenant id on every observation, topic key, table and row policy from day one.** mTLS + per-service credentials between services; tenant-aware credentials for NAP | Adopted (Identity Service); rest Planned |
| 9 | OTA settings (OMA CP) mostly fail on modern phones (iOS ignores it; Android OEM-dependent, needs PIN-authenticated push); consent/DND rules; SMSC throughput; USSD push needs NI-USSD which the gateway defers | Medium | Audience analysis shows **"OTA-capable" reach** (by OS/TAC) separately; consent + opt-out + DND as a hard gate; per-tenant send rates with backpressure; USSD push depends on NI-USSD in our MAP gateway (add to its roadmap) | Planned |
| 10 | NAP: SIM Swap via operator connector fits with no NAP code change; Device Swap / Number Recycling / Device Identifier need NAP code, scopes, purposes, consent and CDR codes (cross-team) | Medium | v1 ships **SIM Swap via connector**; the three new products are a NAP roadmap item with its own schedule. Device Data API answers in a few ms from the Identity/hot store (never ClickHouse) | Adopted (plan) |

## Other gaps adopted

- **Roaming**: tag inbound/outbound roamers (foreign VLR/MME, Visited-PLMN-Id); never fire SIM_SWAP on roamers without home-side evidence.
- **5G NSA**: shows as LTE; NR capability from catalog / UE capability info; 5G SA PEI may be IMEISV or MAC.
- **Replay / shadow**: reprocess `dmc.obs.raw` with new rules into a shadow output before a rule change goes live; rule changes audited.
- **Schema evolution**: Protobuf schema registry and compatibility rules.
- **Raw retention sizing**: 7 days of raw at 50k msg/s ≈ 1 TB — raw retention is configurable (lab 24 h).
- **Lab realism**: simulators cannot reveal decode/correlation problems; we need anonymised real captures from one MNO and one MVNO pilot before freezing rules, plus chaos tests (out-of-order, duplicated, truncated, multi-homed).
- **Bottlenecks at MNO scale** are the TCAP correlator (shard by dialog id), re-key amplification and RocksDB compaction — not Kafka.

## Product-owner direction (2026-11-16): build for every customer, not one

The platform supports every option below; each deployment selects its own through configuration
and licensing. No design choice is tied to a single customer.

| Question | Platform answer (all supported, chosen per deployment) |
|---|---|
| Which sources? | All v1 adapters ship: mirrored and passive MAP (decode-only + TCAP correlator), Diameter via DRA copy hook or probe, OCS Gy feed, files, probes, provisioning feeds. A deployment enables what its network can give. |
| EIR role | Per deployment and per site: **observer** (no answers), **pre-filter** (answers only for listed devices, forwards the rest to the incumbent EIR) or **full EIR**. Every role starts in shadow mode. Blocking is a separately licensed feature; liability is set in the customer contract, not in code. |
| SIM Swap data | Both: provisioning/BSS feed as the authoritative source when available; otherwise signalling-derived "SIM change" with an explicit confidence level and detection-time uncertainty. The API states which kind of answer it gives. |
| Multi-tenancy | Built in from v1: tenant id on every observation, topic key, table and row policy. A single-operator install is simply one tenant. |
| Data protection | Tokenised identifiers in analytics by default (strictest setting); retention per table and on-shore deployment are configuration. Deployable fully on-premises; no cloud dependency. |
| NAP products | SIM Swap via operator connector in v1 (configuration only). Device Swap, Number Recycling and Device Identifier are specified by us and delivered on NAP's roadmap — **owner to be named** (only remaining open item). |

# DeviceLens — Deployment Model and Sizing (30 M active subscribers / day)

Status: **v1.0 sizing model** (2026-11-17). Volumes are engineering estimates from typical signalling
patterns; the lab load tests in PERFORMANCE.md confirm the per-instance rates, and a full-size test on
production-class hardware is the remaining confirmation.

## 1. Deployment model: VM-first, Kubernetes optional

SS7 over SCTP needs kernel SCTP, multi-homing across two networks, fixed IP addresses and fixed
point codes. Most Kubernetes networks handle this badly, so **the signalling edge always runs on
VMs (or bare metal)**. Everything else runs on VMs by default and on Kubernetes where the operator
already has it. The same release artifact serves both: OCI images run with Podman/systemd on VMs
(installed by Ansible roles), or with Helm on Kubernetes.

| Tier | Services | Where | State | HA model |
|---|---|---|---|---|
| **Signalling edge — SS7** | Signal Collector (MAP adapter), EIR Gateway (MAP) | **VMs only**, kernel SCTP (lksctp), two NICs for multi-homing, static IPs, own point code per VM | none persistent (TCAP correlator in memory, seconds) | active-active ASPs in an M3UA load-share AS; STP load-shares by SLS / GT translation |
| **Signalling edge — Diameter** | Signal Collector (Diameter adapter), EIR Gateway (S13) | VMs by default; Kubernetes possible with TCP transport behind the DRA | none persistent | DRA peer redundancy (DRA cluster distributes and fails over) |
| **Feeds edge** | OCS feed, files, provisioning, probe adapters | VM or Kubernetes | none | any instance takes any feed |
| **Stream backbone** | Kafka | VMs (or Strimzi on Kubernetes) | yes | 3+ brokers, replication factor 3, rack/zone aware |
| **Detection** | Detection Engine | VMs with local NVMe (or StatefulSet) | RocksDB, rebuilt from changelogs | standby replicas; static membership |
| **Identity** | Identity Service + Postgres | VMs (or Kubernetes + CloudNativePG) | Postgres | primary + synchronous replica |
| **Analytics** | ClickHouse | VMs with NVMe (or Altinity operator) | yes | replicated tables, 3 nodes |
| **Product services** | Device Intelligence, Campaign Engine, Control Center | VMs behind a load balancer, or Kubernetes Deployments | none (Postgres / ClickHouse / Kafka) | 2+ instances each |

Kubernetes is never required. A full deployment is: two edge VMs per signalling site plus a
central group of VMs.

## 2. Volume model for 30 M active subscribers

| Source (per active subscriber per day, typical) | Messages / sub / day | Daily total | Average / s | Peak / s (×2.5) |
|---|---|---|---|---|
| MAP mobility (UL / UGL / periodic LU, ISD, CheckIMEI where enabled) | 30 | 0.9 B | 10,400 | 26,000 |
| MAP SMS / call routing (SRI-SM, SRI, MO/MT-FSM), CAP | 40 | 1.2 B | 13,900 | 35,000 |
| Diameter S6a / S13 | 15 | 0.45 B | 5,200 | 13,000 |
| Diameter Gx / Gy, OCS feed (CCR-I/U/T) | 60 | 1.8 B | 20,800 | 52,000 |
| **Total decoded at the edge** | **~145** | **~4.4 B** | **~50,000** | **~125,000** |

Each message is decoded, but most carry a triplet the platform already knows.

**Edge de-duplication** forwards an observation only when the triplet or context changes, or when the
per-subscriber heartbeat (default 6 h, configurable) is due:

| After the edge | Daily | Average / s | Notes |
|---|---|---|---|
| Heartbeats (30 M × 4) | 120 M | ~1,400 | keeps last-seen and windows correct |
| Real changes (device, SIM, number, RAT, location area) | ~30–60 M | ~350–700 | location-area changes dominate |
| Identity bindings (new or reconfirmed) | ~30 M | ~350 | most are reconfirmations, collapsed per day |
| **Into the Detection Engine** | **~200 M** | **~2,500 avg, ~6,000 peak** | ≈ 95 % reduction at the edge |
| Detection events (device changes, SIM changes, fraud) | ~0.5–1 M | ~10 | what campaigns and fraud act on |

## 3. Sizing (starting point, to be confirmed in P9)

| Tier | Count | Each | Basis |
|---|---|---|---|
| SS7 Signal Collector VMs | 2 per STP pair (≥ 4 total) | 16 vCPU, 16 GB, 2 NICs | MAP/TCAP decode ~20–25 k msg/s per 8 cores; ~60 k peak MAP |
| Diameter Signal Collector VMs | 2–4 | 8 vCPU, 16 GB | ~65 k peak Diameter incl. Gy |
| EIR Gateway VMs | 2 per site | 4 vCPU, 8 GB | CheckIMEI/S13 answers from memory; p99 < 10 ms target |
| Kafka brokers | 3 (5 for headroom) | 8 vCPU, 32 GB, 2 TB NVMe | post-dedup traffic is small (~2 MB/s); raw replay topic 24 h |
| Detection Engine | 6 (48 partitions) | 8 vCPU, 32 GB, 500 GB NVMe | state ≈ 40 GB total (below) spread over 6 |
| Identity Service + Postgres | 2 app + primary/replica DB | DB 16 vCPU, 64 GB, 1 TB NVMe | ~60 M bindings (incl. inactive), ~15 GB + indexes |
| ClickHouse | 3 | 16 vCPU, 64 GB, 4 TB NVMe | daily device snapshot 30 M rows ≈ 2 GB/day compressed; events small |
| Product services | 2 each | 4 vCPU, 8 GB | stateless |

**Detection state estimate:** ~60 M IMSIs × ~300 B (triplet, baseline, windows) ≈ 18 GB; IMEI index
~60 M × ~150 B ≈ 9 GB; MSISDN index ~45 M × ~150 B ≈ 7 GB; plus overhead ≈ **40 GB**, on NVMe in
RocksDB, not in heap.

## 4. Bottlenecks and how the design removes them

| Bottleneck | Why | Design answer |
|---|---|---|
| **Decode CPU at the edge** (~125 k msg/s peak) | TCAP/MAP and Diameter decoding is CPU-bound | scale collector VMs per link set; decode-only path (no stack termination) for mirrored traffic; zero-copy buffers |
| **TCAP dialog correlation** (UL ↔ ISD) | both directions of a dialog must meet | STP mirrors both directions of a link to the same collector; if they split, collectors route by dialog-id hash to a correlator partition; correlator state lives seconds (~600 k entries ≈ 120 MB) |
| **SCTP in clusters** | kernel SCTP, multi-homing, fixed IPs | SS7 edge on VMs only (§1) |
| **Kafka volume** | raw rate is high | de-dup at the edge (≈ 95 % reduction); raw replay topic optional and short-retained |
| **Re-keying for IMEI and MSISDN views** | three keyed views would triple traffic | only **changes** and **new (IMEI, IMSI) pairs within a window** are re-keyed, not raw observations — tens of messages per second, not thousands |
| **Hot partitions** | uneven keys | IMSI hashing spreads evenly; IMEI view guards against one shared test IMEI with caps |
| **State rebuild after failure** | 40 GB of RocksDB | standby replicas take over in seconds; changelog restore only for lost disks |
| **Postgres write load** | 30 M subscribers | writes on change only (~1–2 k/s batched); segment scans run in ClickHouse, not Postgres |
| **Campaign blasts** | SMSC throughput | per-tenant rate caps with backpressure; a 2 M-subscriber campaign at 1,000 msg/s takes ~35 min by design |
| **HLR/HSS lookups** | must not load the operator | only for pending bindings, hard per-tenant cap, quiet hours |
| **EIR latency** | in the attach path | answers from memory; auto-bypass on budget breach; fail open |

## 5. Multi-site

Each signalling site has its own SS7/Diameter edge VMs next to its STP and DRA, plus a local Kafka
(or a local buffer) so a WAN cut loses nothing; site topics replicate to the central cluster
(MirrorMaker 2). Detection, identity, analytics and product services run centrally; the EIR policy
is replicated to every site so each EIR answers locally.

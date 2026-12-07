# Running DeviceLens

## 1. Local lab (laptop)

Infrastructure (Redpanda, Postgres, ClickHouse, Prometheus, Grafana) runs in Docker; the nine Java
services run on the host with small heaps, which keeps the Docker VM inside a 6 GB budget.

```bash
deploy/lab/lab.sh up        # builds if needed, starts infra and services, waits for health
deploy/lab/lab.sh seed      # imports the lab device catalog (~276K TACs) and models, adds sample EIR lists
deploy/lab/lab.sh load 50000 3000 300 kafka     # 50K subscribers, 3,000 operations/s for 5 minutes
deploy/lab/lab.sh status
deploy/lab/lab.sh down      # stops everything (data kept); `wipe` also deletes the data
```

| What | Where |
|---|---|
| Console | http://localhost:8470 (lab users and passwords: `deploy/lab/lab.env.example`) |
| Grafana | http://localhost:13000 → DeviceLens → Platform, Lab load |
| Prometheus | http://localhost:19090 |
| SMSC simulator messages | http://localhost:8495/smsc/messages |
| Lab generator status | http://localhost:8490/lab/status |

Settings live in `deploy/lab/lab.env.example`; copy it to `deploy/lab/lab.env` to change them.

### Feeds the generator can drive

`load N RATE SECONDS FEEDS`, with FEEDS a comma list:

| Feed | Path through the platform |
|---|---|
| `kafka` | observations straight onto `dmc.obs.raw` (load tests: skips the collector) |
| `http` | collector HTTP feed (`/ingest/observations`), as probes and partner systems send |
| `diameter` | S6a ULR/ULA and Gy CCR bytes to the collector's Diameter mirror port, as a DRA copy hook would |
| `m3ua` | MAP UL/UGL+ISD, SRI-SM and CheckIMEI as M3UA DATA to the collector's mirror port, as an STP copy would |
| `eir` | S13 ECRs to the EIR Gateway, measuring answer latency |

The population includes planted actors (SIM hoppers, a SIM box, stolen IoT SIMs, cloned IMEIs), plus
upgrades, SIM swaps and number recycling, so every rule has something to find.

### Demo path

1. Sign in as the admin; Overview shows the active base, 5G readiness and events today.
2. Investigate any number from `curl localhost:8490/lab/sample`: binding, device, timeline, risk.
3. Detect → Cases: SIM box and SIM hopping cases opened from the planted actors.
4. Engage → Segments: "5G-ready on our bands, not on 5G"; Campaigns: create, approve as a second
   user (maker-checker), start; deliveries and receipts come back from the SMSC simulator.
5. Configure → Detection rules: change the SIM-hopping threshold, backtest, save (applies live).

## 2. Containers (one host or VM)

```bash
mvn install -DskipTests && (cd console && npm ci && npm run build)
docker compose -f deploy/compose/infra.yml -f deploy/compose/services.yml up -d --build
```

## 3. Production shape

VM-first for the signalling edge (Signal Collector MAP/Diameter listeners, EIR Gateway) with kernel
SCTP; the rest runs as containers or on Kubernetes (Deployments; the Detection Engine as a
StatefulSet for its RocksDB state). Sizing for 30–50M subscribers: [SIZING.md](SIZING.md).

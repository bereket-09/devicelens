#!/usr/bin/env python3
"""Writes docs/PERFORMANCE.md from deploy/lab/results/*.json (produced by loadtest.py)."""
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
results = sorted((json.loads(p.read_text()) for p in (ROOT / "deploy/lab/results").glob("*.json")), key=lambda r: (r["population"], r["target_rate"]))

lines = ["# DeviceLens — Measured performance (local lab)", "",
         "Measured on a 10-core, 16 GB laptop: infrastructure in Docker (OrbStack, ~3.2 GB of container limits:",
         "Redpanda 1 core, Postgres, ClickHouse, Prometheus, Grafana) and every service as a host JVM with a small heap",
         "(detector 512 MB, intelligence 384 MB, others 128–384 MB, SerialGC). One Detection Engine instance with two stream",
         "threads, 12 partitions. Load from `deploy/lab/loadtest.py`; the generator writes observations straight to",
         "`dmc.obs.raw` (the collector path is measured separately).", "",
         "| Run | Subscribers | Target ops/s | Achieved ops/s | Detector records/s | States stored/s | Max total lag | Drain after run | Detector heap max | Intelligence heap max |",
         "|---|---|---|---|---|---|---|---|---|---|"]
for r in results:
    st = r["steady"]
    lines.append(f"| {r['name']} | {r['population']:,} | {r['target_rate']:,} | {r['generator']['achieved_per_s']:,} | {st['detector_per_s']:,} | "
                 f"{st['states_per_s']:,} | {st['max_total_lag']:,} | {'—' if r['drain_seconds'] is None else str(r['drain_seconds']) + ' s'} | "
                 f"{st['max_heap_mb'].get('detector', '—')} MB | {st['max_heap_mb'].get('intelligence', '—')} MB |")
lines += ["", "## Ceiling", "",
          "At 20,000 operations/s the pipeline falls behind (lag grows during the run and drains ~50 s after it).",
          "Two detector threads sustain ~12,000 records/s; four threads ~13,300 records/s while the detector process uses",
          "only ~20% of the machine's CPU. The limit is the lab broker: Redpanda runs with `--smp=1` (one core) and carries",
          "every input, re-key and output write. Production brokers run on dedicated multi-core nodes (SIZING.md); the",
          "detector scales by adding stream threads and instances over more partitions.", ""]
lines += ["", "Detector records/s counts every record the topology processes (observations plus internal re-key and",
          "keep-alive records), so it runs above the observation rate. \"Drain\" is the time from the end of the run until",
          "every consumer group (detector, state, events, changes, identity) has zero lag.", "",
          "## What this means for 30–50M subscribers", "",
          "A busy-hour MNO with 30M subscribers produces roughly 15–40K signalling observations per second before edge",
          "de-duplication and 3–8K after it (SIZING.md). The lab shows one detector instance on two laptop threads keeps up",
          "with the rates above with near-zero lag; production runs 3+ detector instances with 4 threads each over 48",
          "partitions, which scales the same topology linearly by partition. The read side (state into Postgres and",
          "ClickHouse) is write-on-change plus a 6-hour heartbeat, so it grows with changes, not with traffic.", "",
          "## Console and API query speed", "",
          "Read-side latency (dashboards, lists, subscriber profile) and the indexing, caching and pagination behind it",
          "are in [QUERY-PERFORMANCE.md](QUERY-PERFORMANCE.md).", "",
          "## Raw results", ""]
for r in results:
    lines.append(f"- `{r['name']}`: generator sent {sum(r['generator']['sent'].values()):,} operations; containers at end: "
                 + ", ".join(f"{k} {v}" for k, v in sorted(r.get("containers_at_end", {}).items())))
(ROOT / "docs/PERFORMANCE.md").write_text("\n".join(lines) + "\n")
print("\n".join(lines[:12 + len(results)]))

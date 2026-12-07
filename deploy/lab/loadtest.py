#!/usr/bin/env python3
"""DeviceLens lab load test.

Starts a generator run, samples the pipeline every 10 s (generator rate, detector rate, consumer-group
lag from Redpanda, CPU and heap per service from Prometheus, container memory), then waits for every
consumer group to drain and records how long that took. Results go to deploy/lab/results/<name>.json
and a summary line is printed (PERFORMANCE.md is written from these files).

  deploy/lab/loadtest.py --population 100000 --rate 6000 --seconds 300 --feeds kafka --name 100k
"""
import argparse
import json
import subprocess
import time
import urllib.parse
import urllib.request
from pathlib import Path

PROM = "http://localhost:19090/api/v1/query"
GROUPS = ["devicelens-detector", "devicelens-intelligence-state", "devicelens-intelligence-events", "devicelens-intelligence-changes",
          "devicelens-identity-bindings"]


def http(url, body=None):
    req = urllib.request.Request(url, data=json.dumps(body).encode() if body is not None else None,
                                 headers={"Content-Type": "application/json"}, method="POST" if body is not None else "GET")
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.loads(r.read())


def prom(q):
    try:
        res = http(PROM + "?query=" + urllib.parse.quote(q))["data"]["result"]
        return {tuple(sorted(x["metric"].items())): float(x["value"][1]) for x in res}
    except Exception:
        return {}


def prom_sum(q):
    return sum(prom(q).values())


def prom_by(q, label):
    return {dict(k).get(label, "?"): v for k, v in prom(q).items()}


def lag():
    out = {}
    for g in GROUPS:
        try:
            txt = subprocess.run(["docker", "exec", "dl-redpanda", "rpk", "group", "describe", g], capture_output=True, text=True, timeout=20).stdout
            for line in txt.splitlines():
                if line.startswith("TOTAL-LAG"):
                    out[g] = int(line.split()[1])
        except Exception:
            out[g] = -1
    return out


def containers():
    txt = subprocess.run(["docker", "stats", "--no-stream", "--format", "{{.Name}} {{.MemUsage}} {{.CPUPerc}}"], capture_output=True, text=True).stdout
    return {l.split()[0]: " ".join(l.split()[1:]) for l in txt.splitlines() if l.startswith("dl-")}


def sample(t0):
    return {
        "t": round(time.time() - t0),
        "generated_per_s": round(prom_sum("sum(rate(devicelens_labgen_operations_total[30s]))")),
        "detector_per_s": round(prom_sum("sum(kafka_stream_thread_process_rate)")),
        "states_per_s": round(prom_sum("sum(rate(intelligence_states_ingested_total[30s]))")),
        "events_per_s": round(prom_sum("sum(rate(intelligence_events_ingested_total[30s]))")),
        "lag": lag(),
        "cpu": {k: round(v, 2) for k, v in prom_by('sum by (service) (process_cpu_usage{run="host"})', "service").items()},
        "heap_mb": {k: round(v / 1048576) for k, v in prom_by('sum by (service) (jvm_memory_used_bytes{area="heap",run="host"})', "service").items()},
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--population", type=int, default=50000)
    ap.add_argument("--rate", type=int, default=3000)
    ap.add_argument("--seconds", type=int, default=300)
    ap.add_argument("--feeds", default="kafka")
    ap.add_argument("--name", default=None)
    a = ap.parse_args()
    name = a.name or f"{a.population // 1000}k-{a.rate}"
    out = Path(__file__).parent / "results"
    out.mkdir(exist_ok=True)
    start = http("http://localhost:8490/lab/run", {"population": a.population, "ratePerSec": a.rate, "durationSec": a.seconds,
                                                    "feeds": a.feeds.split(",")})
    t0 = time.time()
    samples = []
    while True:
        time.sleep(10)
        s = sample(t0)
        samples.append(s)
        print(json.dumps({k: s[k] for k in ("t", "generated_per_s", "detector_per_s", "states_per_s")} | {"lag": sum(v for v in s["lag"].values() if v > 0)}), flush=True)
        if not http("http://localhost:8490/lab/status")["running"]:
            break
    gen = http("http://localhost:8490/lab/status")
    run_end = time.time()
    drained_at = None
    while time.time() - run_end < 900:
        l = lag()
        if all(v == 0 for v in l.values()):
            drained_at = time.time()
            break
        time.sleep(5)
    steady = [s for s in samples if s["t"] > 30 and s["generated_per_s"] > 0]
    result = {
        "name": name, "population": a.population, "target_rate": a.rate, "seconds": a.seconds, "feeds": a.feeds,
        "generator": {"sent": gen["sent"], "achieved_per_s": gen["achievedPerSec"]},
        "steady": {
            "generated_per_s": round(sum(s["generated_per_s"] for s in steady) / max(1, len(steady))),
            "detector_per_s": round(sum(s["detector_per_s"] for s in steady) / max(1, len(steady))),
            "states_per_s": round(sum(s["states_per_s"] for s in steady) / max(1, len(steady))),
            "max_total_lag": max((sum(v for v in s["lag"].values() if v > 0) for s in samples), default=0),
            "max_cpu": {k: max(s["cpu"].get(k, 0) for s in samples) for k in samples[-1]["cpu"]},
            "max_heap_mb": {k: max(s["heap_mb"].get(k, 0) for s in samples) for k in samples[-1]["heap_mb"]},
        },
        "drain_seconds": None if drained_at is None else round(drained_at - run_end),
        "containers_at_end": containers(),
        "samples": samples,
        "start": start.get("startedAt"),
    }
    (out / f"{name}.json").write_text(json.dumps(result, indent=1))
    print(json.dumps({k: result[k] for k in ("name", "generator", "drain_seconds")} | {"steady": {k: v for k, v in result["steady"].items() if k != "max_cpu"}}, indent=1))


if __name__ == "__main__":
    main()

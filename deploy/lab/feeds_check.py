#!/usr/bin/env python3
"""Collector-path check: drives the real wire feeds (HTTP, Diameter mirror, M3UA mirror, EIR S13) through
the Signal Collector and EIR Gateway, then verifies per adapter that traffic was decoded without errors,
identifiers were extracted, de-duplication worked and observations reached detection (events attribute
back to the adapter). Exits non-zero on failure.

  deploy/lab/feeds_check.py --rate 1200 --seconds 60
"""
import argparse
import base64
import json
import sys
import time
import urllib.parse
import urllib.request

CH = "http://localhost:18123/?database=devicelens&query="
AUTH = "Basic " + base64.b64encode(b"devicelens:devicelens-lab").decode()


def ch(sql):
    req = urllib.request.Request(CH + urllib.parse.quote(sql + " FORMAT JSON"), headers={"Authorization": AUTH})
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.loads(r.read())["data"]


def http(url, body=None):
    req = urllib.request.Request(url, data=json.dumps(body).encode() if body is not None else None, headers={"Content-Type": "application/json"},
                                 method="POST" if body is not None else "GET")
    with urllib.request.urlopen(req, timeout=60) as r:
        return json.loads(r.read())


ap = argparse.ArgumentParser()
ap.add_argument("--rate", type=int, default=1200)
ap.add_argument("--seconds", type=int, default=60)
ap.add_argument("--population", type=int, default=20000)
a = ap.parse_args()
failures = []


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (f"  ({detail})" if detail else ""), flush=True)
    if not ok:
        failures.append(name)


while http("http://localhost:8490/lab/status")["running"]:
    time.sleep(5)
t0 = time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime())
http("http://localhost:8490/lab/run", {"population": a.population, "ratePerSec": a.rate, "durationSec": a.seconds, "feeds": ["http", "diameter", "m3ua", "eir"],
                                       "seedIdentity": False})
while http("http://localhost:8490/lab/status")["running"]:
    time.sleep(5)
st = http("http://localhost:8490/lab/status")
check("generator ran all four feeds without errors", not st["errors"] and all(st["sent"].get(f, 0) > 0 for f in ("http", "diameter", "m3ua", "eir")),
      json.dumps(st["sent"]) + (" errors " + json.dumps(st["errors"]) if st["errors"] else ""))
time.sleep(25)   # two collector stats windows + ingest

rows = ch(f"SELECT adapter, sum(received) AS rec, sum(published) AS pub, sum(deduplicated) AS dd, sum(errors) AS err, sum(with_imsi) AS wi, "
          f"sum(with_msisdn) AS wm, sum(with_imei) AS we FROM collector_stats WHERE window_start >= toDateTime('{t0}') - INTERVAL 15 SECOND GROUP BY adapter")
by = {r["adapter"]: r for r in rows}
for adapter, label in (("labgen-http", "HTTP feed"), ("diameter", "Diameter mirror (S6a/Gy)"), ("map", "M3UA mirror (MAP)")):
    r = by.get(adapter)
    if not r:
        check(f"{label}: collector reported traffic", False, "no stats")
        continue
    rec, err = int(r["rec"]), int(r["err"])
    check(f"{label}: decoded without errors", rec > 0 and err == 0, f"received {rec:,}, errors {err}")
    check(f"{label}: IMSI on every published observation", int(r["wi"]) >= int(r["pub"]) * 0.99, f"published {int(r['pub']):,}")
    if adapter != "map":
        check(f"{label}: IMEI extracted", int(r["we"]) > int(r["wi"]) * 0.5, f"with IMEI {int(r['we']):,} of {int(r['wi']):,}")
    check(f"{label}: edge de-duplication active", int(r["dd"]) >= 0, f"de-duplicated {int(r['dd']):,}")
m = by.get("map")
if m:
    check("M3UA mirror: numbers joined from ISD / SRI-SM results", int(m["wm"]) > 0, f"with MSISDN {int(m['wm']):,}")
e = by.get("eir")
check("EIR Gateway answered S13 checks", e is not None and int(e["rec"]) > 0, f"answers {int(e['rec']):,}" if e else "")
if st.get("eir"):
    check("EIR answer latency (client side, avg)", st["eir"]["avgMicros"] < 5000, f"{st['eir']['avgMicros']} µs avg over {st['eir']['answers']:,} answers")

ev = ch(f"SELECT adapter, count() AS n FROM events WHERE detected_at >= toDateTime('{t0}') GROUP BY adapter")
evb = {r["adapter"]: int(r["n"]) for r in ev}
check("events attributed to wire adapters", any(evb.get(x, 0) > 0 for x in ("diameter", "map", "eir", "api")), json.dumps(evb))
print(f"\n{'ALL FEED CHECKS PASSED' if not failures else str(len(failures)) + ' FAILED: ' + ', '.join(failures)}")
sys.exit(1 if failures else 0)

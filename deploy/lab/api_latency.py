#!/usr/bin/env python3
"""Console API latency: first call (cold) and median of three repeats (warm) per endpoint.

  deploy/lab/api_latency.py                       # the default set (dashboards, lists, profile, search)
  deploy/lab/api_latency.py /subscribers?size=50  # specific paths under /api/v1

Logs in with the lab admin user from lab.env.example (override with DL_USER / DL_PASSWORD). Lab only.
"""
import json, os, time, urllib.request, sys, statistics
B = "http://localhost:8470/api/v1"
def call(path, body=None, tok=None):
    req = urllib.request.Request(B + path, data=json.dumps(body).encode() if body is not None else None,
        headers={"Content-Type": "application/json", **({"Authorization": "Bearer " + tok} if tok else {})}, method="POST" if body is not None else "GET")
    t = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=120) as r:
            data = r.read(); code = r.status
    except urllib.error.HTTPError as e:
        data = e.read(); code = e.code
    return code, (time.perf_counter() - t) * 1000, data
_, _, d = call("/auth/login", {"username": os.environ.get("DL_USER", "admin"), "password": os.environ.get("DL_PASSWORD", "devicelens-lab-admin")})
tok = json.loads(d)["token"]
_, _, d = call("/events?size=5", tok=tok)
ev = json.loads(d); items = ev.get("items", ev) if isinstance(ev, dict) else ev
imsi = items[0]["imsi"] if items else "001010000000001"
paths = sys.argv[1:] or ["/insights/overview", "/insights/landscape", "/insights/readiness", "/insights/trends?days=30", "/insights/data-quality",
    "/events?size=50", "/cases", "/eir/lists?size=500", "/eir/status", "/catalog?size=50", f"/subscribers/{imsi}",
    f"/subscribers/{imsi}/timeline", f"/subscribers/{imsi}/activity?days=30", f"/subscribers/{imsi}/related", "/search?q=9999110",
    "/reports", "/subscribers?size=50"]
print(f"{'endpoint':55} {'code':>4} {'cold ms':>9} {'warm ms':>9}")
for p in paths:
    c, cold, _ = call(p, tok=tok)
    warm = statistics.median([call(p, tok=tok)[1] for _ in range(3)])
    print(f"{p[:55]:55} {c:>4} {cold:>9.0f} {warm:>9.0f}")

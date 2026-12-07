#!/usr/bin/env python3
"""Writes docs/REPORTS.md from the running platform's report catalog (GET /api/v1/reports)."""
import json, re, urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ENV = ROOT / "deploy/lab/lab.env"
ENV = ENV if ENV.exists() else ROOT / "deploy/lab/lab.env.example"
env = dict(re.findall(r'^([A-Z_]+)="?(.*?)"?$', ENV.read_text(), re.M))
admin = next(u for u in env["DEVICELENS_SEED_USERS"].split(";") if u.startswith("admin:"))
BASE = "http://localhost:8470/api/v1"

def req(method, path, body=None, token=None):
    r = urllib.request.Request(BASE + path, method=method, data=json.dumps(body).encode() if body else None,
                               headers={"Content-Type": "application/json", **({"Authorization": "Bearer " + token} if token else {})})
    return json.load(urllib.request.urlopen(r, timeout=30))

token = req("POST", "/auth/login", {"username": "admin", "password": admin.rsplit(":", 1)[1]})["token"]
defs = req("GET", "/reports", token=token)
pii = {"sim-swap-log", "sim-box-candidates", "top-offenders", "number-recycling"}
lines = ["# DeviceLens — Report library", "",
         f"{len(defs)} built-in reports plus the custom report builder (any dimension × metric over the active base).",
         "Every report runs on demand (Insights → Reports), can be scheduled daily or weekly (CSV or HTML delivered to a webhook),",
         "and is available over the API (`POST /api/v1/reports/{id}/run`). Reports marked **restricted**",
         "show subscriber identifiers: they need the `fraud` or `admin` role, IMEIs are masked without",
         "`identity:reveal`, and a schedule that sends them outside the platform needs `identity:reveal`.", "",
         "This file is generated from the running catalog by `deploy/lab/reports_doc.py`.", ""]
by = {}
for d in defs:
    by.setdefault(d["category"], []).append(d)
for cat, ds in by.items():
    lines += [f"## {cat}", "", "| Report | What it answers | For | Parameters | Columns |", "|---|---|---|---|---|"]
    for d in ds:
        params = ", ".join(p["label"] for p in d.get("params", [])) or "—"
        cols = ", ".join(c["label"] for c in d.get("columns", []))
        name = f"**{d['title']}**<br>`{d['id']}`" + (" (restricted)" if d["id"] in pii else "")
        lines.append(f"| {name} | {d['description']} | {d.get('audience', '')} | {params} | {cols} |")
    lines.append("")
(ROOT / "docs/REPORTS.md").write_text("\n".join(lines))
print(f"{len(defs)} reports in {len(by)} categories")

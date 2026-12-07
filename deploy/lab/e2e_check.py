#!/usr/bin/env python3
"""End-to-end acceptance check against a running lab (deploy/lab/lab.sh up + a load run).

Exercises the product through the Control Center gateway as real users: sign-in per role, subscriber
investigation, catalog, insights, reports, rules (change + backtest), EIR lists, Device Data API, a
full SMS campaign with maker-checker approval and delivery receipts, role enforcement and the audit.
Prints one line per check and exits non-zero on any failure.
"""
import json
import re
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

BASE = "http://localhost:8470/api/v1"
ENV = Path(__file__).parent / "lab.env"
ENV = ENV if ENV.exists() else Path(__file__).parent / "lab.env.example"
env = dict(re.findall(r'^([A-Z_]+)="?(.*?)"?$', ENV.read_text(), re.M))
users = {u.split(":")[0]: u.rsplit(":", 1)[1] for u in env["DEVICELENS_SEED_USERS"].split(";")}
failures = []


def call(method, path, token=None, body=None, headers=None, raw=False, base=BASE):
    h = {"Content-Type": "application/json"} | (headers or {})
    if token:
        h["Authorization"] = "Bearer " + token
    req = urllib.request.Request(base + path, data=json.dumps(body).encode() if body is not None else None, headers=h, method=method)
    try:
        with urllib.request.urlopen(req, timeout=120) as r:
            data = r.read()
            return r.status, (data if raw else json.loads(data or b"null"))
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read() or b"null")
        except Exception:
            return e.code, None


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (f"  ({detail})" if detail else ""), flush=True)
    if not ok:
        failures.append(name)


def login(u):
    s, r = call("POST", "/auth/login", body={"username": u, "password": users[u]})
    check(f"sign-in {u}", s == 200 and "token" in r)
    return r["token"]


admin, fraud, marketing, viewer = (login(u) for u in ("admin", "fraud", "marketing", "viewer"))
s, page = call("GET", "/", raw=True, base="http://localhost:8470")
check("console served at /", s == 200 and b"DeviceLens" in page)
s, r = call("POST", "/auth/login", body={"username": "admin", "password": "wrong"})
check("wrong password refused", s == 401)
s, _ = call("GET", "/insights/overview")
check("API needs a session", s == 401)

# --- overview and investigation --------------------------------------------------------------
s, ov = call("GET", "/insights/overview", admin)
check("overview", s == 200 and ov["subscribers"] > 0, f"{ov.get('subscribers')} subscribers, {ov.get('openCases')} open cases")
s, sample = call("GET", "/lab/sample", base="http://localhost:8490")
sub = sample[0]
s, v = call("GET", f"/subscribers/{sub['msisdn']}", viewer)
check("subscriber by MSISDN", s == 200 and v["imsi"] == sub["imsi"], f"binding {v.get('bindingState')}, device {(v.get('device') or {}).get('name')}")
check("IMEI masked for viewer", s == 200 and (v.get("imei") or "").find("••") > 0)
s, v2 = call("GET", f"/subscribers/{sub['imsi']}", admin)
check("IMEI visible with reveal role", s == 200 and "••" not in (v2.get("imei") or ""))
s, tl = call("GET", f"/subscribers/{sub['imsi']}/timeline", viewer)
check("timeline", s == 200 and isinstance(tl, list), f"{len(tl or [])} items")
s, act = call("GET", f"/subscribers/{sub['imsi']}/activity?days=30", viewer)
check("activity", s == 200 and "ratMix" in act)
s, rel = call("GET", f"/subscribers/{sub['imsi']}/related", viewer)
check("related SIMs/devices", s == 200 and "devicesForSim" in rel)
s, sr = call("GET", "/search?q=galaxy", viewer)
check("search models", s == 200 and len(sr["models"]) > 0, f"{len(sr.get('models', []))} models")
s, cat = call("GET", "/catalog?q=iphone&size=5", viewer)
check("catalog search", s == 200 and cat["total"] > 0, f"{cat.get('total')} TACs")
if cat.get("items") and cat["items"][0].get("modelId"):
    s, m = call("GET", "/devices/models/" + cat["items"][0]["modelId"], viewer)
    check("model page", s == 200 and "network" in m, f"{m.get('name')}: {m.get('network', {}).get('subscribers')} subscribers")
for p in ("landscape", "readiness", "trends?days=7", "data-quality"):
    s, _ = call("GET", "/insights/" + p, viewer)
    check("insights " + p.split("?")[0], s == 200)

# --- events, cases, reports ------------------------------------------------------------------
s, ev = call("GET", "/events?type=SIM_SWAP&size=5", fraud)
check("events filter", s == 200 and ev["total"] >= 0, f"{ev.get('total')} SIM swaps")
s, cases = call("GET", "/cases?status=OPEN&size=5", fraud)
check("open cases", s == 200 and cases["total"] > 0, f"{cases.get('total')} open")
if cases.get("items"):
    cid = cases["items"][0]["id"]
    s, c = call("PATCH", f"/cases/{cid}", fraud, {"status": "INVESTIGATING", "assignee": "fraud", "note": "e2e check"})
    check("case workflow", s == 200 and c["status"] == "INVESTIGATING")
s, lib = call("GET", "/reports", viewer)
check("report library", s == 200 and len(lib) >= 15, f"{len(lib)} reports")
s, rep = call("POST", "/reports/sim-swap-log/run", fraud, {"params": {"days": 7}})
check("run report", s == 200 and "rows" in rep, f"{len(rep.get('rows', []))} rows in {rep.get('tookMs')} ms")
if rep.get("runId"):
    s, csv = call("GET", f"/reports/runs/{rep['runId']}?format=csv", fraud, raw=True)
    check("report CSV", s == 200 and csv.decode("utf-8-sig").startswith("Time,"))
s, _ = call("POST", "/reports/sim-box-candidates/run", viewer, {"params": {"days": 7}})
check("identifier reports need the fraud role", s == 403)
s, sb = call("POST", "/reports/sim-box-candidates/run", fraud, {"params": {"days": 7}})
check("IMEIs masked in reports without reveal", s == 200 and all("••" in str(r.get("imei", "••")) for r in sb.get("rows", [])))
s, cust = call("POST", "/reports/custom/run", marketing, {"dimensions": ["brand", "radio"], "measures": ["subscribers", "ourNr"], "params": {"limit": 20}})
check("custom report", s == 200 and len(cust.get("rows", [])) > 0)

# --- rules ------------------------------------------------------------------------------------
s, rules = call("GET", "/rules", fraud)
check("rules list", s == 200 and len(rules) == 14)
s, bt = call("POST", "/rules/SIM_HOPPING/backtest?days=7", fraud, {"parameters": {"distinctImeis": 2, "windowHours": 24}})
check("rule backtest", s == 200 and "matchesNew" in bt, f"current {bt.get('matchesCurrent')} → proposed {bt.get('matchesNew')}")
s, upd = call("PUT", "/rules/SIM_HOPPING", fraud, {"parameters": {"distinctImeis": 3, "windowHours": 24}, "mode": "CASE"})
check("rule update (live)", s == 200 and upd["mode"] == "CASE", f"version {upd.get('version')}")
s, sc = call("GET", "/rules/scoring", fraud)
check("case scoring settings served", s == 200 and sc.get("threshold", 0) > 0 and sc.get("points", {}).get("SIM_SWAP", 0) < sc.get("threshold", 0),
      f"threshold {sc.get('threshold')}, window {sc.get('windowDays')} days: a lone SIM swap stays below it")
s, pv = call("POST", "/cases/scoring/preview", fraud, {})
check("case scoring what-if preview", s == 200 and "perDay" in pv, f"{pv.get('perDay')} cases/day vs {pv.get('oneEventOneCase')} one-event-one-case (14 days)")
s, _ = call("POST", "/cases/scoring/preview", marketing, {})
check("marketing cannot run the scoring preview", s == 403)
s, topo = call("GET", "/system/topology", admin)
check("system map from Prometheus", s == 200 and topo.get("source") == "prometheus" and any(n["state"] == "ok" for n in topo.get("nodes", [])),
      f"{sum(1 for e in topo.get('edges', []) if e.get('state') == 'ok')} links flowing")
s, _ = call("GET", "/system/topology", marketing)
check("marketing cannot read the system map", s == 403)
s, _ = call("PUT", "/rules/SIM_HOPPING", marketing, {"mode": "OFF"})
check("marketing cannot change rules", s == 403)

# --- EIR -----------------------------------------------------------------------------------------
s, e = call("POST", "/eir/lists", fraud, {"kind": "IMEI", "value": "35999900000777", "list": "BLACK", "reason": "e2e stolen"})
check("EIR add", s == 200 and e.get("list") == "BLACK")
time.sleep(1.5)
for _ in range(3):   # a single fail-open answer (e.g. a GC pause beyond the latency budget) is designed behaviour
    with urllib.request.urlopen(urllib.request.Request("http://localhost:8425/eir/decide?imei=35999900000777", headers={"X-Service-Key": env["DEVICELENS_SERVICE_KEY"]})) as r:
        d = json.loads(r.read())
    if not d.get("failOpen"):
        break
check("EIR gateway answers black within ~1 s", d["status"] == 1, str(d))
s, _ = call("POST", "/eir/lists", marketing, {"kind": "IMEI", "value": "35999900000778", "list": "BLACK", "reason": "x"})
check("marketing cannot block devices", s == 403)

# --- Device Data API (connector) -----------------------------------------------------------------
s, cli = call("POST", "/connectors/device-data-clients", admin, {"name": "e2e bank", "scopes": ["sim-change", "device"], "ratePerSecond": 20})
check("create API client", s == 200 and cli["apiKey"].startswith("dl_"))
s, sc = call("GET", f"/device-data/v1/sim-change?msisdn={sub['msisdn']}", headers={"X-Api-Key": cli["apiKey"]}, base="http://localhost:8450")
check("Device Data API sim-change", s == 200 and sc["known"] is True, json.dumps(sc)[:120])
s, _ = call("GET", f"/device-data/v1/recycling?msisdn={sub['msisdn']}", headers={"X-Api-Key": cli["apiKey"]}, base="http://localhost:8450")
check("scope enforced", s == 403)
s, unk = call("GET", "/device-data/v1/sim-change?msisdn=999999999", headers={"X-Api-Key": cli["apiKey"]}, base="http://localhost:8450")
check("unknown number is known:false, not 'no'", s == 200 and unk["known"] is False and unk["latestSimChange"] is None)
s, _ = call("DELETE", f"/connectors/device-data-clients/{cli['id']}", admin)
check("revoke API client (check leaves nothing behind)", s in (200, 204))

# --- campaign end to end --------------------------------------------------------------------------
# reuse the check's segment between runs (updated in place) so repeated runs do not pile up copies
_, _segs = call("GET", "/segments", marketing)
_mine = [x for x in (_segs or []) if x.get("name") == "e2e 5G-ready Samsung"]
_body = {"name": "e2e 5G-ready Samsung", "filter": {"brands": ["Samsung"], "capabilities": {"nr": True}}}
s, seg = call("PUT", f"/segments/{_mine[0]['id']}", marketing, _body) if _mine else call("POST", "/segments", marketing, _body)
check("segment create", s == 200 and seg["count"] > 0, f"{seg.get('count')} subscribers")
s, pv = call("POST", "/segments/preview", marketing, {"filter": {"brands": ["Samsung"], "capabilities": {"nr": True}}})
check("segment preview", s == 200 and pv["reachable"] >= 0, f"reachable {pv.get('reachable')}, OTA {pv.get('otaCapable')}")
s, cmp = call("POST", "/campaigns", marketing, {"name": "e2e 5G upgrade", "segmentId": seg["id"], "channel": "SMS", "sender": "DeviceLens",
                                               "message": "Your {model} supports 5G. Reply STOP to opt out.", "throttlePerSec": 200, "quietFromHour": 0,
                                               "quietToHour": 0, "frequencyCapDays": 0})
check("campaign create", s == 200 and cmp["status"] == "DRAFT")
_, dr = call("GET", f"/campaigns/{cmp['id']}", marketing)
check("a draft offers only edit and submit (no start or stop)", set(dr.get("_links", {})) - {"self", "deliveries", "segment"} == {"edit", "submit"}, str(sorted(dr.get("_links", {}))))
s, _ = call("POST", f"/campaigns/{cmp['id']}/approve", marketing)
check("maker-checker: creator cannot approve", s == 409)
s, ap = call("POST", f"/campaigns/{cmp['id']}/approve", admin)
check("approved by a second user", s == 200 and ap["status"] == "APPROVED")
s, st = call("POST", f"/campaigns/{cmp['id']}/start", marketing)
check("campaign start", s == 200 and st["status"] == "RUNNING")
deadline = time.time() + 120
stats = {}
while time.time() < deadline:
    time.sleep(5)
    s, c = call("GET", f"/campaigns/{cmp['id']}", marketing)
    stats = c["stats"]
    if stats["delivered"] > 0 and stats["queued"] == 0:
        break
check("SMS sent and delivery receipts back", stats.get("delivered", 0) > 0, json.dumps(stats))
s, dl = call("GET", f"/campaigns/{cmp['id']}/deliveries?size=3", marketing)
check("deliveries list", s == 200 and dl["total"] > 0)
# other lab campaigns may be sending too: look for this campaign's rendered text among recent messages
with urllib.request.urlopen("http://localhost:8495/smsc/messages?limit=500") as r:
    msgs = json.loads(r.read())
mine = [m for m in msgs if "supports 5G" in m.get("text", "")]
check("SMSC received rendered text", bool(mine) and "{model}" not in mine[0]["text"], mine[0]["text"][:80] if mine else f"{len(msgs)} recent messages, none from this campaign")

# --- features added overnight: custom rules, event webhooks, alerts, report schedules ---------------
s, cr = call("POST", "/rules/custom", fraud, {"name": "e2e Samsung on 2G", "mode": "SHADOW", "severity": "LOW", "trigger": "CHANGE",
                                              "when": {"all": [{"field": "brand", "op": "eq", "value": "Samsung"}, {"field": "rat", "op": "eq", "value": "GERAN"}]}})
check("custom rule create", s == 200 and cr.get("id", "").startswith("cr-"))
s, bad = call("POST", "/rules/custom", fraud, {"name": "bad", "when": {"field": "password", "op": "eq", "value": "x"}})
check("custom rule rejects unknown fields", s == 400)
s, t = call("POST", "/rules/custom/test", fraud, {"when": {"all": [{"field": "brand", "op": "eq", "value": "Samsung"}]}, "facts": {"brand": "samsung"}})
check("custom rule dry-run", s == 200 and t["matches"] is True)
if cr.get("id"):
    call("DELETE", f"/rules/custom/{cr['id']}", fraud)
sink = "http://localhost:8490/lab/webhook-sink"
with urllib.request.urlopen(sink) as r:
    before = json.loads(r.read())["calls"]
s, wh = call("POST", "/connectors/event-webhooks", admin, {"name": "e2e all events", "url": sink, "eventTypes": ["*"]})
check("event webhook subscription", s == 200 and len(wh.get("secret", "")) == 48)
s, _ = call("POST", "/connectors/event-webhooks", admin, {"name": "ssrf", "url": "ftp://example.com/x", "eventTypes": ["SIM_SWAP"]})
check("webhook URL validated", s == 400)
s, al = call("POST", "/alerts/rules", admin, {"name": "e2e always", "metric": "open_cases", "comparator": "ABOVE", "threshold": -1, "windowMin": 1,
                                              "severity": "LOW", "webhookUrl": sink})
check("alert rule create", s == 200)
call("POST", "/alerts/evaluate", admin)
s, inc = call("GET", "/alerts/incidents?status=OPEN", fraud)
check("alert incident opened", s == 200 and any(i["rule"] == "e2e always" for i in inc))
s, sch = call("POST", "/reports/schedules", marketing, {"reportId": "brand-share", "name": "e2e weekly brands", "every": "WEEKLY", "atHour": 6, "webhookUrl": sink})
check("report schedule", s == 200 and sch.get("id", "").startswith("sch_"))
http_load = call("POST", "/run", base="http://localhost:8490/lab", body={"population": 50000, "ratePerSec": 1500, "durationSec": 15, "feeds": ["kafka"], "seedIdentity": False})
time.sleep(35)
with urllib.request.urlopen(sink) as r:
    after = json.loads(r.read())
check("webhooks delivered (events + alert)", after["calls"] > before and after["lastSignature"].startswith("sha256="), f"{after['calls'] - before} calls")
for x in (al.get("id"),):
    if x:
        call("DELETE", f"/alerts/rules/{x}", admin)
if wh.get("id"):
    call("DELETE", f"/connectors/event-webhooks/{wh['id']}", admin)
if sch.get("id"):
    call("DELETE", f"/reports/schedules/{sch['id']}", admin)

# --- settings and audit ---------------------------------------------------------------------------
s, defs = call("GET", "/settings", admin)
check("settings registry", s == 200 and len(defs) >= 30)
s, au = call("GET", "/audit?size=20", admin)
actions = {a["action"] for a in au.get("items", [])}
check("audit trail records the changes", s == 200 and any("RULE_UPDATE" in a or "/eir/lists" in a for a in actions), ", ".join(sorted(actions))[:150])
s, _ = call("GET", "/audit", viewer)
check("viewer cannot read audit", s == 403)

# --- read guards, HAL links, browser hardening -----------------------------------------------------
s, _ = call("GET", "/subscribers?size=1", marketing)
check("marketing cannot list subscribers in bulk", s == 403)
s, _ = call("GET", "/connectors", viewer)
check("viewer cannot read connector configuration", s == 403)
s, d = call("GET", "/subscribers?size=2", fraud)
check("subscriber list carries HAL cursor links", s == 200 and "next" in d.get("_links", {}))
s, cp = call("GET", "/cases?size=2", fraud)
check("case list carries HAL page links", s == 200 and {"self", "first", "last"} <= set(cp.get("_links", {})))
if cp.get("items"):
    s, one = call("GET", f"/cases/{cp['items'][0]['id']}", fraud)
    check("case offers a HAL-FORMS update template", s == 200 and (one.get("_templates") or one.get("status") == "CLOSED"))
_req = urllib.request.Request(BASE + "/insights/overview", headers={"Authorization": "Bearer " + viewer})
with urllib.request.urlopen(_req, timeout=60) as _r:
    _h = {k.lower(): v for k, v in _r.headers.items()}
check("security headers (CSP, frame, no-store)", "frame-ancestors 'none'" in _h.get("content-security-policy", "")
      and _h.get("x-frame-options") == "DENY" and _h.get("cache-control") == "no-store")

print(f"\n{'ALL CHECKS PASSED' if not failures else str(len(failures)) + ' FAILED: ' + ', '.join(failures)}")
sys.exit(1 if failures else 0)

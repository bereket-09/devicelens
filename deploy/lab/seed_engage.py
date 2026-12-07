#!/usr/bin/env python3
"""Seeds the lab's Engage area with realistic segments (idempotent: updated by name, never duplicated).

  deploy/lab/seed_engage.py        # signs in as the lab marketing user from lab.env.example (lab only)
"""
import json
import os
import urllib.error
import urllib.request

BASE = "http://localhost:8470/api/v1"
SEGMENTS = [
    ("5G-ready, not on 5G", "Phones that support our 5G bands but were not seen on 5G in 30 days: upsell or settings push.",
     {"capabilities": {"ourNr": True}, "ratUsed": {"NR": False}}),
    ("2G/3G sunset exposure", "Phones without 4G: they lose service when 2G/3G is switched off. Device upgrade offer.",
     {"capabilities": {"lte": False}, "deviceTypes": ["SMARTPHONE", "FEATURE_PHONE"]}),
    ("4G phones stuck on 3G", "4G-capable phones seen only on 2G/3G: often an old SIM or a plan without 4G.",
     {"capabilities": {"lte": True}, "ratUsed": {"EUTRAN": False, "NR": False}}),
    ("Recent SIM swap (7 days)", "Subscribers whose number moved to a new SIM in the last week: verify before sensitive changes.",
     {"eventWithinDays": {"type": "SIM_SWAP", "days": 7}}),
    ("Upgraded this week", "Moved to a newer handset in the last 7 days: welcome bundle and device settings.",
     {"eventWithinDays": {"type": "DEVICE_CHANGE", "subkind": "UPGRADE", "days": 7}}),
    ("Older handsets (2018 and before)", "Smartphones released in 2018 or earlier: trade-in and financing offers.",
     {"deviceTypes": ["SMARTPHONE"], "releaseYearMax": 2018}),
    ("Inbound roamers", "Visitors from partner networks currently on our network.", {"roaming": True}),
    ("IoT SIMs in handsets", "IoT/M2M SIMs used in phones: tariff abuse, review with the fraud desk.",
     {"iot": True, "deviceTypes": ["SMARTPHONE"]}),
    ("Apple 5G users", "iPhone owners with 5G-capable devices: premium plan offers.", {"brands": ["Apple"], "capabilities": {"nr": True}}),
    ("Samsung flagship base", "Samsung 5G phones: partner promotions.", {"brands": ["Samsung"], "capabilities": {"nr": True}}),
]


def call(method, path, token=None, body=None):
    h = {"Content-Type": "application/json"} | ({"Authorization": "Bearer " + token} if token else {})
    req = urllib.request.Request(BASE + path, data=json.dumps(body).encode() if body is not None else None, headers=h, method=method)
    try:
        with urllib.request.urlopen(req, timeout=120) as r:
            return r.status, json.loads(r.read() or b"null")
    except urllib.error.HTTPError as e:
        return e.code, json.loads(e.read() or b"null")


def main():
    _, login = call("POST", "/auth/login", body={"username": os.environ.get("DL_USER", "marketing"),
                                                 "password": os.environ.get("DL_PASSWORD", "devicelens-lab-mkt")})
    tok = login["token"]
    _, existing = call("GET", "/segments", tok)
    by_name = {s["name"]: s for s in existing}
    for name, desc, flt in SEGMENTS:
        body = {"name": name, "description": desc, "filter": flt}
        if name in by_name:
            s, r = call("PUT", f"/segments/{by_name[name]['id']}", tok, body)
        else:
            s, r = call("POST", "/segments", tok, body)
        print(f"{'ok ' if s == 200 else 'ERR'} {name}: {r.get('count') if isinstance(r, dict) else r}")
    seed_campaigns(tok)


# Lab campaigns: created by marketing, approved by a second user (maker-checker), sent to the lab SMSC simulator.
CAMPAIGNS = [
    {"name": "5G upsell: ready but not on 5G", "kind": "ONE_OFF", "segment": "5G-ready, not on 5G",
     "message": "Your {model} is 5G-ready. Get 5G speed with the 5G Max bundle: dial *123#. Reply STOP to opt out."},
    {"name": "Welcome to your new phone", "kind": "TRIGGERED", "triggerType": "DEVICE_CHANGE", "triggerSubkind": "UPGRADE",
     "segment": "Upgraded this week", "message": "Enjoy your new {model}! We sent its internet settings. Reply STOP to opt out."},
    {"name": "Trade-in offer for older phones", "kind": "ONE_OFF", "segment": "Older handsets (2018 and before)",
     "message": "Trade in your {model} and save on a new 5G phone at any shop this month. Reply STOP to opt out."},
]


def seed_campaigns(tok):
    _, adm = call("POST", "/auth/login", body={"username": "admin", "password": os.environ.get("DL_ADMIN_PASSWORD", "devicelens-lab-admin")})
    admin = adm["token"]
    _, segs = call("GET", "/segments", tok)
    seg_by_name = {x["name"]: x["id"] for x in segs}
    _, existing = call("GET", "/campaigns", tok)
    have = {c["name"] for c in existing}
    for c in CAMPAIGNS:
        if c["name"] in have or c["segment"] not in seg_by_name:
            continue
        body = {"name": c["name"], "kind": c["kind"], "segmentId": seg_by_name[c["segment"]], "channel": "SMS", "sender": "DeviceLens",
                "message": c["message"], "throttlePerSec": 100, "quietFromHour": 0, "quietToHour": 0, "frequencyCapDays": 7}
        if c["kind"] == "TRIGGERED":
            body |= {"triggerType": c["triggerType"], "triggerSubkind": c["triggerSubkind"]}
        s, r = call("POST", "/campaigns", tok, body)
        if s != 200:
            print("ERR campaign", c["name"], r)
            continue
        call("POST", f"/campaigns/{r['id']}/approve", admin)
        s2, st = call("POST", f"/campaigns/{r['id']}/start", tok)
        print(f"{'ok ' if s2 == 200 else 'ERR'} campaign {c['name']}: {st.get('status') if isinstance(st, dict) else st}")


if __name__ == "__main__":
    main()

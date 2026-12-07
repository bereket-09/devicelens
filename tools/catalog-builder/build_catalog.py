#!/usr/bin/env python3
"""DeviceLens lab catalog builder.

Joins TAC lists to open device specs so the lab and demo can show full device pages before the
GSMA TAC file is licensed. Every derived field carries its source; nothing here is presented as
GSMA-confirmed.

Inputs (paths are arguments, data is never bundled in the repo):
  --tac        MoazEb tac_full.csv            (Brand,TAC,SPECS)
  --play       Google Play supported_devices.csv converted to UTF-8 (Retail Branding,Marketing Name,Device,Model)
  --techapi    TechAPI checkout root          (data/smartphone, data/tablet, data/soc)
  --out        output directory

Outputs:
  catalog.jsonl      one record per TAC with brand/model/model code/year, matched specs, NR bands,
                     tags, image (url, licence, attribution) and per-field sources
  models.jsonl       one record per matched TechAPI base model (the device page data)
  coverage.json      match statistics
"""
import argparse
import csv
import json
import os
import re
import sys
from collections import Counter, defaultdict

BRAND_ALIASES = {
    "samsung": "samsung", "apple": "apple", "xiaomi": "xiaomi", "redmi": "xiaomi", "poco": "xiaomi",
    "huawei": "huawei", "honor": "honor", "oppo": "oppo", "realme": "realme", "vivo": "vivo",
    "iqoo": "vivo", "oneplus": "oneplus", "motorola": "motorola", "lenovo": "lenovo", "nokia": "nokia",
    "hmd": "nokia", "tecno": "tecno", "infinix": "infinix", "itel": "itel", "google": "google",
    "zte": "zte", "nubia": "zte", "sony": "sony", "lg": "lg", "asus": "asus", "nothing": "nothing",
}
NOISE = re.compile(r"\b(dual sim|dual|ds|dsn|global|version|model)\b")
NR_BAND = re.compile(r"\bN(\d{1,3})\b", re.I)


def norm_brand(b):
    b = (b or "").strip().lower()
    first = re.split(r"[\s,/]+", b)[0] if b else ""
    return BRAND_ALIASES.get(first, first)


def norm_model(name, brand):
    s = (name or "").lower()
    s = re.sub(r"\b(19|20)\d{2}\b", " ", s)
    for alias, canon in BRAND_ALIASES.items():
        if canon == brand:
            s = re.sub(r"\b" + re.escape(alias) + r"\b", " ", s)
    s = re.sub(r"\(.*?\)", " ", s)
    s = NOISE.sub(" ", s)
    s = re.sub(r"[^a-z0-9+]+", " ", s)
    return " ".join(s.split())


def load_tac(path):
    rows = []
    with open(path, encoding="utf-8", errors="replace") as f:
        for r in csv.DictReader(f):
            specs = r.get("SPECS") or ""
            parts = [p.strip() for p in specs.split(",")]
            years = re.findall(r"(?:19|20)\d{2}", specs)
            code = None
            for p in parts[1:]:
                m = re.search(r"\b([A-Z]{1,4}-?[A-Z0-9]{3,}[A-Z0-9/]*)", p)
                if m:
                    code = m.group(1).split("/")[0]
                    code = re.sub(r"(?:19|20)\d{2}$", "", code)
                    break
            brand = norm_brand(r.get("Brand"))
            rows.append({"tac": (r.get("TAC") or "").strip().zfill(8), "brand": brand,
                         "brand_raw": r.get("Brand"), "name": parts[0] if parts else "",
                         "model_code": code, "year": int(years[-1]) if years else None})
    return rows


def load_play(path):
    by_code = {}
    if not path:
        return by_code
    with open(path, encoding="utf-8", errors="replace") as f:
        for r in csv.DictReader(f):
            code = (r.get("Model") or "").strip().upper()
            if code and r.get("Marketing Name"):
                by_code[code] = (norm_brand(r.get("Retail Branding")), r["Marketing Name"].strip())
    return by_code


def rg(raw, section, key):
    """Raw third-party fields are stored flat ("Connectivity.5G Bands"); accept nested too."""
    if not isinstance(raw, dict):
        return None
    v = raw.get(f"{section}.{key}")
    if v is None and isinstance(raw.get(section), dict):
        v = raw[section].get(key)
    return v if v not in ("", None) else None


def parse_nr_bands(raw):
    txt = rg(raw, "Connectivity", "5G Bands") or ""
    return sorted({f"n{int(b)}" for b in NR_BAND.findall(txt)}, key=lambda x: int(x[1:]))


def yes(v):
    if isinstance(v, bool):
        return v
    return isinstance(v, str) and v.strip().lower().startswith("yes")


def summarise(rec):
    raw = rec.get("raw_smartprix") or {}
    disp = rec.get("display") or {}
    conn = {k: rg(raw, "Connectivity", k) for k in ("GPRS", "EDGE", "3G", "4G", "5G", "VoLTE", "Vo5G", "Wifi Version")}
    tech = {k: rg(raw, "Technical", k) for k in ("Chipset", "Core Details", "CPU", "GPU", "Custom UI")}
    gen = {k: rg(raw, "General", k) for k in ("Sim Type", "eSIM Support")}
    cam = {k: rg(raw, "Camera", k) for k in ("Rear Camera", "Front Camera")}
    extra = {k: rg(raw, "Extra", k) for k in ("IP Rating",)}
    design_dims = rg(raw, "Design", "Dimensions")
    cell = ((rec.get("variant") or {}).get("network") or {}).get("cellular")
    s = {
        "name": rec.get("name"), "release_date": rec.get("release_date"), "os": rec.get("os"),
        "soc": rec.get("soc"), "chipset": tech.get("Chipset") or None, "cpu": tech.get("Core Details") or tech.get("CPU") or None,
        "gpu": tech.get("GPU") or None, "ui": tech.get("Custom UI") or None,
        "ram_gb": rec.get("ram_gb"), "storage_gb": rec.get("storage_options_gb"),
        "display": disp.get("size"), "display_type": disp.get("type"),
        "battery_mah": rec.get("battery_mah"), "weight_g": rec.get("weight_g"),
        "dimensions": design_dims,
        "rear_camera": re.sub(r"<[^>]+>", " ", cam.get("Rear Camera") or "") or None,
        "front_camera": re.sub(r"<[^>]+>", " ", cam.get("Front Camera") or "") or None,
        "wifi": conn.get("Wifi Version") or (rec.get("connectivity") or {}).get("wifi"),
        "bluetooth": (rec.get("connectivity") or {}).get("bluetooth"),
        "nfc": (rec.get("connectivity") or {}).get("nfc"),
        "ip_rating": extra.get("IP Rating") or None,
        "sim": gen.get("Sim Type") or None, "esim": gen.get("eSIM Support") or None,
        "net_2g": True if (conn.get("GPRS") or conn.get("EDGE")) else None,
        "net_3g": yes(conn.get("3G")) or None, "net_4g": yes(conn.get("4G")) or None,
        "net_5g": yes(conn.get("5G")) or (cell == "5G") or None,
        "volte": yes(conn.get("VoLTE")) or None, "vo5g": yes(conn.get("Vo5G")) or None,
        "nr_bands": parse_nr_bands(raw),
        "image": ({"url": rec["image_url"], "license": rec.get("image_license"), "attribution": rec.get("image_attribution")}
                  if rec.get("image_url") else None),
        "sources": rec.get("source_urls") or [],
    }
    return {k: v for k, v in s.items() if v not in (None, "", [])}


def tags_for(s, year):
    t = []
    if s.get("net_5g"): t.append("5g")
    if s.get("net_4g"): t.append("lte")
    if s.get("volte"): t.append("volte")
    if s.get("vo5g"): t.append("vo5g")
    t += [f"5g-band:{b}" for b in s.get("nr_bands", [])]
    w = str(s.get("wifi") or "").lower()
    if "ax" in w or "wi-fi 6" in w: t.append("wifi-6")
    if "be" in w.split() or "wi-fi 7" in w: t.append("wifi-7")
    if yes(s.get("nfc")): t.append("nfc")
    if yes(s.get("esim")): t.append("esim")
    if "dual" in str(s.get("sim") or "").lower(): t.append("dual-sim")
    os_ = str(s.get("os") or "").lower()
    if "android" in os_:
        t.append("android")
        m = re.search(r"(\d+)", os_)
        if m: t.append(f"android-{m.group(1)}")
    if "ios" in os_: t.append("ios")
    if s.get("ip_rating"): t.append("ip:" + str(s["ip_rating"]).lower())
    if s.get("soc"): t.append("chipset:" + s["soc"])
    if s.get("ram_gb"): t.append(f"ram:{s['ram_gb']}gb")
    if (s.get("battery_mah") or 0) >= 5000: t.append("battery:5000mah+")
    m = re.search(r"(\d{2,3})\s*hz", str(s.get("display") or "").lower())
    if m and int(m.group(1)) >= 90: t.append(f"refresh:{m.group(1)}hz")
    if year: t.append(f"release:{year}")
    return t


def load_techapi(root):
    models = {}
    by_key = {}
    for cat in ("smartphone", "tablet"):
        base = os.path.join(root, "data", cat)
        for dp, _, files in os.walk(base):
            for fn in files:
                if not fn.endswith(".json"):
                    continue
                try:
                    rec = json.load(open(os.path.join(dp, fn), encoding="utf-8"))
                except Exception:
                    continue
                brand = norm_brand(rec.get("brand"))
                base_slug = rec.get("base_model_slug") or rec.get("slug")
                mid = f"{cat}:{brand}:{base_slug}"
                s = summarise(rec)
                cur = models.get(mid)
                if cur is None or len(s) > len(cur["specs"]):
                    keep_storage = sorted(set((cur or {}).get("storage_all", [])) | set(s.get("storage_gb") or []))
                    models[mid] = {"id": mid, "category": cat, "brand": brand, "specs": s,
                                   "storage_all": keep_storage}
                else:
                    cur["storage_all"] = sorted(set(cur["storage_all"]) | set(s.get("storage_gb") or []))
                key = (brand, norm_model(rec.get("name"), brand))
                by_key.setdefault(key, mid)
    # Merge sibling records (e.g. "Galaxy A34" and "Galaxy A34 5G"): fill gaps, record conflicts.
    family = defaultdict(list)
    for (brand, name), mid in by_key.items():
        family[(brand, re.sub(r"\s*\b(5g|4g|lte)\b", "", name).strip())].append(mid)
    for mids in family.values():
        mids = sorted(set(mids))
        if len(mids) < 2:
            continue
        for mid in mids:
            m = models[mid]
            for other in mids:
                if other == mid:
                    continue
                for k, v in models[other]["specs"].items():
                    if k in ("name", "sources"):
                        continue
                    if k not in m["specs"]:
                        m["specs"][k] = v
                        m.setdefault("filled_from", {})[k] = other
                    elif k in ("soc", "chipset") and m["specs"][k] != v:
                        m.setdefault("conflicts", {})[k] = [m["specs"][k], v]
    return models, by_key


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tac", required=True)
    ap.add_argument("--play")
    ap.add_argument("--techapi", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--legacy", help="legacy_tac_import.py output (public legacy GSMA extracts)")
    ap.add_argument("--gsma", help="gsma_import.py output (licensed GSMA file, highest priority)")
    a = ap.parse_args()

    def overlay(path):
        o = {}
        if path:
            for line in open(path, encoding="utf-8"):
                r = json.loads(line)
                o[r["tac"]] = r
        return o
    legacy, gsma = overlay(a.legacy), overlay(a.gsma)
    os.makedirs(a.out, exist_ok=True)

    tacs = load_tac(a.tac)
    play = load_play(a.play)
    models, by_key = load_techapi(a.techapi)
    print(f"TACs {len(tacs)}  Play codes {len(play)}  TechAPI models {len(models)}", file=sys.stderr)

    stats = Counter()
    used = set()
    with open(os.path.join(a.out, "catalog.jsonl"), "w", encoding="utf-8") as out:
        for t in tacs:
            key = (t["brand"], norm_model(t["name"], t["brand"]))
            mid, how = by_key.get(key), "name"
            if not mid and t["model_code"]:
                p = play.get(t["model_code"].upper())
                if p:
                    mid, how = by_key.get((p[0] or t["brand"], norm_model(p[1], p[0] or t["brand"]))), "model-code"
            if not mid:
                k2 = (key[0], re.sub(r"\s*\b(5g|4g|lte)\b", "", key[1]).strip())
                mid, how = by_key.get(k2), "name-loose"
            rec = {"tac": t["tac"], "brand": t["brand_raw"], "name": t["name"], "model_code": t["model_code"],
                   "year": t["year"], "sources": {"tac": "moazeb/tac-database"}}
            if mid:
                m = models[mid]
                used.add(mid)
                rec.update({"model": mid, "match": how, "evidence": "inferred-third-party",
                            "tags": tags_for(m["specs"], t["year"] or (m["specs"].get("release_date") or "")[:4])})
                rec["sources"]["specs"] = "TechAPI (CC-BY-SA 4.0)"
                stats["matched"] += 1
                stats["matched_" + how] += 1
                if m["specs"].get("nr_bands"): stats["with_nr_bands"] += 1
                if m["specs"].get("image"): stats["with_image"] += 1
                if m.get("conflicts"): stats["with_conflict"] += 1
                if t["year"] and t["year"] >= 2018: stats["matched_2018plus"] += 1
            else:
                stats["unmatched"] += 1
            if t["year"] and t["year"] >= 2018: stats["tac_2018plus"] += 1
            # Per-TAC overlays: legacy public GSMA extract, then the licensed GSMA file on top.
            for layer, name in ((legacy, "gsma-legacy"), (gsma, "gsma")):
                g = layer.get(t["tac"])
                if not g:
                    continue
                for f in ("net_2g", "net_3g", "net_4g", "net_5g", "volte", "vowifi", "nfc", "esim", "device_type", "os"):
                    if f in g:
                        rec.setdefault("radio", {})[f] = {"value": g[f], "evidence": g.get("evidence", name)}
                if g.get("bands"):
                    rec["bands"] = {"value": g["bands"], "evidence": g.get("evidence", name)}
                    for nr in g["bands"].get("nr", []):
                        rec.setdefault("tags", []).append(f"5g-band:{nr}")
                if not rec.get("name") and g.get("marketing_name"):
                    rec["name"] = g["marketing_name"]
                rec["sources"][name] = g.get("source", name)
                stats[f"overlay_{name}"] += 1
            out.write(json.dumps(rec, ensure_ascii=False) + "\n")

    with open(os.path.join(a.out, "models.jsonl"), "w", encoding="utf-8") as out:
        for mid in sorted(used):
            out.write(json.dumps(models[mid], ensure_ascii=False) + "\n")
    stats["tacs"] = len(tacs)
    stats["models_used"] = len(used)
    json.dump(dict(stats), open(os.path.join(a.out, "coverage.json"), "w"), indent=2)
    print(json.dumps(dict(stats), indent=2))


if __name__ == "__main__":
    main()

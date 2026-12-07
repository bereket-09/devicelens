#!/usr/bin/env python3
"""Import a GSMA Device Database / TAC export into the DeviceLens catalog schema.

The GSMA file is the authoritative source: every value it provides gets evidence level
"confirmed" and overrides open-data values for the same TAC.

Column names differ between GSMA products and export dates, so headers are matched
case-insensitively against aliases (below), and a JSON mapping file can override them:
  {"tac": "TAC", "bands": "Bands", "nr_bands": "5G Bands", ...}

Usage:
  gsma_import.py --in gsma_tac.csv --out gsma.jsonl [--map mapping.json] [--delimiter '|']
Output: one JSON record per TAC (see FIELDS) plus a summary on stderr.
"""
import argparse
import csv
import io
import json
import re
import sys
from collections import Counter

# canonical field -> accepted header aliases (lower-case, punctuation-insensitive)
FIELDS = {
    "tac": ["tac", "type allocation code", "tac code"],
    "marketing_name": ["marketing name", "marketingname", "device marketing name"],
    "model_name": ["model name", "modelname", "model"],
    "brand": ["brand name", "brandname", "brand"],
    "manufacturer": ["manufacturer", "manufacturer or applicant", "manufacturer (or) applicant", "applicant", "organisation name", "oem"],
    "allocation_date": ["allocation date", "allocationdate", "date allocated"],
    "device_type": ["device type", "devicetype", "equipment type"],
    "os": ["operating system", "os", "operatingsystem"],
    "bands": ["bands", "band", "radio bands", "supported bands"],
    "nr_bands": ["5g bands", "nr bands", "5gbands"],
    "lpwan": ["lpwan", "lpwan bands"],
    "radio_interface": ["radio interface", "radiointerface"],
    "nfc": ["nfc"],
    "bluetooth": ["bluetooth"],
    "wlan": ["wlan", "wifi", "wi-fi"],
    "removable_uicc": ["removable uicc", "removableuicc"],
    "removable_euicc": ["removable euicc", "removableeuicc"],
    "nonremovable_uicc": ["nonremovable uicc", "non-removable uicc", "nonremovableuicc"],
    "nonremovable_euicc": ["nonremovable euicc", "non-removable euicc", "nonremovableeuicc"],
    "sim_slots": ["number of sim", "number of simcards", "simslots", "sim slots"],
    "volte": ["volte", "voice over lte"],
    "vowifi": ["vowifi", "voice over wifi", "wifi calling"],
    "lte_category": ["lte category", "ue category", "lte cat"],
}

DEVICE_TYPES = {
    "smartphone": "SMARTPHONE", "mobile phone/feature phone": "FEATURE_PHONE", "feature phone": "FEATURE_PHONE",
    "tablet": "TABLET", "modem": "MODEM", "dongle": "MODEM", "router": "ROUTER", "wlan router": "ROUTER",
    "module": "IOT_MODULE", "iot device": "IOT_DEVICE", "m2m": "IOT_MODULE", "wearable": "WEARABLE",
    "connected computer": "LAPTOP", "portable(include pda)": "HANDHELD", "vehicle": "VEHICLE", "e-book": "EREADER",
}


def key(h):
    return re.sub(r"[^a-z0-9()]+", " ", (h or "").lower()).strip()


def resolve_headers(headers, override):
    cols = {}
    hk = {key(h): h for h in headers}
    for f, aliases in FIELDS.items():
        if override and f in override and override[f] in headers:
            cols[f] = override[f]
            continue
        for a in aliases:
            if key(a) in hk:
                cols[f] = hk[key(a)]
                break
    return cols


def truthy(v):
    if v is None:
        return None
    s = str(v).strip().lower()
    if s in ("y", "yes", "true", "1", "supported"):
        return True
    if s in ("n", "no", "false", "0", "not supported"):
        return False
    return None


def parse_bands(text):
    """GSMA band strings are comma/semicolon lists such as
    'GSM 900,GSM 1800,WCDMA FDD Band I,LTE FDD BAND 3,LTE TDD BAND 40'.
    Returns {"gsm":[...], "umts":[...], "lte":[...], "nr":[...], "other":[...]}"""
    out = {"gsm": [], "umts": [], "lte": [], "nr": [], "other": []}
    if not text:
        return out
    roman = {"I": 1, "II": 2, "III": 3, "IV": 4, "V": 5, "VI": 6, "VII": 7, "VIII": 8, "IX": 9, "X": 10,
             "XI": 11, "XII": 12, "XIII": 13, "XIV": 14, "XIX": 19, "XX": 20, "XXV": 25, "XXVI": 26}
    for raw in re.split(r"[,;|/]+", text):
        t = raw.strip()
        if not t:
            continue
        u = t.upper()
        m = re.match(r"^(?:GSM|DCS|PCS|EGSM|E-GSM)\s*(\d{3,4})", u)
        if m:
            out["gsm"].append(int(m.group(1))); continue
        m = re.search(r"(?:NR|5G)[^0-9N]*N?(\d{1,3})\b", u)
        if m and ("NR" in u or "5G" in u):
            out["nr"].append(f"n{int(m.group(1))}"); continue
        m = re.match(r"^N(\d{1,3})$", u)
        if m:
            out["nr"].append(f"n{int(m.group(1))}"); continue
        m = re.search(r"LTE.*?BAND\s*(\d{1,3})", u) or re.match(r"^(?:LTE\s*)?B(\d{1,3})$", u)
        if m and ("LTE" in u or u.startswith("B")):
            out["lte"].append(int(m.group(1))); continue
        m = re.search(r"(?:WCDMA|UMTS|HSPA|UTRA).*?BAND\s*([IVX]+|\d{1,2})\b", u)
        if m:
            b = m.group(1)
            out["umts"].append(roman.get(b, int(b) if b.isdigit() else b)); continue
        out["other"].append(t)
    for k in ("gsm", "umts", "lte"):
        out[k] = sorted(set(x for x in out[k] if isinstance(x, int)))
    out["nr"] = sorted(set(out["nr"]), key=lambda x: int(x[1:]))
    return out


def device_type(v):
    k = (v or "").strip().lower()
    return DEVICE_TYPES.get(k, k.upper().replace(" ", "_") or None)


def convert(row, cols):
    g = lambda f: (row.get(cols[f]) or "").strip() if f in cols else ""
    tac = re.sub(r"\D", "", g("tac")).zfill(8)
    bands = parse_bands(g("bands"))
    for b in parse_bands(g("nr_bands"))["nr"] + [f"n{x}" for x in re.findall(r"\b[nN]?(\d{1,3})\b", g("nr_bands"))]:
        if b not in bands["nr"]:
            bands["nr"].append(b)
    bands["nr"] = sorted(set(bands["nr"]), key=lambda x: int(x[1:]))
    radio = g("radio_interface").upper()
    rec = {
        "tac": tac,
        "brand": g("brand") or None, "manufacturer": g("manufacturer") or None,
        "marketing_name": g("marketing_name") or None, "model_name": g("model_name") or None,
        "allocation_date": g("allocation_date") or None, "device_type": device_type(g("device_type")),
        "os": g("os") or None,
        "net_2g": bool(bands["gsm"]) or ("GSM" in radio) or None,
        "net_3g": bool(bands["umts"]) or ("WCDMA" in radio or "UMTS" in radio) or None,
        "net_4g": bool(bands["lte"]) or ("LTE" in radio) or None,
        "net_5g": bool(bands["nr"]) or ("NR" in radio or "5G" in radio) or None,
        "bands": bands,
        "lpwan": g("lpwan") or None, "lte_category": g("lte_category") or None,
        "volte": truthy(g("volte")), "vowifi": truthy(g("vowifi")),
        "nfc": truthy(g("nfc")), "bluetooth": truthy(g("bluetooth")), "wlan": truthy(g("wlan")),
        "esim": (truthy(g("removable_euicc")) or truthy(g("nonremovable_euicc"))) if (g("removable_euicc") or g("nonremovable_euicc")) else None,
        "sim_slots": int(g("sim_slots")) if g("sim_slots").isdigit() else None,
        "evidence": "confirmed", "source": "gsma",
    }
    return {k: v for k, v in rec.items() if v not in (None, "", [])}


def sniff_reader(fh, delimiter):
    sample = fh.read(65536)
    fh.seek(0)
    if not delimiter:
        try:
            delimiter = csv.Sniffer().sniff(sample, delimiters=",|;\t").delimiter
        except csv.Error:
            delimiter = ","
    return csv.DictReader(fh, delimiter=delimiter)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--in", dest="inp", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--map")
    ap.add_argument("--delimiter")
    a = ap.parse_args()
    override = json.load(open(a.map)) if a.map else None
    raw = open(a.inp, "rb").read()
    text = raw.decode("utf-16") if raw[:2] in (b"\xff\xfe", b"\xfe\xff") else raw.decode("utf-8-sig", errors="replace")
    reader = sniff_reader(io.StringIO(text), a.delimiter)
    cols = resolve_headers(reader.fieldnames or [], override)
    if "tac" not in cols:
        sys.exit(f"No TAC column found. Headers: {reader.fieldnames}. Pass --map.")
    missing = [f for f in FIELDS if f not in cols]
    stats = Counter()
    with open(a.out, "w", encoding="utf-8") as out:
        for row in reader:
            rec = convert(row, cols)
            if len(rec["tac"]) != 8:
                stats["bad_tac"] += 1
                continue
            stats["rows"] += 1
            for f in ("net_5g", "volte", "esim", "nfc"):
                if rec.get(f):
                    stats[f] += 1
            if rec.get("bands", {}).get("nr"):
                stats["with_nr_bands"] += 1
            out.write(json.dumps(rec, ensure_ascii=False) + "\n")
    print(json.dumps({"columns_mapped": cols, "columns_not_found": missing, **stats}, indent=2), file=sys.stderr)


if __name__ == "__main__":
    main()

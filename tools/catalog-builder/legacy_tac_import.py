#!/usr/bin/env python3
"""Parse the public legacy GSMA TAC extracts mirrored at freecalypso.org/pub/GSM/IMEI/ (lab use).

  169033083-IMEI.txt          "TAC Marketing_Name" per line (~2017)
  82671548-TAC-Code-List.txt  GSMA TAC list printed as 80-column text (~2012): TAC, marketing name,
                              manufacturer and a quoted band string per record, wrapped across lines

Output: one JSON record per TAC with marketing name and, where present, GSMA band lists parsed by
gsma_import.parse_bands. Source tag "gsma-legacy-public" so it can be dropped in one step.

Usage: legacy_tac_import.py --names 169033083-IMEI.txt --codes 82671548-TAC-Code-List.txt --out legacy.jsonl
"""
import argparse
import json
import re
import sys

sys.path.insert(0, __file__.rsplit("/", 1)[0])
from gsma_import import parse_bands  # noqa: E402


TAC_LINE = re.compile(r"^(\d{6,8})(?:\s+(.*))?$")


def load_names(path):
    """Handles both layouts: "TAC name" on one line, and pages printed as a run of TAC lines
    followed by a run of name lines in the same order."""
    names, tacs, pending_names = {}, [], []

    def flush():
        if tacs and pending_names and len(tacs) == len(pending_names):
            for t, n in zip(tacs, pending_names):
                names.setdefault(t, n)
        tacs.clear(); pending_names.clear()

    for line in open(path, encoding="utf-8", errors="replace"):
        line = line.strip()
        if not line or line.startswith("TAC "):
            continue
        m = TAC_LINE.match(line)
        if m:
            if pending_names:
                flush()
            if m.group(2):
                names.setdefault(m.group(1).zfill(8), m.group(2).replace("_", " ").strip())
            else:
                tacs.append(m.group(1).zfill(8))
        else:
            pending_names.append(line.replace("_", " ").strip())
    flush()
    return names


def load_bands(path):
    """Records start at a line beginning with a TAC; the quoted band string may be wrapped
    mid-word across lines, so text inside quotes is joined without separators."""
    text = open(path, encoding="utf-8", errors="replace").read()
    bands, meta = {}, {}
    for m in re.finditer(r"(?m)^(\d{6,8})(?=[ \n])(.*?)(?=^\d{6,8}(?=[ \n])|\Z)", text, re.S):
        tac, body = m.group(1).zfill(8), m.group(2)
        q = re.findall(r'"([^"]+)"', body, re.S)
        band_text = q[-1].replace("\n", "") if q else ""
        if band_text:
            bands[tac] = band_text
        lines = [l.strip() for l in body.split('"')[0].split("\n") if l.strip()]
        if lines:
            meta[tac] = lines
    return bands, meta


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--names", required=True)
    ap.add_argument("--codes", required=True)
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    names = load_names(a.names)
    bands, meta = load_bands(a.codes)
    n_b = 0
    with open(a.out, "w", encoding="utf-8") as out:
        for tac in sorted(set(names) | set(bands)):
            rec = {"tac": tac, "source": "gsma-legacy-public", "evidence": "gsma-legacy"}
            if tac in names:
                rec["marketing_name"] = names[tac]
            elif tac in meta and len(meta[tac]) >= 2:
                rec["marketing_name"] = meta[tac][0]
            if tac in meta and len(meta[tac]) >= 2:
                rec["manufacturer"] = meta[tac][-1]
            if tac in bands:
                b = parse_bands(bands[tac])
                rec["bands"] = b
                rec["bands_raw"] = bands[tac]
                rec["net_2g"] = bool(b["gsm"]) or None
                rec["net_3g"] = bool(b["umts"]) or None
                rec["net_4g"] = bool(b["lte"]) or None
                rec = {k: v for k, v in rec.items() if v is not None}
                n_b += 1
            out.write(json.dumps(rec, ensure_ascii=False) + "\n")
    print(json.dumps({"names": len(names), "with_bands": n_b, "total": len(set(names) | set(bands))}), file=sys.stderr)


if __name__ == "__main__":
    main()

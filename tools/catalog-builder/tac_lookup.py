#!/usr/bin/env python3
"""Local TAC / IMEI lookup over the built lab catalog (MoazEb TAC base + overlays + specs).

  tac_lookup.py build  --catalog DIR --db catalog.sqlite     # load catalog.jsonl + models.jsonl
  tac_lookup.py lookup --db catalog.sqlite 359473191234567   # IMEI, IMEISV or TAC
  tac_lookup.py search --db catalog.sqlite "galaxy a34"      # by name
"""
import argparse
import json
import os
import re
import sqlite3
import sys


def build(catalog_dir, db):
    if os.path.exists(db):
        os.remove(db)
    con = sqlite3.connect(db)
    con.executescript("""
        CREATE TABLE tac (tac TEXT PRIMARY KEY, brand TEXT, name TEXT, model_code TEXT, year INT,
                          model TEXT, tags TEXT, doc TEXT);
        CREATE TABLE model (id TEXT PRIMARY KEY, doc TEXT);
        CREATE INDEX tac_name ON tac(name);""")
    with open(os.path.join(catalog_dir, "catalog.jsonl"), encoding="utf-8") as f:
        con.executemany("INSERT OR REPLACE INTO tac VALUES (?,?,?,?,?,?,?,?)",
                        ((r["tac"], r.get("brand"), r.get("name"), r.get("model_code"), r.get("year"), r.get("model"),
                          " ".join(r.get("tags", [])), json.dumps(r, ensure_ascii=False))
                         for r in map(json.loads, f)))
    with open(os.path.join(catalog_dir, "models.jsonl"), encoding="utf-8") as f:
        con.executemany("INSERT OR REPLACE INTO model VALUES (?,?)",
                        ((m["id"], json.dumps(m, ensure_ascii=False)) for m in map(json.loads, f)))
    con.commit()
    n = con.execute("SELECT COUNT(*) FROM tac").fetchone()[0]
    print(f"loaded {n} TACs into {db}")


def lookup(db, q):
    digits = re.sub(r"\D", "", q)
    if len(digits) < 8:
        sys.exit("give an IMEI, IMEISV or 8-digit TAC")
    con = sqlite3.connect(db)
    row = con.execute("SELECT doc, model FROM tac WHERE tac=?", (digits[:8],)).fetchone()
    if not row:
        print(json.dumps({"tac": digits[:8], "found": False}))
        return
    rec = json.loads(row[0])
    if row[1]:
        m = con.execute("SELECT doc FROM model WHERE id=?", (row[1],)).fetchone()
        if m:
            rec["specs"] = json.loads(m[0])["specs"]
    print(json.dumps(rec, indent=2, ensure_ascii=False))


def search(db, q):
    con = sqlite3.connect(db)
    like = "%" + "%".join(q.split()) + "%"
    for tac, brand, name, code, year in con.execute(
            "SELECT tac, brand, name, model_code, year FROM tac WHERE name LIKE ? ORDER BY year DESC LIMIT 25", (like,)):
        print(f"{tac}  {brand:<10} {name}  {code or ''}  {year or ''}")


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    b = sub.add_parser("build"); b.add_argument("--catalog", required=True); b.add_argument("--db", required=True)
    l = sub.add_parser("lookup"); l.add_argument("--db", required=True); l.add_argument("q")
    s = sub.add_parser("search"); s.add_argument("--db", required=True); s.add_argument("q")
    a = ap.parse_args()
    {"build": lambda: build(a.catalog, a.db), "lookup": lambda: lookup(a.db, a.q), "search": lambda: search(a.db, a.q)}[a.cmd]()


if __name__ == "__main__":
    main()

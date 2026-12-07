#!/usr/bin/env python3
"""LAB ONLY: fetch GSMArena product renders (vv/bigpic/<slug>.jpg) for catalog models.

Local testing aid until the licensed GSMA/device-data images are available. Polite: one request
per second, stops on repeated errors. Uses curl with a pinned address because this Mac's resolver
times out on the CDN host; pass --ip to override.

Usage: fetch_renders.py --models models.jsonl --priorities priorities.json --out DIR [--top 400] [--ip 172.66.148.163]
Writes DIR/<model-id>.jpg and DIR/renders.jsonl (model, slug, file).
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time

UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36"


def slugs(brand, name):
    n = re.sub(r"\(.*?\)", " ", name or "").lower()
    n = re.sub(r"\b\d+\s*gb\b.*$", " ", n)
    if not n.strip().startswith(brand):
        n = f"{brand} {n}"
    base = "-".join(re.findall(r"[a-z0-9+]+", n)).replace("+", "-plus")
    out = [base]
    if base.endswith("-5g"):
        out.append(base[:-3])
    else:
        out.append(base + "-5g")
    return list(dict.fromkeys(out))


def fetch(url, dest, ip):
    host = "fdn2.gsmarena.com"
    r = subprocess.run(["curl", "-sS", "-m", "20", "--resolve", f"{host}:443:{ip}", "-A", UA, "-o", dest,
                        "-w", "%{http_code} %{content_type}", url], capture_output=True, text=True)
    code, _, ctype = r.stdout.partition(" ")
    if code == "200" and ctype.startswith("image/") and os.path.getsize(dest) > 1500:
        return True
    if os.path.exists(dest):
        os.remove(dest)
    return False if code in ("404", "200") else None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--models", required=True)
    ap.add_argument("--priorities", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--top", type=int, default=400)
    ap.add_argument("--ip", default="172.66.148.163")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    models = {json.loads(l)["id"]: json.loads(l) for l in open(a.models, encoding="utf-8")}
    rank = json.load(open(a.priorities))["rank"][: a.top]
    manifest = open(os.path.join(a.out, "renders.jsonl"), "a", encoding="utf-8")
    got = errors = 0
    for i, mid in enumerate(rank, 1):
        m = models[mid]
        dest = os.path.join(a.out, mid.replace(":", "_") + ".jpg")
        if os.path.exists(dest):
            continue
        for s in slugs(m["brand"], m["specs"].get("name")):
            ok = fetch(f"https://fdn2.gsmarena.com/vv/bigpic/{s}.jpg", dest, a.ip)
            time.sleep(1)
            if ok:
                manifest.write(json.dumps({"model": mid, "slug": s, "file": os.path.basename(dest), "source": "gsmarena-lab"}) + "\n")
                manifest.flush()
                got += 1
                break
            if ok is None:
                errors += 1
                if errors > 20:
                    sys.exit(f"stopping: repeated network errors after {i} models")
        if i % 25 == 0:
            print(f"{i}/{len(rank)} models tried, {got} renders", file=sys.stderr, flush=True)
    print(f"done: {got} renders for {len(rank)} models", file=sys.stderr)


if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Find freely licensed photos for catalog models.

Order: Wikidata P18 (bulk, matched by brand + normalised name) → Wikimedia Commons file search for
the highest-ranked models still without a photo. Only Commons files are used, so every photo has a
free licence; licence and author are recorded for the attribution line. Polite rate: 1 request/s.

Usage: enrich_photos.py --models models.jsonl --priorities priorities.json
                        --wikidata wikidata_images.json --out photos.jsonl [--commons-top 600]
"""
import argparse
import json
import re
import sys
import time
import urllib.parse
import urllib.request

sys.path.insert(0, __file__.rsplit("/", 1)[0])
from build_catalog import norm_brand, norm_model  # noqa: E402

UA = "devicelens-catalog-builder/0.1 (lab enrichment)"
API = "https://commons.wikimedia.org/w/api.php"
FREE = re.compile(r"^(cc0|cc[- ]by|cc[- ]by[- ]sa|public domain|pd)", re.I)
SKIP = re.compile(r"(logo|icon|box|packag|screenshot|benchmark|chart|map|diagram|\.svg$|\.pdf$|\.webm$|\.ogv$)", re.I)


def get(params):
    url = API + "?" + urllib.parse.urlencode({**params, "format": "json"})
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r)


def strip_html(s):
    return re.sub(r"<[^>]+>", "", s or "").strip()


def imageinfo(title):
    d = get({"action": "query", "titles": title, "prop": "imageinfo",
             "iiprop": "url|extmetadata", "iiurlwidth": "600"})
    page = next(iter(d["query"]["pages"].values()))
    if "imageinfo" not in page:
        return None
    ii = page["imageinfo"][0]
    md = ii.get("extmetadata", {})
    lic = strip_html(md.get("LicenseShortName", {}).get("value"))
    if not FREE.match(lic or ""):
        return None
    return {"file": title, "url": ii.get("thumburl") or ii.get("url"), "page": ii.get("descriptionurl"),
            "license": lic, "attribution": strip_html(md.get("Artist", {}).get("value"))[:120]}


def tokens(s):
    return [t for t in norm_model(s, "").split() if t not in ("5g", "4g", "lte")]


def commons_search(brand, name):
    q = f"{brand} {name}".strip()
    d = get({"action": "query", "list": "search", "srsearch": q, "srnamespace": "6", "srlimit": "15"})
    want = tokens(name)
    for hit in d["query"]["search"]:
        title = hit["title"]
        if SKIP.search(title):
            continue
        low = title.lower().replace("_", " ")
        if want and all(t in low for t in want):
            time.sleep(1)
            info = imageinfo(title)
            if info:
                return info
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--models", required=True)
    ap.add_argument("--priorities", required=True)
    ap.add_argument("--wikidata", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--commons-top", type=int, default=600)
    a = ap.parse_args()

    models = {}
    for line in open(a.models, encoding="utf-8"):
        m = json.loads(line)
        models[m["id"]] = m
    pr = json.load(open(a.priorities))

    wd = {}
    for b in json.load(open(a.wikidata))["results"]["bindings"]:
        brand = norm_brand(b.get("mfrLabel", {}).get("value") or b["itemLabel"]["value"])
        key = (brand, norm_model(b["itemLabel"]["value"], brand))
        file = urllib.parse.unquote(b["img"]["value"].rsplit("/", 1)[-1])
        wd.setdefault(key, file)

    found = {}
    for mid in pr["noimg"]:
        m = models[mid]
        key = (m["brand"], norm_model(m["specs"].get("name"), m["brand"]))
        if key in wd:
            found[mid] = {"source": "wikidata", "file": "File:" + wd[key]}
    print(f"wikidata matches: {len(found)}", file=sys.stderr)

    # resolve Wikidata files to licence + thumb, then Commons search for the top missing models
    with open(a.out, "w", encoding="utf-8") as out:
        done = 0
        for mid, f in list(found.items()):
            try:
                info = imageinfo(f["file"])
            except Exception as e:  # network hiccup: skip, keep going
                info = None
            time.sleep(1)
            if info:
                out.write(json.dumps({"model": mid, "source": "wikidata", **info}, ensure_ascii=False) + "\n")
                done += 1
        print(f"wikidata photos with free licence: {done}", file=sys.stderr)
        searched = 0
        for mid in pr["noimg"]:
            if mid in found:
                continue
            if searched >= a.commons_top:
                break
            m = models[mid]
            name = re.sub(r"\(.*?\)", "", m["specs"].get("name") or "").strip()
            name = re.sub(r"^" + re.escape(m["brand"]) + r"\s+", "", name, flags=re.I)
            searched += 1
            try:
                info = commons_search(m["brand"], name)
            except Exception:
                info = None
            time.sleep(1)
            if info:
                out.write(json.dumps({"model": mid, "source": "commons-search", **info}, ensure_ascii=False) + "\n")
                done += 1
            if searched % 50 == 0:
                print(f"commons searched {searched}, photos so far {done}", file=sys.stderr, flush=True)
                out.flush()
    print(f"total photos: {done}", file=sys.stderr)


if __name__ == "__main__":
    main()

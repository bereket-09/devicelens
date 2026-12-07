# DeviceLens — Device Catalog Design

Status: **implemented** (v1.0, 2026-11-17; sources researched 2026-11-16). Owner: Device Intelligence.

## 1. Sources found and what each gives

| Source | Rows | Gives | Licence / provenance | Use |
|---|---|---|---|---|
| **MoazEb/tac-database** (GitHub, CSV + XLSX, updated Oct 2026) | **275,864 TACs**, 11,842 brands | TAC → brand, model, internal model number, variant; release year on ~57k rows (36k from 2020+) | Labelled MIT, but the source of the data is not stated; GSMA is the only official TAC issuer, so it is very likely derived from GSMA data | **Lab and development seed.** For commercial deployments, confirm provenance or use the operator's own GSMA file |
| **Osmocom TAC DB** | ~22,500 TACs | TAC → brand, model, aliases, GSMArena page link | CC-BY-SA 3.0, crowdsourced | Seed + links; attribution required |
| **TechAPI** (GitHub GetTechAPI/TechAPI + free static REST API) | **92,856 smartphones**, 3,353 tablets, 2,362 SoCs, 20,366 device-catalog entries (Nov 2026) | Full specs per model and variant: **2G/3G/4G/5G and NR band list**, VoLTE / Vo5G, Wi-Fi standard, Bluetooth, NFC, eSIM / dual SIM, chipset + CPU cores + GPU, RAM/storage, display (size, resolution, type, refresh), cameras, battery and charging, dimensions, IP rating, OS + skin, launch price; Commons `image_url` with licence and attribution where available | **Data CC-BY-SA 4.0** (attribution + share-alike); some records trace back to third-party scraped datasets, noted per record in `source_urls` | **Lab and demo specs now**; keep for production only after per-record provenance review, otherwise GSMA |
| **Google Play supported devices** (public CSV) | all certified Android models | Model code (e.g. SM-A346E) → marketing name and codename | Published by Google for developers | Bridge from TAC model codes to marketing names |
| **Wikidata** (+ Wikimedia Commons) | ~4,000 phone models | **Photo** (1,673 models), **OS** (2,283), GSMArena ID (2,106), manufacturer, release date, dimensions | Data CC0; photos under free licences with attribution | Device photos and OS, clean for commercial use |
| **GSMA Device Database** (operator-supplied) | all allocated TACs | Brand, model, marketing name, OS, device type, bands, 2G/3G/LTE/5G, VoLTE, VoWiFi, LTE category… | Licensed; most MNOs already have access as GSMA members | **Authoritative** capabilities in production ("bring your own GSMA file") |
| Commercial (DeviceAtlas, 51Degrees, IMEI lookup APIs) | all | Same as GSMA plus images | Paid | Optional connector |
| GSMArena-scraped datasets (GitHub/Kaggle) | 2.7k–10k models | Full specs and photos | Scraped against GSMArena's terms; photos copyrighted | **Not used**; we only link to GSMArena pages |
| **Our own network** | every device seen | Observed RAT (2G/3G/LTE/5G SA), VoLTE in use, software versions | Ours | Observed capability, always |

Measured on the MoazEb file: 12,402 TACs have "5G" in the model name, 4,602 say LTE/4G; IoT-module
vendors are clearly identifiable (Quectel 2,962, SIMCom 939, Telit 884, Fibocom 806, Cinterion 389,
Gemalto, Sierra Wireless…).

## 2. Capability with honest confidence

Each capability (2G, 3G, LTE, VoLTE, 5G NSA, 5G SA) and each attribute (OS, device type) carries a
value **and its evidence level**:

| Level | Source | Example |
|---|---|---|
| **Confirmed** | GSMA file or commercial provider | GSMA says 5G = yes |
| **Observed** | seen on our network | registered on 5G SA via AMF; IMS registration proves VoLTE |
| **Inferred** | documented rules | "5G" in the model name → 5G yes; Quectel/SIMCom/Telit → IoT module; Apple → iOS; curated series rules (e.g. iPhone 12 and later → 5G) |
| **Unknown** | nothing yet | shown as unknown, never guessed |

The console always shows the level next to the value. Campaign segments and rules can require a
minimum level (for example "5G campaigns only for Confirmed or Observed").

## 3. Build pipeline (catalog import)

```
                    (lab) TechAPI specs ─┐   Google Play model-code list ─┐
MoazEb TAC file ─┐
Osmocom TAC DB  ─┼─► normalise brand/model ─► merge per TAC ─► match model to Wikidata (brand + name,
GSMA file (opt.)─┘                                              GSMArena ID where both have it)
                                                     │
                                                     ├─► photo + OS from Wikidata/Commons (with attribution)
                                                     ├─► inference rules (5G/LTE from name, IoT vendors, OS by brand, series rules)
                                                     └─► observed capability rolled up from the network (nightly)
```

- Each field keeps its **source and date**; a higher evidence level always wins.
- Imports are versioned; a diff shows new, changed and removed TACs before activation.
- Manual overrides per TAC (Configure → Device catalog → Overrides) win over everything and are audited.
- Photos are cached locally (thumbnail + full) with licence and author for the attribution line;
  where no free photo exists, the console shows a device-type illustration and a "View on GSMArena"
  link.

## 4. What the console shows

### Subscriber view (search by MSISDN, IMSI, IMEI or ICCID)

- **Header:** number, IMSI, ICCID, tenant, binding state (CONFIRMED / STALE / …), home or roaming,
  first seen, last seen, last event.
- **Current device:** photo, brand, model, OS, device type, capabilities with evidence levels,
  software version, since when.
- **Timeline:** every device change, SIM change, number change and fraud event, with source and
  location.
- **Counts:** devices used (30 d / 12 mo / all time), SIMs used, locations, risk score (AI layer later).
- **Recommendation panel:** suggested action with reason — e.g. "Grey-list for 48 h: 6 SIMs on this
  device in 24 h (SIM box rule v7)" — with one-click actions gated by role (block, grey-list,
  allowlist, open case) and every action audited.
- **Related:** other SIMs seen on this device; other devices seen with this SIM.

### Device view (search by IMEI or TAC, or from any model in Insights)

- **Model page (TAC):** photo, brand, model, aliases, OS, type, release year, capabilities with
  evidence, number of subscribers on it, growth over time, regions, share of users actually on
  LTE / 5G, fraud rate, list status.
- **Single device (IMEI):** current SIM and number, SIM history, software versions, locations,
  list status, actions.

## 5. Lab specs pipeline (until GSMA)

1. TAC → brand, marketing name, model code (MoazEb, Osmocom).
2. Model code → marketing name (Google Play supported devices) when the TAC name is only a code.
3. Marketing name → TechAPI base model and variant (normalised brand + name, then fuzzy match with a
   confidence score; low-confidence matches go to a review queue in the console).
4. TechAPI fields → the GSMA-shaped catalog schema, with evidence level **Inferred (third-party spec)**
   until a GSMA file confirms them.
5. Photo: TechAPI `image_url`, else Wikidata P18, else a Wikimedia Commons file search; stored with
   licence and attribution; device-type illustration as the last resort.
6. Tags generated from specs (see CATALOG tags below) so campaigns can filter on them.

**Device tags (auto-generated, editable):** `5g`, `5g-band:n78` (one per NR band), `lte`,
`volte`, `vo5g`, `wifi-6`, `esim`, `dual-sim`, `nfc`, `foldable`, `ip67+`, `android-13+`,
`ios`, `tier:flagship|mid|entry` (from chipset score and launch price), `release:2023`,
`chipset:mediatek-dimensity-1080`, `ram:6gb`, `battery:5000mah+`, `screen:6.5in+`, `refresh:120hz`.
Operators also configure **their own network bands** (e.g. NR n78, LTE B3/B20) so DeviceLens can
compute `supports-our-5g`: a 5G phone that lacks the operator's NR band is not a 5G campaign target.

## 6. First lab build (2026-11-16)

`tools/catalog-builder/build_catalog.py` over the open TAC file (275,864 TACs), Google
Play supported devices (43,750 model codes) and TechAPI (40,028 base models):

| Measure | Result |
|---|---|
| TACs with full specs | 74,905 of 275,864 (27 %); most unmatched TACs are pre-2015 feature phones |
| TACs from 2018 onward with full specs | **40,364 of 45,863 (88 %)** |
| Matched by name / model code / loose name | 68,742 / 4,725 / 1,438 |
| TACs with an NR band list | 5,043 (band data comes from part of TechAPI only) |
| TACs with a licensed photo | 2,158 |
| TACs whose model has a source conflict (e.g. chipset) | 11,600 → review queue |

Next improvements: photos from Wikidata P18 and Commons search for the top models by subscriber
count; NR bands for the top models from further open sources; a conflict-resolution rule (prefer the
record whose model code matches the TAC's model code).

## 7. GSMA import (ready, 2026-11-16)

`tools/catalog-builder/gsma_import.py` converts the GSMA TAC / Device Database export into the
catalog schema as soon as the file is available:

- Detects encoding (UTF-8 / UTF-16) and delimiter (`,` `|` `;` tab).
- Matches headers case-insensitively against known GSMA column names (TAC, Marketing Name, Brand
  Name, Model Name, Manufacturer, Allocation Date, Device Type, Operating System, Bands, 5G Bands,
  LPWAN, NFC, Bluetooth, WLAN, (Non)Removable (e)UICC, Number of SIM, VoLTE, VoWiFi, LTE category);
  a JSON mapping file overrides any column name. Unmapped columns are reported, not guessed.
- Parses band strings into structured GSM / UMTS / LTE / NR lists (e.g. `LTE FDD BAND 3` → LTE 3,
  `WCDMA FDD Band VIII` → UMTS 8, `NR n78` → n78), derives 2G/3G/4G/5G flags, eSIM, device type.
- Every value is evidence level **confirmed** and overrides open-data values for the same TAC.
- Tests: `python3 -m unittest test_gsma_import` (synthetic rows only).

When the real file arrives: run the importer, compare its headers with the report, adjust the
mapping if needed, then rebuild the catalog with GSMA as the primary source. Open data (TechAPI,
Commons photos) stays only as a fallback for fields GSMA does not carry, such as photos.

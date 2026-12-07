# DeviceLens — Operator Console

The production operator console for **DeviceLens**, a telecom Device Management Center (DMC). Built with React 18, TypeScript, Vite and a dark-first design system matching `docs/site/console-preview/index.src.html`.

---

## 1. Quick Start

### Installation

```bash
cd console
npm install
```

### Development Server

```bash
npm run dev
```

By default, the application runs at `http://localhost:5173` with **Mock Mode enabled (`VITE_MOCK=1`)**, allowing full exploration and live demoing without any backend dependencies.

### Production Build

```bash
npm run build
```

The compiled and optimized assets are emitted into `console/dist/`.

---

## 2. Environment Variables

| Variable | Description | Default |
|---|---|---|
| `VITE_API_BASE` | Base URL prefix for the Control Center BFF API | `/api/v1` |
| `VITE_MOCK` | Enable simulated in-memory telecom dataset and live mock streaming | `1` (enabled) |

To connect to a live backend service:
```bash
VITE_MOCK=0 VITE_API_BASE=http://localhost:8470/api/v1 npm run dev
```

---

## 3. Mock Mode & Data Consistency

When `VITE_MOCK=1` (the default in dev):
- **Subscriber Base:** 200,000+ active subscribers summarised across 4 Ethiopian regional core sites (Addis Ababa Bole/Kirkos, Adama, Bahir Dar, Hawassa, Mekelle).
- **Realistic Handset Models:** ~40 real-world device models with full GSMA TS.06 specifications (Samsung Galaxy A34 5G, Tecno Spark 8C, Apple iPhone 13, Infinix Hot 30, itel A70, Xiaomi Redmi Note 12, Nokia 105 2G, Huawei B311 Router, etc.).
- **Hero Subscriber:** `+999 911 042 117` (IMSI `001 01 0000042117`) matching the approved visual prototype with 5-year lifeline swimlanes, 30-day activity bars, and 5G n78 upgrade recommendation.
- **Stateful In-Memory Mutations:** Creating segments, overriding TAC definitions, adding EIR blocklist entries, and modifying configuration settings persist in-memory with live UI reflection and audit log generation.
- **Simulated Real-Time SSE:** The live activity stream simulates incoming mobility events (`DEVICE_CHANGE`, `SIM_SWAP`, `SIM_BOX_SUSPECT`, `IMEI_SHARED`) in real time.

---

## 4. Key Capabilities & Page Structure

### Operate
- **Overview Dashboard:** Fleet KPIs, network readiness ratios (LTE, VoLTE, 5G NR), 24-hour traffic throughput graph, and event breakdown.
- **Live Activity:** Real-time event stream evaluated by the detection core over incoming SS7 MAP and Diameter frames, with event detail inspector.
- **Subscriber View:** Search by MSISDN, IMSI, IMEI, or ICCID. Features the **Identity Triplet** (SIM · Number · Device), device stage with capability cells & evidence badges, **Next Best Action**, **Risk Ring**, **Lifeline** swimlanes, 30-day activity bars, RAT mix stack, and location distribution.
- **Device Model View:** Hero stage, hardware specifications, capability matrix with GSMA evidence badges, 26-week subscriber trend sparkline, and **5G NR Band Chart** on a logarithmic frequency axis with operator band n78 highlighted.
- **Single IMEI View:** Single handset investigation, active bound SIM, historical SIMs, and software version (SVN) transitions.
- **Device Catalog:** Searchable table with filters, CSV/TSV import dialog (GSMA TS.06 or Lab format), and instant manual TAC override editor.
- **Fraud & EIR:** Investigation cases with status transitions and notes, EIR multi-list management (Blacklist, Greylist, Whitelist) with expiry, and EIR site role status (Observer, Pre-filter, Full EIR) with sub-5ms latency budgets.

### Insights
- **Device Landscape:** Fleet breakdown by manufacturer brand, device type (Smartphone, Feature phone, Router/CPE, IoT), and OS.
- **Network Readiness:** Capable vs. used analysis for LTE, VoLTE, and 5G NR. Identifies actionable gaps (e.g., "5G-capable handset on LTE network") with one-click **"Create Targeted Segment"** actions.
- **Trends & Dynamics:** 7d / 30d / 90d historical trends of upgrades, downgrades, new subscribers, and SIM swaps.
- **Data Quality:** Real-time health, throughput, completeness percentages (IMSI, MSISDN, IMEI), and deduplication ratios across collector adapters.

### Engage
- **Segments:** Dynamic cohort builder with live reach preview (total matching, reachable after DND, and OTA-capable reach).
- **Campaigns:** Triggered (on event) and one-off batch campaigns. Funnel visualization (Targeted → Sent → Delivered → Suppressed) and delivery receipts log.
- **Device Settings Profiles:** APN, Auth, and MMSC profiles with binary OMA-CP (WAP-push SMS on port 2948) preview and test push generator.

### Configure
Tabbed settings registry according to `docs/CONFIGURATION.md`:
- **Data sources:** Collector adapters, links, and Add Source 5-step wizard.
- **Identity:** Binding sources, freshness thresholds, active Sh/SLh lookups, and quiet hours.
- **Detection rules:** 14 built-in templates with thresholds, CEL custom rules, and **Historical Replay Backtest** runner.
- **EIR Gateway:** Roles, latency budgets, fail-open circuit breakers, and shadow mode.
- **Connectors:** Device Data API clients, NAP / CAMARA connector, and webhook gateways.
- **Users & Access:** Operator accounts, role-based access control, and immutable audit logs.

### Navigation & Utilities
- **Command Palette (`⌘K` / `Ctrl+K`):** Global fast jump searching identifiers (MSISDN, IMSI, IMEI, TAC) and console pages.
- **Theme Switcher:** Dark-first color system with full Light theme mirroring.
- **Persona Switcher:** One-click role switching between Admin, Fraud Analyst, Marketing Manager, and Operator Viewer.
- **First-Run Setup Wizard:** Multi-step guided cluster onboarding at `/setup`.
- **Operator Guides:** In-app markdown documentation at `/help`.

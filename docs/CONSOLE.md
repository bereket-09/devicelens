# DeviceLens — Control Center console: how it is built

Prototype: `docs/site/console-preview/` (published privately). The production console keeps the
prototype's information design and visual language and rebuilds it as a proper application.

## 1. Stack

| Concern | Choice | Why |
|---|---|---|
| App | React 18 + TypeScript + Vite | fast builds, typed contracts with the API |
| Routing | TanStack Router (typed routes, URL as state: filters, tabs, time ranges) | deep links to any subscriber, device, segment |
| Data | TanStack Query against the Control Center API (BFF); SSE for live activity and EIR answers | caching, retries, live updates without polling |
| Primitives | Radix UI (dialog, popover, tabs, tooltip, combobox) styled with our tokens | accessible behaviour without a generic look |
| Styling | CSS variables for tokens (colour, type, radius, spacing) + CSS modules | one source for dark/light and operator branding |
| Icons | Phosphor, one stroke weight | consistent line icons |
| Charts | visx (D3 under React) for the lifeline, band chart, sparklines, stacked RAT bars | precise, telecom-specific charts |
| Tables | TanStack Table + virtualisation | lists of millions of subscribers, events, TACs |
| Forms | React Hook Form + zod (schemas shared with the settings registry) | wizards and settings with inline validation |
| Command bar | ⌘K palette: search MSISDN / IMSI / IMEI / ICCID / TAC, jump to any page or setting | operators work by identifier |
| Auth | OIDC (Keycloak or the operator's IdP), roles from the API | SSO, per-role screens |
| i18n | ICU messages; English first, Amharic ready | Ethiopian operators |
| Quality | Storybook for every component, Playwright end-to-end, axe accessibility checks, visual regression | product-grade consistency |

## 2. Design system (from the prototype)

- **Tokens:** neutral greys with one accent; semantic ok / warning / critical separate from the accent;
  Geist for text, Geist Mono for identifiers and numbers (tabular figures).
- **Evidence encoding** used everywhere a fact appears: Confirmed (GSMA), Observed (our network),
  Specification (third party), Unknown — one badge component, one colour each.
- **Identifiers** (IMSI, MSISDN, IMEI, ICCID, TAC) always in mono, grouped for reading, masked by
  role with an audited reveal.
- **Cards only for objects** (device stage, recommendation, risk); data groups use lines and space.

## 3. Core components

| Component | Shows |
|---|---|
| `IdentityTriplet` | SIM · Number · Device nodes with binding state, source, confidence, since-when |
| `DeviceStage` | device photo (or type illustration), name, quick facts, capability cells with evidence |
| `CapabilityMatrix` | radio / voice / wireless / SIM / positioning, each value with its evidence badge |
| `Lifeline` | swimlanes (SIM, number, device, network use) on a time axis with event markers and tooltips |
| `BandChart` | NR / LTE bands on a log frequency axis, operator bands highlighted |
| `NextBestAction` | recommendation with reasons and one-click actions (role-gated, audited) |
| `RiskRing` | risk score with the signals behind it |
| `SpecSheet` | grouped specification list |
| `SourcesTable` | every fact with value, source and evidence |
| `SegmentBuilder`, `CampaignWizard`, `RuleBuilder`, `SettingsWindow` | per CONFIGURATION.md and RULES.md |

## 4. Pages (first release)

Operate: Overview · Live activity · Subscriber · Device (model and single IMEI) · Fraud & EIR cases.
Insights: Device landscape · Network readiness · Trends. Engage: Segments · Campaigns · Device settings.
Configure: per CONFIGURATION.md. Help: guides rendered from `docs/guides`.

## 5. Images

The catalog stores a photo per model with licence and attribution. Production: images from the
licensed device-data source. Lab: Wikimedia Commons photos cut out on a neutral stage (Apple Vision
cut-out tool, `tools/catalog-builder/cutout.swift`), device-type illustration when none exists.

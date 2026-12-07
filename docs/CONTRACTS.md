# DeviceLens — Contracts (binding for all modules and the console)

## 1. Services, ports, environment

| Service | Port | Image | Talks to |
|---|---|---|---|
| devicelens-collector | 8420 (HTTP feeds + actuator), 3868 Diameter mirror, 2905 M3UA mirror | `devicelens/collector` | Kafka |
| devicelens-eir | 8425, 3869 Diameter S13 | `devicelens/eir` | Kafka |
| devicelens-detector | 8430 | `devicelens/detector` | Kafka, Postgres (schema `detector`) |
| devicelens-identity | 8440 | `devicelens/identity` | Kafka, Postgres (`identity`) |
| devicelens-intelligence | 8450 | `devicelens/intelligence` | Kafka, Postgres (`intelligence`), ClickHouse |
| devicelens-campaigns | 8460 | `devicelens/campaigns` | Kafka, Postgres (`campaigns`), SMPP |
| devicelens-control | 8470 (API), console served at `/` | `devicelens/control` | Postgres (`control`), the services above |
| labgen (lab) | 8490 | `devicelens/labgen` | Kafka, collector HTTP |
| smppsim (lab) | 8495 HTTP, 2775 SMPP | `devicelens/smppsim` | — |

Common env: `KAFKA_BOOTSTRAP`, `PG_URL`, `PG_USER`, `PG_PASSWORD`, `CH_URL`, `CH_USER`, `CH_PASSWORD`,
`DEVICELENS_TENANT`, `DEVICELENS_SITE`. Lab defaults are in each `application.yml`.

## 2. Kafka topics (values Protobuf, `platform/devicelens-proto`)

| Topic | Key | Value | Producer → consumers |
|---|---|---|---|
| `dmc.obs.raw` | `tenant\|imsi` | Observation | collector, eir, labgen → detector |
| `dmc.events` | `tenant\|imsi` | DeviceEvent | detector → intelligence (cases, ClickHouse), campaigns (triggers) |
| `dmc.changes` | `tenant\|imsi` | TripletChange | detector → intelligence (ClickHouse) |
| `dmc.state` (compacted) | `tenant\|imsi` | SubscriberState | detector → intelligence (Postgres hot state) |
| `dmc.identity` (compacted) | `tenant\|imsi` | Binding | detector → identity |
| `dmc.eir.policy` (compacted) | `tenant\|kind\|value` | EirPolicyEntry | intelligence → eir, detector |
| `dmc.collector.stats` | `collectorId\|adapter\|link` | CollectorStats | collector, eir → intelligence |
| `dmc.rules` (compacted) | `tenant` | RuleSet JSON | control → detector |
| `dmc.catalog` (compacted) | `tac` | CatalogEntry JSON | intelligence → detector |

## 3. Console API (Control Center, prefix `/api/v1`, JSON, `Authorization: Bearer <jwt>`)

Paged list: `{ "items": T[], "total": number, "page": number, "size": number }`. Times: ISO-8601 strings.
Errors: `{ "error": string, "detail"?: string }` with HTTP status. Identifiers are strings.

```ts
type Evidence = "confirmed" | "observed" | "inferred" | "unknown";
type Severity = "INFO" | "LOW" | "MEDIUM" | "HIGH" | "CRITICAL";
type Rat = "GERAN" | "UTRAN" | "EUTRAN" | "NR";
type BindingState = "CONFIRMED" | "STALE" | "CONFLICT" | "PENDING" | "NO_MSISDN" | "UNKNOWN";
interface Source { collectorId?: string; site?: string; adapter?: string; mode?: string; link?: string; peer?: string; node?: string; interface?: string }
interface Valued<T> { value: T | null; evidence: Evidence; source?: string }

interface DeviceSummary {
  tac: string; modelId?: string; brand?: string; name?: string; modelCode?: string; deviceType?: string;
  os?: string; releaseYear?: number; imageUrl?: string;
  caps: { gsm: Valued<boolean>; umts: Valued<boolean>; lte: Valued<boolean>; nr: Valued<boolean>;
          volte: Valued<boolean>; vonr: Valued<boolean>; vowifi: Valued<boolean>; esim: Valued<boolean>;
          nfc: Valued<boolean>; dualSim: Valued<boolean>; wifi?: string };
  nrBands: string[]; supportsOurNr: boolean; tags: string[];
}
interface SubscriberView {
  tenant: string; imsi: string; msisdn?: string; iccid?: string; bindingState: BindingState; bindingConfidence: number;
  bindingSources: { kind: string; count: number; last: string }[];
  imei?: string /* masked unless role allows */; imeisvSv?: string; device?: DeviceSummary; deviceSince?: string;
  firstSeen: string; lastSeen: string; lastSource?: Source; roaming: boolean; iot: boolean;
  ratMix30d: Record<Rat, number>; lastRat?: Rat; lastLocation?: { area?: string; cell?: string; region?: string };
  counts: { devices30d: number; devices12m: number; simsAllTime: number; cells30d: number; regions30d: number };
  risk: { score: number; level: "low" | "medium" | "high"; signals: { name: string; value: string }[] };
  recommendations: { id: string; title: string; reason: string[]; actions: { id: string; label: string }[] }[];
}
interface TimelineItem { at: string; lane: "SIM" | "NUMBER" | "DEVICE" | "NETWORK"; type: string; title: string; detail: string; source?: Source; severity?: Severity }
interface DeviceEvent { id: string; version: number; at: string; type: string; subkind?: string; severity: Severity;
  imsi: string; msisdn?: string; imei?: string; tac?: string; device?: string; previous?: { imsi?: string; msisdn?: string; imei?: string; tac?: string };
  confidence: number; roaming: boolean; ruleId?: string; source?: Source; details: Record<string, string> }
interface ModelView extends DeviceSummary { tacs: string[]; modelCodes: string[]; specs: Record<string, Record<string, string>>;
  sources: { fact: string; value: string; source: string; evidence: Evidence }[];
  network: { subscribers: number; growth90d: number; usedNrShare: number; fraudEvents30d: number; weekly: { week: string; subscribers: number }[] } }
```

| Method | Path | Returns |
|---|---|---|
| POST | `/auth/login` `{username,password}` | `{token, user:{username, displayName, roles[]}}` |
| GET | `/auth/me` | user |
| GET | `/search?q=` | `{ subscribers: {imsi,msisdn}[], devices: {tac,name}[], models: {modelId,name}[] }` |
| GET | `/subscribers/{id}` (MSISDN, IMSI, IMEI or ICCID) | `SubscriberView` |
| GET | `/subscribers/{id}/timeline?from=&to=` | `TimelineItem[]` |
| GET | `/subscribers/{id}/activity?days=30` | `{ days: {date, observations}[], ratMix: Record<Rat,number>, locations: {region, area, share}[] }` |
| GET | `/subscribers/{id}/related` | `{ simsOnDevice: {imsi, lastSeen}[], devicesForSim: {imei, tac, name, from, to}[] }` |
| GET | `/devices/models/{modelId}` | `ModelView` |
| GET | `/devices/tac/{tac}` | `DeviceSummary` |
| GET | `/devices/imei/{imei}` | `{ device: DeviceSummary, currentSim?: {imsi, msisdn}, sims: {imsi, from, to}[], softwareVersions: {sv, from}[] }` |
| GET | `/catalog?q=&type=&evidence=&page=&size=` | paged `DeviceSummary` |
| PUT | `/catalog/{tac}` | overrides → `DeviceSummary` |
| POST | `/catalog/import?format=gsma\|lab` (multipart) | `{ imported, updated, skipped, unmappedColumns[] }` |
| GET | `/insights/overview` | `{ subscribers, devices, models, obsPerSec, eventsToday, openCases, readiness:{lte,volte,nr}:{capable,used}, eventsByType:{type,count}[], last24h:{hour,observations,events}[] }` |
| GET | `/insights/landscape` | `{ total, byType, byBrand, byOs, topModels:{modelId,name,brand,count,share}[] }` |
| GET | `/insights/readiness` | `{ total, capabilities:{capability, capable, used, unknown}[], gaps:{id,name,count}[] }` |
| GET | `/insights/trends?days=` | `{ days:{date,newSubscribers,deviceChanges,upgrades,downgrades,simSwaps,fraudEvents}[] }` |
| GET | `/insights/data-quality` | `{ collectors:{collectorId,adapter,link,ratePerSec,completeness:{imsi,msisdn,imei},dedupRatio,errors}[] }` |
| GET | `/events?type=&severity=&from=&to=&page=` | paged `DeviceEvent` |
| GET | `/events/stream` (SSE) | `DeviceEvent` per message |
| GET / PATCH | `/cases`, `/cases/{id}` | case `{id,type,severity,subject,status,openedAt,updatedAt,eventCount,assignee,note}` |
| GET / POST / DELETE | `/eir/lists`, `/eir/lists/{id}` | entries `{id,kind,value,list,origin,reason,expiresAt}` |
| GET | `/eir/status` | `{ sites:{site, role, mode, answersPerSec, p99Ms, white, grey, black, failOpen}[] }` |
| GET / POST / PUT / DELETE | `/segments`, `/segments/{id}`; POST `/segments/preview` | segment `{id,name,description,filter,count}`; preview `{count, reachable, otaCapable, sample[]}` |
| GET / POST / PUT | `/campaigns`, `/campaigns/{id}`; POST `/campaigns/{id}/{start\|pause\|stop\|approve}` | campaign (CONFIGURATION/SPEC §6) |
| GET | `/campaigns/{id}/deliveries?page=` | paged `{msisdn, status, reason, at}` |
| GET / PUT | `/rules`, `/rules/{id}`; POST `/rules/{id}/backtest` | rule (RULES.md §1) |
| GET / PUT | `/settings`, `/settings/{section}` | settings registry (CONFIGURATION.md §1) |
| GET | `/sources` | collectors with links, rates, completeness, last heartbeat |
| GET / POST / PATCH | `/connectors`, `/connectors/{id}` | Device Data API clients, webhooks, exports, NAP |
| GET / POST / PATCH | `/users`, `/users/{id}`; GET `/audit?page=` | users, audit entries |

### 3.1 Reports (Device Intelligence)

| Method | Path | Returns |
|---|---|---|
| GET | `/reports` | library: `{id, title, category, description, audience, params[], columns[], chart}`; `custom` lists `dimensions[]`, `measures{}` |
| POST | `/reports/{id}/run` `{params}` (custom: `{dimensions[], measures[], params}`) | `{runId, title, columns[], rows[], chart, summary, generatedAt, tookMs}` |
| GET | `/reports/runs`, `/reports/runs/{runId}?format=json\|csv\|html` | history; result as JSON, CSV (UTF-8 BOM, formula-safe) or a printable HTML document |
| GET / POST / DELETE | `/reports/schedules`, `/reports/schedules/{id}` | `{reportId, name, params, every: DAILY\|WEEKLY\|MONTHLY, atHour, webhookUrl?}`; deliveries POST the CSV signed with `X-DeviceLens-Signature` |

### 3.2 Internal calls
Services behind the Control Center accept `/api/v1/**` only with `X-Service-Key` (the deployment
service key); the gateway adds it together with `X-DeviceLens-Actor` and `X-DeviceLens-Roles`.
Users never call services directly. The Device Data API (`/device-data/v1`) uses its own API keys.

## 4. Device Data API (for connectors such as NAP; Device Intelligence, prefix `/device-data/v1`, API key)

| Path | Returns |
|---|---|
| `GET /sim-change?msisdn=` | `{ msisdn, latestSimChange: string\|null, source: "provisioning"\|"signalling"\|null, confidence, windowStart?: string }` |
| `GET /device-change?msisdn=` | `{ msisdn, latestDeviceChange: string\|null, confidence }` |
| `GET /recycling?msisdn=&since=` | `{ msisdn, recycled: boolean\|null, at?: string }` |
| `GET /device?msisdn=` | `{ msisdn, tac, brand, model, deviceType, imei?: string }` (`imei` only with scope) |
Unknown numbers return `200` with null values and `"known": false`, never a false "no".

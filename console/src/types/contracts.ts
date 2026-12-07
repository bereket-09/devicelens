// DeviceLens — Contracts (Binding for console API)

export type Evidence = "confirmed" | "observed" | "inferred" | "unknown";
export type Severity = "INFO" | "LOW" | "MEDIUM" | "HIGH" | "CRITICAL";
export type Rat = "GERAN" | "UTRAN" | "EUTRAN" | "NR";
export type BindingState = "CONFIRMED" | "STALE" | "CONFLICT" | "PENDING" | "NO_MSISDN" | "UNKNOWN";

export interface Source {
  collectorId?: string;
  site?: string;
  adapter?: string;
  mode?: string;
  link?: string;
  peer?: string;
  node?: string;
  interface?: string;
}

export interface Valued<T> {
  value: T | null;
  evidence: Evidence;
  source?: string;
}

export interface DeviceSummary {
  tac: string;
  modelId?: string;
  brand?: string;
  name?: string;
  modelCode?: string;
  deviceType?: string;
  os?: string;
  releaseYear?: number;
  imageUrl?: string;
  highlights?: { label: string; value: string; sub?: string }[];
  ourNrBands?: string[];
  caps: {
    gsm: Valued<boolean>;
    umts: Valued<boolean>;
    lte: Valued<boolean>;
    nr: Valued<boolean>;
    volte: Valued<boolean>;
    vonr: Valued<boolean>;
    vowifi: Valued<boolean>;
    esim: Valued<boolean>;
    nfc: Valued<boolean>;
    dualSim: Valued<boolean>;
    wifi?: string;
  };
  nrBands: string[];
  supportsOurNr: boolean | null;
  tags: string[];
}

export interface SubscriberView {
  tenant: string;
  imsi: string;
  msisdn?: string;
  iccid?: string;
  bindingState: BindingState;
  bindingConfidence: number;
  bindingSources: { kind: string; count: number; last: string }[];
  imei?: string; /* masked unless role allows */
  imeisvSv?: string;
  device?: DeviceSummary;
  deviceSince?: string;
  firstSeen: string;
  lastSeen: string;
  lastSource?: Source;
  roaming: boolean;
  iot: boolean;
  ratMix30d: Record<Rat, number>;
  lastRat?: Rat;
  lastLocation?: { area?: string; cell?: string; region?: string };
  counts: {
    devices30d: number;
    devices12m: number;
    simsAllTime: number;
    cells30d: number;
    regions30d: number;
  };
  risk: {
    score: number;
    level: "low" | "medium" | "high" | "unknown";
    signals: { name: string; value: string }[];
  };
  recommendations: {
    id: string;
    title: string;
    reason: string[];
    actions: { id: string; label: string }[];
  }[];
}

export interface TimelineItem {
  at: string;
  lane: "SIM" | "NUMBER" | "DEVICE" | "NETWORK" | "LOCATION" | "RISK";
  type: string;
  title: string;
  detail: string;
  source?: Source;
  severity?: Severity;
}

export interface DeviceEvent {
  id: string;
  version: number;
  at: string;
  type: string;
  subkind?: string;
  severity: Severity;
  imsi: string;
  msisdn?: string;
  imei?: string;
  tac?: string;
  device?: string;
  previous?: {
    imsi?: string;
    msisdn?: string;
    imei?: string;
    tac?: string;
  };
  confidence: number;
  roaming: boolean;
  ruleId?: string;
  source?: Source;
  details: Record<string, string>;
}

export interface ModelView extends DeviceSummary {
  tacs: string[];
  modelCodes: string[];
  specs: Record<string, Record<string, string>>;
  sources: {
    fact: string;
    value: string;
    source: string;
    evidence: Evidence;
  }[];
  network: {
    subscribers: number;
    growth90d: number;
    usedNrShare: number;
    fraudEvents30d: number;
    weekly: { week: string; subscribers: number }[];
  };
}

export interface PagedList<T> {
  items: T[];
  total: number;
  page: number;
  size: number;
}

// User & Auth
export interface User {
  username: string;
  displayName: string;
  roles: ("admin" | "fraud" | "marketing" | "viewer")[];
  tenant?: string;
  email?: string;
  lastLogin?: string;
}

export interface AuthResponse {
  token: string;
  user: User;
}

// Search
export interface SearchResult {
  subscribers: { imsi: string; msisdn?: string; name?: string; device?: string }[];
  devices: { tac: string; name: string; brand: string }[];
  models: { modelId: string; name: string; brand: string }[];
}

// Subscriber Activity & Related
export interface SubscriberActivity {
  days: { date: string; observations: number }[];
  ratMix: Record<Rat, number>;
  /** share of active days on each radio, 0..1 */
  ratShare?: Partial<Record<Rat, number>>;
  activeDays?: number;
  locations: { region: string; area: string; share: number }[];
}

export interface SubscriberRelated {
  simsOnDevice: { imsi: string; lastSeen: string; isCurrent: boolean }[];
  devicesForSim: { imei: string; tac: string; name: string; from: string; to?: string; isCurrent: boolean }[];
}

// Single IMEI View
export interface SingleImeiView {
  device: DeviceSummary;
  imei: string;
  currentSim?: { imsi: string; msisdn?: string };
  sims: { imsi: string; msisdn?: string; from: string; to?: string; isCurrent: boolean }[];
  softwareVersions: { sv: string; from: string; to?: string }[];
}

// Fraud & EIR
export interface FraudCase {
  id: string;
  type: string;
  severity: Severity;
  subject: string; // IMSI or IMEI or MSISDN
  subjectType: "IMSI" | "IMEI" | "MSISDN";
  status: "OPEN" | "INVESTIGATING" | "CLOSED" | "FALSE_POSITIVE";
  openedAt: string;
  updatedAt: string;
  eventCount: number;
  assignee?: string;
  note?: string;
  events?: DeviceEvent[];
  /** Risk score that opened the case and the signals behind it (case engine). */
  score?: number | null;
  scoring?: { score: number; threshold: number; windowDays: number; reasons: { type?: string; combo?: string; count?: number; points: number; last?: string; note?: string }[] } | null;
}

export interface EirEntry {
  id: string;
  kind: "IMEI" | "IMSI" | "TAC" | "RANGE";
  value: string;
  list: "BLACK" | "GREY" | "WHITE";
  origin: "MANUAL" | "RULE" | "CEIR" | "GSMA";
  reason: string;
  expiresAt?: string;
  createdAt: string;
  createdBy?: string;
}

export interface EirSiteStatus {
  site: string;
  role: "OBSERVER" | "PRE_FILTER" | "FULL";
  mode: "SHADOW" | "LIVE";
  answersPerSec: number;
  p99Ms: number;
  white: number;
  grey: number;
  black: number;
  failOpen: boolean;
}

// Insights
export interface OverviewInsights {
  catalogCoverage?: number;
  upgradesToday?: number;
  deviceChangesToday?: number;
  simSwapsToday?: number;
  collectorsReporting?: number;
  sitesReporting?: number;
  subscribers: number;
  devices: number;
  models: number;
  obsPerSec: number;
  eventsToday: number;
  openCases: number;
  readiness: {
    lte: { capable: number; used: number };
    volte: { capable: number; used: number };
    nr: { capable: number; used: number };
  };
  eventsByType: { type: string; count: number }[];
  last24h: { hour: string; observations: number; events: number }[];
}

export interface LandscapeInsights {
  total: number;
  byType: Record<string, number>;
  byBrand: Record<string, number>;
  byOs: Record<string, number>;
  topModels: {
    modelId: string;
    name: string;
    brand: string;
    count: number;
    share: number;
  }[];
}

export interface ReadinessInsights {
  total: number;
  capabilities: {
    capability: string;
    capable: number;
    used: number;
    unknown: number;
  }[];
  gaps: {
    id: string;
    name: string;
    count: number;
    description: string;
  }[];
}

export interface TrendsInsights {
  days: {
    date: string;
    newSubscribers: number;
    deviceChanges: number;
    upgrades: number;
    downgrades: number;
    simSwaps: number;
    fraudEvents: number;
  }[];
}

export interface CollectorQuality {
  collectorId: string;
  adapter: string;
  link: string;
  ratePerSec: number;
  completeness: {
    imsi: number;
    msisdn: number;
    imei: number;
  };
  dedupRatio: number;
  errors: number;
  lastHeartbeat: string;
}

// Segments & Campaigns
export interface SegmentFilter {
  brand?: string[];
  os?: string[];
  deviceType?: string[];
  ratCapable?: Rat[];
  ratObserved?: Rat[];
  region?: string[];
  capabilities?: string[];
  roaming?: boolean;
  iot?: boolean;
  eventsWithinDays?: { eventType: string; days: number };
  notOnNr?: boolean;
}

export interface Segment {
  id: string;
  name: string;
  description: string;
  filter: SegmentFilter;
  /** the filter as the API stores it (for display) */
  rawFilter?: Record<string, any>;
  count: number;
  createdAt: string;
  updatedAt: string;
}

export interface SegmentPreview {
  count: number;
  reachable: number;
  otaCapable: number;
  sample: {
    imsi: string;
    msisdn?: string;
    device: string;
    region?: string;
  }[];
}

export interface Campaign {
  id: string;
  name: string;
  segmentId: string;
  segmentName: string;
  type: "ONE_OFF" | "TRIGGERED";
  triggerEvent?: string;
  channel: "SMS" | "OTA_SETTINGS" | "USSD" | "WEBHOOK";
  status: "DRAFT" | "PENDING_APPROVAL" | "APPROVED" | "ACTIVE" | "PAUSED" | "COMPLETED";
  scheduledStart?: string;
  rateLimitPerSec: number;
  quietHours: { enabled: boolean; start: string; end: string };
  messageTemplate: string;
  deviceSettingsProfileId?: string;
  stats: {
    targeted: number;
    sent: number;
    delivered: number;
    failed: number;
  };
  createdAt: string;
  updatedAt: string;
  createdBy?: string;
  approvedBy?: string;
  /** HAL links from the server: only the actions this campaign allows now, for the caller. */
  links?: Record<string, { href: string; method?: string }>;
}

export interface CampaignDelivery {
  id: string;
  campaignId: string;
  msisdn: string;
  status: "SENT" | "DELIVERED" | "FAILED" | "SUPPRESSED";
  reason?: string;
  at: string;
}

export interface DeviceSettingsProfile {
  id: string;
  name: string;
  apn: string;
  authType: "PAP" | "CHAP" | "NONE";
  username?: string;
  password?: string;
  proxyHost?: string;
  proxyPort?: number;
  mmscUrl?: string;
  pinType: "USER_PIN" | "NETWORK_PIN" | "NONE";
  defaultForNewDevices: boolean;
  updatedAt: string;
}

// Detection Rules
export interface DetectionRule {
  id: string;
  name: string;
  description: string;
  template: string; // e.g. "SIM_BOX_SUSPECT"
  isCustom: boolean;
  celExpression?: string;
  parameters: Record<string, number | string | boolean>;
  scope: {
    tenants?: string[];
    regions?: string[];
    deviceTypes?: string[];
    imsiPrefixes?: string[];
    roamingOnly?: boolean;
    homeOnly?: boolean;
  };
  exceptions: {
    tacAllowlist?: string[];
    imsiAllowlist?: string[];
  };
  mode: "OFF" | "SHADOW" | "ALERT" | "CASE" | "ENFORCE";
  severity: Severity;
  actions: {
    emitEvent: boolean;
    openCase: boolean;
    addToGreyListHours?: number;
    addToBlackList?: boolean;
    webhookUrl?: string;
    triggerCampaignId?: string;
  };
  suppression: {
    cooldownHours: number;
    maxAlertsPerHour: number;
  };
  version: number;
  updatedBy: string;
  updatedAt: string;
}

export interface BacktestResult {
  ruleId: string;
  windowDays: number;
  observationsReplayed: number;
  matchesCurrent: number;
  matchesNew: number;
  differenceCount: number;
  sampleHits: {
    subject: string;
    subjectType: string;
    at: string;
    matchedBy: string;
    details: Record<string, string>;
  }[];
}

// Connectors & API Clients
export interface ConnectorClient {
  id: string;
  name: string;
  type: "DEVICE_DATA_API" | "NAP_CAMARA" | "WEBHOOK" | "BI_EXPORT" | "SIEM_EXPORT";
  apiKeyPrefix: string;
  scopes: string[];
  status: "ACTIVE" | "REVOKED";
  targetUrl?: string;
  requests24h: number;
  lastUsed?: string;
  createdAt: string;
}

// System & Audit
export interface AuditEntry {
  id: string;
  at: string;
  user: string;
  role: string;
  action: string;
  targetType: string;
  targetId: string;
  details: string;
  diff?: { before: unknown; after: unknown };
}

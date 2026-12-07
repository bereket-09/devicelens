import { SettingDefinition, SettingsSection } from '../types/configuration';

export const SETTINGS_SECTIONS: SettingsSection[] = [
  {
    id: "sources",
    title: "Data sources",
    description: "Manage collector adapters, link configurations, deduplication filters and completeness thresholds.",
    tabs: [
      { id: "collectors", label: "Collectors & links" },
      { id: "dedup", label: "De-dup & heartbeat" },
      { id: "completeness", label: "Completeness report" }
    ]
  },
  {
    id: "identity",
    title: "Identity",
    description: "Binding resolution policies, authoritative feeds, freshness timeouts, and no-number SIM rules.",
    tabs: [
      { id: "sources", label: "Binding sources" },
      { id: "lookups", label: "Active lookups (Sh/SLh)" },
      { id: "freshness", label: "Freshness thresholds" },
      { id: "no-number", label: "No-number SIMs" },
      { id: "readiness", label: "Resolution rates" }
    ]
  },
  {
    id: "rules",
    title: "Detection rules",
    description: "Thresholds, scopes, exception allowlists, suppression limits and rule lifecycle.",
    tabs: [
      { id: "templates", label: "Templates" },
      { id: "custom", label: "Custom rules (CEL)" },
      { id: "allowlists", label: "Allowlists" },
      { id: "approvals", label: "Versions & approvals" }
    ]
  },
  {
    id: "eir",
    title: "EIR Gateway",
    description: "Diameter S13 / MAP CheckIMEI site roles, latency budget, auto-bypass safety, and shadow mode.",
    tabs: [
      { id: "roles", label: "Site roles" },
      { id: "lists", label: "Lists & sync" },
      { id: "safety", label: "Latency & fail-open" },
      { id: "shadow", label: "Shadow comparison" }
    ]
  },
  {
    id: "campaigns",
    title: "Campaigns & engagement",
    description: "SMPP delivery gateway, binary OTA WAP push credentials, quiet hours, and frequency capping.",
    tabs: [
      { id: "channels", label: "Delivery channels" },
      { id: "consent", label: "Consent & opt-out" },
      { id: "limits", label: "Quiet hours & throttling" },
      { id: "approvals", label: "Approval workflow" }
    ]
  },
  {
    id: "connectors",
    title: "Connectors",
    description: "External Device Data API clients, NAP / CAMARA endpoints, webhooks and BI exports.",
    tabs: [
      { id: "api-clients", label: "Device Data API" },
      { id: "nap", label: "NAP / CAMARA connector" },
      { id: "webhooks", label: "Webhooks" },
      { id: "exports", label: "Exports & feeds" }
    ]
  },
  {
    id: "catalog",
    title: "Device catalog",
    description: "GSMA TS.06 imports, Osmocom synchronization, TAC manual overrides, and TAC classification.",
    tabs: [
      { id: "sources", label: "Data feeds" },
      { id: "overrides", label: "Manual overrides" },
      { id: "rules", label: "Device-type rules" }
    ]
  },
  {
    id: "privacy",
    title: "Privacy & retention",
    description: "Tokenisation, role-based identifier reveal auditing, retention TTLs, and GDPR/local erasure.",
    tabs: [
      { id: "masking", label: "Identifier masking" },
      { id: "retention", label: "Data retention TTLs" },
      { id: "erasure", label: "Erasure requests" }
    ]
  },
  {
    id: "tenants",
    title: "Tenants",
    description: "Multi-tenant configuration, IMSI/MSISDN range allocations, MNO vs MVNO editions, and quotas.",
    tabs: [
      { id: "list", label: "Tenant partitions" },
      { id: "ranges", label: "Range assignments" },
      { id: "quotas", label: "Capacity quotas" }
    ]
  },
  {
    id: "users",
    title: "Users & access",
    description: "User directories, SSO OpenID Connect integration, role definitions, and immutable audit logs.",
    tabs: [
      { id: "users", label: "Operators" },
      { id: "roles", label: "Role permissions" },
      { id: "sso", label: "Single Sign-On (SSO)" },
      { id: "audit", label: "Audit log" }
    ]
  },
  {
    id: "system",
    title: "System & storage",
    description: "Kafka topic retentions, ClickHouse table partitions, licenses, performance profiles, and health.",
    tabs: [
      { id: "storage", label: "Storage & queues" },
      { id: "performance", label: "Performance profile" },
      { id: "licence", label: "Licences" },
      { id: "health", label: "Cluster health" }
    ]
  }
];

export const MOCK_SETTINGS_DEFINITIONS: SettingDefinition[] = [
  // Identity freshness
  {
    key: "identity.freshness.campaigns",
    section: "identity",
    tab: "freshness",
    label: "Maximum number binding age for campaigns",
    help: "Older bindings are skipped during audience expansion so messages do not reach a number that has migrated.",
    type: "duration",
    unit: "days",
    defaultValue: 30,
    currentValue: 30,
    scope: "global",
    applies: "live",
    requiredRole: "marketing",
    sourceLayer: "console"
  },
  {
    key: "identity.freshness.fraud",
    section: "identity",
    tab: "freshness",
    label: "Maximum binding age for fraud evaluation",
    help: "Historical threshold used when verifying whether an identity triplet binding is currently stable.",
    type: "duration",
    unit: "days",
    defaultValue: 14,
    currentValue: 14,
    scope: "global",
    applies: "live",
    requiredRole: "fraud",
    sourceLayer: "built-in"
  },
  {
    key: "identity.lookups.sh_rate_cap",
    section: "identity",
    tab: "lookups",
    label: "Active Diameter Sh lookup rate cap",
    help: "Protects HSS / UDM from overload by throttling asynchronous MSISDN enrichment queries.",
    type: "number",
    unit: "req/sec",
    defaultValue: 500,
    currentValue: 350,
    scope: "global",
    applies: "live",
    requiredRole: "admin",
    sourceLayer: "console"
  },
  {
    key: "identity.lookups.quiet_hours_enabled",
    section: "identity",
    tab: "lookups",
    label: "Suspend active lookups during maintenance window",
    help: "Disables Sh / SLh probing between 01:00 and 05:00 local time.",
    type: "boolean",
    defaultValue: true,
    currentValue: true,
    scope: "global",
    applies: "live",
    requiredRole: "admin",
    sourceLayer: "console"
  },
  // Data sources
  {
    key: "sources.dedup.window_seconds",
    section: "sources",
    tab: "dedup",
    label: "Observation deduplication window",
    help: "Identical observations for the same IMSI and IMEI received within this window are coalesced.",
    type: "number",
    unit: "seconds",
    defaultValue: 60,
    currentValue: 60,
    scope: "global",
    applies: "restart",
    requiredRole: "admin",
    sourceLayer: "startup",
    isLocked: false
  },
  {
    key: "sources.heartbeat.timeout_seconds",
    section: "sources",
    tab: "dedup",
    label: "Collector heartbeat alert threshold",
    help: "Alerts the operator when an active collector stops emitting statistics.",
    type: "number",
    unit: "seconds",
    defaultValue: 30,
    currentValue: 30,
    scope: "global",
    applies: "live",
    requiredRole: "admin",
    sourceLayer: "built-in"
  },
  // EIR Gateway
  {
    key: "eir.safety.latency_budget_ms",
    section: "eir",
    tab: "safety",
    label: "Diameter S13 response latency budget",
    help: "If EIR decision takes longer than this budget, response defaults immediately to white-list.",
    type: "number",
    unit: "milliseconds",
    defaultValue: 25,
    currentValue: 20,
    scope: "global",
    applies: "live",
    requiredRole: "admin",
    sourceLayer: "console"
  },
  {
    key: "eir.safety.fail_open",
    section: "eir",
    tab: "safety",
    label: "Fail-open on policy synchronization stall",
    help: "Always return White (permit registration) if local cache policy is older than 60 seconds.",
    type: "boolean",
    defaultValue: true,
    currentValue: true,
    scope: "global",
    applies: "live",
    requiredRole: "admin",
    sourceLayer: "built-in"
  },
  // Campaigns
  {
    key: "campaigns.limits.rate_limit_smsc",
    section: "campaigns",
    tab: "limits",
    label: "Global SMSC throughput limit",
    help: "Maximum outbound SMPP submit_sm PDUs dispatched per second across all active campaigns.",
    type: "number",
    unit: "messages/sec",
    defaultValue: 200,
    currentValue: 150,
    scope: "global",
    applies: "live",
    requiredRole: "marketing",
    sourceLayer: "console"
  },
  {
    key: "campaigns.consent.dnd_enforced",
    section: "campaigns",
    tab: "consent",
    label: "Enforce National Do-Not-Disturb (DND) Registry",
    help: "Hard gate preventing commercial promotional campaigns from messaging opted-out subscribers.",
    type: "boolean",
    defaultValue: true,
    currentValue: true,
    scope: "global",
    applies: "live",
    requiredRole: "admin",
    sourceLayer: "built-in"
  },
  // Privacy
  {
    key: "privacy.masking.imei_middle_digits",
    section: "privacy",
    tab: "masking",
    label: "Mask IMEI serial digits in operator views",
    help: "Displays 35947319 41 **** * for viewers without elevated fraud investigation privileges.",
    type: "boolean",
    defaultValue: true,
    currentValue: true,
    scope: "global",
    applies: "live",
    requiredRole: "admin",
    sourceLayer: "built-in"
  },
  {
    key: "privacy.retention.raw_obs_days",
    section: "privacy",
    tab: "retention",
    label: "Raw signalling observation retention in Kafka",
    help: "Compacted retention period for raw observation topic before Kafka segment cleanup.",
    type: "number",
    unit: "days",
    defaultValue: 7,
    currentValue: 7,
    scope: "global",
    applies: "restart",
    requiredRole: "admin",
    sourceLayer: "startup",
    isLocked: true
  }
];

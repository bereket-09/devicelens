import {
  SubscriberView, ModelView, DeviceSummary, DeviceEvent, FraudCase,
  EirEntry, EirSiteStatus, Segment, Campaign, CampaignDelivery,
  DeviceSettingsProfile, DetectionRule, ConnectorClient, User, AuditEntry,
  SegmentPreview, SingleImeiView, PagedList, SearchResult, BacktestResult
} from '../types/contracts';
import { SettingDefinition } from '../types/configuration';

import { MOCK_HERO_SUBSCRIBER, MOCK_OTHER_SUBSCRIBERS, MOCK_TIMELINE, MOCK_ACTIVITY, MOCK_RELATED, MOCK_SINGLE_IMEI } from './subscribers';
import { MOCK_MODELS } from './devices';
import { MOCK_EVENTS } from './events';
import { MOCK_OVERVIEW_INSIGHTS, MOCK_LANDSCAPE_INSIGHTS, MOCK_READINESS_INSIGHTS, MOCK_TRENDS_INSIGHTS, MOCK_COLLECTORS } from './insights';
import { MOCK_RULES, runMockBacktest } from './rules';
import { SETTINGS_SECTIONS, MOCK_SETTINGS_DEFINITIONS } from './settings';

class MockDatabase {
  subscribers: SubscriberView[] = [MOCK_HERO_SUBSCRIBER, ...MOCK_OTHER_SUBSCRIBERS];
  models: ModelView[] = [...MOCK_MODELS];
  events: DeviceEvent[] = [...MOCK_EVENTS];
  settings: SettingDefinition[] = [...MOCK_SETTINGS_DEFINITIONS];
  rules: DetectionRule[] = [...MOCK_RULES];

  cases: FraudCase[] = [
    {
      id: "CS-2026-0941",
      type: "SIM_BOX_SUSPECT",
      severity: "CRITICAL",
      subject: "359633871928401",
      subjectType: "IMEI",
      status: "OPEN",
      openedAt: "2026-11-16T12:04:18Z",
      updatedAt: "2026-11-16T12:05:00Z",
      eventCount: 7,
      assignee: "Tadesse W.",
      note: "7 distinct IMSIs active in single cell ADM-CTR-110 within 24 hours.",
      events: [MOCK_EVENTS[0]]
    },
    {
      id: "CS-2026-0938",
      type: "SIM_SWAP",
      severity: "HIGH",
      subject: "+999911728491",
      subjectType: "MSISDN",
      status: "INVESTIGATING",
      openedAt: "2026-11-16T11:42:09Z",
      updatedAt: "2026-11-16T11:50:00Z",
      eventCount: 2,
      assignee: "Mekdes T.",
      note: "Old IMSI silent for 36 hours. Customer service ticket pending confirmation.",
      events: [MOCK_EVENTS[2]]
    },
    {
      id: "CS-2026-0930",
      type: "IOT_SIM_IN_HANDSET",
      severity: "CRITICAL",
      subject: "001019900041289",
      subjectType: "IMSI",
      status: "OPEN",
      openedAt: "2026-11-16T11:15:40Z",
      updatedAt: "2026-11-16T11:15:40Z",
      eventCount: 1,
      note: "Smart Metering tariff IMSI running in consumer iPhone 13.",
      events: [MOCK_EVENTS[4]]
    },
    {
      id: "CS-2026-0912",
      type: "BLOCKED_DEVICE",
      severity: "HIGH",
      subject: "357289110029481",
      subjectType: "IMEI",
      status: "CLOSED",
      openedAt: "2026-11-15T18:20:00Z",
      updatedAt: "2026-11-16T09:00:00Z",
      eventCount: 3,
      assignee: "Abebe B.",
      note: "Device blacklisted via CEIR. S13 answered with Black-list check."
    }
  ];

  eirEntries: EirEntry[] = [
    {
      id: "eir-001",
      kind: "IMEI",
      value: "357289110029481",
      list: "BLACK",
      origin: "CEIR",
      reason: "Stolen in Bole Subcity incident #CR-88219",
      createdAt: "2026-11-15T18:00:00Z",
      createdBy: "CEIR Gateway Sync"
    },
    {
      id: "eir-002",
      kind: "IMEI",
      value: "359633871928401",
      list: "GREY",
      origin: "RULE",
      reason: "Automated quarantine via SIM_BOX_SUSPECT rule",
      expiresAt: "2026-11-18T12:04:18Z",
      createdAt: "2026-11-16T12:04:18Z",
      createdBy: "RulesEngine"
    },
    {
      id: "eir-003",
      kind: "TAC",
      value: "00440248",
      list: "BLACK",
      origin: "MANUAL",
      reason: "Bogus test TAC flooding registration requests",
      createdAt: "2026-09-01T10:00:00Z",
      createdBy: "admin"
    },
    {
      id: "eir-004",
      kind: "IMSI",
      value: "001019900041289",
      list: "GREY",
      origin: "RULE",
      reason: "IoT Tariff Violation investigation",
      expiresAt: "2026-11-19T11:15:40Z",
      createdAt: "2026-11-16T11:15:40Z",
      createdBy: "RulesEngine"
    }
  ];

  eirSiteStatus: EirSiteStatus[] = [
    {
      site: "Addis Ababa Core 01",
      role: "FULL",
      mode: "LIVE",
      answersPerSec: 1240,
      p99Ms: 4.8,
      white: 1198,
      grey: 38,
      black: 4,
      failOpen: true
    },
    {
      site: "Adama Core 02",
      role: "PRE_FILTER",
      mode: "LIVE",
      answersPerSec: 680,
      p99Ms: 3.9,
      white: 672,
      grey: 7,
      black: 1,
      failOpen: true
    },
    {
      site: "Bahir Dar Edge 01",
      role: "OBSERVER",
      mode: "SHADOW",
      answersPerSec: 210,
      p99Ms: 2.1,
      white: 209,
      grey: 1,
      black: 0,
      failOpen: true
    }
  ];

  segments: Segment[] = [
    {
      id: "seg-5g-dormant",
      name: "5G-capable, never on 5G",
      description: "Subscribers with confirmed n78 band 5G handsets who have never attached on 5G NR.",
      filter: {
        ratCapable: ["NR"],
        ratObserved: ["EUTRAN", "UTRAN", "GERAN"]
      },
      count: 32080,
      createdAt: "2026-10-15T09:00:00Z",
      updatedAt: "2026-11-16T00:00:00Z"
    },
    {
      id: "seg-volte-fallback",
      name: "VoLTE-capable on 2G/3G Voice",
      description: "Subscribers on 4G LTE whose voice traffic falls back to CSFB.",
      filter: {
        capabilities: ["VoLTE"],
        ratCapable: ["EUTRAN"]
      },
      count: 44400,
      createdAt: "2026-10-20T11:00:00Z",
      updatedAt: "2026-11-16T00:00:00Z"
    },
    {
      id: "seg-esim-migration",
      name: "eSIM-Ready Flagship Fleet",
      description: "Apple iPhone 12+ and Samsung Galaxy S23/S24 users on physical SIM cards.",
      filter: {
        capabilities: ["eSIM"],
        brand: ["Apple", "Samsung"]
      },
      count: 28450,
      createdAt: "2026-11-01T14:30:00Z",
      updatedAt: "2026-11-16T00:00:00Z"
    }
  ];

  campaigns: Campaign[] = [
    {
      id: "camp-5g-welcome",
      name: "Welcome to 5G n78 Fast Lane",
      segmentId: "seg-5g-dormant",
      segmentName: "5G-capable, never on 5G",
      type: "TRIGGERED",
      triggerEvent: "DEVICE_CHANGE",
      channel: "SMS",
      status: "ACTIVE",
      rateLimitPerSec: 50,
      quietHours: { enabled: true, start: "21:00", end: "08:00" },
      messageTemplate: "Welcome! Your new {{device.name}} supports Northwind Mobile 5G. Enjoy complimentary 10 GB 5G data by dialing *100# today.",
      stats: {
        targeted: 32080,
        sent: 12450,
        delivered: 12180,
        failed: 270
      },
      createdAt: "2026-11-05T10:00:00Z",
      updatedAt: "2026-11-16T12:00:00Z"
    },
    {
      id: "camp-ota-apn-push",
      name: "Automated APN Settings Push on New Handset",
      segmentId: "seg-volte-fallback",
      segmentName: "VoLTE-capable on 2G/3G Voice",
      type: "TRIGGERED",
      triggerEvent: "DEVICE_CHANGE",
      channel: "OTA_SETTINGS",
      status: "ACTIVE",
      rateLimitPerSec: 30,
      quietHours: { enabled: false, start: "22:00", end: "07:00" },
      messageTemplate: "Network configuration update",
      deviceSettingsProfileId: "prof-etc-lte",
      stats: {
        targeted: 18200,
        sent: 14100,
        delivered: 13200,
        failed: 900
      },
      createdAt: "2026-10-18T08:30:00Z",
      updatedAt: "2026-11-16T11:30:00Z"
    },
    {
      id: "camp-esim-promo",
      name: "Digital eSIM Activation Invitation",
      segmentId: "seg-esim-migration",
      segmentName: "eSIM-Ready Flagship Fleet",
      type: "ONE_OFF",
      channel: "SMS",
      status: "COMPLETED",
      rateLimitPerSec: 100,
      quietHours: { enabled: true, start: "21:00", end: "08:00" },
      messageTemplate: "Convert your physical SIM to an instant digital eSIM at zero cost in the Northwind app or visit any Northwind Mobile branch.",
      stats: {
        targeted: 28450,
        sent: 28450,
        delivered: 27980,
        failed: 470
      },
      createdAt: "2026-11-02T09:00:00Z",
      updatedAt: "2026-11-08T18:00:00Z"
    }
  ];

  deviceSettingsProfiles: DeviceSettingsProfile[] = [
    {
      id: "prof-etc-lte",
      name: "Northwind Mobile Standard 4G/5G APN",
      apn: "etc.net",
      authType: "PAP",
      username: "",
      password: "",
      mmscUrl: "http://mmsc.example.com:8002",
      pinType: "NETWORK_PIN",
      defaultForNewDevices: true,
      updatedAt: "2026-10-01T00:00:00Z"
    },
    {
      id: "prof-etc-iot",
      name: "Dedicated IoT / M2M APN Profile",
      apn: "m2m.example.com",
      authType: "CHAP",
      username: "m2m_auth",
      password: "•••",
      pinType: "NETWORK_PIN",
      defaultForNewDevices: false,
      updatedAt: "2026-09-15T00:00:00Z"
    }
  ];

  connectors: ConnectorClient[] = [
    {
      id: "conn-nap-camara",
      name: "NAP / CAMARA connector",
      type: "NAP_CAMARA",
      apiKeyPrefix: "dl_nap_8f3a",
      scopes: ["sim-swap", "device-swap", "device-status"],
      status: "ACTIVE",
      targetUrl: "https://nap.example.com/v1/callbacks",
      requests24h: 48210,
      lastUsed: "1 minute ago",
      createdAt: "2026-08-01T10:00:00Z"
    },
    {
      id: "conn-fraud-webhook",
      name: "Central SOC Alert Webhook",
      type: "WEBHOOK",
      apiKeyPrefix: "dl_wh_91b2",
      scopes: ["events:critical", "cases:all"],
      status: "ACTIVE",
      targetUrl: "https://soc.example.com/webhooks/devicelens",
      requests24h: 312,
      lastUsed: "4 minutes ago",
      createdAt: "2026-09-12T14:00:00Z"
    },
    {
      id: "conn-bi-clickhouse",
      name: "Corporate BI ClickHouse Data Pipeline",
      type: "BI_EXPORT",
      apiKeyPrefix: "dl_bi_104e",
      scopes: ["export:daily_triplets", "export:landscape"],
      status: "ACTIVE",
      requests24h: 24,
      lastUsed: "1 hour ago",
      createdAt: "2026-07-20T08:00:00Z"
    }
  ];

  users: User[] = [
    {
      username: "admin",
      displayName: "Mekdes Tadesse",
      roles: ["admin", "fraud", "marketing"],
      tenant: "Northwind Mobile",
      email: "mekdes.t@example.com",
      lastLogin: "2026-11-16T12:00:00Z"
    },
    {
      username: "fraud-analyst",
      displayName: "Tadesse Wolde",
      roles: ["fraud"],
      tenant: "Northwind Mobile",
      email: "tadesse.w@example.com",
      lastLogin: "2026-11-16T11:30:00Z"
    },
    {
      username: "marketing-lead",
      displayName: "Helen Bekele",
      roles: ["marketing"],
      tenant: "Northwind Mobile",
      email: "helen.b@example.com",
      lastLogin: "2026-11-16T10:15:00Z"
    },
    {
      username: "operator-viewer",
      displayName: "Abebe Balcha",
      roles: ["viewer"],
      tenant: "Northwind Mobile",
      email: "abebe.b@example.com",
      lastLogin: "2026-11-16T09:00:00Z"
    }
  ];

  currentUser: User = this.users[0];

  auditLogs: AuditEntry[] = [
    {
      id: "aud-001",
      at: "2026-11-16T12:05:00Z",
      user: "admin",
      role: "admin",
      action: "EIR_GREYLIST_ADD",
      targetType: "IMEI",
      targetId: "359633871928401",
      details: "Added to greylist with 48h expiry following SIM box suspicion"
    },
    {
      id: "aud-002",
      at: "2026-11-16T11:40:00Z",
      user: "fraud-analyst",
      role: "fraud",
      action: "CASE_STATUS_UPDATE",
      targetType: "Case",
      targetId: "CS-2026-0938",
      details: "Changed status from OPEN to INVESTIGATING"
    },
    {
      id: "aud-003",
      at: "2026-11-16T10:15:00Z",
      user: "admin",
      role: "admin",
      action: "SETTING_UPDATE",
      targetType: "Setting",
      targetId: "eir.safety.latency_budget_ms",
      details: "Updated value from 25 to 20 ms (live applied)"
    }
  ];

  // Helper methods
  search(q: string): SearchResult {
    const query = q.trim().toLowerCase().replace(/[\s\+\-\.]/g, '');
    const cleanQ = q.trim().toLowerCase();

    const matchedSubs = this.subscribers.filter(s => {
      const imsi = s.imsi.toLowerCase();
      const msisdn = (s.msisdn || '').toLowerCase().replace(/[\s\+\-]/g, '');
      const imei = (s.imei || '').toLowerCase().replace(/[\s]/g, '');
      const iccid = (s.iccid || '').toLowerCase().replace(/[\s]/g, '');
      return imsi.includes(query) || msisdn.includes(query) || imei.includes(query) || iccid.includes(query);
    }).map(s => ({
      imsi: s.imsi,
      msisdn: s.msisdn,
      name: s.device ? s.device.name : 'Unknown Device',
      device: s.device ? `${s.device.brand} ${s.device.name}` : undefined
    }));

    const matchedDevices = this.models.filter(m => {
      return m.tac.includes(query) || m.tacs.some(t => t.includes(query)) ||
             m.name?.toLowerCase().includes(cleanQ) || m.brand?.toLowerCase().includes(cleanQ);
    }).map(m => ({
      tac: m.tac,
      name: m.name || 'Unknown',
      brand: m.brand || 'Unknown'
    }));

    const matchedModels = this.models.filter(m => {
      return (m.modelId && m.modelId.toLowerCase().includes(cleanQ)) ||
             (m.name && m.name.toLowerCase().includes(cleanQ)) ||
             (m.brand && m.brand.toLowerCase().includes(cleanQ));
    }).map(m => ({
      modelId: m.modelId || m.tac,
      name: m.name || 'Unknown',
      brand: m.brand || 'Unknown'
    }));

    return {
      subscribers: matchedSubs,
      devices: matchedDevices,
      models: matchedModels
    };
  }

  getSubscriber(id: string): SubscriberView | undefined {
    const cleanId = id.trim().replace(/[\s\+\-\.]/g, '');
    return this.subscribers.find(s => {
      return s.imsi.replace(/\s/g, '') === cleanId ||
             (s.msisdn && s.msisdn.replace(/[\s\+\-]/g, '') === cleanId) ||
             (s.imei && s.imei.replace(/\s/g, '') === cleanId) ||
             (s.iccid && s.iccid.replace(/\s/g, '') === cleanId);
    }) || MOCK_HERO_SUBSCRIBER;
  }

  getModel(modelId: string): ModelView | undefined {
    return this.models.find(m => m.modelId === modelId || m.tac === modelId) || this.models[0];
  }

  getTac(tac: string): DeviceSummary | undefined {
    return this.models.find(m => m.tac === tac || m.tacs.includes(tac)) || this.models[0];
  }

  getImei(imei: string): SingleImeiView {
    const cleanImei = imei.replace(/\s/g, '');
    if (cleanImei === MOCK_SINGLE_IMEI.imei) {
      return MOCK_SINGLE_IMEI;
    }
    const tac = cleanImei.slice(0, 8);
    const device = this.getTac(tac) || this.models[0];
    return {
      imei: cleanImei,
      device,
      currentSim: {
        imsi: "001010000042117",
        msisdn: "+999911042117"
      },
      sims: [
        {
          imsi: "001010000042117",
          msisdn: "+999911042117",
          from: "2026-11-02T14:32:00Z",
          isCurrent: true
        }
      ],
      softwareVersions: [
        { sv: "02", from: "2026-11-02T14:32:00Z" }
      ]
    };
  }

  getCatalog(query?: string, type?: string, evidence?: string, page = 1, size = 15): PagedList<DeviceSummary> {
    let items = [...this.models];
    if (query) {
      const q = query.toLowerCase();
      items = items.filter(m =>
        m.name?.toLowerCase().includes(q) ||
        m.brand?.toLowerCase().includes(q) ||
        m.tac.includes(q) ||
        m.modelCode?.toLowerCase().includes(q)
      );
    }
    if (type && type !== "ALL") {
      items = items.filter(m => m.deviceType?.toLowerCase() === type.toLowerCase());
    }
    if (evidence && evidence !== "ALL") {
      items = items.filter(m => m.caps.lte.evidence === evidence || m.caps.nr.evidence === evidence);
    }
    const total = items.length;
    const start = (page - 1) * size;
    return {
      items: items.slice(start, start + size),
      total,
      page,
      size
    };
  }

  updateTacOverride(tac: string, overrides: Partial<DeviceSummary>): DeviceSummary {
    const idx = this.models.findIndex(m => m.tac === tac);
    if (idx !== -1) {
      this.models[idx] = { ...this.models[idx], ...overrides };
      this.logAudit("TAC_OVERRIDE", "DeviceSummary", tac, `Updated TAC override for ${tac}`);
      return this.models[idx];
    }
    throw new Error(`TAC ${tac} not found in catalog`);
  }

  getEvents(type?: string, severity?: string, from?: string, to?: string, page = 1, size = 15): PagedList<DeviceEvent> {
    let items = [...this.events];
    if (type && type !== "ALL") {
      items = items.filter(e => e.type === type);
    }
    if (severity && severity !== "ALL") {
      items = items.filter(e => e.severity === severity);
    }
    const total = items.length;
    const start = (page - 1) * size;
    return {
      items: items.slice(start, start + size),
      total,
      page,
      size
    };
  }

  previewSegment(filter: unknown): SegmentPreview {
    return {
      count: 32080,
      reachable: 29840,
      otaCapable: 21920,
      sample: [
        { imsi: "001010000042117", msisdn: "+999911042117", device: "Samsung Galaxy A34 5G", region: "Addis Ababa" },
        { imsi: "001010000099412", msisdn: "+999911894102", device: "Apple iPhone 13", region: "Addis Ababa" },
        { imsi: "001010000055412", msisdn: "+999922481029", device: "Xiaomi Redmi Note 12 4G", region: "Adama" }
      ]
    };
  }

  createSegment(data: Omit<Segment, 'id' | 'createdAt' | 'updatedAt' | 'count'>): Segment {
    const id = `seg-${Date.now().toString(36)}`;
    const newSeg: Segment = {
      id,
      ...data,
      count: 14200,
      createdAt: new Date().toISOString(),
      updatedAt: new Date().toISOString()
    };
    this.segments.unshift(newSeg);
    this.logAudit("SEGMENT_CREATE", "Segment", id, `Created segment ${newSeg.name}`);
    return newSeg;
  }

  createCampaign(data: Partial<Campaign>): Campaign {
    const id = `camp-${Date.now().toString(36)}`;
    const newCamp: Campaign = {
      id,
      name: data.name || "Untitled Campaign",
      segmentId: data.segmentId || "seg-5g-dormant",
      segmentName: data.segmentName || "5G-capable, never on 5G",
      type: data.type || "ONE_OFF",
      channel: data.channel || "SMS",
      status: "DRAFT",
      rateLimitPerSec: data.rateLimitPerSec || 50,
      quietHours: data.quietHours || { enabled: true, start: "21:00", end: "08:00" },
      messageTemplate: data.messageTemplate || "",
      stats: { targeted: 0, sent: 0, delivered: 0, failed: 0 },
      createdAt: new Date().toISOString(),
      updatedAt: new Date().toISOString()
    };
    this.campaigns.unshift(newCamp);
    this.logAudit("CAMPAIGN_CREATE", "Campaign", id, `Created campaign ${newCamp.name}`);
    return newCamp;
  }

  setCampaignStatus(id: string, action: 'start' | 'pause' | 'stop' | 'approve' | 'submit'): Campaign {
    const camp = this.campaigns.find(c => c.id === id);
    if (!camp) throw new Error("Campaign not found");
    if (action === 'approve') camp.status = "APPROVED";
    if (action === 'start') camp.status = "ACTIVE";
    if (action === 'pause') camp.status = "PAUSED";
    if (action === 'stop') camp.status = "COMPLETED";
    camp.updatedAt = new Date().toISOString();
    this.logAudit("CAMPAIGN_STATUS_CHANGE", "Campaign", id, `Action ${action} executed on campaign ${camp.name}`);
    return camp;
  }

  getCampaignDeliveries(campaignId: string, page = 1, size = 15): PagedList<CampaignDelivery> {
    const items: CampaignDelivery[] = [
      { id: "del-1", campaignId, msisdn: "+999911042117", status: "DELIVERED", at: "2026-11-16T12:00:10Z" },
      { id: "del-2", campaignId, msisdn: "+999911894102", status: "DELIVERED", at: "2026-11-16T12:00:12Z" },
      { id: "del-3", campaignId, msisdn: "+999912440182", status: "FAILED", reason: "SMSC error 54: Subscriber absent", at: "2026-11-16T12:00:15Z" },
      { id: "del-4", campaignId, msisdn: "+999922481029", status: "SENT", at: "2026-11-16T12:00:18Z" },
      { id: "del-5", campaignId, msisdn: "+999966102948", status: "SUPPRESSED", reason: "Do Not Disturb (DND) opt-out", at: "2026-11-16T12:00:19Z" }
    ];
    return { items, total: items.length, page, size };
  }

  updateRule(ruleId: string, updates: Partial<DetectionRule>): DetectionRule {
    const idx = this.rules.findIndex(r => r.id === ruleId);
    if (idx === -1) throw new Error("Rule not found");
    this.rules[idx] = {
      ...this.rules[idx],
      ...updates,
      version: this.rules[idx].version + 1,
      updatedBy: this.currentUser.username,
      updatedAt: new Date().toISOString()
    };
    this.logAudit("RULE_UPDATE", "DetectionRule", ruleId, `Updated detection rule ${this.rules[idx].name}`);
    return this.rules[idx];
  }

  backtestRule(ruleId: string, days = 7): BacktestResult {
    return runMockBacktest(ruleId, days);
  }

  addEirEntry(entry: Omit<EirEntry, 'id' | 'createdAt' | 'createdBy'>): EirEntry {
    const id = `eir-${Date.now().toString(36)}`;
    const newEntry: EirEntry = {
      id,
      ...entry,
      createdAt: new Date().toISOString(),
      createdBy: this.currentUser.username
    };
    this.eirEntries.unshift(newEntry);
    this.logAudit("EIR_ENTRY_ADD", "EirEntry", id, `Added ${entry.kind} ${entry.value} to ${entry.list} list`);
    return newEntry;
  }

  deleteEirEntry(id: string): void {
    const idx = this.eirEntries.findIndex(e => e.id === id);
    if (idx !== -1) {
      const entry = this.eirEntries[idx];
      this.eirEntries.splice(idx, 1);
      this.logAudit("EIR_ENTRY_DELETE", "EirEntry", id, `Removed ${entry.kind} ${entry.value} from ${entry.list} list`);
    }
  }

  updateSettings(changes: Record<string, unknown>): SettingDefinition[] {
    for (const [key, value] of Object.entries(changes)) {
      const setting = this.settings.find(s => s.key === key);
      if (setting) {
        setting.currentValue = value;
        setting.sourceLayer = "console";
        this.logAudit("SETTING_UPDATE", "Setting", key, `Changed ${setting.label} to ${JSON.stringify(value)}`);
      }
    }
    return [...this.settings];
  }

  logAudit(action: string, targetType: string, targetId: string, details: string): void {
    this.auditLogs.unshift({
      id: `aud-${Date.now().toString(36)}`,
      at: new Date().toISOString(),
      user: this.currentUser.username,
      role: this.currentUser.roles[0] || "viewer",
      action,
      targetType,
      targetId,
      details
    });
  }
}

export const db = new MockDatabase();

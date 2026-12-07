import type { ScoringConfig } from '../lib/caseScoring';
import {
  AuthResponse, User, SearchResult, SubscriberView, TimelineItem,
  SubscriberActivity, SubscriberRelated, ModelView, DeviceSummary,
  SingleImeiView, PagedList, OverviewInsights, LandscapeInsights,
  ReadinessInsights, TrendsInsights, CollectorQuality, DeviceEvent,
  FraudCase, EirEntry, EirSiteStatus, Segment, SegmentPreview,
  Campaign, CampaignDelivery, DeviceSettingsProfile, DetectionRule,
  BacktestResult, ConnectorClient, AuditEntry
} from '../types/contracts';
import { SettingDefinition, SettingsSection } from '../types/configuration';
import { db } from '../mocks/db';
import { MOCK_TIMELINE, MOCK_ACTIVITY, MOCK_RELATED } from '../mocks/subscribers';
import { MOCK_OVERVIEW_INSIGHTS, MOCK_LANDSCAPE_INSIGHTS, MOCK_READINESS_INSIGHTS, MOCK_TRENDS_INSIGHTS, MOCK_COLLECTORS } from '../mocks/insights';
import { SETTINGS_SECTIONS } from '../mocks/settings';
import * as A from './adapters';

const API_BASE = import.meta.env.VITE_API_BASE || '/api/v1';

export interface SubscriberRow {
  imsi: string; msisdn: string; imei: string; tac: string | null; device: string | null; deviceType: string | null;
  bindingState: string | null; lastSeen: string | null; firstSeen: string | null; rat: string | null; area: string | null;
  roaming: boolean; iot: boolean; deviceChanges12m: number;
}
export interface SubscriberPage {
  items: SubscriberRow[]; size: number; nextCursor: string | null; total: number; totalExact: boolean; totalCapped: boolean;
}
// In dev, default to mock mode unless explicitly set to '0'
const IS_MOCK = import.meta.env.VITE_MOCK ? import.meta.env.VITE_MOCK !== '0' : import.meta.env.DEV;

// Delay helper to simulate realistic network latency in mock mode
async function mockDelay(ms = 80): Promise<void> {
  return new Promise(resolve => setTimeout(resolve, ms));
}

// Token storage
let authToken = localStorage.getItem('devicelens_token') || (IS_MOCK ? 'mock-bearer-token-12345' : '');

// Real mode: an expired or missing session sends the user back to sign-in; other API errors become exceptions
// carrying the server's explanation, so pages show it instead of rendering an error body as data.
if (!IS_MOCK && typeof window !== 'undefined') {
  const nativeFetch = window.fetch.bind(window);
  // GET de-duplication: identical requests in flight share one response, and an answer younger than 4 s is
  // reused (the top bar, the Overview and their polls ask for the same data). Bounded; any write clears it.
  type Cached = { at: number; p: Promise<{ status: number; statusText: string; headers: [string, string][]; body: string }> };
  const recent = new Map<string, Cached>();
  const TTL = 4000;
  const shared = (url: string, init?: RequestInit) => {
    const now = Date.now();
    const hit = recent.get(url);
    if (hit && now - hit.at < TTL) return hit.p;
    const p = nativeFetch(url, init).then(async r => ({ status: r.status, statusText: r.statusText, headers: [...r.headers.entries()], body: await r.text() }));
    recent.set(url, { at: now, p });
    p.catch(() => recent.delete(url));
    if (recent.size > 100) {
      for (const [k, v] of recent) if (now - v.at >= TTL) recent.delete(k);
      while (recent.size > 100) recent.delete(recent.keys().next().value as string);
    }
    return p;
  };
  window.fetch = async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url;
    const method = (init?.method || (input instanceof Request ? input.method : 'GET')).toUpperCase();
    const cacheable = method === 'GET' && url.includes(API_BASE) && !url.includes('/stream') && !url.includes('/auth/');
    if (method !== 'GET') recent.clear();   // a write may change what the cached reads would return
    const res = cacheable
      ? await shared(url, init).then(c => new Response(c.body, { status: c.status, statusText: c.statusText, headers: c.headers }))
      : await nativeFetch(input, init);
    if (url.includes(API_BASE) && !url.includes('/auth/login')) {
      if (res.status === 401) {
        localStorage.removeItem('devicelens_token');
        if (!window.location.pathname.startsWith('/login')) window.location.assign('/login');
      } else if (!res.ok) {
        let detail = `${res.status}`;
        try { const b = await res.clone().json(); detail = b.detail || b.message || b.error || detail; } catch { /* not JSON */ }
        throw new Error(detail);
      }
    }
    return res;
  };
}

export interface TopologyNode { id: string; label: string; kind: string; detail?: string; state: string; note?: string }
export interface TopologyEdge { id: string; from: string; to: string; label: string; state: string; ratePerSec?: number | null; errors?: number; lag?: number; why?: string; heartbeat?: string }
export interface Topology { nodes: TopologyNode[]; edges: TopologyEdge[]; source: string; error?: string; asOf: string }
export interface TopologyCheck { checkedAt: string; ok: boolean; results: { node: string; ok: boolean; status?: number; answer?: string; ms: number }[] }

/** The network-side links (SS7, Diameter) take their state from the collectors' own heartbeats. */
function joinCollectorLinks(t: Topology, dq: { collectors?: { adapter: string; ratePerSec: number; errors: number; lastHeartbeat: string }[] } | null): Topology {
  const now = Date.now();
  const byAdapter: Record<string, string> = { 'ss7-collector': 'map', 'diameter-collector': 'diameter' };
  const edges = t.edges.map((e) => {
    const adapter = byAdapter[e.id];
    if (!adapter || e.state !== 'external') return e;
    const reports = (dq?.collectors || []).filter((c) => c.adapter === adapter);
    if (!reports.length) return { ...e, state: 'idle', ratePerSec: 0, why: 'no collector reports this link' };
    const rate = reports.reduce((a, c) => a + (c.ratePerSec || 0), 0);
    const errors = reports.reduce((a, c) => a + (c.errors || 0), 0);
    const hb = reports.map((c) => c.lastHeartbeat).sort().pop() as string;
    const age = (now - new Date(hb).getTime()) / 1000;
    const state = age > 120 ? 'down' : errors > 0 ? 'warn' : rate > 0 ? 'ok' : 'idle';
    const why = age > 120 ? `collector silent for ${Math.round(age / 60)} min` : errors > 0 ? `${errors} decode errors` : rate > 0 ? undefined : 'link up, no traffic';
    return { ...e, state, ratePerSec: Math.round(rate * 100) / 100, errors, heartbeat: hb, why };
  });
  const nodes = t.nodes.map((n) => {
    if (n.id !== 'ss7' && n.id !== 'diameter') return n;
    const e = edges.find((x) => x.from === n.id);
    return e ? { ...n, state: e.state === 'external' ? 'unknown' : e.state } : n;
  });
  return { ...t, nodes, edges };
}

export interface ScoringPreview {
  days: number; cases: number; perDay: number; threshold: number; subjectsWithSignals: number; oneEventOneCase: number; estimate: boolean;
  byLead: { k: string; v: number }[]; histogram: { k: number; v: number }[];
}

/** The server's error message (problem+json detail, or error/message), else the fallback. */
async function problem(res: Response, fallback: string): Promise<string> {
  try {
    const b = await res.json();
    return b.detail || b.message || b.error || `${fallback} (${res.status})`;
  } catch {
    return `${fallback} (${res.status})`;
  }
}

export const api = {
  isMock: IS_MOCK,

  /** Server-sent events URL (real mode). The Control Center accepts the token as a query parameter for EventSource. */
  eventStreamUrl(): string {
    return `${API_BASE}/events/stream?access_token=${encodeURIComponent(authToken)}`;
  },

  setToken(token: string) {
    authToken = token;
    localStorage.setItem('devicelens_token', token);
  },

  clearToken() {
    authToken = '';
    localStorage.removeItem('devicelens_token');
  },

  // Auth
  async login(username: string, password?: string): Promise<AuthResponse> {
    if (IS_MOCK) {
      await mockDelay(120);
      const user = db.users.find(u => u.username === username) || {
        username,
        displayName: username.charAt(0).toUpperCase() + username.slice(1),
        roles: ["admin", "fraud", "marketing", "viewer"] as ("admin" | "fraud" | "marketing" | "viewer")[],
        tenant: "Northwind Mobile",
        email: `${username}@example.com`
      };
      db.currentUser = user;
      const res: AuthResponse = { token: `jwt-${Date.now()}`, user };
      this.setToken(res.token);
      return res;
    }
    const res = await fetch(`${API_BASE}/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ username, password })
    });
    if (!res.ok) throw new Error('Authentication failed');
    const data: AuthResponse = await res.json();
    this.setToken(data.token);
    return data;
  },

  async getMe(): Promise<User> {
    if (IS_MOCK) {
      await mockDelay(40);
      return db.currentUser;
    }
    const res = await fetch(`${API_BASE}/auth/me`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    return res.json();
  },

  // Search
  async search(q: string): Promise<SearchResult> {
    if (IS_MOCK) {
      await mockDelay(60);
      return db.search(q);
    }
    const res = await fetch(`${API_BASE}/search?q=${encodeURIComponent(q)}`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  // Subscribers
  async getSubscriber(id: string): Promise<SubscriberView> {
    if (IS_MOCK) {
      await mockDelay(100);
      const sub = db.getSubscriber(id);
      if (!sub) throw new Error(`Subscriber ${id} not found`);
      return sub;
    }
    const res = await fetch(`${API_BASE}/subscribers/${encodeURIComponent(id)}`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    if (!res.ok) throw new Error(`Subscriber ${id} not found`);
    return res.json();
  },

  /** Subscriber directory: keyset-paginated (pass nextCursor back as cursor), newest activity first. */
  async listSubscribers(filters: Record<string, string | number | boolean | undefined>, cursor?: string, size = 50): Promise<SubscriberPage> {
    if (IS_MOCK) {
      await mockDelay(80);
      return { items: [], size, nextCursor: null, total: 0, totalExact: true, totalCapped: false };
    }
    const url = new URL(`${API_BASE}/subscribers`, window.location.origin);
    Object.entries(filters).forEach(([k, v]) => {
      if (v !== undefined && v !== '' && v !== 'ALL') url.searchParams.set(k, String(v));
    });
    if (cursor) url.searchParams.set('cursor', cursor);
    url.searchParams.set('size', String(size));
    const res = await fetch(url.toString(), { headers: { Authorization: `Bearer ${authToken}` } });
    if (!res.ok) throw new Error((await res.json().catch(() => ({}))).detail || `HTTP ${res.status}`);
    return res.json();
  },

  async getTimeline(id: string, from?: string, to?: string): Promise<TimelineItem[]> {
    if (IS_MOCK) {
      await mockDelay(60);
      return MOCK_TIMELINE;
    }
    const res = await fetch(`${API_BASE}/subscribers/${encodeURIComponent(id)}/timeline?from=${from || ''}&to=${to || ''}`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  async getActivity(id: string, days = 30): Promise<SubscriberActivity> {
    if (IS_MOCK) {
      await mockDelay(60);
      return MOCK_ACTIVITY;
    }
    const res = await fetch(`${API_BASE}/subscribers/${encodeURIComponent(id)}/activity?days=${days}`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  async getRelated(id: string): Promise<SubscriberRelated> {
    if (IS_MOCK) {
      await mockDelay(50);
      return MOCK_RELATED;
    }
    const res = await fetch(`${API_BASE}/subscribers/${encodeURIComponent(id)}/related`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  // Devices & Catalog
  async getModel(modelId: string): Promise<ModelView> {
    if (IS_MOCK) {
      await mockDelay(80);
      const m = db.getModel(modelId);
      if (!m) throw new Error(`Model ${modelId} not found`);
      return m;
    }
    const res = await fetch(`${API_BASE}/devices/models/${encodeURIComponent(modelId)}`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  async getTac(tac: string): Promise<DeviceSummary> {
    if (IS_MOCK) {
      await mockDelay(60);
      const d = db.getTac(tac);
      if (!d) throw new Error(`TAC ${tac} not found`);
      return d;
    }
    const res = await fetch(`${API_BASE}/devices/tac/${encodeURIComponent(tac)}`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  async getImei(imei: string): Promise<SingleImeiView> {
    if (IS_MOCK) {
      await mockDelay(80);
      return db.getImei(imei);
    }
    const res = await fetch(`${API_BASE}/devices/imei/${encodeURIComponent(imei)}`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  async getCatalog(q?: string, type?: string, evidence?: string, page = 1, size = 15): Promise<PagedList<DeviceSummary>> {
    if (IS_MOCK) {
      await mockDelay(90);
      return db.getCatalog(q, type, evidence, page, size);
    }
    const url = new URL(`${API_BASE}/catalog`, window.location.origin);
    if (q) url.searchParams.set('q', q);
    if (type) url.searchParams.set('type', type);
    if (evidence) url.searchParams.set('evidence', evidence);
    url.searchParams.set('page', String(Math.max(0, page - 1)));
    url.searchParams.set('size', String(size));
    const res = await fetch(url.toString(), {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return A.paged(await res.json());
  },

  async updateTacOverride(tac: string, overrides: Partial<DeviceSummary>): Promise<DeviceSummary> {
    if (IS_MOCK) {
      await mockDelay(120);
      return db.updateTacOverride(tac, overrides);
    }
    const res = await fetch(`${API_BASE}/catalog/${encodeURIComponent(tac)}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${authToken}` },
      body: JSON.stringify(overrides)
    });
    return res.json();
  },

  async importCatalog(format: 'gsma' | 'lab', file: File): Promise<{ imported: number; updated: number; skipped: number; unmappedColumns: string[] }> {
    if (IS_MOCK) {
      await mockDelay(400);
      return { imported: 124, updated: 18, skipped: 3, unmappedColumns: ["WIFI_6E_OBSERVED"] };
    }
    const fd = new FormData();
    fd.append('file', file);
    const res = await fetch(`${API_BASE}/catalog/import?format=${format}`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${authToken}` },
      body: fd
    });
    return res.json();
  },

  // Insights
  async getOverview(): Promise<OverviewInsights> {
    if (IS_MOCK) {
      await mockDelay(70);
      return MOCK_OVERVIEW_INSIGHTS;
    }
    const res = await fetch(`${API_BASE}/insights/overview`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  /** Device analytics (pre-computed on the server, refreshed every 30 s). */
  async getDeviceAnalytics(): Promise<any> {
    const res = await fetch(`${API_BASE}/insights/devices`, { headers: { Authorization: `Bearer ${authToken}` } });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    return res.json();
  },

  async getLandscape(): Promise<LandscapeInsights> {
    if (IS_MOCK) {
      await mockDelay(80);
      return MOCK_LANDSCAPE_INSIGHTS;
    }
    const res = await fetch(`${API_BASE}/insights/landscape`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  async getReadiness(): Promise<ReadinessInsights> {
    if (IS_MOCK) {
      await mockDelay(80);
      return MOCK_READINESS_INSIGHTS;
    }
    const res = await fetch(`${API_BASE}/insights/readiness`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  async getTrends(days = 30): Promise<TrendsInsights> {
    if (IS_MOCK) {
      await mockDelay(80);
      return MOCK_TRENDS_INSIGHTS;
    }
    const res = await fetch(`${API_BASE}/insights/trends?days=${days}`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  async getDataQuality(): Promise<{ collectors: CollectorQuality[] }> {
    if (IS_MOCK) {
      await mockDelay(60);
      return { collectors: MOCK_COLLECTORS };
    }
    const res = await fetch(`${API_BASE}/insights/data-quality`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  // Events
  async getEvents(type?: string, severity?: string, from?: string, to?: string, page = 1, size = 15): Promise<PagedList<DeviceEvent>> {
    if (IS_MOCK) {
      await mockDelay(80);
      return db.getEvents(type, severity, from, to, page, size);
    }
    const url = new URL(`${API_BASE}/events`, window.location.origin);
    if (type) url.searchParams.set('type', type);
    if (severity) url.searchParams.set('severity', severity);
    if (from) url.searchParams.set('from', from);
    if (to) url.searchParams.set('to', to);
    url.searchParams.set('page', String(Math.max(0, page - 1)));
    url.searchParams.set('size', String(size));
    const res = await fetch(url.toString(), {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return A.paged(await res.json());
  },

  // Cases & EIR
  /** Case queue page with filters (backend statuses: OPEN, INVESTIGATING, CONFIRMED, DISMISSED, CLOSED). */
  async getCasesPage(f: { status?: string; type?: string; severity?: string; page?: number; size?: number }): Promise<{ items: FraudCase[]; total: number }> {
    if (IS_MOCK) {
      await mockDelay(70);
      return { items: [...db.cases], total: db.cases.length };
    }
    const url = new URL(`${API_BASE}/cases`, window.location.origin);
    Object.entries(f).forEach(([k, v]) => { if (v !== undefined && v !== '' && v !== 'ALL') url.searchParams.set(k, String(v)); });
    const res = await fetch(url.toString(), { headers: { Authorization: `Bearer ${authToken}` } });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const j = await res.json();
    return { items: j.items.map(A.toCase), total: j.total };
  },

  async getCaseStats(): Promise<any> {
    const res = await fetch(`${API_BASE}/cases/stats`, { headers: { Authorization: `Bearer ${authToken}` } });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    return res.json();
  },

  async getCases(): Promise<FraudCase[]> {
    if (IS_MOCK) {
      await mockDelay(70);
      return [...db.cases];
    }
    const res = await fetch(`${API_BASE}/cases`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return (await res.json()).items.map(A.toCase);
  },

  async updateCase(id: string, updates: Partial<FraudCase>): Promise<FraudCase> {
    if (IS_MOCK) {
      await mockDelay(100);
      const c = db.cases.find(x => x.id === id);
      if (!c) throw new Error("Case not found");
      Object.assign(c, updates, { updatedAt: new Date().toISOString() });
      db.logAudit("CASE_UPDATE", "FraudCase", id, `Updated case ${id}: status=${c.status}`);
      return c;
    }
    const res = await fetch(`${API_BASE}/cases/${encodeURIComponent(id)}`, {
      method: 'PATCH',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${authToken}` },
      body: JSON.stringify(A.caseToBackend(updates))
    });
    return A.toCase(await res.json());
  },

  /** One page of EIR list entries (server-side filter by list), with per-list totals. */
  async getEirPage(list: string, page: number, size = 25): Promise<{ items: EirEntry[]; total: number; counts: Record<string, number> }> {
    if (IS_MOCK) {
      await mockDelay(60);
      const all = db.eirEntries.filter(e => list === 'ALL' || e.list === list);
      return { items: all.slice(page * size, (page + 1) * size), total: all.length, counts: {} };
    }
    const res = await fetch(`${API_BASE}/eir/lists?page=${page}&size=${size}${list !== 'ALL' ? `&list=${list}` : ''}`, { headers: { Authorization: `Bearer ${authToken}` } });
    const j = await res.json();
    return { items: j.items.map(A.toEir), total: j.total, counts: j.counts || {} };
  },

  async getEirLists(): Promise<EirEntry[]> {
    if (IS_MOCK) {
      await mockDelay(60);
      return [...db.eirEntries];
    }
    const res = await fetch(`${API_BASE}/eir/lists?size=500`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return (await res.json()).items.map(A.toEir);
  },

  async addEirEntry(entry: Omit<EirEntry, 'id' | 'createdAt' | 'createdBy'>): Promise<EirEntry> {
    if (IS_MOCK) {
      await mockDelay(100);
      return db.addEirEntry(entry);
    }
    const res = await fetch(`${API_BASE}/eir/lists`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${authToken}` },
      body: JSON.stringify(A.eirToBackend(entry))
    });
    return A.toEir(await res.json());
  },

  async deleteEirEntry(id: string): Promise<void> {
    if (IS_MOCK) {
      await mockDelay(70);
      db.deleteEirEntry(id);
      return;
    }
    await fetch(`${API_BASE}/eir/lists/${encodeURIComponent(id)}`, {
      method: 'DELETE',
      headers: { Authorization: `Bearer ${authToken}` }
    });
  },

  async getEirStatus(): Promise<{ sites: EirSiteStatus[] }> {
    if (IS_MOCK) {
      await mockDelay(60);
      return { sites: db.eirSiteStatus };
    }
    const res = await fetch(`${API_BASE}/eir/status`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return { sites: ((await res.json()).sites || []).map(A.toSite) };
  },

  // Segments
  async getSegments(): Promise<Segment[]> {
    if (IS_MOCK) {
      await mockDelay(70);
      return [...db.segments];
    }
    const res = await fetch(`${API_BASE}/segments`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return (await res.json()).map(A.toSegment);
  },

  async createSegment(data: Omit<Segment, 'id' | 'createdAt' | 'updatedAt' | 'count'>): Promise<Segment> {
    if (IS_MOCK) {
      await mockDelay(120);
      return db.createSegment(data);
    }
    const res = await fetch(`${API_BASE}/segments`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${authToken}` },
      body: JSON.stringify({ ...data, filter: A.filterToBackend(data.filter) })
    });
    return A.toSegment(await res.json());
  },

  async previewSegment(filter: unknown): Promise<SegmentPreview> {
    if (IS_MOCK) {
      await mockDelay(100);
      return db.previewSegment(filter);
    }
    const res = await fetch(`${API_BASE}/segments/preview`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${authToken}` },
      body: JSON.stringify({ filter: A.filterToBackend(filter as never) })
    });
    return A.toPreview(await res.json());
  },

  // Campaigns
  async getCampaigns(): Promise<Campaign[]> {
    if (IS_MOCK) {
      await mockDelay(70);
      return [...db.campaigns];
    }
    const res = await fetch(`${API_BASE}/campaigns`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return (await res.json()).map(A.toCampaign);
  },

  async getCampaign(id: string): Promise<Campaign> {
    if (IS_MOCK) {
      await mockDelay(60);
      const camp = db.campaigns.find(c => c.id === id);
      if (!camp) throw new Error("Campaign not found");
      return camp;
    }
    const res = await fetch(`${API_BASE}/campaigns/${encodeURIComponent(id)}`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    if (!res.ok) throw new Error(await problem(res, 'Campaign not found'));
    return A.toCampaign(await res.json());
  },

  async createCampaign(data: Partial<Campaign>): Promise<Campaign> {
    if (IS_MOCK) {
      await mockDelay(120);
      return db.createCampaign(data);
    }
    const res = await fetch(`${API_BASE}/campaigns`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${authToken}` },
      body: JSON.stringify(A.campaignToBackend(data))
    });
    return A.toCampaign(await res.json());
  },

  async campaignAction(id: string, action: 'start' | 'pause' | 'stop' | 'approve' | 'submit'): Promise<Campaign> {
    if (IS_MOCK) {
      await mockDelay(100);
      return db.setCampaignStatus(id, action);
    }
    const res = await fetch(`${API_BASE}/campaigns/${encodeURIComponent(id)}/${action}`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${authToken}` }
    });
    if (!res.ok) throw new Error(await problem(res, `Could not ${action} the campaign`));
    // The action answer may not carry links for this caller; re-read so the buttons match the new state.
    return this.getCampaign(id);
  },

  async getCampaignDeliveries(id: string, page = 1): Promise<PagedList<CampaignDelivery>> {
    if (IS_MOCK) {
      await mockDelay(70);
      return db.getCampaignDeliveries(id, page);
    }
    const res = await fetch(`${API_BASE}/campaigns/${encodeURIComponent(id)}/deliveries?page=${Math.max(0, page - 1)}`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return A.paged(await res.json(), A.toDelivery(id));
  },

  async getDeviceSettingsProfiles(): Promise<DeviceSettingsProfile[]> {
    if (IS_MOCK) {
      await mockDelay(50);
      return [...db.deviceSettingsProfiles];
    }
    const res = await fetch(`${API_BASE}/device-settings/profiles`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return (await res.json()).map(A.toProfile);
  },

  // Detection Rules
  async getScoring(): Promise<ScoringConfig & { ruleSetVersion?: number; custom?: boolean; updatedBy?: string; updatedAt?: string }> {
    const res = await fetch(`${API_BASE}/rules/scoring`, { headers: { Authorization: `Bearer ${authToken}` } });
    if (!res.ok) throw new Error(await problem(res, 'Scoring settings unavailable'));
    return res.json();
  },

  async saveScoring(c: ScoringConfig): Promise<ScoringConfig & { ruleSetVersion?: number }> {
    const res = await fetch(`${API_BASE}/rules/scoring`, {
      method: 'PUT', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${authToken}` }, body: JSON.stringify(c)
    });
    if (!res.ok) throw new Error(await problem(res, 'Not saved'));
    return res.json();
  },

  async previewScoring(c: ScoringConfig): Promise<ScoringPreview> {
    const res = await fetch(`${API_BASE}/cases/scoring/preview`, {
      method: 'POST', headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${authToken}` }, body: JSON.stringify(c)
    });
    if (!res.ok) throw new Error(await problem(res, 'Preview unavailable'));
    return res.json();
  },

  async getRules(): Promise<DetectionRule[]> {
    if (IS_MOCK) {
      await mockDelay(70);
      return [...db.rules];
    }
    const res = await fetch(`${API_BASE}/rules`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  async updateRule(id: string, data: Partial<DetectionRule>): Promise<DetectionRule> {
    if (IS_MOCK) {
      await mockDelay(120);
      return db.updateRule(id, data);
    }
    const res = await fetch(`${API_BASE}/rules/${encodeURIComponent(id)}`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${authToken}` },
      body: JSON.stringify(data)
    });
    return res.json();
  },

  async backtestRule(id: string, days = 7): Promise<BacktestResult> {
    if (IS_MOCK) {
      await mockDelay(250);
      return db.backtestRule(id, days);
    }
    const res = await fetch(`${API_BASE}/rules/${encodeURIComponent(id)}/backtest?days=${days}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${authToken}` },
      body: JSON.stringify({ days })
    });
    return res.json();
  },

  // Settings
  async getSettingsSections(): Promise<SettingsSection[]> {
    return SETTINGS_SECTIONS;
  },

  async getSettings(section?: string): Promise<SettingDefinition[]> {
    if (IS_MOCK) {
      await mockDelay(60);
      if (section) {
        return db.settings.filter(s => s.section === section);
      }
      return [...db.settings];
    }
    const res = await fetch(`${API_BASE}/settings${section ? `/${section}` : ''}`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  async updateSettings(changes: Record<string, unknown>): Promise<SettingDefinition[]> {
    if (IS_MOCK) {
      await mockDelay(150);
      return db.updateSettings(changes);
    }
    const res = await fetch(`${API_BASE}/settings`, {
      method: 'PUT',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${authToken}` },
      body: JSON.stringify(changes)
    });
    return res.json();
  },

  // Connectors
  async getTopology(): Promise<Topology> {
    const res = await fetch(`${API_BASE}/system/topology`, { headers: { Authorization: `Bearer ${authToken}` } });
    if (!res.ok) throw new Error(await problem(res, 'System map unavailable'));
    const t = (await res.json()) as Topology;
    let dq = null;
    try {
      const r = await fetch(`${API_BASE}/insights/data-quality`, { headers: { Authorization: `Bearer ${authToken}` } });
      if (r.ok) dq = await r.json();
    } catch { /* the map still renders; network links show unknown */ }
    return joinCollectorLinks(t, dq);
  },

  async checkTopology(): Promise<TopologyCheck> {
    const res = await fetch(`${API_BASE}/system/topology/check`, { method: 'POST', headers: { Authorization: `Bearer ${authToken}` } });
    if (!res.ok) throw new Error(await problem(res, 'Link check failed'));
    return res.json();
  },

  async getConnectors(): Promise<ConnectorClient[]> {
    if (IS_MOCK) {
      await mockDelay(60);
      return [...db.connectors];
    }
    const res = await fetch(`${API_BASE}/connectors`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  async createConnector(c: { name: string; type: ConnectorClient['type']; targetUrl?: string; scopes: string[] }): Promise<ConnectorClient> {
    const res = await fetch(`${API_BASE}/connectors`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${authToken}` },
      body: JSON.stringify(c)
    });
    return res.json();
  },

  // Users & Audit
  async getUsers(): Promise<User[]> {
    if (IS_MOCK) {
      await mockDelay(60);
      return [...db.users];
    }
    const res = await fetch(`${API_BASE}/users`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return res.json();
  },

  async getAudit(page = 1): Promise<PagedList<AuditEntry>> {
    if (IS_MOCK) {
      await mockDelay(60);
      const total = db.auditLogs.length;
      return { items: [...db.auditLogs], total, page, size: 20 };
    }
    const res = await fetch(`${API_BASE}/audit?page=${Math.max(0, page - 1)}`, {
      headers: { Authorization: `Bearer ${authToken}` }
    });
    return A.paged(await res.json(), (a) => ({ ...a, diff: typeof a.diff === 'string' ? JSON.parse(a.diff) : a.diff }) as AuditEntry);
  }
};

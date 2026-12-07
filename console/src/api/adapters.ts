// Maps between the backend contract (docs/CONTRACTS.md) and the console's view types.
// Keeps page code unchanged when it was written against slightly different field names.
import {
  Campaign, CampaignDelivery, DeviceSettingsProfile, EirEntry, EirSiteStatus, FraudCase,
  PagedList, Segment, SegmentFilter, SegmentPreview
} from '../types/contracts';

/* eslint-disable @typescript-eslint/no-explicit-any */
type Json = Record<string, any>;

export function paged<T>(b: Json, map: (x: Json) => T = (x) => x as T): PagedList<T> {
  return { items: (b.items || []).map(map), total: b.total ?? 0, page: (b.page ?? 0) + 1, size: b.size ?? 0 };
}

const CAP_TO_BACKEND: Record<string, string> = { '5G': 'nr', NR: 'nr', '4G': 'lte', LTE: 'lte', VoLTE: 'volte', VoNR: 'vonr', VoWiFi: 'vowifi', eSIM: 'esim', '5G_OUR_BANDS': 'ourNr' };
const CAP_TO_CONSOLE: Record<string, string> = { nr: '5G', lte: '4G', volte: 'VoLTE', vonr: 'VoNR', vowifi: 'VoWiFi', esim: 'eSIM', ourNr: '5G_OUR_BANDS' };

export function filterToBackend(f: SegmentFilter | undefined | null): Json {
  const out: Json = {};
  if (!f) return out;
  if (f.brand?.length) out.brands = f.brand;
  if (f.os?.length) out.os = f.os;
  if (f.deviceType?.length) out.deviceTypes = f.deviceType;
  if (f.region?.length) out.areas = f.region;
  const caps: Json = {};
  (f.capabilities || []).forEach((c) => { if (CAP_TO_BACKEND[c]) caps[CAP_TO_BACKEND[c]] = true; });
  (f.ratCapable || []).forEach((r) => { if (r === 'NR') caps.nr = true; if (r === 'EUTRAN') caps.lte = true; });
  if (Object.keys(caps).length) out.capabilities = caps;
  if (f.ratObserved?.length) out.ratUsed = Object.fromEntries(f.ratObserved.map((r) => [r, true]));
  if ((f as Json).notOnNr) out.ratUsed = { ...(out.ratUsed || {}), NR: false };
  if (typeof f.roaming === 'boolean') out.roaming = f.roaming;
  if (typeof f.iot === 'boolean') out.iot = f.iot;
  if (f.eventsWithinDays) out.eventWithinDays = { type: f.eventsWithinDays.eventType, days: f.eventsWithinDays.days };
  return out;
}

export function filterToConsole(b: Json | undefined | null): SegmentFilter {
  const f: SegmentFilter = {};
  if (!b) return f;
  if (b.brands) f.brand = b.brands;
  if (b.os) f.os = b.os;
  if (b.deviceTypes) f.deviceType = b.deviceTypes;
  if (b.areas) f.region = b.areas;
  if (b.capabilities) {
    const caps = Object.entries(b.capabilities).filter(([, v]) => v).map(([k]) => k);
    if (caps.includes('nr')) f.ratCapable = ['NR'];
    f.capabilities = caps.filter((c) => c !== 'nr').map((c) => CAP_TO_CONSOLE[c] || c);
  }
  if (b.ratUsed) f.ratObserved = Object.entries(b.ratUsed).filter(([, v]) => v).map(([k]) => k) as SegmentFilter['ratObserved'];
  if (b.ratUsed && b.ratUsed.NR === false) (f as Json).notOnNr = true;
  if (typeof b.roaming === 'boolean') f.roaming = b.roaming;
  if (typeof b.iot === 'boolean') f.iot = b.iot;
  if (b.eventWithinDays) f.eventsWithinDays = { eventType: b.eventWithinDays.type, days: b.eventWithinDays.days };
  return f;
}

export function toSegment(b: Json): Segment {
  return {
    id: b.id, name: b.name, description: b.description || '', filter: filterToConsole(b.filter), rawFilter: b.filter || {}, count: b.count ?? 0,
    createdAt: b.createdAt || b.countedAt || b.updatedAt, updatedAt: b.updatedAt || b.countedAt
  };
}

export function toPreview(b: Json): SegmentPreview {
  return {
    count: b.count ?? 0, reachable: b.reachable ?? 0, otaCapable: b.otaCapable ?? 0,
    sample: (b.sample || []).map((s: Json) => ({
      imsi: s.imsi, msisdn: s.msisdn || undefined,
      device: [s.brand, s.name].filter(Boolean).join(' ').trim() || `TAC ${s.tac || 'unknown'}`
    }))
  };
}

const hh = (h: number) => `${String(h ?? 0).padStart(2, '0')}:00`;

export function toCampaign(b: Json): Campaign {
  const s = b.stats || {};
  const status = ({ RUNNING: 'ACTIVE', STOPPED: 'COMPLETED' } as Json)[b.status] || b.status;
  return {
    id: b.id, name: b.name, segmentId: b.segmentId || '', segmentName: b.segmentName || '', type: b.kind,
    triggerEvent: b.triggerType || undefined, channel: b.channel === 'OTA' ? 'OTA_SETTINGS' : b.channel, status,
    scheduledStart: b.startAt || undefined, rateLimitPerSec: b.throttlePerSec ?? 50,
    quietHours: { enabled: b.quietFromHour !== b.quietToHour, start: hh(b.quietFromHour), end: hh(b.quietToHour) },
    messageTemplate: b.message || '', deviceSettingsProfileId: b.profileId || undefined,
    stats: { targeted: s.targeted ?? 0, sent: s.sent ?? 0, delivered: s.delivered ?? 0, failed: s.failed ?? 0 },
    createdAt: b.createdAt, updatedAt: b.updatedAt, createdBy: b.createdBy || undefined, approvedBy: b.approvedBy || undefined,
    links: b._links || undefined
  };
}

export function campaignToBackend(c: Partial<Campaign>): Json {
  const hour = (t?: string) => (t ? parseInt(t.split(':')[0], 10) : undefined);
  const out: Json = {
    name: c.name, kind: c.type || 'ONE_OFF', channel: c.channel === 'OTA_SETTINGS' ? 'OTA' : c.channel || 'SMS',
    segmentId: c.segmentId || undefined, message: c.messageTemplate, profileId: c.deviceSettingsProfileId,
    triggerType: c.triggerEvent, throttlePerSec: c.rateLimitPerSec
  };
  if (c.quietHours) {
    out.quietFromHour = c.quietHours.enabled ? hour(c.quietHours.start) : 0;
    out.quietToHour = c.quietHours.enabled ? hour(c.quietHours.end) : 0;
  }
  return out;
}

export function toDelivery(campaignId: string) {
  return (b: Json): CampaignDelivery => ({
    id: b.imsi, campaignId, msisdn: b.msisdn || '', status: (b.status === 'SKIPPED' ? 'SUPPRESSED' : b.status) as CampaignDelivery['status'],
    reason: b.reason || undefined, at: b.at
  });
}

export function toProfile(b: Json): DeviceSettingsProfile {
  const s = b.settings || {};
  const pin = ({ NETWPIN: 'NETWORK_PIN', USERPIN: 'USER_PIN' } as Json)[b.pinMode] || 'NONE';
  return {
    id: b.id, name: b.name, apn: s.apn || '', authType: s.authType || 'NONE', username: s.username, proxyHost: s.proxy,
    proxyPort: s.proxyPort ? Number(s.proxyPort) : undefined, mmscUrl: s.mmsc, pinType: pin, defaultForNewDevices: false, updatedAt: b.createdAt
  };
}

export function toCase(b: Json): FraudCase {
  const subjectType = b.type === 'IMEI_SHARED' || b.type === 'SIM_BOX_SUSPECT' ? 'IMEI' : 'IMSI';
  let scoring = null;
  try { scoring = typeof b.signals === 'string' ? JSON.parse(b.signals) : b.signals || null; } catch { scoring = null; }
  const status = ({ DISMISSED: 'FALSE_POSITIVE', CONFIRMED: 'INVESTIGATING' } as Json)[b.status] || b.status;
  return { id: b.id, type: b.type, severity: b.severity, subject: b.subject, subjectType, status, openedAt: b.openedAt, updatedAt: b.updatedAt,
    eventCount: b.eventCount ?? 1, assignee: b.assignee || undefined, note: b.note || undefined, score: b.score ?? null, scoring };
}

export function caseToBackend(u: Partial<FraudCase>): Json {
  const out: Json = { ...u };
  if (u.status === 'FALSE_POSITIVE') out.status = 'DISMISSED';
  return out;
}

export function toEir(b: Json): EirEntry {
  return {
    id: String(b.id), kind: b.kind === 'IMEI_RANGE' ? 'RANGE' : b.kind, value: b.value, list: b.list,
    origin: b.origin === 'OWN' ? 'MANUAL' : b.origin, reason: b.reason || '', expiresAt: b.expiresAt || undefined,
    createdAt: b.createdAt, createdBy: b.changedBy || undefined
  };
}

export function eirToBackend(e: Partial<EirEntry>): Json {
  return { kind: e.kind === 'RANGE' ? 'IMEI_RANGE' : e.kind, value: e.value, list: e.list, reason: e.reason, expiresAt: e.expiresAt,
    origin: e.origin === 'CEIR' || e.origin === 'GSMA' ? e.origin : 'OWN' };
}

export function toSite(b: Json): EirSiteStatus {
  const role = String(b.mode || '').split(' ')[0] as EirSiteStatus['role'];
  return { site: b.site, role, mode: role === 'OBSERVER' ? 'SHADOW' : 'LIVE', answersPerSec: b.answersPerSec ?? 0, p99Ms: b.p99Ms ?? 0,
    white: b.white ?? 0, grey: b.grey ?? 0, black: b.black ?? 0, failOpen: !!b.failOpen };
}

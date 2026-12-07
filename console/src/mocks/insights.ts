import { OverviewInsights, LandscapeInsights, ReadinessInsights, TrendsInsights, CollectorQuality } from '../types/contracts';

export const MOCK_OVERVIEW_INSIGHTS: OverviewInsights = {
  subscribers: 214892,
  devices: 203842,
  models: 42,
  obsPerSec: 1842,
  eventsToday: 3892,
  openCases: 7,
  readiness: {
    lte: { capable: 194200, used: 188400 },
    volte: { capable: 142600, used: 98200 },
    nr: { capable: 48920, used: 16840 }
  },
  eventsByType: [
    { type: "DEVICE_CHANGE", count: 1840 },
    { type: "NEW_SUBSCRIBER", count: 1120 },
    { type: "SOFTWARE_UPDATE", count: 642 },
    { type: "UNKNOWN_TAC", count: 119 },
    { type: "IMEI_SHARED", count: 65 },
    { type: "SIM_SWAP", count: 42 },
    { type: "INVALID_IMEI", count: 23 },
    { type: "BLOCKED_DEVICE", count: 19 },
    { type: "SIM_BOX_SUSPECT", count: 14 },
    { type: "IOT_SIM_IN_HANDSET", count: 8 }
  ],
  last24h: [
    { hour: "00:00", observations: 42100, events: 72 },
    { hour: "01:00", observations: 28400, events: 45 },
    { hour: "02:00", observations: 19200, events: 31 },
    { hour: "03:00", observations: 14800, events: 24 },
    { hour: "04:00", observations: 18900, events: 29 },
    { hour: "05:00", observations: 38200, events: 65 },
    { hour: "06:00", observations: 78400, events: 142 },
    { hour: "07:00", observations: 124000, events: 218 },
    { hour: "08:00", observations: 168200, events: 294 },
    { hour: "09:00", observations: 192400, events: 341 },
    { hour: "10:00", observations: 210800, events: 378 },
    { hour: "11:00", observations: 218400, events: 395 },
    { hour: "12:00", observations: 204100, events: 362 },
    { hour: "13:00", observations: 198900, events: 349 },
    { hour: "14:00", observations: 206500, events: 368 },
    { hour: "15:00", observations: 214200, events: 384 },
    { hour: "16:00", observations: 221800, events: 402 },
    { hour: "17:00", observations: 228900, events: 419 },
    { hour: "18:00", observations: 219400, events: 391 },
    { hour: "19:00", observations: 201200, events: 356 },
    { hour: "20:00", observations: 184500, events: 320 },
    { hour: "21:00", observations: 152800, events: 264 },
    { hour: "22:00", observations: 108400, events: 188 },
    { hour: "23:00", observations: 68900, events: 112 }
  ]
};

export const MOCK_LANDSCAPE_INSIGHTS: LandscapeInsights = {
  total: 203842,
  byType: {
    "Smartphone": 171227,
    "Feature phone": 22422,
    "Router/CPE": 8153,
    "IoT Device": 2040
  },
  byBrand: {
    "Samsung": 69306,
    "Tecno": 57075,
    "Infinix": 28537,
    "itel": 22422,
    "Apple": 12230,
    "Xiaomi": 8153,
    "Nokia": 4076,
    "Huawei": 2043
  },
  byOs: {
    "Android": 179380,
    "iOS": 12230,
    "Series 30+ / KaiOS": 10192,
    "Embedded Linux": 2040
  },
  topModels: [
    { modelId: "tecno-spark-8c", name: "Tecno Spark 8C", brand: "Tecno", count: 28410, share: 13.9 },
    { modelId: "itel-a70", name: "itel A70", brand: "itel", count: 22150, share: 10.9 },
    { modelId: "infinix-hot-30", name: "Infinix Hot 30", brand: "Infinix", count: 19230, share: 9.4 },
    { modelId: "nokia-105-2g", name: "Nokia 105 (2G)", brand: "Nokia", count: 18920, share: 9.3 },
    { modelId: "samsung-galaxy-a14-4g", name: "Galaxy A14 4G", brand: "Samsung", count: 17400, share: 8.5 },
    { modelId: "xiaomi-redmi-note-12-4g", name: "Redmi Note 12 4G", brand: "Xiaomi", count: 15300, share: 7.5 },
    { modelId: "samsung-galaxy-a34-5g", name: "Galaxy A34 5G", brand: "Samsung", count: 14820, share: 7.3 },
    { modelId: "apple-iphone-11", name: "Apple iPhone 11", brand: "Apple", count: 13910, share: 6.8 },
    { modelId: "apple-iphone-13", name: "Apple iPhone 13", brand: "Apple", count: 11840, share: 5.8 },
    { modelId: "samsung-galaxy-a54-5g", name: "Galaxy A54 5G", brand: "Samsung", count: 9810, share: 4.8 }
  ]
};

export const MOCK_READINESS_INSIGHTS: ReadinessInsights = {
  total: 203842,
  capabilities: [
    { capability: "4G LTE", capable: 194200, used: 188400, unknown: 1200 },
    { capability: "VoLTE", capable: 142600, used: 98200, unknown: 4800 },
    { capability: "5G NR", capable: 48920, used: 16840, unknown: 900 },
    { capability: "VoNR", capable: 18400, used: 2100, unknown: 12400 },
    { capability: "eSIM", capable: 34200, used: 5750, unknown: 2100 },
    { capability: "NFC", capable: 88400, used: 31200, unknown: 6400 }
  ],
  gaps: [
    {
      id: "gap-5g-dormant",
      name: "5G-capable handset on LTE network",
      count: 32080,
      description: "Devices with confirmed 5G NR band n78 support that have made zero 5G attachments in the last 30 days."
    },
    {
      id: "gap-volte-fallback",
      name: "VoLTE-capable handset falling back to 3G/2G voice (CSFB)",
      count: 44400,
      description: "Handsets certified for VoLTE where voice calls consistently trigger Circuit Switched Fallback."
    },
    {
      id: "gap-esim-physical",
      name: "eSIM-capable device using physical SIM card",
      count: 28450,
      description: "Subscribers on GSMA Consumer eSIM handsets eligible for digital migration and dual-SIM activation."
    }
  ]
};

export const MOCK_TRENDS_INSIGHTS: TrendsInsights = {
  days: Array.from({ length: 30 }).map((_, i) => {
    const d = new Date(Date.now() - (29 - i) * 86400000);
    const dateStr = d.toISOString().split('T')[0];
    return {
      date: dateStr,
      newSubscribers: 1050 + Math.floor(Math.sin(i * 0.4) * 180) + (i % 7 === 0 ? 300 : 0),
      deviceChanges: 1720 + Math.floor(Math.cos(i * 0.3) * 220),
      upgrades: 980 + Math.floor(Math.sin(i * 0.5) * 150),
      downgrades: 240 + Math.floor(Math.cos(i * 0.2) * 40),
      simSwaps: 38 + Math.floor(Math.sin(i * 0.8) * 12),
      fraudEvents: 14 + Math.floor(Math.cos(i * 0.7) * 8)
    };
  })
};

export const MOCK_COLLECTORS: CollectorQuality[] = [
  {
    collectorId: "dia-addis-1",
    adapter: "Diameter S6a / S13",
    link: "mme-bole-core01.example.com",
    ratePerSec: 942,
    completeness: { imsi: 1.0, msisdn: 0.98, imei: 0.99 },
    dedupRatio: 1.04,
    errors: 0,
    lastHeartbeat: "2 seconds ago"
  },
  {
    collectorId: "dia-adama-1",
    adapter: "Diameter S6a / S13",
    link: "mme-adama-core01.example.com",
    ratePerSec: 518,
    completeness: { imsi: 1.0, msisdn: 0.96, imei: 0.98 },
    dedupRatio: 1.02,
    errors: 1,
    lastHeartbeat: "3 seconds ago"
  },
  {
    collectorId: "map-addis-1",
    adapter: "SS7 MAP Mirror",
    link: "stp-addis-linkset-a",
    ratePerSec: 284,
    completeness: { imsi: 1.0, msisdn: 0.84, imei: 0.72 },
    dedupRatio: 1.15,
    errors: 0,
    lastHeartbeat: "1 second ago"
  },
  {
    collectorId: "ocs-gy-1",
    adapter: "Diameter Gy OCS Feed",
    link: "ocs-fe01.billing.internal",
    ratePerSec: 98,
    completeness: { imsi: 1.0, msisdn: 1.0, imei: 0.91 },
    dedupRatio: 1.01,
    errors: 0,
    lastHeartbeat: "5 seconds ago"
  }
];

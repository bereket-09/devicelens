import { SubscriberView, TimelineItem, SubscriberActivity, SubscriberRelated, SingleImeiView } from '../types/contracts';
import { MOCK_MODELS } from './devices';

const A34_SUMMARY = MOCK_MODELS[0];
const TECNO_SUMMARY = MOCK_MODELS[1];
const IPHONE13_SUMMARY = MOCK_MODELS[2];

export const MOCK_HERO_SUBSCRIBER: SubscriberView = {
  tenant: "Northwind Mobile",
  imsi: "001010000042117",
  msisdn: "+999911042117",
  iccid: "89999010000042117",
  bindingState: "CONFIRMED",
  bindingConfidence: 0.98,
  bindingSources: [
    { kind: "Provisioning feed", count: 1, last: "2021-06-03T10:00:00Z" },
    { kind: "S6a ULA", count: 142, last: "2026-11-16T08:14:22Z" },
    { kind: "Gy CCR", count: 864, last: "2026-11-16T11:45:10Z" }
  ],
  imei: "359473194122763",
  imeisvSv: "02",
  device: A34_SUMMARY,
  deviceSince: "2026-11-02T14:32:00Z",
  firstSeen: "2021-06-03T09:12:00Z",
  lastSeen: "2026-11-16T11:45:10Z",
  lastSource: {
    collectorId: "dia-addis-1",
    site: "Addis Ababa Core",
    adapter: "Diameter S6a",
    link: "mme-bole-01",
    node: "MME-BOLE-01",
    interface: "S6a"
  },
  roaming: false,
  iot: false,
  ratMix30d: {
    GERAN: 0.006,
    UTRAN: 0.023,
    EUTRAN: 0.971,
    NR: 0.0
  },
  lastRat: "EUTRAN",
  lastLocation: {
    region: "Addis Ababa",
    area: "Bole Subcity",
    cell: "ADD-BOL-042"
  },
  counts: {
    devices30d: 2,
    devices12m: 2,
    simsAllTime: 1,
    cells30d: 4,
    regions30d: 2
  },
  risk: {
    score: 12,
    level: "low",
    signals: [
      { name: "SIM swap", value: "none in 5 yrs" },
      { name: "Device changes", value: "1 in 12 mo" },
      { name: "SIMs on this device", value: "1" },
      { name: "Roaming", value: "home only" }
    ]
  },
  recommendations: [
    {
      id: "rec-5g-upgrade",
      title: "Offer 5G activation",
      reason: [
        "Device: 5G NR with n78 (catalog spec)",
        "Network: 0 registrations on 5G SA or NSA in 14 days",
        "Consent: marketing SMS allowed · not contacted this week"
      ],
      actions: [
        { id: "act-add-campaign-5g", label: "Add to '5G-capable, never on 5G'" },
        { id: "act-push-settings", label: "Push network settings" }
      ]
    }
  ]
};

export const MOCK_OTHER_SUBSCRIBERS: SubscriberView[] = [
  {
    tenant: "Northwind Mobile",
    imsi: "001019900018429",
    msisdn: "+999912440182",
    iccid: "89999010000084291",
    bindingState: "CONFLICT",
    bindingConfidence: 0.42,
    bindingSources: [
      { kind: "Diameter S6a", count: 88, last: "2026-11-16T10:12:00Z" }
    ],
    imei: "359633871928401",
    imeisvSv: "05",
    device: TECNO_SUMMARY,
    deviceSince: "2026-11-15T02:11:00Z",
    firstSeen: "2024-02-10T12:00:00Z",
    lastSeen: "2026-11-16T12:04:00Z",
    lastSource: {
      collectorId: "map-adama-1",
      site: "Adama Core",
      adapter: "SS7 MAP",
      link: "vlr-adama-02",
      node: "VLR-ADAMA-02",
      interface: "MAP D"
    },
    roaming: false,
    iot: false,
    ratMix30d: {
      GERAN: 0.12,
      UTRAN: 0.82,
      EUTRAN: 0.06,
      NR: 0.0
    },
    lastRat: "UTRAN",
    lastLocation: {
      region: "Adama",
      area: "Central Market",
      cell: "ADM-CTR-110"
    },
    counts: {
      devices30d: 6,
      devices12m: 14,
      simsAllTime: 1,
      cells30d: 12,
      regions30d: 3
    },
    risk: {
      score: 84,
      level: "high",
      signals: [
        { name: "SIM hopping", value: "6 devices in 30 days" },
        { name: "High churn rate", value: "Multiple IMEI changes" },
        { name: "Shared IMEI", value: "IMEI active on 4 other IMSIs" }
      ]
    },
    recommendations: [
      {
        id: "rec-fraud-case",
        title: "Investigate SIM box / clone suspicion",
        reason: [
          "Device seen alternating across 6 IMEIs within 30 days",
          "Low dwell time on each cell, atypical call pattern",
          "Subject attached to open Case #CS-2026-0941"
        ],
        actions: [
          { id: "act-open-case", label: "Open Fraud Case" },
          { id: "act-greylist", label: "Add to Greylist" }
        ]
      }
    ]
  },
  {
    tenant: "Northwind Mobile",
    imsi: "001010000099412",
    msisdn: "+999911894102",
    iccid: "89999010000099412",
    bindingState: "CONFIRMED",
    bindingConfidence: 0.99,
    bindingSources: [
      { kind: "Provisioning feed", count: 1, last: "2022-09-18T00:00:00Z" },
      { kind: "S6a ULA", count: 320, last: "2026-11-16T11:20:00Z" }
    ],
    imei: "353842109401284",
    imeisvSv: "18",
    device: IPHONE13_SUMMARY,
    deviceSince: "2023-01-14T16:00:00Z",
    firstSeen: "2022-09-18T10:00:00Z",
    lastSeen: "2026-11-16T12:15:00Z",
    lastSource: {
      collectorId: "dia-addis-1",
      site: "Addis Ababa Core",
      adapter: "Diameter S6a",
      link: "mme-bole-01",
      node: "MME-BOLE-01",
      interface: "S6a"
    },
    roaming: false,
    iot: false,
    ratMix30d: {
      GERAN: 0.001,
      UTRAN: 0.005,
      EUTRAN: 0.28,
      NR: 0.714
    },
    lastRat: "NR",
    lastLocation: {
      region: "Addis Ababa",
      area: "Kirkos Subcity",
      cell: "ADD-KRK-019"
    },
    counts: {
      devices30d: 1,
      devices12m: 1,
      simsAllTime: 1,
      cells30d: 9,
      regions30d: 1
    },
    risk: {
      score: 5,
      level: "low",
      signals: [
        { name: "5G Active", value: "71.4% 5G use" },
        { name: "Stable handset", value: "3+ years on device" }
      ]
    },
    recommendations: [
      {
        id: "rec-high-arpu",
        title: "Invite to VIP 5G Unlimited bundle",
        reason: [
          "High 5G NR usage on iPhone 13",
          "Consistently exceeds 30 GB/month data bucket"
        ],
        actions: [
          { id: "act-vip-offer", label: "Send 5G VIP Promotion" }
        ]
      }
    ]
  }
];

export const MOCK_TIMELINE: TimelineItem[] = [
  {
    at: "2021-06-03T09:12:00Z",
    lane: "SIM",
    type: "NEW_SUBSCRIBER",
    title: "SIM activated",
    detail: "Provisioning feed (SIM inventory · Northwind Mobile Store Addis Bole)",
    severity: "INFO",
    source: { adapter: "Provisioning feed", site: "BSS" }
  },
  {
    at: "2021-06-03T09:15:00Z",
    lane: "NUMBER",
    type: "MSISDN_BIND",
    title: "MSISDN Bound: +999 911 042 117",
    detail: "Provisioning feed mapped MSISDN to IMSI 001 01 0000042117",
    severity: "INFO"
  },
  {
    at: "2022-04-20T11:24:00Z",
    lane: "DEVICE",
    type: "DEVICE_CHANGE",
    title: "First device: Tecno Spark 8C",
    detail: "TAC 35963387 · MAP UpdateLocation via VLR addis-2",
    severity: "INFO",
    source: { adapter: "SS7 MAP", node: "VLR-ADDIS-02" }
  },
  {
    at: "2025-03-14T15:10:00Z",
    lane: "DEVICE",
    type: "SOFTWARE_UPDATE",
    title: "Tecno Spark 8C software 02 → 05",
    detail: "Gy CCR via OCS feed · Addis Core",
    severity: "INFO"
  },
  {
    at: "2026-11-02T14:32:00Z",
    lane: "DEVICE",
    type: "DEVICE_CHANGE",
    title: "DEVICE_CHANGE · UPGRADE",
    detail: "Tecno Spark 8C → Galaxy A34 5G · S6a ULR · MME addis-1 · collector dia-1",
    severity: "INFO",
    source: { adapter: "Diameter S6a", node: "MME-BOLE-01", collectorId: "dia-addis-1" }
  },
  {
    at: "2026-11-16T08:14:22Z",
    lane: "NETWORK",
    type: "ATTACH",
    title: "LTE EUTRAN Attach",
    detail: "Bole Subcity · Cell ADD-BOL-042 · Band 3 (1800 MHz)",
    severity: "INFO"
  }
];

export const MOCK_ACTIVITY: SubscriberActivity = {
  days: [
    { date: "2026-10-18", observations: 38 },
    { date: "2026-10-19", observations: 41 },
    { date: "2026-10-20", observations: 36 },
    { date: "2026-10-21", observations: 52 },
    { date: "2026-10-22", observations: 47 },
    { date: "2026-10-23", observations: 44 },
    { date: "2026-10-24", observations: 29 },
    { date: "2026-10-25", observations: 22 },
    { date: "2026-10-26", observations: 40 },
    { date: "2026-10-27", observations: 49 },
    { date: "2026-10-28", observations: 51 },
    { date: "2026-10-29", observations: 46 },
    { date: "2026-10-30", observations: 43 },
    { date: "2026-10-31", observations: 31 },
    { date: "2026-11-01", observations: 27 },
    { date: "2026-11-02", observations: 45 },
    { date: "2026-11-03", observations: 53 },
    { date: "2026-11-04", observations: 48 },
    { date: "2026-11-05", observations: 50 },
    { date: "2026-11-06", observations: 44 },
    { date: "2026-11-07", observations: 39 },
    { date: "2026-11-08", observations: 28 },
    { date: "2026-11-09", observations: 24 },
    { date: "2026-11-10", observations: 47 },
    { date: "2026-11-11", observations: 58 },
    { date: "2026-11-12", observations: 61 },
    { date: "2026-11-13", observations: 55 },
    { date: "2026-11-14", observations: 49 },
    { date: "2026-11-15", observations: 42 },
    { date: "2026-11-16", observations: 36 }
  ],
  ratMix: {
    GERAN: 0.006,
    UTRAN: 0.023,
    EUTRAN: 0.971,
    NR: 0.0
  },
  locations: [
    { region: "Addis Ababa", area: "Bole", share: 71.4 },
    { region: "Addis Ababa", area: "Kirkos", share: 19.8 },
    { region: "Adama", area: "Central", share: 6.3 },
    { region: "Adama", area: "Bole Road", share: 2.5 }
  ]
};

export const MOCK_RELATED: SubscriberRelated = {
  simsOnDevice: [
    { imsi: "001010000042117", lastSeen: "2026-11-16T11:45:10Z", isCurrent: true }
  ],
  devicesForSim: [
    { imei: "359473194122763", tac: "35947319", name: "Samsung Galaxy A34 5G", from: "2026-11-02", isCurrent: true },
    { imei: "359633870014299", tac: "35963387", name: "Tecno Spark 8C", from: "2022-04-20", to: "2026-11-02", isCurrent: false }
  ]
};

export const MOCK_SINGLE_IMEI: SingleImeiView = {
  imei: "359473194122763",
  device: A34_SUMMARY,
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
    { sv: "02", from: "2026-11-02T14:32:00Z" },
    { sv: "01", from: "2026-03-10T08:00:00Z", to: "2026-11-02T14:32:00Z" }
  ]
};

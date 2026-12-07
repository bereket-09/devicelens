import { DetectionRule, BacktestResult } from '../types/contracts';

export const MOCK_RULES: DetectionRule[] = [
  {
    id: "rule-simbox-01",
    name: "SIM Box Suspect Detection",
    description: "Identifies single IMEI operating 5 or more distinct IMSIs within 24 hours at the same location cell.",
    template: "SIM_BOX_SUSPECT",
    isCustom: false,
    parameters: {
      distinctImsis: 5,
      windowHours: 24,
      minCallsSmsPerSim: 1,
      sameCellRequired: true
    },
    scope: {
      deviceTypes: ["Smartphone", "Feature phone"],
      homeOnly: true
    },
    exceptions: {
      tacAllowlist: ["35874220"] // known testing dual-SIM device
    },
    mode: "CASE",
    severity: "CRITICAL",
    actions: {
      emitEvent: true,
      openCase: true,
      addToGreyListHours: 48,
      addToBlackList: false,
      webhookUrl: "https://soc.example.com/api/v1/alerts"
    },
    suppression: {
      cooldownHours: 24,
      maxAlertsPerHour: 20
    },
    version: 4,
    updatedBy: "fraud-team",
    updatedAt: "2026-11-10T14:30:00Z"
  },
  {
    id: "rule-simswap-01",
    name: "SIM Swap Detection (Signalling & Provisioning)",
    description: "Detects phone number migration to a new SIM card combined with silence of the prior IMSI.",
    template: "SIM_SWAP",
    isCustom: false,
    parameters: {
      mode: "both",
      oldSimSilenceHours: 24,
      requireProvisioningConfirmationForCase: false,
      roamingExclusion: true
    },
    scope: {
      homeOnly: true
    },
    exceptions: {
      imsiAllowlist: []
    },
    mode: "ALERT",
    severity: "HIGH",
    actions: {
      emitEvent: true,
      openCase: true,
      triggerCampaignId: "camp-simswap-notify"
    },
    suppression: {
      cooldownHours: 12,
      maxAlertsPerHour: 50
    },
    version: 7,
    updatedBy: "admin",
    updatedAt: "2026-10-22T09:15:00Z"
  },
  {
    id: "rule-devchange-01",
    name: "Device Change and Upgrade Classifier",
    description: "Emits event when IMSI operates on an IMEI outside its 14-day baseline and categorizes model transition.",
    template: "DEVICE_CHANGE",
    isCustom: false,
    parameters: {
      baselineDays: 14,
      baselineSize: 2,
      minDwellMinutes: 0,
      emitSubkinds: "all"
    },
    scope: {},
    exceptions: {},
    mode: "ALERT",
    severity: "INFO",
    actions: {
      emitEvent: true,
      openCase: false
    },
    suppression: {
      cooldownHours: 1,
      maxAlertsPerHour: 1000
    },
    version: 2,
    updatedBy: "marketing-ops",
    updatedAt: "2026-09-01T12:00:00Z"
  },
  {
    id: "rule-iot-01",
    name: "IoT SIM in Consumer Handset Violation",
    description: "Flags dedicated IoT / M2M tariff SIM cards being used inside regular smartphones or tablets.",
    template: "IOT_SIM_IN_HANDSET",
    isCustom: false,
    parameters: {
      iotImsiPrefixes: "0010199",
      targetDeviceTypes: "Smartphone,Tablet"
    },
    scope: {
      imsiPrefixes: ["0010199"]
    },
    exceptions: {},
    mode: "CASE",
    severity: "CRITICAL",
    actions: {
      emitEvent: true,
      openCase: true,
      addToGreyListHours: 72
    },
    suppression: {
      cooldownHours: 24,
      maxAlertsPerHour: 15
    },
    version: 3,
    updatedBy: "revenue-assurance",
    updatedAt: "2026-11-05T16:20:00Z"
  },
  {
    id: "rule-imeishared-01",
    name: "Cloned & Shared IMEI Detector",
    description: "Detects one IMEI concurrently active across multiple IMSIs in geographically disparate serving cells.",
    template: "IMEI_SHARED",
    isCustom: false,
    parameters: {
      distinctImsis: 2,
      windowHours: 24,
      requireDifferentServingAreas: true,
      openCase: false
    },
    scope: {},
    exceptions: {},
    mode: "ALERT",
    severity: "MEDIUM",
    actions: {
      emitEvent: true,
      openCase: false
    },
    suppression: {
      cooldownHours: 12,
      maxAlertsPerHour: 50
    },
    version: 5,
    updatedBy: "fraud-team",
    updatedAt: "2026-10-18T11:00:00Z"
  },
  {
    id: "rule-invalidimei-01",
    name: "Invalid & Corrupt IMEI Guard",
    description: "Flags all-zero, repeated digit, and check digit failures on authoritative Diameter/Provisioning links.",
    template: "INVALID_IMEI",
    isCustom: false,
    parameters: {
      luhnCheckAuthoritativeOnly: true,
      flagZeroPatterns: true
    },
    scope: {},
    exceptions: {},
    mode: "ALERT",
    severity: "HIGH",
    actions: {
      emitEvent: true,
      openCase: false
    },
    suppression: {
      cooldownHours: 6,
      maxAlertsPerHour: 100
    },
    version: 1,
    updatedBy: "system",
    updatedAt: "2026-08-15T00:00:00Z"
  },
  {
    id: "rule-custom-addis-hopping",
    name: "Addis Night-time High Velocity Hopping",
    description: "Custom CEL rule detecting rapid handset swapping in Addis Ababa between 00:00 and 06:00.",
    template: "CUSTOM_CEL",
    isCustom: true,
    celExpression: `subject == "IMEI" && distinct(imsi) >= 3 && location.region == "Addis Ababa" && time.hour() >= 0 && time.hour() <= 6`,
    parameters: {
      window: "6h"
    },
    scope: {
      regions: ["Addis Ababa"]
    },
    exceptions: {},
    mode: "SHADOW",
    severity: "HIGH",
    actions: {
      emitEvent: true,
      openCase: false
    },
    suppression: {
      cooldownHours: 6,
      maxAlertsPerHour: 10
    },
    version: 1,
    updatedBy: "fraud-lead",
    updatedAt: "2026-11-14T18:40:00Z"
  }
];

export function runMockBacktest(ruleId: string, days = 7): BacktestResult {
  const isSimbox = ruleId.includes("simbox");
  return {
    ruleId,
    windowDays: days,
    observationsReplayed: days * 1840 * 86400,
    matchesCurrent: isSimbox ? 14 : 42,
    matchesNew: isSimbox ? 19 : 45,
    differenceCount: isSimbox ? 5 : 3,
    sampleHits: [
      {
        subject: "359633871928401",
        subjectType: "IMEI",
        at: "2026-11-16T08:24:00Z",
        matchedBy: "distinct(imsi) >= 5 within 24h",
        details: { imsiCount: "6", cell: "ADM-CTR-110", deltaVsCurrent: "New hit under lowered threshold" }
      },
      {
        subject: "351984228941029",
        subjectType: "IMEI",
        at: "2026-11-15T19:12:00Z",
        matchedBy: "distinct(imsi) >= 5 within 24h",
        details: { imsiCount: "5", cell: "ADD-BOL-014", deltaVsCurrent: "Matched current & candidate" }
      },
      {
        subject: "357289114920194",
        subjectType: "IMEI",
        at: "2026-11-15T02:40:00Z",
        matchedBy: "distinct(imsi) >= 5 within 24h",
        details: { imsiCount: "7", cell: "BHR-TNA-003", deltaVsCurrent: "New hit in Bahir Dar" }
      }
    ]
  };
}

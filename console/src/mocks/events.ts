import { DeviceEvent } from '../types/contracts';

export const MOCK_EVENTS: DeviceEvent[] = [
  {
    id: "evt-2026-1116-0001",
    version: 1,
    at: "2026-11-16T12:04:18Z",
    type: "SIM_BOX_SUSPECT",
    subkind: "MULTIPLE_IMSIS_PER_IMEI",
    severity: "CRITICAL",
    imsi: "001019900018429",
    msisdn: "+999912440182",
    imei: "359633871928401",
    tac: "35963387",
    device: "Tecno Spark 8C",
    confidence: 0.94,
    roaming: false,
    ruleId: "rule-simbox-01",
    source: {
      collectorId: "map-adama-1",
      site: "Adama Core",
      adapter: "SS7 MAP",
      link: "vlr-adama-02",
      node: "VLR-ADAMA-02",
      interface: "MAP D"
    },
    details: {
      distinctImsis24h: "7",
      windowHours: "24",
      servingCell: "ADM-CTR-110",
      reason: "7 distinct IMSIs observed on one IMEI within 24 hours at the same cell"
    }
  },
  {
    id: "evt-2026-1116-0002",
    version: 1,
    at: "2026-11-16T11:58:32Z",
    type: "DEVICE_CHANGE",
    subkind: "UPGRADE",
    severity: "INFO",
    imsi: "001010000042117",
    msisdn: "+999911042117",
    imei: "359473194122763",
    tac: "35947319",
    device: "Samsung Galaxy A34 5G",
    previous: {
      imei: "359633870014299",
      tac: "35963387"
    },
    confidence: 0.99,
    roaming: false,
    ruleId: "rule-devchange-01",
    source: {
      collectorId: "dia-addis-1",
      site: "Addis Ababa Core",
      adapter: "Diameter S6a",
      link: "mme-bole-01",
      node: "MME-BOLE-01",
      interface: "S6a"
    },
    details: {
      oldModel: "Tecno Spark 8C",
      newModel: "Samsung Galaxy A34 5G",
      dwellTimeMinutes: "1440",
      upgradeCategory: "LTE_TO_5G"
    }
  },
  {
    id: "evt-2026-1116-0003",
    version: 1,
    at: "2026-11-16T11:42:09Z",
    type: "SIM_SWAP",
    subkind: "SIGNALLING_DETECTED",
    severity: "HIGH",
    imsi: "001010000088194",
    msisdn: "+999911728491",
    imei: "351984228941029",
    tac: "35198422",
    device: "itel A70",
    previous: {
      imsi: "001010000011842"
    },
    confidence: 0.88,
    roaming: false,
    ruleId: "rule-simswap-01",
    source: {
      collectorId: "dia-addis-1",
      site: "Addis Ababa Core",
      adapter: "Diameter S6a",
      node: "HSS-FE-01"
    },
    details: {
      oldImsiSilenceHours: "36",
      detectionMode: "Signalling mode",
      reason: "MSISDN bound to new IMSI after previous IMSI went silent"
    }
  },
  {
    id: "evt-2026-1116-0004",
    version: 1,
    at: "2026-11-16T11:30:15Z",
    type: "IMEI_SHARED",
    subkind: "CLONED_SUSPECT",
    severity: "MEDIUM",
    imsi: "001010000055412",
    msisdn: "+999922481029",
    imei: "867492051189402",
    tac: "86749205",
    device: "Xiaomi Redmi Note 12 4G",
    confidence: 0.76,
    roaming: false,
    ruleId: "rule-imeishared-01",
    source: {
      collectorId: "map-addis-1",
      site: "Addis Ababa Core",
      adapter: "SS7 MAP"
    },
    details: {
      activeImsis: "3",
      locationsObserved: "Addis Ababa, Bahir Dar",
      simultaneousUse: "true",
      reason: "Same IMEI simultaneously attached to cells 400km apart"
    }
  },
  {
    id: "evt-2026-1116-0005",
    version: 1,
    at: "2026-11-16T11:15:40Z",
    type: "IOT_SIM_IN_HANDSET",
    subkind: "POLICY_VIOLATION",
    severity: "CRITICAL",
    imsi: "001019900041289",
    msisdn: "+999966102948",
    imei: "353842109401284",
    tac: "35384210",
    device: "Apple iPhone 13",
    confidence: 0.99,
    roaming: false,
    ruleId: "rule-iot-01",
    source: {
      collectorId: "dia-addis-1",
      site: "Addis Ababa Core",
      adapter: "Diameter S6a"
    },
    details: {
      imsiRange: "0010199 (IoT / Smart Metering tariff)",
      detectedHandsetType: "Smartphone (Apple iPhone 13)",
      apn: "m2m.example.com",
      reason: "IoT data plan inserted into commercial consumer handset"
    }
  },
  {
    id: "evt-2026-1116-0006",
    version: 1,
    at: "2026-11-16T10:48:22Z",
    type: "BLOCKED_DEVICE",
    subkind: "CEIR_BLACKLIST_MATCH",
    severity: "HIGH",
    imsi: "001010000077319",
    msisdn: "+999911993201",
    imei: "357289110029481",
    tac: "35728911",
    device: "Infinix Hot 30",
    confidence: 1.0,
    roaming: false,
    ruleId: "rule-eir-01",
    source: {
      collectorId: "eir-addis-1",
      site: "Addis Ababa Core",
      adapter: "Diameter S13",
      interface: "S13"
    },
    details: {
      list: "BLACK",
      origin: "National CEIR Feed",
      reportReason: "Reported stolen in Bole Subcity incident #CR-88219"
    }
  },
  {
    id: "evt-2026-1116-0007",
    version: 1,
    at: "2026-11-16T10:20:00Z",
    type: "NEW_SUBSCRIBER",
    subkind: "INITIAL_PROVISION",
    severity: "INFO",
    imsi: "001010000099412",
    msisdn: "+999911894102",
    imei: "353842109401284",
    tac: "35384210",
    device: "Apple iPhone 13",
    confidence: 1.0,
    roaming: false,
    source: {
      collectorId: "prov-sync-1",
      adapter: "BSS Provisioning API"
    },
    details: {
      plan: "Postpaid Enterprise Unlimited",
      storeLocation: "Addis Ababa Headquarters"
    }
  },
  {
    id: "evt-2026-1116-0008",
    version: 1,
    at: "2026-11-16T09:55:12Z",
    type: "INVALID_IMEI",
    subkind: "LUHN_FAILURE",
    severity: "HIGH",
    imsi: "001010000033109",
    msisdn: "+999933091284",
    imei: "004402480000000",
    tac: "00440248",
    confidence: 0.99,
    roaming: false,
    ruleId: "rule-invalidimei-01",
    source: {
      collectorId: "dia-adama-1",
      site: "Adama Core",
      adapter: "Diameter S6a"
    },
    details: {
      failureType: "All-zeros serial / Test TAC",
      actionTaken: "Open investigation case"
    }
  }
];

import { DeviceSummary, ModelView, Evidence, Valued } from '../types/contracts';

function v<T>(val: T, evidence: Evidence, source = 'GSMA TS.06'): Valued<T> {
  return { value: val, evidence, source };
}

export const MOCK_MODELS: ModelView[] = [
  {
    tac: "35947319",
    modelId: "samsung-galaxy-a34-5g",
    brand: "Samsung",
    name: "Galaxy A34 5G",
    modelCode: "SM-A346B",
    deviceType: "Smartphone",
    os: "Android 13, One UI 5.1",
    releaseYear: 2023,
    tacs: ["35947319", "35947320", "35492111", "35874220"],
    modelCodes: ["SM-A346B", "SM-A346E", "SM-A346M", "SM-A346N", "SM-A3460"],
    caps: {
      gsm: v(true, "confirmed"),
      umts: v(true, "observed", "S6a ULR · Addis Core"),
      lte: v(true, "observed", "S6a ULR · Addis Core"),
      nr: v(true, "confirmed"),
      volte: v(true, "observed", "IMS registration"),
      vonr: v(false, "unknown"),
      vowifi: v(true, "observed", "ePDG SWm"),
      esim: v(false, "confirmed"),
      nfc: v(true, "confirmed"),
      dualSim: v(true, "confirmed"),
      wifi: "Wi-Fi 5 (802.11ac)"
    },
    nrBands: ["n1", "n3", "n5", "n7", "n8", "n28", "n40", "n41", "n66", "n77", "n78"],
    supportsOurNr: true,
    tags: ["5G Capable", "VoLTE Verified", "Mid-range", "Popular"],
    specs: {
      "Platform": {
        "Chipset": "MediaTek Dimensity 1080 (6 nm)",
        "CPU": "2× Cortex-A78 2.6 GHz + 6× Cortex-A55 2.0 GHz",
        "GPU": "Mali-G68 MC4",
        "Memory": "6 / 8 GB RAM · 128 / 256 GB storage (microSD up to 1 TB)",
        "Software": "Android 13, One UI 5.1 at launch (upgradable to Android 14)"
      },
      "Battery": {
        "Capacity": "5,000 mAh Li-Po non-removable",
        "Charging": "25 W wired fast charging"
      },
      "Display": {
        "Panel": "Super AMOLED, 120 Hz, 1,000 nits (HBM)",
        "Size": "6.6 inches, 20:9 ratio (~84.9% screen-to-body)",
        "Resolution": "1080 × 2340 pixels (~390 ppi)"
      },
      "Camera": {
        "Rear": "48 MP f/1.8 (OIS) + 8 MP ultra-wide + 5 MP macro",
        "Front": "13 MP f/2.2",
        "Video": "4K at 30 fps, 1080p at 30/60 fps"
      },
      "Body": {
        "Size": "161.3 × 78.1 × 8.2 mm · 199 g",
        "Protection": "IP67 dust/water resistant (up to 1m for 30 min)",
        "Colors": "Awesome Lime, Awesome Graphite, Awesome Violet, Awesome Silver"
      }
    },
    sources: [
      { fact: "TAC → Model", value: "35947319 → Galaxy A34 5G, SM-A346B", source: "GSMA TS.06 Database", evidence: "confirmed" },
      { fact: "Specifications & NR bands", value: "11 bands (n1..n78)", source: "TechAPI Manufacturer Sheet", evidence: "confirmed" },
      { fact: "Chipset", value: "MediaTek Dimensity 1080", source: "TechAPI Spec DB", evidence: "confirmed" },
      { fact: "LTE & VoLTE in use", value: "Active across Addis & Adama", source: "S6a ULR · IMS Core", evidence: "observed" },
      { fact: "Product render", value: "Galaxy A34 studio render", source: "DeviceLens Media Library", evidence: "confirmed" }
    ],
    network: {
      subscribers: 14820,
      growth90d: 18.6,
      usedNrShare: 41.3,
      fraudEvents30d: 2,
      weekly: [
        { week: "W20", subscribers: 11420 },
        { week: "W21", subscribers: 11750 },
        { week: "W22", subscribers: 12090 },
        { week: "W23", subscribers: 12380 },
        { week: "W24", subscribers: 12690 },
        { week: "W25", subscribers: 13010 },
        { week: "W26", subscribers: 13290 },
        { week: "W27", subscribers: 13580 },
        { week: "W28", subscribers: 13890 },
        { week: "W29", subscribers: 14190 },
        { week: "W30", subscribers: 14500 },
        { week: "W31", subscribers: 14820 }
      ]
    }
  },
  {
    tac: "35963387",
    modelId: "tecno-spark-8c",
    brand: "Tecno",
    name: "Spark 8C",
    modelCode: "KG5k",
    deviceType: "Smartphone",
    os: "Android 11 (Go edition), HiOS 7.6",
    releaseYear: 2022,
    tacs: ["35963387", "35963388"],
    modelCodes: ["KG5k", "KG5j"],
    caps: {
      gsm: v(true, "confirmed"),
      umts: v(true, "confirmed"),
      lte: v(true, "observed", "S6a ULR · Addis Core"),
      nr: v(false, "confirmed"),
      volte: v(true, "observed", "IMS registration"),
      vonr: v(false, "unknown"),
      vowifi: v(false, "inferred"),
      esim: v(false, "confirmed"),
      nfc: v(false, "confirmed"),
      dualSim: v(true, "confirmed"),
      wifi: "Wi-Fi 4 (802.11n)"
    },
    nrBands: [],
    supportsOurNr: false,
    tags: ["LTE Only", "Entry-level", "Volume Driver"],
    specs: {
      "Platform": { "Chipset": "Unisoc T606 (12 nm)", "CPU": "2× Cortex-A75 1.6 GHz + 6× Cortex-A55 1.6 GHz", "Memory": "2 / 3 / 4 GB RAM · 64 GB storage" },
      "Battery": { "Capacity": "5,000 mAh Li-Po", "Charging": "10 W microUSB" },
      "Display": { "Panel": "IPS LCD, 90 Hz", "Size": "6.6 inches, 720 × 1612 pixels" }
    },
    sources: [
      { fact: "TAC → Model", value: "35963387 → Tecno Spark 8C", source: "GSMA TAC feed", evidence: "confirmed" },
      { fact: "4G LTE observed", value: "Present on EUTRAN bands 1, 3, 7, 20", source: "S6a ULR", evidence: "observed" }
    ],
    network: {
      subscribers: 28410,
      growth90d: -4.2,
      usedNrShare: 0,
      fraudEvents30d: 5,
      weekly: [
        { week: "W20", subscribers: 29800 },
        { week: "W24", subscribers: 29200 },
        { week: "W28", subscribers: 28750 },
        { week: "W31", subscribers: 28410 }
      ]
    }
  },
  {
    tac: "35384210",
    modelId: "apple-iphone-13",
    brand: "Apple",
    name: "iPhone 13",
    modelCode: "A2633",
    deviceType: "Smartphone",
    os: "iOS 17.5",
    releaseYear: 2021,
    tacs: ["35384210", "35384211", "35790411"],
    modelCodes: ["A2633", "A2482", "A2631"],
    caps: {
      gsm: v(true, "confirmed"),
      umts: v(true, "confirmed"),
      lte: v(true, "observed"),
      nr: v(true, "confirmed"),
      volte: v(true, "observed"),
      vonr: v(true, "inferred"),
      vowifi: v(true, "observed"),
      esim: v(true, "confirmed"),
      nfc: v(true, "confirmed"),
      dualSim: v(true, "confirmed"),
      wifi: "Wi-Fi 6 (802.11ax)"
    },
    nrBands: ["n1", "n2", "n3", "n5", "n7", "n8", "n12", "n20", "n25", "n28", "n38", "n40", "n41", "n66", "n77", "n78", "n79"],
    supportsOurNr: true,
    tags: ["5G Premium", "eSIM Capable", "VoLTE/VoWiFi Certified"],
    specs: {
      "Platform": { "Chipset": "Apple A15 Bionic (5 nm)", "CPU": "6-core (2 performance + 4 efficiency)", "Memory": "4 GB RAM · 128 / 256 / 512 GB" },
      "Display": { "Panel": "Super Retina XDR OLED", "Size": "6.1 inches, 1170 × 2532 pixels" }
    },
    sources: [
      { fact: "TAC → Model", value: "35384210 → Apple iPhone 13 (A2633)", source: "Apple GSMA Registry", evidence: "confirmed" },
      { fact: "VoLTE & VoWiFi", value: "Fully provisioned via Carrier Bundle", source: "Core IMS Log", evidence: "observed" }
    ],
    network: {
      subscribers: 11840,
      growth90d: 14.1,
      usedNrShare: 68.4,
      fraudEvents30d: 0,
      weekly: [
        { week: "W20", subscribers: 10100 },
        { week: "W24", subscribers: 10720 },
        { week: "W28", subscribers: 11300 },
        { week: "W31", subscribers: 11840 }
      ]
    }
  },
  {
    tac: "35728911",
    modelId: "infinix-hot-30",
    brand: "Infinix",
    name: "Hot 30",
    modelCode: "X6831",
    deviceType: "Smartphone",
    os: "Android 13, XOS 12.6",
    releaseYear: 2023,
    tacs: ["35728911", "35728912"],
    modelCodes: ["X6831"],
    caps: {
      gsm: v(true, "confirmed"),
      umts: v(true, "confirmed"),
      lte: v(true, "observed"),
      nr: v(false, "confirmed"),
      volte: v(true, "observed"),
      vonr: v(false, "unknown"),
      vowifi: v(false, "inferred"),
      esim: v(false, "confirmed"),
      nfc: v(true, "confirmed"),
      dualSim: v(true, "confirmed"),
      wifi: "Wi-Fi 5 (802.11ac)"
    },
    nrBands: [],
    supportsOurNr: false,
    tags: ["LTE", "High Volume", "Youth Segment"],
    specs: {
      "Platform": { "Chipset": "MediaTek Helio G88 (12 nm)", "CPU": "Octa-core 2.0 GHz", "Memory": "8 GB RAM · 128 / 256 GB" },
      "Battery": { "Capacity": "5,000 mAh", "Charging": "33 W wired" }
    },
    sources: [{ fact: "TAC → Model", value: "35728911 → Infinix Hot 30", source: "GSMA TS.06", evidence: "confirmed" }],
    network: {
      subscribers: 19230,
      growth90d: 12.8,
      usedNrShare: 0,
      fraudEvents30d: 1,
      weekly: [{ week: "W20", subscribers: 16800 }, { week: "W31", subscribers: 19230 }]
    }
  },
  {
    tac: "35198422",
    modelId: "itel-a70",
    brand: "itel",
    name: "A70",
    modelCode: "A665L",
    deviceType: "Smartphone",
    os: "Android 13 (Go edition)",
    releaseYear: 2023,
    tacs: ["35198422", "35198423"],
    modelCodes: ["A665L"],
    caps: {
      gsm: v(true, "confirmed"),
      umts: v(true, "confirmed"),
      lte: v(true, "observed"),
      nr: v(false, "confirmed"),
      volte: v(true, "observed"),
      vonr: v(false, "unknown"),
      vowifi: v(false, "unknown"),
      esim: v(false, "confirmed"),
      nfc: v(false, "confirmed"),
      dualSim: v(true, "confirmed"),
      wifi: "Wi-Fi 4"
    },
    nrBands: [],
    supportsOurNr: false,
    tags: ["LTE Entry", "Affordable", "Mass Market"],
    specs: {
      "Platform": { "Chipset": "Unisoc T603", "Memory": "3 / 4 GB RAM · 128 / 256 GB" },
      "Battery": { "Capacity": "5,000 mAh", "Charging": "10 W Type-C" }
    },
    sources: [{ fact: "TAC → Model", value: "35198422 → itel A70", source: "GSMA TS.06", evidence: "confirmed" }],
    network: {
      subscribers: 22150,
      growth90d: 31.4,
      usedNrShare: 0,
      fraudEvents30d: 3,
      weekly: [{ week: "W20", subscribers: 16400 }, { week: "W31", subscribers: 22150 }]
    }
  },
  {
    tac: "86749205",
    modelId: "xiaomi-redmi-note-12-4g",
    brand: "Xiaomi",
    name: "Redmi Note 12 4G",
    modelCode: "23021RAAEG",
    deviceType: "Smartphone",
    os: "Android 13, MIUI 14",
    releaseYear: 2023,
    tacs: ["86749205", "86749206"],
    modelCodes: ["23021RAAEG"],
    caps: {
      gsm: v(true, "confirmed"),
      umts: v(true, "confirmed"),
      lte: v(true, "observed"),
      nr: v(false, "confirmed"),
      volte: v(true, "observed"),
      vonr: v(false, "unknown"),
      vowifi: v(true, "observed"),
      esim: v(false, "confirmed"),
      nfc: v(true, "inferred"),
      dualSim: v(true, "confirmed"),
      wifi: "Wi-Fi 5"
    },
    nrBands: [],
    supportsOurNr: false,
    tags: ["LTE Popular", "AMOLED", "Mainstream"],
    specs: {
      "Platform": { "Chipset": "Qualcomm Snapdragon 685 (6 nm)", "Memory": "4 / 6 / 8 GB RAM · 128 GB" },
      "Display": { "Panel": "AMOLED 120Hz", "Size": "6.67 inches, 1080 × 2400 pixels" }
    },
    sources: [{ fact: "TAC → Model", value: "86749205 → Redmi Note 12", source: "GSMA TAC DB", evidence: "confirmed" }],
    network: {
      subscribers: 15300,
      growth90d: 16.2,
      usedNrShare: 0,
      fraudEvents30d: 0,
      weekly: [{ week: "W20", subscribers: 13100 }, { week: "W31", subscribers: 15300 }]
    }
  },
  {
    tac: "35418909",
    modelId: "samsung-galaxy-a14-4g",
    brand: "Samsung",
    name: "Galaxy A14 4G",
    modelCode: "SM-A145F",
    deviceType: "Smartphone",
    os: "Android 13",
    releaseYear: 2023,
    tacs: ["35418909", "35418910"],
    modelCodes: ["SM-A145F", "SM-A145M"],
    caps: {
      gsm: v(true, "confirmed"),
      umts: v(true, "confirmed"),
      lte: v(true, "observed"),
      nr: v(false, "confirmed"),
      volte: v(true, "observed"),
      vonr: v(false, "unknown"),
      vowifi: v(false, "unknown"),
      esim: v(false, "confirmed"),
      nfc: v(true, "confirmed"),
      dualSim: v(true, "confirmed"),
      wifi: "Wi-Fi 5"
    },
    nrBands: [],
    supportsOurNr: false,
    tags: ["LTE", "Volume Leader", "Samsung Entry"],
    specs: {
      "Platform": { "Chipset": "MediaTek Helio G80 (12 nm)", "Memory": "4 / 6 GB RAM · 64 / 128 GB" }
    },
    sources: [{ fact: "TAC → Model", value: "35418909 → Samsung Galaxy A14", source: "GSMA", evidence: "confirmed" }],
    network: { subscribers: 17400, growth90d: 8.5, usedNrShare: 0, fraudEvents30d: 0, weekly: [{ week: "W20", subscribers: 16000 }, { week: "W31", subscribers: 17400 }] }
  },
  {
    tac: "35678219",
    modelId: "samsung-galaxy-s23-ultra",
    brand: "Samsung",
    name: "Galaxy S23 Ultra",
    modelCode: "SM-S918B",
    deviceType: "Smartphone",
    os: "Android 14, One UI 6.1",
    releaseYear: 2023,
    tacs: ["35678219", "35678220"],
    modelCodes: ["SM-S918B/DS"],
    caps: {
      gsm: v(true, "confirmed"),
      umts: v(true, "confirmed"),
      lte: v(true, "observed"),
      nr: v(true, "confirmed"),
      volte: v(true, "observed"),
      vonr: v(true, "observed"),
      vowifi: v(true, "observed"),
      esim: v(true, "confirmed"),
      nfc: v(true, "confirmed"),
      dualSim: v(true, "confirmed"),
      wifi: "Wi-Fi 6E"
    },
    nrBands: ["n1", "n2", "n3", "n5", "n7", "n8", "n12", "n20", "n25", "n28", "n38", "n40", "n41", "n66", "n75", "n77", "n78"],
    supportsOurNr: true,
    tags: ["Flagship", "5G Ultra", "eSIM", "Enterprise"],
    specs: {
      "Platform": { "Chipset": "Snapdragon 8 Gen 2 for Galaxy (4 nm)", "Memory": "8 / 12 GB RAM · 256 / 512 GB / 1 TB" }
    },
    sources: [{ fact: "TAC → Model", value: "35678219 → Galaxy S23 Ultra", source: "GSMA", evidence: "confirmed" }],
    network: { subscribers: 3410, growth90d: 22.4, usedNrShare: 79.2, fraudEvents30d: 0, weekly: [{ week: "W20", subscribers: 2790 }, { week: "W31", subscribers: 3410 }] }
  },
  {
    tac: "35811209",
    modelId: "nokia-105-2g",
    brand: "Nokia",
    name: "Nokia 105 (2G)",
    modelCode: "TA-1174",
    deviceType: "Feature phone",
    os: "Series 30+",
    releaseYear: 2019,
    tacs: ["35811209"],
    modelCodes: ["TA-1174"],
    caps: {
      gsm: v(true, "confirmed"),
      umts: v(false, "confirmed"),
      lte: v(false, "confirmed"),
      nr: v(false, "confirmed"),
      volte: v(false, "confirmed"),
      vonr: v(false, "unknown"),
      vowifi: v(false, "confirmed"),
      esim: v(false, "confirmed"),
      nfc: v(false, "confirmed"),
      dualSim: v(true, "confirmed"),
      wifi: "None"
    },
    nrBands: [],
    supportsOurNr: false,
    tags: ["2G Only", "Legacy Voice", "Rural Segment"],
    specs: {
      "Platform": { "Chipset": "Unisoc 6531E", "Memory": "4 MB RAM · 4 MB storage" },
      "Battery": { "Capacity": "800 mAh removable", "Standby": "Up to 25 days" }
    },
    sources: [{ fact: "TAC → Model", value: "35811209 → Nokia 105", source: "GSMA", evidence: "confirmed" }],
    network: { subscribers: 18920, growth90d: -9.8, usedNrShare: 0, fraudEvents30d: 0, weekly: [{ week: "W20", subscribers: 21000 }, { week: "W31", subscribers: 18920 }] }
  },
  {
    tac: "86940103",
    modelId: "huawei-b311-router",
    brand: "Huawei",
    name: "B311 4G Router",
    modelCode: "B311-221",
    deviceType: "Router/CPE",
    os: "Huawei Linux Embedded",
    releaseYear: 2020,
    tacs: ["86940103"],
    modelCodes: ["B311-221"],
    caps: {
      gsm: v(false, "confirmed"),
      umts: v(true, "confirmed"),
      lte: v(true, "observed"),
      nr: v(false, "confirmed"),
      volte: v(false, "confirmed"),
      vonr: v(false, "unknown"),
      vowifi: v(false, "unknown"),
      esim: v(false, "confirmed"),
      nfc: v(false, "confirmed"),
      dualSim: v(false, "confirmed"),
      wifi: "Wi-Fi 4 (802.11b/g/n)"
    },
    nrBands: [],
    supportsOurNr: false,
    tags: ["Fixed Wireless", "CPE", "Home Broadband"],
    specs: {
      "Platform": { "Chipset": "HiSilicon Balong 711", "Ethernet": "1× Gigabit GE LAN/WAN port" },
      "Radio": { "LTE Category": "Cat 4 (150 Mbps DL / 50 Mbps UL)" }
    },
    sources: [{ fact: "TAC → Model", value: "86940103 → Huawei B311-221", source: "GSMA", evidence: "confirmed" }],
    network: { subscribers: 6840, growth90d: 5.1, usedNrShare: 0, fraudEvents30d: 0, weekly: [{ week: "W20", subscribers: 6500 }, { week: "W31", subscribers: 6840 }] }
  },
  {
    tac: "35294011",
    modelId: "infinix-note-30-5g",
    brand: "Infinix",
    name: "Note 30 5G",
    modelCode: "X6711",
    deviceType: "Smartphone",
    os: "Android 13, XOS 13",
    releaseYear: 2023,
    tacs: ["35294011"],
    modelCodes: ["X6711"],
    caps: {
      gsm: v(true, "confirmed"),
      umts: v(true, "confirmed"),
      lte: v(true, "observed"),
      nr: v(true, "confirmed"),
      volte: v(true, "observed"),
      vonr: v(false, "unknown"),
      vowifi: v(false, "unknown"),
      esim: v(false, "confirmed"),
      nfc: v(true, "confirmed"),
      dualSim: v(true, "confirmed"),
      wifi: "Wi-Fi 5"
    },
    nrBands: ["n1", "n3", "n5", "n7", "n8", "n20", "n28", "n38", "n40", "n41", "n77", "n78"],
    supportsOurNr: true,
    tags: ["5G Affordable", "Fast Charging", "High Value"],
    specs: {
      "Platform": { "Chipset": "MediaTek Dimensity 6080 (6 nm)", "Memory": "8 GB RAM · 128 / 256 GB" },
      "Charging": { "Power": "45 W wired bypass charging" }
    },
    sources: [{ fact: "TAC → Model", value: "35294011 → Infinix Note 30 5G", source: "GSMA", evidence: "confirmed" }],
    network: { subscribers: 8430, growth90d: 28.5, usedNrShare: 34.2, fraudEvents30d: 1, weekly: [{ week: "W20", subscribers: 6550 }, { week: "W31", subscribers: 8430 }] }
  },
  {
    tac: "35492109",
    modelId: "tecno-camon-20-premier-5g",
    brand: "Tecno",
    name: "Camon 20 Premier 5G",
    modelCode: "CK9n",
    deviceType: "Smartphone",
    os: "Android 13, HiOS 13",
    releaseYear: 2023,
    tacs: ["35492109"],
    modelCodes: ["CK9n"],
    caps: {
      gsm: v(true, "confirmed"),
      umts: v(true, "confirmed"),
      lte: v(true, "observed"),
      nr: v(true, "confirmed"),
      volte: v(true, "observed"),
      vonr: v(false, "unknown"),
      vowifi: v(true, "observed"),
      esim: v(false, "confirmed"),
      nfc: v(true, "confirmed"),
      dualSim: v(true, "confirmed"),
      wifi: "Wi-Fi 6"
    },
    nrBands: ["n1", "n3", "n5", "n8", "n28", "n38", "n40", "n41", "n77", "n78"],
    supportsOurNr: true,
    tags: ["5G Camera", "Tecno Premium", "AMOLED"],
    specs: {
      "Platform": { "Chipset": "MediaTek Dimensity 8050 (6 nm)", "Memory": "8 GB RAM · 512 GB" }
    },
    sources: [{ fact: "TAC → Model", value: "35492109 → Tecno Camon 20 Premier", source: "GSMA", evidence: "confirmed" }],
    network: { subscribers: 5120, growth90d: 21.0, usedNrShare: 46.8, fraudEvents30d: 0, weekly: [{ week: "W20", subscribers: 4230 }, { week: "W31", subscribers: 5120 }] }
  },
  {
    tac: "86392014",
    modelId: "zte-mf927u-mifi",
    brand: "ZTE",
    name: "MF927U 4G MiFi",
    modelCode: "MF927U",
    deviceType: "Router/CPE",
    os: "Proprietary",
    releaseYear: 2021,
    tacs: ["86392014"],
    modelCodes: ["MF927U"],
    caps: {
      gsm: v(false, "confirmed"),
      umts: v(true, "confirmed"),
      lte: v(true, "observed"),
      nr: v(false, "confirmed"),
      volte: v(false, "confirmed"),
      vonr: v(false, "unknown"),
      vowifi: v(false, "unknown"),
      esim: v(false, "confirmed"),
      nfc: v(false, "confirmed"),
      dualSim: v(false, "confirmed"),
      wifi: "Wi-Fi 4 (802.11b/g/n)"
    },
    nrBands: [],
    supportsOurNr: false,
    tags: ["MiFi", "Portable Hotspot", "Data Only"],
    specs: {
      "Platform": { "Battery": "2,000 mAh portable", "Clients": "Up to 32 concurrent Wi-Fi devices" }
    },
    sources: [{ fact: "TAC → Model", value: "86392014 → ZTE MF927U", source: "GSMA", evidence: "confirmed" }],
    network: { subscribers: 4890, growth90d: 3.2, usedNrShare: 0, fraudEvents30d: 0, weekly: [{ week: "W20", subscribers: 4740 }, { week: "W31", subscribers: 4890 }] }
  },
  {
    tac: "35128091",
    modelId: "apple-iphone-11",
    brand: "Apple",
    name: "iPhone 11",
    modelCode: "A2221",
    deviceType: "Smartphone",
    os: "iOS 17.5",
    releaseYear: 2019,
    tacs: ["35128091"],
    modelCodes: ["A2221"],
    caps: {
      gsm: v(true, "confirmed"),
      umts: v(true, "confirmed"),
      lte: v(true, "observed"),
      nr: v(false, "confirmed"),
      volte: v(true, "observed"),
      vonr: v(false, "unknown"),
      vowifi: v(true, "observed"),
      esim: v(true, "confirmed"),
      nfc: v(true, "confirmed"),
      dualSim: v(true, "confirmed"),
      wifi: "Wi-Fi 6"
    },
    nrBands: [],
    supportsOurNr: false,
    tags: ["LTE", "High ARPU", "Active iOS Fleet"],
    specs: {
      "Platform": { "Chipset": "Apple A13 Bionic (7 nm+)", "Memory": "4 GB RAM · 64 / 128 / 256 GB" }
    },
    sources: [{ fact: "TAC → Model", value: "35128091 → iPhone 11", source: "GSMA", evidence: "confirmed" }],
    network: { subscribers: 13910, growth90d: -2.1, usedNrShare: 0, fraudEvents30d: 0, weekly: [{ week: "W20", subscribers: 14200 }, { week: "W31", subscribers: 13910 }] }
  },
  {
    tac: "35619022",
    modelId: "samsung-galaxy-a54-5g",
    brand: "Samsung",
    name: "Galaxy A54 5G",
    modelCode: "SM-A546B",
    deviceType: "Smartphone",
    os: "Android 14",
    releaseYear: 2023,
    tacs: ["35619022"],
    modelCodes: ["SM-A546B/DS"],
    caps: {
      gsm: v(true, "confirmed"),
      umts: v(true, "confirmed"),
      lte: v(true, "observed"),
      nr: v(true, "confirmed"),
      volte: v(true, "observed"),
      vonr: v(true, "observed"),
      vowifi: v(true, "observed"),
      esim: v(true, "confirmed"),
      nfc: v(true, "confirmed"),
      dualSim: v(true, "confirmed"),
      wifi: "Wi-Fi 6"
    },
    nrBands: ["n1", "n3", "n7", "n8", "n20", "n28", "n38", "n40", "n41", "n77", "n78"],
    supportsOurNr: true,
    tags: ["5G Premium", "eSIM", "Popular"],
    specs: {
      "Platform": { "Chipset": "Exynos 1380 (5 nm)", "Memory": "8 GB RAM · 128 / 256 GB" }
    },
    sources: [{ fact: "TAC → Model", value: "35619022 → Galaxy A54 5G", source: "GSMA", evidence: "confirmed" }],
    network: { subscribers: 9810, growth90d: 24.3, usedNrShare: 52.1, fraudEvents30d: 0, weekly: [{ week: "W20", subscribers: 7890 }, { week: "W31", subscribers: 9810 }] }
  }
];

// Helper to find model or generate summary
export function getModelById(modelId: string): ModelView | undefined {
  return MOCK_MODELS.find(m => m.modelId === modelId || m.tac === modelId);
}

export function getDeviceByTac(tac: string): DeviceSummary | undefined {
  const model = MOCK_MODELS.find(m => m.tac === tac || m.tacs.includes(tac));
  if (model) return model;
  return undefined;
}

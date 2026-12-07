# DeviceLens DMC — System Overview

DeviceLens is a production Device Management Center (DMC) purpose-built for mobile operators, MVNOs and SMS/API aggregators. It operates passively over telecommunications signalling streams (SS7 MAP and Diameter S6a/S13/Gy) to provide real-time identity correlation, hardware intelligence, fraud detection and automated engagement.

## Architecture & Data Flow

1. **Signalling Collectors (`devicelens-collector`):**
   - Ingests mirrored SS7 MAP messages (Port 2905 via M3UA) and Diameter links (Port 3868).
   - Extracts identity observations (IMSI, MSISDN, IMEI, IMEISV, location cell, APN).
   - Coalesces duplicate messages within configurable windows and publishes to Kafka topic `dmc.obs.raw`.

2. **Detection Core (`devicelens-detector`):**
   - Maintains continuous hot state per IMSI and IMEI in Kafka compacted state stores.
   - Evaluates observations against learned baselines and 14 built-in detection templates.
   - Emits events (`dmc.events`) and triplet changes (`dmc.changes`).

3. **Intelligence & Storage (`devicelens-intelligence`):**
   - Aggregates long-term device trends and historical observations into ClickHouse.
   - Manages fraud cases and synchronizes policy changes with the EIR Gateway (`dmc.eir.policy`).

4. **Engagement & OTA Provisioning (`devicelens-campaigns`):**
   - Evaluates dynamic audience cohorts.
   - Dispatches binary OMA-CP WAP push SMS (Port 2948) and marketing SMS via SMPP connections.

5. **Control Center Console (`devicelens-control`):**
   - Web application providing real-time operator surveillance, device catalog overrides, fraud case disposition and configuration management.

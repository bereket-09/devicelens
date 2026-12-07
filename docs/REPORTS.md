# DeviceLens — Report library

32 built-in reports plus the custom report builder (any dimension × metric over the active base).
Every report runs on demand (Insights → Reports), can be scheduled daily or weekly (CSV or HTML delivered to a webhook),
and is available over the API (`POST /api/v1/reports/{id}/run`). Reports marked **restricted**
show subscriber identifiers: they need the `fraud` or `admin` role, IMEIs are masked without
`identity:reveal`, and a schedule that sends them outside the platform needs `identity:reveal`.

This file is generated from the running catalog by `deploy/lab/reports_doc.py`.

## Builder

| Report | What it answers | For | Parameters | Columns |
|---|---|---|---|---|
| **Custom report**<br>`custom` | Group the active base by any dimensions and pick the measures. Filters by area, brand and device type. | Anyone | Area (TAI/LAI), Brand, Device type, Rows |  |

## Market

| Report | What it answers | For | Parameters | Columns |
|---|---|---|---|---|
| **Device landscape**<br>`device-landscape` | Active base by brand and model with share, 5G capability and average device age. | Marketing, product | Area (TAI/LAI), Device type, Rows | Brand, Model, Subscribers, Share, 5G-capable, Avg. age (years) |
| **Brand share**<br>`brand-share` | Subscribers per brand, OS and device type. | Marketing, partners | Area (TAI/LAI), Device type | Brand, Subscribers, Share, Smartphones, Feature phones, Other devices |
| **Brand migration**<br>`brand-migration` | Device changes from one brand to another in the period: who wins customers from whom. | Marketing, retail partners | Period (days), Rows | From brand, To brand, Changes, Upgrades, Downgrades |
| **Model trends (weekly)**<br>`model-trends` | Weekly active subscribers for the top models: rising and falling devices. | Marketing, product | Period (days), Rows | Week, Model, Subscribers |
| **Device changes per day**<br>`device-changes-daily` | Upgrades, downgrades and same-model swaps per day. | Marketing, retail | Period (days) | Date, All changes, Upgrades, Downgrades, Same model, New subscribers |
| **Device age profile**<br>`device-age-profile` | Active base by device age (years since the model's release): the size of the upgrade market. | Marketing, retail, finance | Area (TAI/LAI), Brand, Device type | Device age, Subscribers, Share, Smartphones, 5G-capable |
| **Upgrade candidates by area**<br>`upgrade-candidates` | Per area: subscribers on smartphones four or more years old, on devices without 4G, and on 4G devices that cannot use our 5G. | Marketing, retail | Brand, Rows | Area, Subscribers, Smartphones 4+ years, No 4G, 4G but not 5G-ready, Upgrade candidates |
| **Operating systems**<br>`os-mix` | Subscribers per device OS with share, average device age and eSIM capability: for app, content and self-care planning. | Digital, product, partners | Area (TAI/LAI), Device type | OS, Subscribers, Share, Avg. age (years), eSIM-capable |
| **New devices on the network**<br>`new-devices` | Device models first seen on the network in the period, by subscribers: launches and grey imports. | Marketing, catalog owner, partners | Period (days), Rows | TAC, Brand, Model, Subscribers, First seen |

## Network

| Report | What it answers | For | Parameters | Columns |
|---|---|---|---|---|
| **5G readiness by area**<br>`nr-readiness-by-area` | Per area: devices that support our 5G bands, how many actually use 5G, and the gap. | RAN planning, marketing | Device type, Rows | Area, Subscribers, 5G-ready (our bands), Using 5G, Ready, not on 5G, Readiness |
| **2G/3G sunset exposure**<br>`legacy-sunset` | Subscribers whose devices cannot use 4G, by area and brand: who must be migrated before a sunset. | Network strategy, retail | Area (TAI/LAI), Rows | Area, Brand, Subscribers, Feature phones, Smartphones |
| **VoLTE readiness**<br>`volte-readiness` | VoLTE-capable devices still seen only on 2G/3G (CS voice): candidates for VoLTE enablement. | Core network, marketing | Area (TAI/LAI), Rows | Model, Subscribers, VoLTE-capable, Seen only on 2G/3G |
| **Radio access mix per day**<br>`rat-mix-daily` | Subscribers active on each radio technology per day. | RAN planning | Period (days) | Date, 2G, 3G, 4G, 5G |
| **Roamers by device**<br>`roaming-devices` | Subscribers seen roaming, by brand and device type. | Roaming, wholesale | Rows | Brand, Type, Roaming subscribers, 5G-capable |
| **Area device profile**<br>`area-profile` | Per area: smartphone share, device age and 4G/5G/VoLTE/VoWiFi/eSIM capability: one row per cell area for RAN and retail planning. | RAN planning, retail, marketing | Brand, Device type, Rows | Area, Subscribers, Smartphones, Avg. age (years), 4G-capable, 5G-ready, VoLTE, VoWiFi, eSIM, IoT SIMs |
| **eSIM readiness**<br>`esim-readiness` | eSIM-capable devices per brand and model: the addressable base for eSIM sales and digital onboarding. | Digital, product | Area (TAI/LAI), Rows | Brand, Model, Subscribers, eSIM-capable, Capability unknown |

## Fraud & security

| Report | What it answers | For | Parameters | Columns |
|---|---|---|---|---|
| **Fraud summary**<br>`fraud-summary` | Fraud events per type and day. | Fraud, revenue assurance | Period (days) | Date, SIM hopping, IMEI shared, SIM box, IoT SIM in handset, Blocked device, Invalid IMEI |
| **SIM swap log**<br>`sim-swap-log` (restricted) | Every SIM swap in the period with the old and new SIM, the source and confidence: for banks and regulators. | Fraud, banking partners, regulator | Period (days), Rows | Time, Number, Previous IMSI, New IMSI, Device, Source, Confidence |
| **SIM box candidates**<br>`sim-box-candidates` (restricted) | Devices that carried the most distinct SIMs in the period (interconnect bypass). | Fraud, interconnect | Period (days), Rows | IMEI, Device, Distinct SIMs, Events, Last seen |
| **Top offending subscribers**<br>`top-offenders` (restricted) | Subscribers with the most fraud events in the period. | Fraud | Period (days), Rows | IMSI, Number, Fraud events, Types, Last event |
| **Number recycling**<br>`number-recycling` (restricted) | Numbers re-issued to new customers: notify banks and services still bound to the old owner. | Banking partners, regulator | Period (days), Rows | Time, Number, Previous IMSI, New IMSI |
| **Fraud by area**<br>`fraud-by-area` | Fraud events per area (the subscriber's current area) and type: where to send field teams and where SIM boxes sit. | Fraud, security, regional teams | Period (days), Rows | Area, Fraud events, Subscribers, SIM box, SIM hopping, IMEI shared, IoT SIM in handset |
| **Fraud by device model**<br>`fraud-by-model` | Device models involved in fraud events, against their share of the base: models favoured by fraudsters. | Fraud, interconnect | Period (days), Rows | Model, Fraud events, Subscribers involved, Devices, Types |
| **Rule performance**<br>`rule-performance` | Every detection rule (built-in and custom): live and shadow events, subscribers affected and confidence. Use it to tune thresholds before going live. | Fraud analysts, rule owners | Period (days) | Event type, Rule, Live events, Shadow events, Subscribers, Avg. confidence, Last event |

## Operations

| Report | What it answers | For | Parameters | Columns |
|---|---|---|---|---|
| **EIR activity**<br>`eir-activity` | EIR answers per day and site: white, grey, black and the slowest answer. | Core network, security | Period (days) | Date, Site, Answers, White, Grey, Black, p99 (ms) |
| **Data source quality**<br>`source-quality` | Per collector and link: volume, identifier completeness, de-duplication and errors. | Operations, integration | Period (days) | Collector, Adapter, Link, Received, With number, With IMEI, De-duplicated, Errors |
| **Devices missing from the catalog**<br>`unknown-tacs` | TACs seen on the network without a catalog entry, by subscribers: what to ask GSMA for. | Catalog owner | Rows | TAC, Subscribers, First seen |
| **IoT fleet**<br>`iot-fleet` | IoT and M2M SIMs: active count, device types and SIMs seen in handsets. | IoT business | Rows | Device type, Module brand, SIMs, In handsets |
| **Dormant SIMs**<br>`dormant-sims` | SIMs not seen for 30-90 days and for over 90 days, by area and device type: churn, reclamation and number-recycling planning. | Customer base management, finance | Rows | Area, Device type, Silent 30-90 days, Silent 90+ days, Active |
| **Detection events by type**<br>`event-types` | Every event type the platform produced in the period with volume, subscribers and the latest occurrence. | Operations, product owner | Period (days) | Event type, Severity, Events, Subscribers, First, Last |
| **Identity binding quality**<br>`binding-quality` | Subscribers by binding state (confirmed, inferred, conflict, no number) per device type: how complete the IMSI-number-IMEI triplet is. | Operations, integration, data protection | — | Binding state, Device type, Subscribers, Share |

# Understanding the Identity Triplet

The core abstraction of DeviceLens is the **Identity Triplet**:

- **IMSI (International Mobile Subscriber Identity):** Identifies the SIM card. Present in every mobility management transaction.
- **MSISDN (Mobile Station International Subscriber Directory Number):** Identifies the commercial telephone number. Present in provisioning feeds, Diameter S6a ULA, and OCS Gy credit control messages.
- **IMEI (International Mobile Equipment Identity):** Identifies the physical device handset. First 8 digits constitute the Type Allocation Code (TAC).

## Binding States

- **CONFIRMED:** At least two authoritative signaling feeds or an authoritative CRM provisioning feed agree on the current mapping.
- **STALE:** The binding was verified in the past, but no recent observations have confirmed presence within the freshness timeout window (default 30 days).
- **CONFLICT:** Discrepancy detected between multiple core sources (e.g., Diameter S6a reports a new MSISDN while OCS Gy still reports the old number).
- **NO_MSISDN:** The IMSI is actively attaching and consuming data, but no telephone number has ever been associated (common in IoT and data-only SIM cards).

## Baseline Learning

Every IMSI learns a normal device baseline over a configurable period (default 14 days). Dual-SIM co-active handsets are automatically recognized to prevent false positive device change alerts when a subscriber alternates between SIM slots.

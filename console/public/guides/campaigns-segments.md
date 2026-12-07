# Campaigns & OTA Device Settings

DeviceLens unites certified device catalog capabilities with automated messaging and configuration push.

## Audience Cohorts & Reach

When creating segments, DeviceLens computes three critical reach figures:
1. **Total Matching Subscribers:** Handsets satisfying hardware and location criteria.
2. **Reachable Audience:** Subscribers remaining after applying regulatory Do-Not-Disturb (DND) opt-outs, frequency caps and quiet hours.
3. **OTA-Capable Audience:** Devices compatible with binary OMA Client Provisioning (OMA-CP). Note: iOS devices do not accept OMA-CP pushes and require carrier bundle provisioning or alternative channels.

## Binary Settings Push (OMA-CP)

APN and MMS profiles are rendered to WBXML binary SMS and dispatched via SMPP to destination port 2948 with WSP push headers. Network PIN authentication is generated deterministically from the IMSI to guarantee secure device acceptance.

# Operator Playbook: Fraud Investigations

This playbook outlines investigation procedures for the primary security detection events encountered in the DeviceLens Control Center.

## Incident 1: SIM Box Suspect (`SIM_BOX_SUSPECT`)

- **Symptoms:** Critical alert emitted when single IMEI operates ≥ 5 distinct IMSIs within 24 hours at the same serving cell.
- **Verification Steps:**
  1. Open the fraud case in Operate → Fraud & EIR.
  2. Inspect the Lifeline of the subject IMEI. Check if call records show continuous outgoing call durations with zero incoming terminating calls.
  3. Verify cell sector location: GSM gateway antennas are typically situated in dense urban hubs or near international border points.
- **Action:** Add IMEI to EIR Greylist for 48 hours. If multiple new IMSIs continue rotating in the slot, escalate to permanent Blacklist.

## Incident 2: SIM Swap Flag (`SIM_SWAP`)

- **Symptoms:** High severity alert triggered when MSISDN binds to a new IMSI following silence on the prior SIM card.
- **Verification Steps:**
  1. Check if the swap was accompanied by an authoritative CRM provisioning ticket.
  2. If detected solely via signalling without CRM confirmation, check subscriber location and recent transaction velocity.
- **Action:** If unauthorized swap is suspected, flag subject for bank notification via CAMARA SIM Swap API (`GET /sim-change`) and initiate temporary financial transaction hold.

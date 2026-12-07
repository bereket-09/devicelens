# EIR Gateway & Enforcement Policies

The Equipment Identity Register (EIR) Gateway answers 3GPP Diameter S13 and SS7 MAP `CheckIMEI` queries directly from MMEs, SGSNs and MSCs.

## Site Roles

- **Observer:** Never responds to network queries; observes and compares decisions against the incumbent legacy EIR in shadow mode.
- **Pre-Filter:** Intercepts incoming queries for devices explicitly listed on local blocklists. Forwards all other queries transparently to the incumbent EIR.
- **Full EIR:** Authoritative gateway for the entire core site network.

## Strict Latency & Fail-Open Safety

- Target p99 decision latency is under 5 milliseconds.
- If policy evaluation exceeds the latency budget (default 20 ms), the gateway immediately returns `White-list` (permitting attach) to ensure subscriber continuity.
- In the event of internal cluster stall or policy synchronization delay, the fail-open circuit breaker prevents network outages.

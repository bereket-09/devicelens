# DeviceLens API reference (OpenAPI 3)

Generated from the running services (springdoc); each service also serves it live at `/v3/api-docs` and
`/swagger-ui.html` on its own port.

| File | Service | Who calls it |
|---|---|---|
| control.json | Control Center (8470) | the console and API users: sign-in, users, settings, rules (built-in and custom), audit; it also routes `/api/v1/**` to the services below |
| intelligence.json | Device Intelligence (8450) | via the Control Center: subscribers, devices, catalog, insights, events, cases, EIR lists, reports, alerts, connectors; `/device-data/v1/**` for partners (API key) |
| identity.json | Identity Service (8440) | services only (service key): bindings, history, resolve, tokens, lookups |
| campaigns.json | Campaign Engine (8460) | via the Control Center: segments, campaigns, deliveries, device settings, consent |
| collector.json | Signal Collector (8420) | probes and feeds (ingest key): observations, OCS, provisioning, raw Diameter, TCAP |

Regenerate with the lab running: `for p in control:8470 intelligence:8450 identity:8440 campaigns:8460 collector:8420; do curl -s localhost:${p##*:}/v3/api-docs -o docs/openapi/${p%%:*}.json; done`

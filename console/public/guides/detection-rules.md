# Detection Rules & Backtest Methodology

DeviceLens features an advanced rules engine executing within the Detection Core (`devicelens-detector`).

## Rule Lifecycle

No detection rule reaches production unverified:
`Draft ─► Validate ─► Backtest ─► Shadow ─► Live ─► (Rollback)`

1. **Draft & Validation:** Rules are composed either from built-in templates or custom Common Expression Language (CEL) expressions. Syntax, memory bounds and evaluation cost are validated.
2. **Backtest:** Replays recent historical observations (raw Kafka topics and ClickHouse change logs). Compares hit volumes and sample subjects against the running production version.
3. **Shadow Mode:** Runs concurrently with live production traffic without triggering outward automated actions (EIR blocking or external webhooks).
4. **Live Activation:** Production deployment with automated alerting and fraud case opening. Note: Setting a rule to `ENFORCE` mode requires four-eyes approval by an administrator.

## Built-In Templates

- `SIM_BOX_SUSPECT`: Distinct IMSIs per IMEI exceeding threshold within window (default ≥ 5 IMSIs in 24 hours at same cell).
- `SIM_SWAP`: Detects number migration combined with old SIM silence.
- `IOT_SIM_IN_HANDSET`: IoT range tariff cards placed inside commercial smartphones.
- `IMEI_SHARED`: Cloned IMEI simultaneously registered in geographically distant cells.
- `DEVICE_CHANGE`: Classifies hardware transitions as `UPGRADE`, `DOWNGRADE`, `SAME_MODEL` or `TYPE_CHANGE`.
- `INVALID_IMEI`: Identifies corrupted, all-zero, or Luhn checksum failure IMEIs on authoritative feeds.

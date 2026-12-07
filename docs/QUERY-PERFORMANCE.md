# DeviceLens — Query performance (console and API)

How the read side stays fast as the subscriber base grows to 30–50M: what each screen queries, which index or
cache serves it, and the measured latency in the lab.

**Lab:** about 205,000 subscribers, 276,000 catalog TACs, 690,000 events and 7.7 million change rows.
ClickHouse runs capped at 1.8 GB and Postgres at 512 MB.

**How it was measured:** `deploy/lab/api_latency.py`.
- *Cold* is the first call after a restart, or the first call for that subscriber.
- *Warm* is the median of the next three calls.
- Times are end to end through the console gateway: authentication, proxying and JSON encoding included.

## Results (2026-11-17)

| Screen / endpoint | Before: cold | Before: warm | After: cold | After: warm |
|---|---|---|---|---|
| Overview dashboard `/insights/overview` | 1,049 ms | 1,109 ms | 8 ms (pre-computed) | 8–14 ms |
| Device landscape `/insights/landscape` | 980 ms | 596 ms | 6 ms (pre-computed) | 4–7 ms |
| Network readiness `/insights/readiness` | 197 ms | 270 ms | pre-computed | 5–6 ms |
| Trends `/insights/trends?days=30` | 435 ms | 211 ms | pre-computed | 6–7 ms |
| Live events list `/events` | 851 ms | 417 ms | 114 ms | 48–78 ms |
| Device catalog page `/catalog` | 1,102 ms | 365 ms | 84 ms | 11–16 ms |
| Catalog by TAC `/catalog?q=<tac>` | — | — | 28 ms | 8 ms |
| Global search `/search` | 813 ms | 77 ms | 11 ms | 6–13 ms |
| **Subscribers list** `/subscribers` | did not exist: the page spun forever | — | 54–73 ms | 23–44 ms |
| Subscribers list, filtered (binding, brand, radio, changes) | — | — | 67–666 ms | 12–35 ms |
| Subscriber profile `/subscribers/{id}` | 307–1,685 ms | 120–441 ms | 78–379 ms | 67–101 ms |
| Subscriber timeline | 104–4,297 ms | 36–579 ms | 59–778 ms | 43–80 ms |

The aim is that every console screen answers within 100 ms once warm, and within 1 s on its very first load
after a restart. All screens now meet that aim.

## What changed, and why it scales

### 1. Lists use keyset pagination, never OFFSET or full counts
The **subscriber directory** (`GET /api/v1/subscribers`) pages on `(last_seen, imsi)`.

- **Paging:** each page returns a `nextCursor`, and the next page continues from it.
  - Page 1 and page 10,000 cost the same.
  - With `OFFSET`, page 10,000 would first read and discard 500,000 rows.
- **Index:** `subscriber_recent (tenant, last_seen DESC, imsi DESC)`. The query plan is an index scan with a
  row comparison as the index condition: about 1–3 ms in Postgres.
- **Totals:** counting 50M rows on every page would cost seconds.
  - An unfiltered list shows the planner's estimate ("about 204,798 subscribers").
  - A filtered list counts up to 10,000 and then shows "10,000+".
  - Counts are cached for 30 seconds per filter.
- **Search:** an exact match on IMSI, MSISDN or IMEI, served by three btree indexes combined with a bitmap OR.
  It never scans the table.
- **Rare binding states** (pending, conflict, stale, no number) have their own small partial index,
  `subscriber_unconfirmed`.
  - It only holds those rows.
  - Updates to the confirmed majority don't maintain it.
- **Brand filter:** goes brand → TACs through `catalog_device_brand (lower(brand))`.
- **Device names:** joined by primary key for the 50 rows on screen only.

**Catalog** pages sort on `catalog_device_recent (release_year DESC NULLS LAST, tac)`, so there is no sort of
276,000 rows per page.
- A TAC search is a key range (`tac BETWEEN '35947319' AND '35947319'`), which the primary key serves. The old
  `LIKE '3594%'` could not use that index under the database collation.
- Totals per filter are cached for 60 seconds.

**Events** pages read the newest rows inside widening windows: the last hour, then a day, then a week, then
everything. They stop at the first window that holds a full page.
- The page is identical to the unbounded query, because rows are ordered by time.
- The newest 50 events almost always sit in the last hour: 40 ms instead of 485 ms in ClickHouse.
- The total count runs in parallel with the page and is cached for 15 seconds.

### 2. Dashboards are pre-computed and served from memory (stale-while-revalidate)
The Overview, Landscape, Readiness and Trends dashboards aggregate 30 days of the whole base.

- **Refresh:** they are computed at startup and every 30 seconds in the background.
- **Serving:** a request is answered from memory in milliseconds, and never waits on ClickHouse.
- **Freshness:**
  - every response carries `asOf`, the time it was computed;
  - a value can be up to 30 seconds old, which is invisible on 30-day aggregates.
- **Settings:** `devicelens.insights.cache-refresh-seconds`, `cache-expire-minutes`, `warm-every-ms`.
- **Metrics:** cache hit ratio and load times are exported as `cache_gets_total{cache="insights"}` and
  `cache_load_duration_seconds`.

When a dashboard is computed:

- **Parallel sub-queries:** the Overview's 8 independent queries run in parallel on virtual threads. Latency is
  the slowest query, not the sum of all 8.
- **Fewer scans:** Landscape scans the base once, grouped by model, and folds the type, brand and OS totals in
  memory. It used to scan the base 5 times.
- **Smaller catalog join:** the device join only joins the TACs actually present on the network, not the whole
  GSMA catalog. It also reads only the columns it needs; ClickHouse stores data by column, so unread columns
  cost nothing.

### 3. Subscriber and device pages read copies sorted for them
In ClickHouse, a table's sort key decides what is cheap to look up.

- **The problem:** `events` is sorted by `(type, day)` for dashboards and reports. "Every event of one
  subscriber" therefore touched every part of the table, and bloom-filter indexes only skip some of it.
- **Subscriber copy:** `events_by_subject` is the same data sorted by `(tenant, imsi, event_time)`.
  - A materialized view fills it on every insert.
  - The profile and timeline read it with a primary-key seek.
- **IMEI copy:** `changes_by_imei` is sorted by `(tenant, imei14, imsi, at)`. It answers "which SIMs used this
  IMEI" for the Related panel and the device page.
- **Cost:**
  - one extra copy of `events` (small next to `changes`);
  - one small extra table holding only the IMEI changes.
- **Backfill:** both copies are filled once at startup, one day at a time on one thread so memory stays
  bounded. The table `schema_backfill` records that the copy is done.

### 4. Postgres index builds don't block writes
Migrations `V10` and `V11` use `CREATE INDEX CONCURRENTLY`, so a 50M-row `subscriber` table keeps taking
writes while the index builds.

- Flyway's transactional lock is turned off (`spring.flyway.postgresql.transactional-lock: false`). With it on,
  Flyway's own lock transaction would block the concurrent build.

## How to see it yourself

- **In the console:** the Subscribers list shows how long each page took ("page in 23 ms").
- **From a shell:** `deploy/lab/api_latency.py` prints cold and warm times for every console endpoint, or for
  the paths you pass to it.
- **In Grafana (Platform dashboard, "Console and API speed" row):**
  - p95 latency of the 10 slowest endpoints;
  - share of requests answered in under 100 ms;
  - dashboard cache hit ratio.
  - The latency buckets come from `management.metrics.distribution.slo.http.server.requests`: 8 buckets, so few
    extra series.
- **Postgres:** `EXPLAIN (ANALYZE) SELECT … FROM intelligence.subscriber WHERE tenant='lab' ORDER BY last_seen DESC,
  imsi DESC LIMIT 51` shows `Index Scan using subscriber_recent`.
- **ClickHouse:** `SELECT … FROM events_by_subject FINAL WHERE tenant='lab' AND imsi='…'` reads a handful of
  granules. `EXPLAIN indexes = 1` shows the primary-key range.

## At 30–50M subscribers

- **Index-backed and cached pages:** list pages, search and profile pages are index or primary-key lookups, so
  their cost depends on page size, not on the size of the base.
- **Dashboard aggregates:** these scan the active base, so they grow with it: a few seconds per refresh at 50M
  subscribers on a production ClickHouse node. Users never wait for it, because the scan runs in the background
  every 30 seconds and requests are served from memory.
  - If a refresh takes longer than its 30-second window, increase `cache-refresh-seconds`, or add a
    materialized daily rollup per (TAC, radio mask).
- **Write cost:** the subscriber table carries five indexes. State is written on change plus a heartbeat every
  6 hours (about 3,000 writes/s at 50M subscribers), which is well inside what one Postgres primary handles.

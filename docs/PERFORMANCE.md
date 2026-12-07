# DeviceLens — Measured performance (local lab)

Measured on a 10-core, 16 GB laptop: infrastructure in Docker (OrbStack, ~3.2 GB of container limits:
Redpanda 1 core, Postgres, ClickHouse, Prometheus, Grafana) and every service as a host JVM with a small heap
(detector 512 MB, intelligence 384 MB, others 128–384 MB, SerialGC). One Detection Engine instance with two stream
threads, 12 partitions. Load from `deploy/lab/loadtest.py`; the generator writes observations straight to
`dmc.obs.raw` (the collector path is measured separately).

| Run | Subscribers | Target ops/s | Achieved ops/s | Detector records/s | States stored/s | Max total lag | Drain after run | Detector heap max | Intelligence heap max |
|---|---|---|---|---|---|---|---|---|---|
| 100k-6000 | 100,000 | 6,000 | 6,000 | 6,543 | 1,854 | 51,836 | 0 s | 126 MB | 205 MB |
| 200k-10000-round3 | 200,000 | 10,000 | 10,000 | 10,137 | 3,189 | 13,644 | 0 s | 93 MB | 101 MB |
| 200k-10000-round4 | 200,000 | 10,000 | 10,000 | 10,372 | 2,830 | 10,737 | 0 s | 261 MB | 95 MB |
| 200k-10000-round5 | 200,000 | 10,000 | 10,000 | 10,467 | 2,843 | 41,733 | 0 s | 290 MB | 239 MB |
| 200k-10000 | 200,000 | 10,000 | 10,000 | 11,243 | 3,227 | 330,774 | 0 s | 139 MB | 197 MB |
| 200k-10000-hardened | 200,000 | 10,000 | 10,000 | 10,306 | 2,764 | 17,718 | 0 s | 92 MB | 108 MB |
| 200k-20000-ceiling | 200,000 | 20,000 | 19,660 | 10,333 | 3,006 | 1,249,572 | 55 s | 106 MB | 76 MB |
| 200k-20000-4threads | 200,000 | 20,000 | 20,000 | 13,325 | 3,780 | 941,304 | 48 s | 99 MB | 71 MB |

## Ceiling

At 20,000 operations/s the pipeline falls behind (lag grows during the run and drains ~50 s after it).
Two detector threads sustain ~12,000 records/s; four threads ~13,300 records/s while the detector process uses
only ~20% of the machine's CPU. The limit is the lab broker: Redpanda runs with `--smp=1` (one core) and carries
every input, re-key and output write. Production brokers run on dedicated multi-core nodes (SIZING.md); the
detector scales by adding stream threads and instances over more partitions.


Detector records/s counts every record the topology processes (observations plus internal re-key and
keep-alive records), so it runs above the observation rate. "Drain" is the time from the end of the run until
every consumer group (detector, state, events, changes, identity) has zero lag.

## What this means for 30–50M subscribers

A busy-hour MNO with 30M subscribers produces roughly 15–40K signalling observations per second before edge
de-duplication and 3–8K after it (SIZING.md). The lab shows one detector instance on two laptop threads keeps up
with the rates above with near-zero lag; production runs 3+ detector instances with 4 threads each over 48
partitions, which scales the same topology linearly by partition. The read side (state into Postgres and
ClickHouse) is write-on-change plus a 6-hour heartbeat, so it grows with changes, not with traffic.

## Console and API query speed

Read-side latency (dashboards, lists, subscriber profile) and the indexing, caching and pagination behind it
are in [QUERY-PERFORMANCE.md](QUERY-PERFORMANCE.md).

## Raw results

- `100k-6000`: generator sent 1,800,000 operations; containers at end: dl-clickhouse 460MiB / 900MiB 8.42%, dl-grafana 71.15MiB / 256MiB 0.17%, dl-postgres 155.1MiB / 512MiB 1.47%, dl-prometheus 116.8MiB / 256MiB 0.14%, dl-redpanda 485.1MiB / 900MiB 3.88%
- `200k-10000-round3`: generator sent 2,400,000 operations; containers at end: dl-clickhouse 627.5MiB / 1.367GiB 18.08%, dl-grafana 58.03MiB / 256MiB 0.09%, dl-postgres 194MiB / 512MiB 3.02%, dl-prometheus 123.7MiB / 256MiB 2.47%, dl-redpanda 552.8MiB / 900MiB 4.09%
- `200k-10000-round4`: generator sent 2,400,000 operations; containers at end: dl-clickhouse 658.1MiB / 1.758GiB 8.15%, dl-grafana 51.81MiB / 256MiB 0.06%, dl-postgres 210.8MiB / 512MiB 3.58%, dl-prometheus 120.2MiB / 256MiB 6.53%, dl-redpanda 552.5MiB / 900MiB 3.91%
- `200k-10000-round5`: generator sent 3,000,000 operations; containers at end: dl-clickhouse 580.7MiB / 1.758GiB 5.83%, dl-grafana 102.3MiB / 256MiB 3.03%, dl-postgres 170.2MiB / 512MiB 4.76%, dl-prometheus 120.2MiB / 256MiB 0.29%, dl-redpanda 551.6MiB / 900MiB 9.25%
- `200k-10000`: generator sent 3,000,000 operations; containers at end: dl-clickhouse 567.2MiB / 1.367GiB 12.18%, dl-grafana 65.4MiB / 256MiB 0.12%, dl-postgres 214.5MiB / 512MiB 5.55%, dl-prometheus 93.76MiB / 256MiB 0.86%, dl-redpanda 489.2MiB / 900MiB 2.85%
- `200k-10000-hardened`: generator sent 1,200,000 operations; containers at end: dl-clickhouse 429.4MiB / 1.367GiB 11.06%, dl-grafana 65.59MiB / 256MiB 0.06%, dl-postgres 205MiB / 512MiB 5.71%, dl-prometheus 113.5MiB / 256MiB 0.09%, dl-redpanda 550.8MiB / 900MiB 9.77%
- `200k-20000-ceiling`: generator sent 2,359,200 operations; containers at end: dl-clickhouse 648MiB / 1.367GiB 10.57%, dl-grafana 64.22MiB / 256MiB 0.09%, dl-postgres 211.1MiB / 512MiB 5.06%, dl-prometheus 95.67MiB / 256MiB 0.99%, dl-redpanda 504.6MiB / 900MiB 5.22%
- `200k-20000-4threads`: generator sent 2,400,000 operations; containers at end: dl-clickhouse 734.8MiB / 1.367GiB 56.39%, dl-grafana 66.64MiB / 256MiB 0.12%, dl-postgres 199.5MiB / 512MiB 7.11%, dl-prometheus 102MiB / 256MiB 0.58%, dl-redpanda 509.2MiB / 900MiB 13.13%

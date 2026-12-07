#!/usr/bin/env bash
# DeviceLens local lab: infrastructure in Docker (OrbStack), services as host JVMs with small heaps.
#   deploy/lab/lab.sh up        build if needed, start infra and all services
#   deploy/lab/lab.sh down      stop services and infra (data volumes kept)
#   deploy/lab/lab.sh status    health of every service
#   deploy/lab/lab.sh seed      import the lab catalog and models, publish EIR lists
#   deploy/lab/lab.sh load N RATE SECONDS [feeds]   e.g. load 50000 3000 300 kafka
#   deploy/lab/lab.sh wipe      down + delete infra volumes and detector state
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"
# Java 21+ is required; fall back to Homebrew's openjdk@21 when the shell's JAVA_HOME is older.
if [ -z "${JAVA_HOME:-}" ] || ! "$JAVA_HOME/bin/java" -version 2>&1 | grep -qE 'version "(2[1-9]|[3-9][0-9])'; then
  export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
fi
ENV_FILE="deploy/lab/lab.env"; [ -f "$ENV_FILE" ] || ENV_FILE="deploy/lab/lab.env.example"
set -a; . "$ENV_FILE"; set +a
export DEVICELENS_CONSOLE_DIR="${DEVICELENS_CONSOLE_DIR:-$ROOT/console/dist}"   # services run jar copies from deploy/lab/state/jars
LOGS="deploy/lab/logs"; mkdir -p "$LOGS"
COMPOSE="docker compose -f deploy/compose/infra.yml"

# service  module-dir  port  heap
SERVICES="collector:services/devicelens-collector:8420:192m
detector:services/devicelens-detector:8430:512m
identity:services/devicelens-identity:8440:256m
intelligence:services/devicelens-intelligence:8450:384m
campaigns:services/devicelens-campaigns:8460:256m
eir:services/devicelens-eir:8425:160m
control:services/devicelens-control:8470:192m
labgen:lab/devicelens-labgen:8490:384m
smppsim:lab/devicelens-smppsim:8495:128m"

jar() { echo "$2/target/devicelens-$1.jar"; }

build() {
  local missing=0
  while IFS=: read -r s dir port heap; do [ -f "$(jar "$s" "$dir")" ] || missing=1; done <<< "$SERVICES"
  if [ "$missing" = 1 ] || [ "${REBUILD:-0}" = 1 ]; then
    echo "building services…"; mvn -q -B install -DskipTests
  fi
  if [ ! -f console/dist/index.html ]; then (cd console && npm install --no-audit --no-fund >/dev/null && npm run build >/dev/null); fi
}

wait_http() { for _ in $(seq 1 "${3:-90}"); do curl -fs "$1" >/dev/null 2>&1 && return 0; sleep 1; done; echo "timeout waiting for $2"; return 1; }

up() {
  build
  $COMPOSE up -d
  echo "waiting for infrastructure…"
  for c in dl-redpanda dl-postgres dl-clickhouse; do
    for _ in $(seq 1 90); do [ "$(docker inspect -f '{{.State.Health.Status}}' $c 2>/dev/null)" = healthy ] && break; sleep 2; done
  done
  while IFS=: read -r s dir port heap; do
    if [ -f "$LOGS/$s.pid" ] && kill -0 "$(cat "$LOGS/$s.pid")" 2>/dev/null; then echo "$s already running"; continue; fi
    local extra=""
    [ "$s" = detector ] && extra="-Ddevicelens.detector.state-dir=$ROOT/deploy/lab/state/detector"
    gc="-XX:+UseSerialGC"
    [ "$s" = eir ] && gc="-XX:+UseG1GC -XX:MaxGCPauseMillis=2"   # inline answers: short pauses
    # run a copy: a later `mvn install` rewrites target/*.jar under a running JVM and breaks class loading
    mkdir -p "$ROOT/deploy/lab/state/jars"; cp "$(jar "$s" "$dir")" "$ROOT/deploy/lab/state/jars/$s.jar"
    nohup "$JAVA_HOME/bin/java" -Xms64m -Xmx"$heap" $gc -XX:TieredStopAtLevel=1 -Xss512k $extra \
      -jar "$ROOT/deploy/lab/state/jars/$s.jar" > "$LOGS/$s.log" 2>&1 &
    echo $! > "$LOGS/$s.pid"
    echo "started $s (pid $!, heap $heap, port $port)"
  done <<< "$SERVICES"
  while IFS=: read -r s dir port heap; do wait_http "http://localhost:$port/actuator/health" "$s" 120 || tail -20 "$LOGS/$s.log"; done <<< "$SERVICES"
  status
  echo "console: http://localhost:8470   grafana: http://localhost:13000"
}

down() {
  while IFS=: read -r s dir port heap; do
    if [ -f "$LOGS/$s.pid" ]; then kill "$(cat "$LOGS/$s.pid")" 2>/dev/null || true; rm -f "$LOGS/$s.pid"; fi
  done <<< "$SERVICES"
  sleep 3
  $COMPOSE stop
}

status() {
  while IFS=: read -r s dir port heap; do
    printf "%-13s %-6s %s\n" "$s" "$port" "$(curl -fs "http://localhost:$port/actuator/health" 2>/dev/null | head -c 60 || echo DOWN)"
  done <<< "$SERVICES"
}

seed() {
  local K="X-Service-Key: ${DEVICELENS_SERVICE_KEY}"
  echo "catalog (lab, ~276K TACs)…"
  curl -fs -X POST -H "$K" "http://localhost:8450/api/v1/catalog/import-local?format=lab&file=catalog.jsonl" | head -c 300; echo
  echo "models…"
  curl -fs -X POST -H "$K" "http://localhost:8450/api/v1/catalog/import-local?format=models&file=models.jsonl" | head -c 200; echo
  echo "Engage segments (lab)…"
  python3 "$ROOT/deploy/lab/seed_engage.py" | tail -n +1
    echo "EIR lists (lab)…"
  for imei in 35999900000001 35999900000002; do
    curl -fs -X POST localhost:8450/api/v1/eir/lists -H "$K" -H 'Content-Type: application/json' -H 'X-DeviceLens-Actor: lab' \
      -d "{\"kind\":\"IMEI\",\"value\":\"$imei\",\"list\":\"BLACK\",\"reason\":\"lab: reported stolen\"}" >/dev/null
  done
  curl -fs -X POST localhost:8450/api/v1/eir/lists -H "$K" -H 'Content-Type: application/json' -H 'X-DeviceLens-Actor: lab' \
    -d '{"kind":"TAC","value":"35693803","list":"GREY","reason":"lab: 2G-only model, sunset"}' >/dev/null
  echo done
}

load() {
  local n="${1:-50000}" rate="${2:-3000}" secs="${3:-300}" feeds="${4:-kafka}"
  local fj; fj=$(printf '"%s",' ${feeds//,/ }); fj="[${fj%,}]"
  curl -fs -X POST localhost:8490/lab/run -H 'Content-Type: application/json' \
    -d "{\"population\":$n,\"ratePerSec\":$rate,\"durationSec\":$secs,\"feeds\":$fj}" | head -c 400; echo
}

restart() {
  local svc="$1"
  [ -f "$LOGS/$svc.pid" ] && kill "$(cat "$LOGS/$svc.pid")" 2>/dev/null || true
  rm -f "$LOGS/$svc.pid"; sleep 3; up >/dev/null; status
}

wipe() { down; $COMPOSE down -v; rm -rf deploy/lab/state; }

case "${1:-status}" in
  up) up ;; restart) shift; restart "$1" ;; down) down ;; status) status ;; seed) seed ;; load) shift; load "$@" ;; wipe) wipe ;; build) REBUILD=1 build ;;
  *) echo "usage: $0 up|down|status|seed|load N RATE SECONDS [feeds]|wipe|build"; exit 1 ;;
esac

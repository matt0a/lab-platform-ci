#!/usr/bin/env bash
# S2.11 investigation of a slow or hung request (not part of the gate). Expects the seeded,
# instrumented throwaway stack (perf/README.md, "Investigating a slow or hung request"). Runs, at the
# same time:
#   - the k6 probe (perf/probe-setup-burst.js): the gate's setup(), then the 90-day Haem/Chem results
#     list from the k6 container, a new connection per request;
#   - the same request from the host every 0.5 s (no Docker forwarding);
#   - pg_stat_activity every second (state, wait event, how long; statement text without values);
#   - with DIAG_JVM=1 (off by default): a JFR recording of the backend JVM with
#     jdk.VirtualThreadPinned (threshold 20 ms), a thread dump every 5 s and at once whenever a host
#     request passes 5 s (jcmd Thread.dump_to_file -format=json), and the Tomcat connector and Hikari
#     pool MBeans every second (perf/JmxSampler.java; start the backend with
#     --server.tomcat.mbeanregistry.enabled=true --spring.datasource.hikari.register-mbeans=true).
#
# THROWAWAY STACKS ONLY: the probe's setup() is the gate's, which cancels and acknowledges every open
# save of the four writer logins and writes about a thousand records. Refuses unless BACKEND_URL is
# this machine's loopback and BACKEND_LOG shows that backend with profile ci (perf/lib.sh).
#
# Logs to perf/logs/ (not committed). Prints a short comparison at the end.
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
LOGS="$HERE/logs"
BACKEND_URL="${BACKEND_URL:-http://127.0.0.1:8294}"
K6_IMAGE="grafana/k6:2.4.0"
[ -n "${SEED_USER_PASSWORD:-}" ] || { echo "set SEED_USER_PASSWORD" >&2; exit 1; }

# shellcheck source=perf/lib.sh
. "$HERE/lib.sh"
read -r _ BACKEND_PORT < <(url_host_port "$BACKEND_URL")
K6_BACKEND_URL="${K6_BACKEND_URL:-http://host.docker.internal:$BACKEND_PORT}"
require_throwaway_stack "$BACKEND_URL" "$K6_BACKEND_URL" "${BACKEND_LOG:-}"
mkdir -p "$LOGS"

token="$(curl -sS -X POST "$BACKEND_URL/api/v1/auth/login" -H 'Content-Type: application/json' \
  -d "{\"username\":\"haemchem.head\",\"password\":\"$SEED_USER_PASSWORD\"}" |
  node -e "let s='';process.stdin.on('data',d=>s+=d).on('end',()=>console.log(JSON.parse(s).accessToken))")"
pg="$(docker ps --filter ancestor=postgres:17 --format '{{.Names}}' | head -n 1)"
[ -n "$pg" ] || { echo "no postgres:17 container" >&2; exit 1; }

ninety_days() {
  node -e "const d=864e5,o=144e5,m=Math.floor((Date.now()-o)/d)*d+o;console.log(encodeURIComponent(new Date(m-89*d).toISOString())+' '+encodeURIComponent(new Date(m+d).toISOString()))"
}

# The backend JVM's Windows process id, from the port it listens on.
backend_pid() {
  netstat -ano | grep -E "[:.]$BACKEND_PORT[[:space:]].*LISTENING" | awk '{print $NF}' | head -n 1
}

DIAG_JVM="${DIAG_JVM:-0}"
DUMPS="$LOGS/dumps"
jvm_pid=""
last_dump=0
thread_dump() {
  [ -n "$jvm_pid" ] || return 0
  jcmd "$jvm_pid" Thread.dump_to_file -format=json "$(cygpath -w "$DUMPS/threads-$(date -u +%H%M%S)-$1.json" 2>/dev/null || echo "$DUMPS/threads-$(date -u +%H%M%S)-$1.json")" >/dev/null 2>&1 || true
}

# The host's own requests, every 0.5 s; with DIAG_JVM=1 a request over 5 s takes a thread dump at once.
host_loop() {
  read -r from to < <(ninety_days)
  local url="$BACKEND_URL/api/v1/results?department=haem-chem&from=$from&to=$to&size=50&sort=receivedAt%2Cdesc"
  local result
  while :; do
    result="$(curl -s -o /dev/null --max-time 90 -w 'status=%{http_code} ms=%{time_total}' -H "Authorization: Bearer $token" "$url")"
    printf 'host %s %s\n' "$(date -u +%FT%T.%3NZ)" "$result"
    if [ "$DIAG_JVM" = 1 ] && awk -v r="$result" 'BEGIN { split(r, a, "ms="); exit !(a[2] + 0 >= 5) }'; then
      thread_dump slow-host-request
    fi
    sleep 0.5
  done
}

# pg_stat_activity of the application database, every second (no parameter values are shown).
pg_loop() {
  while :; do
    docker exec "$pg" psql -U test -d test -At -F ' | ' -c \
      "select to_char(clock_timestamp() at time zone 'UTC','HH24:MI:SS.MS'), pid, state, coalesce(wait_event_type,'-'), coalesce(wait_event,'-'), round(extract(epoch from clock_timestamp()-query_start)*1000), round(extract(epoch from clock_timestamp()-xact_start)*1000), left(regexp_replace(query, '\s+', ' ', 'g'), 80) from pg_stat_activity where datname = 'test' and pid <> pg_backend_pid() and backend_type = 'client backend' order by state, pid" \
      2>&1 | sed 's/^/pg /'
    echo "pg ---"
    sleep 1
  done
}

# A thread dump every 5 s, so any request that takes longer than that is caught in one.
dump_loop() {
  while :; do
    thread_dump periodic
    sleep 5
  done
}

pids=()
cleanup() {
  for pid in "${pids[@]}"; do kill "$pid" 2>/dev/null || true; done
  if [ -n "$jvm_pid" ]; then jcmd "$jvm_pid" JFR.stop name=s211 >/dev/null 2>&1 || true; fi
}
trap cleanup EXIT

if [ "$DIAG_JVM" = 1 ]; then
  jvm_pid="$(backend_pid)"
  [ -n "$jvm_pid" ] || { echo "no process listens on port $BACKEND_PORT" >&2; exit 1; }
  mkdir -p "$DUMPS"
  jfr_file="$(cygpath -w "$LOGS/s211-$(date -u +%H%M%S).jfr" 2>/dev/null || echo "$LOGS/s211.jfr")"
  jcmd "$jvm_pid" JFR.start name=s211 settings=profile "filename=$jfr_file" \
    "jdk.VirtualThreadPinned#enabled=true" "jdk.VirtualThreadPinned#threshold=20ms" >/dev/null
  echo "JFR recording to $jfr_file; thread dumps in $DUMPS"
  dump_loop >/dev/null 2>&1 &
  pids+=($!)
  java --add-modules jdk.attach "$HERE/JmxSampler.java" "$jvm_pid" 100000 >"$LOGS/probe-jmx.log" 2>&1 &
  pids+=($!)
fi
host_loop >"$LOGS/probe-host.log" 2>&1 &
pids+=($!)
pg_loop >"$LOGS/probe-pg.log" 2>&1 &
pids+=($!)

perf_dir="$(cygpath -w "$HERE" 2>/dev/null || echo "$HERE")"
MSYS_NO_PATHCONV=1 docker run --rm ${K6_NETWORK:+--network "$K6_NETWORK"} -v "$perf_dir:/perf" \
  -e BASE_URL="$K6_BACKEND_URL" -e SEED_USER_PASSWORD -e PERF_THROWAWAY_STACK \
  -e PROBE_DURATION="${PROBE_DURATION:-180s}" -e PROBE_RATE="${PROBE_RATE:-4}" \
  -e PROBE_SETUP="${PROBE_SETUP:-1}" \
  "$K6_IMAGE" run --quiet /perf/probe-setup-burst.js >"$LOGS/probe-k6.log" 2>&1 || true

cleanup
trap - EXIT
echo "k6 probe requests: $(grep -c 'msg="probe ' "$LOGS/probe-k6.log" || true), over 1 s: $(grep -oE ' ms=[0-9]+ ' "$LOGS/probe-k6.log" | awk -F= '$2>1000' | wc -l), failed: $(grep -c 'Request Failed' "$LOGS/probe-k6.log" || true)"
echo "host requests: $(grep -c '^host ' "$LOGS/probe-host.log"), over 1 s: $(grep -oE 'ms=[0-9.]+' "$LOGS/probe-host.log" | awk -F= '$2>1' | wc -l)"
echo "most active connections at once: $(awk '/^pg / && / \| active \| / {n++} /^pg ---/ {if (n>m) m=n; n=0} END {print m+0}' "$LOGS/probe-pg.log")"
grep 'probe-marker' "$LOGS/probe-k6.log" || true

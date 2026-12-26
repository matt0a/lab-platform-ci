#!/usr/bin/env bash
# S2.11 performance gate (plan D26), local only. Starts nothing: it expects the seeded stack
# (backend and `vite preview` of the production build) to be running already. See perf/README.md.
#
#   perf/run.sh smoke     k6 for 1 minute at 2 VUs: proves the script and its checks
#   perf/run.sh browser   browser timing on the idle stack (median of 3 loads per page, gated < 2 s)
#   perf/run.sh gate      the k6 gate (1 min warm-up + 10 min at 20 VUs) with one browser timing under load
#   perf/run.sh all       browser, a pause, then gate (the plan's order; the default)
#
# THROWAWAY STACKS ONLY: the run cancels and acknowledges every open save of the four writer logins
# (including another session's save in progress) and writes about a thousand records. It refuses
# unless BACKEND_URL is this machine's loopback and BACKEND_LOG shows that backend with profile ci
# (perf/lib.sh); never point it at a demo or rehearsal stack.
#
# k6: a native `k6` on the PATH of the pinned version (v2.4.0) is used when present, against
# BACKEND_URL directly; otherwise the grafana/k6:2.4.0 Docker image through host.docker.internal
# (whose forwarding can stall a new connection for 30 s: perf/README.md). K6_RUNNER=docker|native
# forces one.
#
# Environment (fake, test-only values; never .env):
#   SEED_USER_PASSWORD  the stack's fake seed password (required)
#   BACKEND_LOG         the backend's log file, for the profile, port, seed and statistics lines (required)
#   BACKEND_URL         default http://127.0.0.1:8294 (from this machine; loopback only)
#   K6_BACKEND_URL      default http://host.docker.internal:<port of BACKEND_URL> (Docker runner only)
#   FRONTEND_URL        default http://localhost:4294 (vite preview of the production build)
#   REQUEST_TIMEOUT     k6 per-request timeout (default 30s); any answer over 30 s fails the run anyway
#   PAUSE_SECONDS      pause between the browser timing and the gate in `all` (default 60)
#   GATE_FORCE          1 to run a second gate on the same stack (normally refused: one gate per fresh stack)
#
# Every step first waits (bounded, 600 s) for /actuator/health/readiness to be UP (rollups and the
# QC backfill included) and for the log lines CI waits for. On timeout it fails and measures nothing.
# Writes perf/results/<date>-<short-sha>.json (k6 summary of the gate) and the browser timing reports
# perf/results/<date>-<short-sha>-browser-idle.json and -browser-load.json; the smoke summary goes to
# perf/results/<date>-<short-sha>-smoke.json.
set -euo pipefail

STEP="${1:-all}"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
BACKEND_URL="${BACKEND_URL:-http://127.0.0.1:8294}"
FRONTEND_URL="${FRONTEND_URL:-http://localhost:4294}"
PAUSE_SECONDS="${PAUSE_SECONDS:-60}"
K6_VERSION="v2.4.0"
K6_IMAGE="grafana/k6:2.4.0"
READY_TIMEOUT=600

fail() {
  echo "perf/run.sh: $*" >&2
  exit 1
}

# shellcheck source=perf/lib.sh
. "$HERE/lib.sh"

[ -n "${SEED_USER_PASSWORD:-}" ] || fail "set SEED_USER_PASSWORD to the stack's fake seed password."
read -r _ BACKEND_PORT < <(url_host_port "$BACKEND_URL")
K6_BACKEND_URL="${K6_BACKEND_URL:-http://host.docker.internal:$BACKEND_PORT}"

# Native k6 of the pinned version if present (no Docker forwarding), else the Docker image.
# The Windows installer puts k6.exe in "C:\Program Files\k6", which Git Bash does not have on its PATH.
if [ -x "/c/Program Files/k6/k6.exe" ]; then PATH="/c/Program Files/k6:$PATH"; fi
native_k6() {
  command -v k6 >/dev/null 2>&1 && k6 version 2>/dev/null | grep -Eq "^k6(\.exe)? $K6_VERSION "
}
K6_RUNNER="${K6_RUNNER:-}"
if [ -z "$K6_RUNNER" ]; then
  if native_k6; then K6_RUNNER=native; else K6_RUNNER=docker; fi
fi
case "$K6_RUNNER" in
  native)
    native_k6 || fail "K6_RUNNER=native needs k6 $K6_VERSION on the PATH."
    K6_TARGET="$BACKEND_URL"
    ;;
  docker) K6_TARGET="$K6_BACKEND_URL" ;;
  *) fail "K6_RUNNER must be native or docker." ;;
esac

[ -n "${BACKEND_LOG:-}" ] && [ -f "$BACKEND_LOG" ] || fail "set BACKEND_LOG to the running backend's log file."
# Loopback targets only, before anything is sent; the profile and port in the log are checked once ready.
require_loopback_urls "$BACKEND_URL" "$K6_TARGET"
echo "k6 runner: $K6_RUNNER ($K6_VERSION), target $K6_TARGET"

DAY="$(date +%F)"
SHA="$(git -C "$ROOT" rev-parse --short HEAD)"
RESULTS="$HERE/results"
mkdir -p "$RESULTS"

# Bounded wait for readiness UP and the seed, rollup and QC backfill lines (as .github/workflows/ci.yml).
wait_until_ready() {
  local deadline=$((SECONDS + READY_TIMEOUT)) left limit body
  echo "Waiting for the stack to be ready (at most ${READY_TIMEOUT} s)..."
  while :; do
    left=$((deadline - SECONDS))
    if [ "$left" -le 0 ]; then
      fail "the stack was not ready within ${READY_TIMEOUT} s (readiness UP, 'Synthetic seed complete', 'Daily rollups ready: <n> keys built', 'QC backfill complete'). Nothing was measured."
    fi
    limit=$((left < 5 ? left : 5))
    body="$(curl -sS --connect-timeout "$limit" --max-time "$limit" "$BACKEND_URL/actuator/health/readiness" 2>/dev/null || true)"
    if [[ "$body" == *'"status":"UP"'* ]] \
      && grep -q 'Synthetic seed complete' "$BACKEND_LOG" \
      && grep -Eq 'Daily rollups ready: [0-9]+ keys built' "$BACKEND_LOG" \
      && grep -q 'QC backfill complete' "$BACKEND_LOG"; then
      break
    fi
    sleep 3
  done
  local status
  status="$(curl -sS -o /dev/null -w '%{http_code}' --max-time 10 "$FRONTEND_URL/" || true)"
  [ "$status" = "200" ] || fail "the frontend at $FRONTEND_URL did not answer 200 (got '$status'). Nothing was measured."
  # Refuses anything but a throwaway ci stack on this machine; sets PERF_THROWAWAY_STACK=1. Checked
  # once the backend is up, so its log already names its profile and port.
  require_throwaway_stack "$BACKEND_URL" "$K6_TARGET" "$BACKEND_LOG"
  echo "Stack ready."
}

# k6, native or in Docker (the perf directory mounted at /perf); the summary is written to results/.
run_k6() {
  local smoke="$1" summary="$2" log="$3"
  if [ "$K6_RUNNER" = native ]; then
    local script results
    script="$(cygpath -m "$HERE/mvp-load.js" 2>/dev/null || echo "$HERE/mvp-load.js")"
    results="$(cygpath -m "$RESULTS" 2>/dev/null || echo "$RESULTS")"
    BASE_URL="$K6_TARGET" SMOKE="$smoke" REQUEST_TIMEOUT="${REQUEST_TIMEOUT:-30s}" \
      SUMMARY_FILE="$results/$summary" PERF_THROWAWAY_STACK="$PERF_THROWAWAY_STACK" \
      k6 run --quiet "$script" >"$log" 2>&1
    return
  fi
  local perf_dir
  perf_dir="$(cygpath -w "$HERE" 2>/dev/null || echo "$HERE")"
  MSYS_NO_PATHCONV=1 docker run --rm \
    -v "$perf_dir:/perf" \
    -e BASE_URL="$K6_TARGET" \
    -e SEED_USER_PASSWORD \
    -e SMOKE="$smoke" \
    -e REQUEST_TIMEOUT="${REQUEST_TIMEOUT:-30s}" \
    -e PERF_THROWAWAY_STACK \
    -e SUMMARY_FILE="/perf/results/$summary" \
    "$K6_IMAGE" run --quiet /perf/mvp-load.js >"$log" 2>&1
}

browser_timing() {
  local mode="$1" report="$2"
  rm -f "$report"
  if [ "$mode" = idle ]; then
    (
      cd "$ROOT/frontend"
      E2E_BASE_URL="$FRONTEND_URL" E2E_PASSWORD="$SEED_USER_PASSWORD" PERF_MODE="$mode" PERF_REPORT="$report" \
        npx playwright test perf.spec.ts --grep @perf --reporter=list
    )
    return
  fi
  # Under load: one page per Playwright run, so each page gets a fresh browser that is closed before
  # the next (in run A Chromium died when memory ran low with all four in one browser). Every page is
  # tried; the step fails if any page fails.
  local page status=0
  for page in "department dashboard" "results table" "QC chart" "Director hub" "Microbiology dashboard" "Alerts list" "Audit log"; do
    (
      cd "$ROOT/frontend"
      E2E_BASE_URL="$FRONTEND_URL" E2E_PASSWORD="$SEED_USER_PASSWORD" PERF_MODE="$mode" PERF_REPORT="$report" \
        npx playwright test perf.spec.ts --grep "$page" --reporter=list
    ) || status=$?
  done
  return "$status"
}

step_smoke() {
  wait_until_ready
  local log="$RESULTS/$DAY-$SHA-smoke.log"
  echo "k6 smoke (1 minute, 2 VUs)..."
  if run_k6 1 "$DAY-$SHA-smoke.json" "$log"; then echo "Smoke passed."; else
    tail -n 40 "$log" >&2
    fail "the smoke run failed (see $log)."
  fi
  tail -n 20 "$log"
}

step_browser() {
  wait_until_ready
  echo "Browser timing on the idle stack (median of 3 loads per page)..."
  browser_timing idle "$RESULTS/$DAY-$SHA-browser-idle.json"
}

step_gate() {
  wait_until_ready
  # One gate per freshly seeded stack (a run uses about 1,500 of the day's accession numbers the seed
  # leaves, perf/README.md): a marker per backend process; GATE_FORCE=1 runs a second one anyway.
  local pid marker
  pid="$(listening_pid_of "$BACKEND_PORT")"
  [ -n "$pid" ] || fail "no process found listening on port $BACKEND_PORT; cannot tell whether a gate already ran on this stack."
  marker="$HERE/logs/gate-ran-pid-$pid"
  if [ -e "$marker" ] && [ "${GATE_FORCE:-0}" != 1 ]; then
    fail "a gate already ran on this stack (backend process $pid, $(cat "$marker")). Start a freshly seeded stack, or set GATE_FORCE=1."
  fi
  mkdir -p "$HERE/logs"
  date -u +%FT%TZ >"$marker"
  local log="$RESULTS/$DAY-$SHA.log" k6_status=0 browser_status=0
  echo "k6 gate: 1 minute warm-up to 20 VUs, then 10 minutes at 20 VUs..."
  run_k6 0 "$DAY-$SHA.json" "$log" &
  local k6_pid=$!
  # The browser timing under load: early in the steady phase (after setup and warm-up).
  local waited=0
  until grep -q 'perf-marker: steady phase started' "$log" 2>/dev/null; do
    kill -0 "$k6_pid" 2>/dev/null || break
    sleep 5
    waited=$((waited + 5))
    [ "$waited" -lt 1800 ] || break
  done
  if grep -q 'perf-marker: steady phase started' "$log" 2>/dev/null; then
    # Early in the steady phase (30 s in), so all seven pages are timed well before the run ends.
    sleep 30
    echo "Browser timing under load (one load per page, a fresh browser each, reported, not gated)..."
    browser_timing load "$RESULTS/$DAY-$SHA-browser-load.json" || browser_status=$?
  else
    echo "The steady phase never started; no timing under load." >&2
  fi
  wait "$k6_pid" || k6_status=$?
  tail -n 20 "$log"
  [ "$browser_status" -eq 0 ] || echo "The browser timing under load did not complete (status $browser_status)." >&2
  [ "$k6_status" -eq 0 ] || fail "the k6 gate failed (k6 exit $k6_status; thresholds above, full summary in $RESULTS/$DAY-$SHA.json, log $log)."
  echo "Gate passed."
}

case "$STEP" in
  smoke) step_smoke ;;
  browser) step_browser ;;
  gate) step_gate ;;
  all)
    step_browser
    echo "Pausing ${PAUSE_SECONDS} s before the gate..."
    sleep "$PAUSE_SECONDS"
    step_gate
    ;;
  *) fail "unknown step '$STEP' (smoke, browser, gate or all)." ;;
esac

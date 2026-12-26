#!/usr/bin/env bash
# Wait until the CI backend is ready, seeded and its statistics are ready, then sign in with each
# seeded role (S1.15, S2.15b). Used twice by the e2e job: for the shared suite's stack and, after
# the database is recreated, for the demo story's own fresh seed (S3.7).
#
# Usage: wait-for-seeded-backend.sh <backend log> <backend pid file>
# Needs BACKEND_URL and SEED_USER_PASSWORD (fake, CI only) in the environment. WAIT_DEADLINE_SECONDS
# (default 360) exists only so that WaitForSeededBackendScriptTest can run its failing case in
# seconds; CI does not set it.
#
# It reads READINESS, not the overall /actuator/health (main-application plan, Amendment 16, D209):
# the overall status answers DOWN for a day after a background job was given up, while the
# application serves normally. Readiness does not show that the database still answers; the eight
# sign-ins below do (each reads app_user), so a backend that cannot reach its database fails here.
#
# Every request is limited to the time left, so a server that accepts connections and never answers
# cannot outlast the deadline or delay the check that the backend is still running. The
# statistics too: a page that asks for them before the daily rollups and the QC backfill are ready
# is answered 503 "being prepared", which the browser logs, and the journeys expect a clean console.
# The rollup build after the seed logs "Daily rollups ready: <n> keys built"; the one at startup,
# before the seed, says "no keys to build".
set -u
log="$1"
pid_file="$2"
wait_seconds="${WAIT_DEADLINE_SECONDS:-360}"
# Refused before any arithmetic: a whole number of seconds, at least 1, without a leading zero (bash would read 010
# as octal). Empty means 360.
if ! [[ "$wait_seconds" =~ ^[1-9][0-9]*$ ]]; then
  echo "::error::WAIT_DEADLINE_SECONDS must be a whole number of seconds (at least 1), or empty for 360."
  exit 2
fi
deadline=$((SECONDS + wait_seconds))
while :; do
  if ! kill -0 "$(cat "$pid_file")" 2>/dev/null; then
    echo "::error::The backend stopped during startup. See $(basename "$log") in the e2e-artifacts artifact."
    exit 1
  fi
  left=$((deadline - SECONDS))
  if [ "$left" -le 0 ]; then
    echo "::error::The backend was not ready, seeded and its statistics ready within $wait_seconds s."
    exit 1
  fi
  limit=$((left < 5 ? left : 5))
  readiness=$(curl -sS --connect-timeout "$limit" --max-time "$limit" "$BACKEND_URL/actuator/health/readiness" 2>/dev/null || true)
  if [[ "$readiness" == *'"status":"UP"'* ]] && grep -q 'Synthetic seed complete' "$log" \
    && grep -Eq 'Daily rollups ready: [0-9]+ keys built' "$log" \
    && grep -q 'QC backfill complete' "$log"; then
    break
  fi
  left=$((deadline - SECONDS))
  if [ "$left" -gt 0 ]; then sleep $((left < 3 ? left : 3)); fi
done
for login in admin director haemchem.head haemchem.entry serology.head serology.entry micro.head micro.entry; do
  status=$(curl -sS -o /dev/null -w '%{http_code}' --connect-timeout 5 --max-time 20 \
    -X POST "$BACKEND_URL/api/v1/auth/login" \
    -H 'Content-Type: application/json' \
    -d "{\"username\":\"$login\",\"password\":\"$SEED_USER_PASSWORD\"}" 2>/dev/null) || status="no answer within 20 s"
  if [ "$status" != "200" ]; then
    echo "::error::Sign-in for $login failed: $status."
    exit 1
  fi
  echo "Signed in: $login"
done

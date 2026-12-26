#!/usr/bin/env bash
# S2.11 investigation helper (not part of the gate): samples pg_stat_activity of the throwaway stack's
# Testcontainers database twice a second until stopped, so the statement a backend process was running
# when it crashed can be found by its pid afterwards. Statement text only, with $n placeholders and no
# parameter values. The container is the one of the stack whose log is BACKEND_LOG (its published port,
# perf/lib.sh), or PG_PORT; never "the first postgres container". Prints the container name first and
# the number of lines and samples written when stopped.
# Usage: BACKEND_LOG=perf/logs/<stack>/backend.log perf/pg-sampler.sh > perf/logs/<name>.log &
set -uo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=perf/lib.sh
. "$HERE/lib.sh"
pg="$(pg_container_of_stack)"
[ -n "$pg" ] || { echo "no PostgreSQL container found for this stack (set BACKEND_LOG or PG_PORT)" >&2; exit 1; }
echo "pg-sampler: container $pg ($(docker inspect "$pg" --format '{{.Config.Image}}'))"
lines=0
samples=0
finish() {
  echo "pg-sampler: stopped after $samples samples, $lines activity lines"
  exit 0
}
trap finish INT TERM
while :; do
  out="$(docker exec "$pg" psql -U test -d test -At -F ' | ' -c \
    "select to_char(clock_timestamp() at time zone 'UTC','HH24:MI:SS.MS'), pid, state, coalesce(wait_event_type,'-'), coalesce(wait_event,'-'), round(extract(epoch from clock_timestamp()-query_start)*1000), left(regexp_replace(query, '\s+', ' ', 'g'), 400) from pg_stat_activity where datname = 'test' and pid <> pg_backend_pid() and backend_type = 'client backend' and state <> 'idle' order by pid" 2>&1)"
  if [ -n "$out" ]; then
    printf '%s\n' "$out" | sed 's/^/pg /'
    lines=$((lines + $(printf '%s\n' "$out" | wc -l)))
  fi
  samples=$((samples + 1))
  echo "pg --- $(date -u +%T.%3N)"
  sleep 0.5
done

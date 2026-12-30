# Shared by perf/run.sh and perf/investigate.sh (sourced, not run).
#
# The throwaway-stack guard (S2.11 review round 1, finding 2). setup() in mvp-load.js cancels and
# acknowledges EVERY open save of the four writer logins (haemchem.entry, haemchem.head,
# serology.entry, serology.head), including a person's save in progress in another session, and
# writes about a thousand samples, results and QC runs (also on the demo story's glucose level 2
# lot). It must never run against a demo or rehearsal stack. These scripts refuse unless:
#   - BACKEND_URL (and the k6 container's K6_BACKEND_URL) point at this machine's loopback, and
#   - BACKEND_LOG is the log of the backend on that port, with the `ci` profile active
#     (the throwaway profile; the demo stack runs `demo`, the developer stack `dev`).
# Only then do they pass PERF_THROWAWAY_STACK=1 to k6, without which setup() fails at once.

guard_fail() {
  echo "perf: refusing to run: $*" >&2
  exit 1
}

# host and port of an http URL ("http://127.0.0.1:8294/..." -> "127.0.0.1 8294")
url_host_port() {
  local rest="${1#http://}"
  rest="${rest%%/*}"
  case "$rest" in
    \[*\]:*) echo "${rest%%]*}]" "${rest##*:}" ;;
    *:*) echo "${rest%%:*}" "${rest##*:}" ;;
    *) echo "$rest" 80 ;;
  esac
}

# The URL part alone, checked before anything is sent anywhere.
require_loopback_urls() {
  require_throwaway_stack "$1" "$2" "" urls-only
}

require_throwaway_stack() {
  local backend_url="$1" k6_url="$2" log="$3" only="${4:-}" host port k6_host k6_port
  [[ "$backend_url" == http://* ]] || guard_fail "BACKEND_URL must be a plain http URL on this machine ($backend_url)."
  read -r host port < <(url_host_port "$backend_url")
  case "$host" in
    127.0.0.1 | localhost | "[::1]") ;;
    *) guard_fail "BACKEND_URL host '$host' is not this machine's loopback; the perf scripts only run against a throwaway local stack." ;;
  esac
  if [ -n "$k6_url" ]; then
    read -r k6_host k6_port < <(url_host_port "$k6_url")
    case "$k6_host" in
      127.0.0.1 | localhost | "[::1]" | host.docker.internal) ;;
      *) guard_fail "the k6 target host '$k6_host' is not this machine." ;;
    esac
    [ "$k6_port" = "$port" ] || guard_fail "the k6 target port ($k6_port) is not BACKEND_URL's ($port)."
  fi
  [ "$only" = urls-only ] && return 0
  [ -n "$log" ] && [ -f "$log" ] || guard_fail "set BACKEND_LOG to the log file of the backend on port $port."
  grep -Eq "Tomcat started on port $port " "$log" \
    || guard_fail "BACKEND_LOG is not the log of a backend on port $port."
  grep -Eq 'The following [0-9]+ profiles? (is|are) active: "ci"[[:space:]]*$' "$log" \
    || guard_fail "the backend in BACKEND_LOG does not run the throwaway profile ci (only profile ci is accepted)."
  # The log must belong to the process that listens on the port now (not a stale log of an earlier
  # backend), and that backend must have started its own Testcontainers PostgreSQL 17 (not a datasource
  # pointed at a persistent database).
  local logged_pid listening_pid
  logged_pid="$(grep -oE 'Starting [A-Za-z]+ using Java [^ ]+ with PID [0-9]+' "$log" | tail -n 1 | awk '{print $NF}')"
  listening_pid="$(listening_pid_of "$port")"
  [ -n "$logged_pid" ] || guard_fail "BACKEND_LOG names no process id (Spring's 'Starting ... with PID n' line)."
  [ "$logged_pid" = "$listening_pid" ] \
    || guard_fail "BACKEND_LOG is from process $logged_pid, but port $port is served by process ${listening_pid:-none}: a stale log."
  grep -Eq 'Container postgres:17[^ ]* started in ' "$log" \
    || guard_fail "the backend in BACKEND_LOG did not start a Testcontainers postgres:17 container (a persistent database?)."
  export PERF_THROWAWAY_STACK=1
}

# The process listening on 127.0.0.1:<port> (Windows netstat in Git Bash; ss or lsof elsewhere).
listening_pid_of() {
  local port="$1"
  if command -v netstat >/dev/null 2>&1 && netstat -ano >/dev/null 2>&1; then
    netstat -ano | awk -v p=":$port" '$0 ~ /LISTENING/ && ($2 ~ p"$") {print $NF; exit}'
  elif command -v ss >/dev/null 2>&1; then
    ss -ltnpH "sport = :$port" | grep -oE 'pid=[0-9]+' | head -n 1 | cut -d= -f2
  elif command -v lsof >/dev/null 2>&1; then
    lsof -nP -iTCP:"$port" -sTCP:LISTEN -t | head -n 1
  fi
}

# The Testcontainers PostgreSQL container of the stack whose log is BACKEND_LOG: the host port in the
# log's "Container is started (JDBC URL: jdbc:postgresql://localhost:<port>/...)" line is the port that
# container publishes. PG_PORT names the port directly. Prints the container name, or nothing.
pg_container_of_stack() {
  local port="${PG_PORT:-}"
  if [ -z "$port" ] && [ -n "${BACKEND_LOG:-}" ] && [ -f "$BACKEND_LOG" ]; then
    port="$(grep -oE 'jdbc:postgresql://localhost:[0-9]+' "$BACKEND_LOG" | tail -n 1 | awk -F: '{print $NF}')"
  fi
  [ -n "$port" ] || return 0
  docker ps --filter "publish=$port" --format '{{.Names}}' | head -n 1
}

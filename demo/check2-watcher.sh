#!/bin/bash -p
# Watcher for demo-setup checks 2 and 2b (plan S3.7): hard-kills the demo backend JVM at the planned moment of the
# first load on a fresh rehearsal volume, so the kill is never done by hand.
#
#   bash -p demo/check2-watcher.sh <project> <pid> before-commit   check 2: once the backend has logged "Started" and the
#       seed's open transaction has written to the sample table (pg_relation_size('sample') > 0, read-only), and
#       while "Synthetic seed complete" is not logged: taskkill /F the JVM. The kill is provisional: the seed
#       commits a moment before it logs that line, so afterwards the watcher waits until no JDBC session of the
#       backend is left and reads (read-only) whether patient and sample are empty. Empty: the fault is in place.
#       Rows: the seed had committed, "fault not reached".
#   bash -p demo/check2-watcher.sh <project> <pid> after-commit    check 2b: as soon as "Synthetic seed complete" is
#       logged: taskkill /F the JVM. Reports whether "QC backfill complete" was already logged (then the attempt
#       does not count: repeat on a fresh volume).
#
# The watcher is bound to one run of demo/start.sh. It refuses unless:
#   - <project> is nphrl-labplatform-rehearsal (any other project is refused, as demo/recreate-volume.sh does), and
#     no inherited variable could point Docker or Compose elsewhere (COMPOSE_*, DOCKER_HOST, DOCKER_CONTEXT);
#   - .reviews/tmp/demo-backend.run (written by demo/start.sh) carries the same run token as the first line of
#     .reviews/tmp/demo-backend.log, names <pid>, and <pid> is also the newest "Starting ... with PID" line of that
#     log and the content of demo-backend.pid;
#   - <pid> is a live java.exe whose identity from `ps -W` (start time and image) is the one the run file recorded
#     when the backend started. A PID that Windows reused after an earlier run has another start time, and a stale
#     run file from an earlier run has another token or identity, so both are refused. (`ps -W` shows the image,
#     not the arguments; PowerShell's process query was not available to the builder, so the arguments are not
#     checked.)
# The first check takes a snapshot of the token, PID and identity; every later check, the one immediately before the
# kill included, must find exactly that snapshot again, so a new demo start that replaced the files while the
# watcher polled is refused even if its JVM got the same PID. The env file may hold only the documented secret keys
# (lib.sh). Only the backend JVM is killed: never Docker; the database container keeps running.
#
# Exit 0: the JVM was killed at the planned moment (before-commit: and the seed rolled back). Exit 2: "fault not
# reached" (the moment had passed, the backend ended first, or the seed had committed; record it and repeat on a
# fresh volume). Exit 4: killed, but the outcome could not be read (sessions still open after 120 s, or the
# database not readable): check by hand as in the plan's step (4). Exit 1: refused or failed. Exit 3: test mode
# (DEMO_TEST=1) reached the kill boundary with the snapshot intact and killed nothing.
#
# The whole of check 2, run by the main session with Matthias (plan S3.7, "Check 2"), on a fresh volume only:
#   (1) start once with the seed off, so the migrations run, then stop with Ctrl-C once the log shows "Started":
#       bash -p demo/start.sh --no-seed
#       (the same guarded start, lock, secrets and pins as every demo start; only the seed flag and anchor are
#       left out. Never a raw java or ./mvnw command: those skip the guards, and spring-boot:run is pinned to dev.)
#   (2) from the repo root: docker compose --env-file .env -p nphrl-labplatform-rehearsal -f backend/compose.demo.yaml up -d
#       then ALTER TABLE patient SET (autovacuum_enabled = false) and the same for sample, through
#       ... exec -T postgres psql -U labplatform -d labplatform -c "..."
#   (3) bash -p demo/start.sh <anchor> in one window; once it prints the backend PID, in another window:
#       bash -p demo/check2-watcher.sh nphrl-labplatform-rehearsal <pid> before-commit
#   (4) to (6) as in the plan (pg_stat_activity, ANALYZE, reltuples = 0 AND relpages > 0, restart and time).
# Check 2b: fresh volume; bash -p demo/start.sh <anchor>, then this watcher with after-commit; restart likewise.
# A lock note: demo/start.sh takes .reviews/tmp/maven.lock.1 itself and releases it on Ctrl-C, so step (1)'s start
# needs the lock free, and step (3)'s start finds it free again.
# Privileged mode first (plan S3.7 review, final check). Run it as:  bash -p demo/check2-watcher.sh ...
# In privileged mode bash imports no shell function from the environment and ignores BASH_ENV, ENV, SHELLOPTS and
# BASHOPTS (bash 5.2, checked on this laptop). The test below uses only shell keywords ([[, if, then, else, fi) and
# the special parameter $-, which no function, alias or environment variable can replace; the whole script is inside
# it, so without -p nothing but the refusal at the very end runs. CDPATH and GLOBIGNORE are still imported in
# privileged mode, so they are cleared first. lib.sh's guard remains a second layer.
# The refusal runs no command at all: without -p, echo, printf, exit and return may be exported functions, and one
# that ended the script with status 0 would make the refusal look like success. It assigns the empty array
# DEMO_REFUSED and expands its unset first element with ${...?message}: bash prints the message and, not being
# interactive, exits there with status 1. Should it ever go on, its last statement is the false keyword test
# [[ refused == run ]], so the script still ends with status 1. Nothing follows the closing fi. (What -p alone
# prevents: without it, a BASH_ENV file runs before the first line, and could set an EXIT trap that changes the
# status, and SHELLOPTS=noexec makes bash run nothing at all; no statement in the script can counter those.)
if [[ $- == *p* ]]; then
unset -v CDPATH GLOBIGNORE
set -euo pipefail

# shellcheck source=demo/lib.sh
. "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/lib.sh"

refuse_redirecting_env docker

usage="usage: bash -p $DEMO_SCRIPT $REHEARSAL_PROJECT <pid> before-commit|after-commit"
[ $# -eq 3 ] || demo_fail "$usage"
PROJECT="$1"
PID="$2"
MODE="$3"
case "$MODE" in before-commit | after-commit) ;; *) demo_fail "unknown mode '$MODE'. $usage" ;; esac
require_rehearsal_project "$PROJECT"
case "$PID" in '' | *[!0-9]*) demo_fail "the PID '$PID' is not a number." ;; esac

STATE="$(demo_state_dir)"
LOG="$STATE/demo-backend.log"
PIDFILE="$STATE/demo-backend.pid"
RUNFILE="$STATE/demo-backend.run"

# This run's identity. The first call takes a snapshot of the token, PID and identity (start time and image); every
# later call (the one immediately before the kill included) must find exactly that snapshot again: the same token
# in the run file and on the log's first line, the same PID everywhere, and the live process with the same start
# time and image. A new demo start that replaced the log, run and PID files meanwhile (even if Windows gave its JVM
# the same PID) has another token, so it is refused.
SNAP_TOKEN=""
SNAP_IDENTITY=""
validate_run() {
  local token logged identity
  [ -f "$LOG" ] || demo_fail "no demo backend log at $LOG (start the run with bash -p demo/start.sh <anchor>)."
  [ -f "$RUNFILE" ] || demo_fail "no run file $RUNFILE (start the run with bash -p demo/start.sh <anchor>)."
  token="$(state_value "$RUNFILE" token)"
  [ -n "$token" ] && [ "$token" = "$(log_run_token "$LOG")" ] \
    || demo_fail "the run file and the log belong to different runs (a stale run file?)."
  [ -z "$SNAP_TOKEN" ] || [ "$token" = "$SNAP_TOKEN" ] \
    || demo_fail "the run changed while watching (a new demo start replaced the files); nothing was killed."
  [ "$(state_value "$RUNFILE" pid)" = "$PID" ] || demo_fail "the run file does not name PID $PID (a stale PID?)."
  logged="$(logged_backend_pid "$LOG")" || demo_fail "the demo log could not be read."
  [ "$logged" = "$PID" ] || demo_fail "PID $PID is not this run's backend (its log's 'Starting ... with PID' line names '${logged:-none}')."
  [ -f "$PIDFILE" ] && [ "$(tr -d '\r\n ' <"$PIDFILE")" = "$PID" ] \
    || demo_fail "demo-backend.pid does not name PID $PID."
  java_pid_alive "$PID" || return 1
  identity="$(state_value "$RUNFILE" identity)"
  [ -z "$SNAP_IDENTITY" ] || [ "$identity" = "$SNAP_IDENTITY" ] \
    || demo_fail "the run changed while watching (another recorded identity); nothing was killed."
  [ -n "$identity" ] && [ "$(process_identity "$PID")" = "$identity" ] \
    || demo_fail "PID $PID is not the process this run started (its start time or image differs: a reused PID?)."
  case "$identity" in *"/bin/java" | *"/bin/java.exe" | *"\bin\java.exe") ;;
    *) demo_fail "the recorded process is not a java executable." ;; esac
  SNAP_TOKEN="$token"
  SNAP_IDENTITY="$identity"
}

validate_run || demo_fail "PID $PID is not a live java.exe."
if grep -q 'Synthetic seed complete' "$LOG"; then
  demo_info "fault not reached: 'Synthetic seed complete' is already logged; this run is past the moment."
  exit 2
fi
[ -f "$DEMO_ENV_FILE" ] || demo_fail "the repo-root .env is missing (Docker needs POSTGRES_PASSWORD to read compose.demo.yaml)."
check_demo_secrets "$DEMO_ENV_FILE"
if [ "$DEMO_TEST" = 1 ]; then
  # Test mode watches (after-commit only: before-commit needs the rehearsal database) but never kills: the kill
  # boundary below validates the snapshot again and then stops with exit 3.
  [ "$MODE" = after-commit ] || demo_fail "test mode watches in after-commit mode only."
  demo_info "test mode (DEMO_TEST=1): watching; nothing will be killed."
else
  rehearsal_postgres_running || demo_fail "the rehearsal database (project $PROJECT) is not running."
fi

kill_backend() {
  validate_run || { demo_info "fault not reached: the backend ended before the kill."; exit 2; }
  if [ "$DEMO_TEST" = 1 ]; then
    demo_info "test mode: the snapshot still holds at the kill boundary; would kill PID $PID now; nothing was killed."
    exit 3
  fi
  if ! MSYS_NO_PATHCONV=1 taskkill /F /PID "$PID" >/dev/null 2>&1; then
    demo_info "taskkill failed for PID $PID; the backend may still run. Check it by hand; nothing else was done."
    exit 1
  fi
  local waited=0
  while java_pid_alive "$PID" && [ "$waited" -lt 20 ]; do
    sleep 0.5
    waited=$((waited + 1))
  done
  if java_pid_alive "$PID"; then
    demo_info "PID $PID is still alive 10 s after taskkill; check it by hand; nothing else was done."
    exit 1
  fi
  demo_info "killed the backend JVM (PID $PID) at $(date +%T): $1"
}

DEADLINE=$((SECONDS + 600))
if [ "$MODE" = before-commit ]; then
  demo_info "waiting for 'Started', then for the sample table to grow (read-only polling)..."
  until grep -qE 'Started [A-Za-z]+ in ' "$LOG"; do
    java_pid_alive "$PID" || { demo_info "fault not reached: the backend ended before 'Started'."; exit 2; }
    [ "$SECONDS" -lt "$DEADLINE" ] || demo_fail "no 'Started' line within 600 s."
    sleep 0.5
  done
  while :; do
    if grep -q 'Synthetic seed complete' "$LOG"; then
      demo_info "fault not reached: the seed committed before the sample table was seen growing. Repeat on a fresh volume."
      exit 2
    fi
    size="$(rehearsal_sql "SELECT pg_relation_size('sample')" 2>/dev/null || echo 0)"
    case "$size" in '' | *[!0-9]*) size=0 ;; esac
    if [ "$size" -gt 0 ]; then
      if grep -q 'Synthetic seed complete' "$LOG"; then
        demo_info "fault not reached: the seed committed while the size was read. Repeat on a fresh volume."
        exit 2
      fi
      kill_backend "sample relation $size bytes, 'Synthetic seed complete' not logged (provisional)"
      break
    fi
    java_pid_alive "$PID" || { demo_info "fault not reached: the backend ended before the seed wrote samples."; exit 2; }
    [ "$SECONDS" -lt "$DEADLINE" ] || demo_fail "the sample table did not grow within 600 s."
    sleep 0.2
  done
  # The seed may have committed between the last log check and the kill: read the outcome.
  outcome_status=0
  outcome="$(seed_outcome_after_kill rehearsal_sql 120)" || outcome_status=$?
  case "$outcome_status" in
    0) demo_info "the seed's transaction $outcome. The fault is in place: go on with step (4)." ;;
    1) demo_info "fault not reached: the seed had already $outcome. Repeat on a fresh volume."; exit 2 ;;
    *) demo_info "killed, but the outcome is unknown ($outcome); check by hand as in step (4)."; exit 4 ;;
  esac
  exit 0
fi

demo_info "waiting for 'Synthetic seed complete'..."
until grep -q 'Synthetic seed complete' "$LOG"; do
  java_pid_alive "$PID" || { demo_info "fault not reached: the backend ended before the seed committed."; exit 2; }
  [ "$SECONDS" -lt "$DEADLINE" ] || demo_fail "no 'Synthetic seed complete' line within 600 s."
  sleep 0.1
done
kill_backend "'Synthetic seed complete' logged"
if grep -q 'QC backfill complete' "$LOG"; then
  demo_info "'QC backfill complete' was already logged: this attempt does not count. Repeat on a fresh volume."
  exit 2
fi
demo_info "'QC backfill complete' was not logged before the kill: the attempt counts. Restart with bash -p demo/start.sh <anchor>."
else
  DEMO_REFUSED=()
  [[ -z ${DEMO_REFUSED[0]?refusing: run it in privileged mode: bash -p demo/check2-watcher.sh ...} ]]
  [[ refused == run ]]
fi

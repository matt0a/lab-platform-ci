#!/bin/bash -p
# Guarded recreate of the rehearsal database volume (plan S3.7, D109, D111). Run by Matthias himself, or with his
# explicit go-ahead each time: it DELETES the rehearsal (and demo) database and creates its volume again, empty.
# The dev database and its volume are never touched.
#
#   bash -p demo/recreate-volume.sh nphrl-labplatform-rehearsal nphrl-labplatform-rehearsal_rehearsal-pgdata --check
#       every guard below, then prints what it would do; deletes nothing (safe to run at any time)
#   bash -p demo/recreate-volume.sh nphrl-labplatform-rehearsal nphrl-labplatform-rehearsal_rehearsal-pgdata
#       the same guards, then asks you to type the volume name again, checks again, then recreates it
#
# It takes the one-heavy-job lock (.reviews/tmp/maven.lock.1, owner kind "recreate") before its first check and
# holds it through the confirmation and the recreate, so no demo start can begin meanwhile; it refuses at once if
# the lock is held (by a demo start, a Maven run or a test stack), and releases it at the end only if it still owns
# it. A demo start that is still starting (no PID file, no port yet) holds the lock, so it is refused too.
#
# Refuses unless:
#   - no inherited variable could point Docker or Compose elsewhere (COMPOSE_*, DOCKER_HOST, DOCKER_CONTEXT; names
#     printed, never values);
#   - the project and the volume are named explicitly and are exactly the rehearsal ones (any other name, the dev
#     project nphrl-labplatform and the dev volume nphrl-labplatform_pgdata included, is refused);
#   - backend/compose.demo.yaml still declares that project name, and the repo-root .env passes the strict secret
#     rules (lib.sh, check_demo_secrets); Compose gets only POSTGRES_PASSWORD, through its environment, and an empty
#     --env-file, never the .env itself;
#   - the lock can be taken now;
#   - no demo backend is running: nothing listens on port 8080, and .reviews/tmp/demo-backend.pid does not name a
#     live java.exe;
#   - the volume, if it exists, carries Compose's labels for that project and volume, and every container that
#     uses it belongs to that project; a volume that cannot be inspected is refused, never taken for absent;
#   - (recreate only) it runs in a terminal and the volume name is typed again at the prompt. A run without a
#     terminal (a script, an agent) is refused before anything is deleted. After the prompt every check above is
#     made again, immediately before the first command that changes anything.
#
# What the recreate does: stops and removes the project's postgres container (`compose rm --stop --force postgres`,
# never `down`), removes exactly that one volume, then `compose create postgres`, which creates the volume again,
# empty, with its Compose labels, without starting anything. bash -p demo/start.sh (or `compose up -d`) starts it later.
# Run it from Git Bash; the working directory does not matter.
#
# If a recreate was interrupted (window closed, laptop crash), the lock can stay behind with kind=recreate. Nothing
# clears it automatically. To recover, by hand, from the repo root of the main checkout:
#   1. cat .reviews/tmp/maven.lock.1/demo-start.owner
#      kind=recreate; script_pid= and script_started= name the recreate's Git Bash process (for information).
#   2. Make sure the recreate and its Docker commands have stopped:
#      MSYS_NO_PATHCONV=1 tasklist /FI "PID eq <script_pid>"   shows no bash.exe with that PID (if one is listed,
#        compare its start time in `ps -W` with script_started; the same start time means it is still running:
#        wait or close its window);
#      ps -W | grep -iE 'docker(-compose)?(\.exe)?$'   shows no docker command started since script_started (the
#        Docker Desktop service processes are fine).
#   3. Only then clear the lock: rm .reviews/tmp/maven.lock.1/demo-start.owner && rmdir .reviews/tmp/maven.lock.1
#      (if .reviews/tmp/maven.lock.1.transfer exists too and no demo script runs: rmdir it as well).
#   4. Inspect the rehearsal volume: docker volume inspect nphrl-labplatform-rehearsal_rehearsal-pgdata
#      (it may be absent, or present and empty, depending on where the recreate stopped), then run
#      bash -p demo/recreate-volume.sh nphrl-labplatform-rehearsal nphrl-labplatform-rehearsal_rehearsal-pgdata --check
#      and retry the recreate if the volume should be recreated.
# Privileged mode first (plan S3.7 review, final check). Run it as:  bash -p demo/recreate-volume.sh ...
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

usage="usage: bash -p $DEMO_SCRIPT <project> <volume> [--check]  (project $REHEARSAL_PROJECT, volume $REHEARSAL_VOLUME)"
[ $# -eq 2 ] || [ $# -eq 3 ] || demo_fail "$usage"
PROJECT="$1"
VOLUME="$2"
MODE="${3:-recreate}"
case "$MODE" in
  --check) MODE=check ;;
  recreate) ;;
  *) demo_fail "unknown option '$MODE'. $usage" ;;
esac

require_rehearsal_project "$PROJECT"
[ "$VOLUME" != "$DEV_VOLUME" ] || demo_fail "'$VOLUME' is the dev database's volume; it is never recreated."
[ "$VOLUME" = "$REHEARSAL_VOLUME" ] || demo_fail "volume '$VOLUME' is not the rehearsal volume $REHEARSAL_VOLUME."
[ -f "$DEMO_ENV_FILE" ] || demo_fail "the repo-root .env is missing (Docker needs POSTGRES_PASSWORD to read compose.demo.yaml)."
check_demo_secrets "$DEMO_ENV_FILE"
docker info >/dev/null 2>&1 || demo_fail "Docker is not running (start Docker Desktop)."

# The shared lock, from here to the end.
STATE="$(demo_state_dir)"
LOCK="$STATE/maven.lock.1"
TOKEN="$(new_token)"
[ "${#TOKEN}" -eq 32 ] || demo_fail "could not draw a token."
mkdir -p "$STATE"
transfer_in_progress "$LOCK" \
  && demo_fail "the lock's owner is being changed by a demo script just now (or such a change was interrupted: see demo/start.sh's header)."
if ! take_free_lock "$LOCK"; then
  if [ "$(state_value "$LOCK/demo-start.owner" kind)" = demo-start ]; then
    demo_fail "a demo start holds the lock (its backend may still be starting); stop it first."
  fi
  demo_fail "the one-heavy-job lock is held by another job; try again when it is released (if a recreate was interrupted, see the header)."
fi
if ! write_owner "$LOCK" "$TOKEN" recreate; then
  rmdir "$LOCK" 2>/dev/null
  demo_fail "could not write the lock's owner file."
fi
trap 'release_owned_lock "$LOCK" "$TOKEN" || demo_info "the lock was NOT released (see the header)."' EXIT

# Every check that a recreate depends on; run before the prompt and again immediately before the first change.
CREATED=""
check_everything() {
  local pid labels name owner users
  owns_lock "$LOCK" "$TOKEN" || demo_fail "this run no longer owns the lock."
  if port_listening "$DEMO_PORT"; then
    demo_fail "something listens on port $DEMO_PORT; stop the backend first."
  fi
  if [ -f "$STATE/demo-backend.pid" ]; then
    pid="$(tr -d '\r\n ' <"$STATE/demo-backend.pid")"
    if java_pid_alive "$pid"; then
      demo_fail "the demo backend (PID $pid, a live java.exe) is still running; stop it first."
    fi
  fi
  CREATED="$(volume_created_at "$VOLUME")"
  [ "$CREATED" != error ] || demo_fail "volume $VOLUME could not be inspected (Docker did not answer); nothing was changed."
  [ "$CREATED" != absent ] || return 0
  labels="$(docker volume inspect --format \
    '{{ index .Labels "com.docker.compose.project" }} {{ index .Labels "com.docker.compose.volume" }}' "$VOLUME" \
    | tr -d '\r')" || demo_fail "volume $VOLUME's labels could not be read; nothing was changed."
  [ "$labels" = "$PROJECT $REHEARSAL_VOLUME_KEY" ] \
    || demo_fail "volume $VOLUME does not carry Compose's labels for project $PROJECT (found '$labels')."
  # Read first, with its status: a failing docker ps must not look like "no container uses it".
  # In `docker ps` a container's .Labels is one string, not a map, so the label is read with .Label (found on the
  # first real run, 30 Nov 2026: `index .Labels` failed there, and the script refused and changed nothing).
  users="$(docker ps -a --filter "volume=$VOLUME" \
    --format '{{.Names}} {{.Label "com.docker.compose.project"}}' | tr -d '\r')" \
    || demo_fail "the containers using $VOLUME could not be listed; nothing was changed."
  while read -r name owner; do
    [ -n "$name" ] || continue
    [ "$owner" = "$PROJECT" ] || demo_fail "container $name (project '${owner:-none}') uses $VOLUME; refusing."
  done <<<"$users"
}
check_everything

if [ "$MODE" = check ]; then
  demo_info "check only: every guard passed; nothing was changed."
  if [ "$CREATED" = absent ]; then
    demo_info "volume $VOLUME does not exist; a recreate would create it empty."
  else
    demo_info "volume $VOLUME exists (created $CREATED); a recreate would stop and remove the project's postgres"
    demo_info "container, remove this volume and create it again, empty."
  fi
  exit 0
fi

# A person at a terminal confirms by typing the volume name. Nothing has been changed before this point.
[ -t 0 ] && [ -t 1 ] || demo_fail "a recreate runs only in a terminal, by a person (use --check from scripts)."
[ "$DEMO_TEST" != 1 ] || demo_fail "test mode (DEMO_TEST=1) never recreates; nothing was changed."
printf '%s' "This deletes the rehearsal/demo database. Type the volume name to go on: "
read -r typed
[ "$typed" = "$VOLUME" ] || demo_fail "the typed name does not match; nothing was changed."

check_everything
demo_info "stopping and removing the project's postgres container (rm --stop --force; never down)..."
rehearsal_compose rm --stop --force postgres || demo_fail "docker compose rm failed; the volume was not removed."
if [ "$(volume_created_at "$VOLUME")" != absent ]; then
  demo_info "removing volume $VOLUME..."
  docker volume rm "$VOLUME" >/dev/null || demo_fail "docker volume rm failed; check the volume by hand (see the header)."
fi
demo_info "creating the volume again, empty (compose create; nothing is started)..."
rehearsal_compose create postgres || demo_fail "docker compose create failed; the volume may be absent (see the header)."
AFTER="$(volume_created_at "$VOLUME")"
case "$AFTER" in absent | error) demo_fail "the volume was not created again; run 'docker compose ... up -d' and check." ;; esac
demo_info "done: $VOLUME recreated empty (created $AFTER). The dev database was not touched."
else
  DEMO_REFUSED=()
  [[ -z ${DEMO_REFUSED[0]?refusing: run it in privileged mode: bash -p demo/recreate-volume.sh ...} ]]
  [[ refused == run ]]
fi

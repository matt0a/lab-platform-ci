#!/bin/bash -p
# Sentinel check (plan S3.7): proves that a sentinel record in the dev database survives a rehearsal reset.
#
#   bash -p demo/sentinel.sh plant    the dev database must be running (docker compose --env-file .env -f
#                             backend/compose.yaml up -d), and the rehearsal volume must exist (it is the baseline:
#                             create it first with `docker compose --env-file .env -p nphrl-labplatform-rehearsal
#                             -f backend/compose.demo.yaml create postgres` if it does not). Writes one row with a
#                             random token into the dev database (schema rehearsal_sentinel, table sentinel; no
#                             application table is touched) and notes the token and both volumes' creation times in
#                             .reviews/tmp/rehearsal-sentinel.<project>.state
#   (then Matthias recreates the rehearsal volume: bash -p demo/recreate-volume.sh, see that script)
#   bash -p demo/sentinel.sh verify   passes only if (1) the rehearsal volume that existed at the plant was replaced (it
#                             exists now with another creation time; a volume that merely appeared does not count),
#                             (2) the dev volume is the same volume (its creation time did not change) and (3) the
#                             token row is still in the dev database. Exit 0 on a pass, 1 otherwise.
# A volume that cannot be inspected (Docker not answering) is an error, never taken for "absent".
#
# Preconditions of plan S3.7: until verify has passed, nothing of the demo-setup checks may run.
#
# Removing the sentinel afterwards (for the owner, by hand; it deletes only the sentinel schema, nothing else):
#   docker compose --env-file .env -f backend/compose.yaml exec -T postgres \
#     psql -U labplatform -d labplatform -c "DROP SCHEMA rehearsal_sentinel CASCADE;"
#
# Tests only (DEMO_TEST=1, lib.sh): SENTINEL_DEV_PROJECT must name a throwaway Compose project (never the dev or the
# rehearsal project), with SENTINEL_DEV_COMPOSE_FILE its compose file and SENTINEL_ENV_FILE its fake env file, and
# DEMO_TEST_REHEARSAL_VOLUME a throwaway volume standing in for the rehearsal volume. Without them test mode
# refuses before any SQL. Outside test mode these overrides are refused (lib.sh). The script only ever adds the
# sentinel; it deletes nothing.
# Privileged mode first (plan S3.7 review, final check). Run it as:  bash -p demo/sentinel.sh ...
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

[ $# -eq 1 ] || demo_fail "usage: bash -p $DEMO_SCRIPT plant|verify"
ACTION="$1"
case "$ACTION" in plant | verify) ;; *) demo_fail "usage: bash -p $DEMO_SCRIPT plant|verify" ;; esac

if [ "$DEMO_TEST" = 1 ]; then
  [ -n "${SENTINEL_DEV_PROJECT:-}" ] && [ -n "${SENTINEL_DEV_COMPOSE_FILE:-}" ] && [ -n "${SENTINEL_ENV_FILE:-}" ] \
    && [ -n "${DEMO_TEST_REHEARSAL_VOLUME:-}" ] \
    || demo_fail "test mode needs SENTINEL_DEV_PROJECT, SENTINEL_DEV_COMPOSE_FILE, SENTINEL_ENV_FILE and DEMO_TEST_REHEARSAL_VOLUME (throwaways)."
  SENT_PROJECT="$SENTINEL_DEV_PROJECT"
  SENT_COMPOSE="$SENTINEL_DEV_COMPOSE_FILE"
  SENT_ENV="$SENTINEL_ENV_FILE"
  REH_VOLUME="$DEMO_TEST_REHEARSAL_VOLUME"
  case "$SENT_PROJECT" in
    "$DEV_PROJECT" | "$REHEARSAL_PROJECT") demo_fail "test mode never plants into '$SENT_PROJECT'." ;;
  esac
  case "$REH_VOLUME" in
    "$DEV_VOLUME" | "$REHEARSAL_VOLUME") demo_fail "test mode never uses '$REH_VOLUME' as its stand-in volume." ;;
  esac
  for compose in "$DEV_COMPOSE" "$REHEARSAL_COMPOSE"; do
    [ ! -f "$SENT_COMPOSE" ] || [ "$(cd "$(dirname "$SENT_COMPOSE")" && pwd -P)/$(basename "$SENT_COMPOSE")" != "$(cd "$(dirname "$compose")" && pwd -P)/$(basename "$compose")" ] \
      || demo_fail "test mode never uses $(basename "$compose")."
  done
else
  SENT_PROJECT="$DEV_PROJECT"
  SENT_COMPOSE="$DEV_COMPOSE"
  SENT_ENV="$DEMO_ENV_FILE"
  REH_VOLUME="$REHEARSAL_VOLUME"
fi
SENT_VOLUME="${SENT_PROJECT}_pgdata"

case "$SENT_PROJECT" in
  '' | *[!a-z0-9_-]*) demo_fail "the dev project name '$SENT_PROJECT' is not a Compose project name." ;;
esac
[ -f "$SENT_COMPOSE" ] || demo_fail "compose file $SENT_COMPOSE is missing."
[ -f "$SENT_ENV" ] || demo_fail "env file $SENT_ENV is missing (Docker needs POSTGRES_PASSWORD from it)."
check_demo_secrets "$SENT_ENV"
EMPTY_ENV="$(demo_empty_env_file)" || demo_fail "could not create the empty env file."
docker info >/dev/null 2>&1 || demo_fail "Docker is not running (start Docker Desktop)."

STATE_FILE="$(demo_state_dir)/rehearsal-sentinel.$SENT_PROJECT.state"

# Compose reads no env file (an empty --env-file); POSTGRES_PASSWORD, which compose.yaml interpolates, comes only
# through this command's environment, read from the checked env file into a local variable. psql runs inside the container (local socket).
dev_sql() {
  local pg
  pg="$(secret_value "$SENT_ENV" POSTGRES_PASSWORD)" || demo_fail "POSTGRES_PASSWORD could not be read from the env file."
  POSTGRES_PASSWORD="$pg" docker compose --env-file "$EMPTY_ENV" -p "$SENT_PROJECT" -f "$SENT_COMPOSE" \
    exec -T postgres psql -U labplatform -d labplatform -At -v ON_ERROR_STOP=1 -c "$1" | tr -d '\r'
}

[ -n "$(docker ps -q --filter "label=com.docker.compose.project=$SENT_PROJECT" \
  --filter 'label=com.docker.compose.service=postgres')" ] \
  || demo_fail "the dev database (project $SENT_PROJECT) is not running; start it with: docker compose --env-file .env -f backend/compose.yaml up -d"

DEV_CREATED="$(volume_created_at "$SENT_VOLUME")"
[ "$DEV_CREATED" != error ] || demo_fail "the dev volume $SENT_VOLUME could not be inspected; nothing was done."
[ "$DEV_CREATED" != absent ] || demo_fail "the dev volume $SENT_VOLUME does not exist."
REH_CREATED="$(volume_created_at "$REH_VOLUME")"
[ "$REH_CREATED" != error ] || demo_fail "the rehearsal volume $REH_VOLUME could not be inspected; nothing was done."

if [ "$ACTION" = plant ]; then
  [ "$REH_CREATED" != absent ] \
    || demo_fail "the rehearsal volume $REH_VOLUME does not exist yet; create it first (see the header), so that a later reset can be told from its first creation."
  TOKEN="$(new_token)"
  [ "${#TOKEN}" -eq 32 ] || demo_fail "could not draw a random token."
  dev_sql "CREATE SCHEMA IF NOT EXISTS rehearsal_sentinel;
    COMMENT ON SCHEMA rehearsal_sentinel IS 'Plan S3.7 sentinel check: rows here prove the dev database survives a rehearsal reset. Not used by the application.';
    CREATE TABLE IF NOT EXISTS rehearsal_sentinel.sentinel (token text PRIMARY KEY, planted_at timestamptz NOT NULL DEFAULT now());
    INSERT INTO rehearsal_sentinel.sentinel (token) VALUES ('$TOKEN');" >/dev/null \
    || demo_fail "the sentinel could not be written into the dev database."
  mkdir -p "$(dirname "$STATE_FILE")" && {
    echo "token=$TOKEN"
    echo "dev_volume_created=$DEV_CREATED"
    echo "rehearsal_volume_created=$REH_CREATED"
  } >"$STATE_FILE" && [ "$(state_value "$STATE_FILE" token)" = "$TOKEN" ] \
    || demo_fail "the sentinel was planted but its state file could not be written; plant again."
  demo_info "planted a sentinel in the dev database (project $SENT_PROJECT, volume created $DEV_CREATED)."
  demo_info "rehearsal volume $REH_VOLUME: created $REH_CREATED. Now recreate it (bash -p demo/recreate-volume.sh $REHEARSAL_PROJECT $REHEARSAL_VOLUME), then run: bash -p $DEMO_SCRIPT verify"
  exit 0
fi

[ -f "$STATE_FILE" ] || demo_fail "no planted sentinel for project $SENT_PROJECT; run 'bash -p $DEMO_SCRIPT plant' first."
TOKEN="$(state_value "$STATE_FILE" token)"
PLANTED_DEV="$(state_value "$STATE_FILE" dev_volume_created)"
PLANTED_REH="$(state_value "$STATE_FILE" rehearsal_volume_created)"
case "$TOKEN" in '' | *[!0-9a-f]*) demo_fail "the state file holds no valid token." ;; esac
case "$PLANTED_REH" in
  '' | absent | error) demo_fail "the plant recorded no existing rehearsal volume as its baseline; plant again." ;;
esac

ok=1
if [ "$REH_CREATED" != absent ] && [ "$REH_CREATED" != "$PLANTED_REH" ]; then
  echo "PASS rehearsal volume replaced since the plant ($PLANTED_REH -> $REH_CREATED)"
else
  echo "FAIL no rehearsal reset since the plant (rehearsal volume: $PLANTED_REH -> $REH_CREATED)"
  ok=0
fi
if [ "$DEV_CREATED" = "$PLANTED_DEV" ]; then
  echo "PASS dev volume $SENT_VOLUME unchanged (created $DEV_CREATED)"
else
  echo "FAIL dev volume $SENT_VOLUME changed ($PLANTED_DEV -> $DEV_CREATED)"
  ok=0
fi
found="$(dev_sql "SELECT count(*) FROM rehearsal_sentinel.sentinel WHERE token = '$TOKEN'" 2>/dev/null || echo error)"
if [ "$found" = 1 ]; then
  echo "PASS sentinel row still in the dev database"
else
  echo "FAIL sentinel row not found in the dev database ($found)"
  ok=0
fi
if [ "$ok" = 1 ]; then
  demo_info "sentinel check passed: the dev database survived a rehearsal reset."
  exit 0
fi
demo_info "sentinel check NOT passed."
exit 1
else
  DEMO_REFUSED=()
  [[ -z ${DEMO_REFUSED[0]?refusing: run it in privileged mode: bash -p demo/sentinel.sh ...} ]]
  [[ refused == run ]]
fi

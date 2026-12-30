#!/bin/bash -p
# Demo start (plan S3.7, D109, D111): one command, run by Matthias, starts the backend in the demo profile on the
# rehearsal Compose project (backend/compose.demo.yaml). Checks, rehearsals, department visits and the demo all start
# this way, and so does check 2's seed-off preparation start.
#
#   bash -p demo/start.sh YYYY-MM-DD    the seed on, with that anchor: a real calendar date, not after today (this laptop
#                               keeps Guyana time, so plain `date` gives the Guyana day)
#   bash -p demo/start.sh --no-seed     check 2, step (1) only: exactly the same start, guards and pins, without the seed
#                               flag and anchor (the migrations run; nothing is seeded)
# Anything else is refused. It runs the JVM in the working folder .reviews/tmp/demo-run.<token>/app of a fresh,
# private run folder:
#   java -cp "<backend/target/classes>;<target/demo-classpath.txt>" gy.gov.moh.nphrl.labplatform.LabPlatformApplication \
#     --spring.profiles.active=demo [--labplatform.seed.enabled=true --labplatform.seed.anchor=<anchor>] \
#     --spring.config.location=classpath:/ --LABPLATFORM_SECRETS_DIR=<run folder>/secrets/ \
#     --spring.docker.compose.enabled=true --spring.docker.compose.file=<absolute path of backend/compose.demo.yaml> \
#     --spring.docker.compose.host=127.0.0.1 \
#     --spring.docker.compose.arguments[0]=--env-file --spring.docker.compose.arguments[1]=<run folder>/compose.env \
#     --spring.docker.compose.arguments[2]=--project-name \
#     --spring.docker.compose.arguments[3]=nphrl-labplatform-rehearsal
# No labplatform.assistant setting (D110). Start the frontend preview separately. Stop with Ctrl-C in this window.
#
# The secrets (plan S3.7 review, round 3 and the confirm round; details in lib.sh, "The secrets"). No secret is in
# any process environment or argument list, and none is printed or logged:
#   - The script checks the repo-root .env under strict rules (lib.sh, check_demo_secrets: exactly JWT_SECRET,
#     SEED_USER_PASSWORD and POSTGRES_PASSWORD as NAME=value lines; comments with '#'; CRLF allowed; a bare CR, a BOM,
#     a duplicate, an empty value, a trailing backslash, a character outside printable ASCII, or a single quote in
#     POSTGRES_PASSWORD refused). No Spring loader or Compose reader ever reads that file in a demo start.
#   - Into the fresh run folder it writes <run>/.env (JWT_SECRET and SEED_USER_PASSWORD only, escaped for Spring's
#     properties loader) and <run>/compose.env (POSTGRES_PASSWORD only, single-quoted for Compose). The JVM runs in
#     <run>/app, so application-demo.yaml's optional:file:../.env[.properties] import finds <run>/.env and no profile
#     variant (the folder is new; nothing else is in it). (Shown on a throwaway: from backend/, a fake ../.env and
#     ../.env-demo carrying a logging pattern were imported; from a fresh run folder only the run's own file was.)
#   - Compose, which Spring Boot runs as a child of the JVM with the JVM's whole environment (ProcessRunner), gets
#     --env-file <run>/compose.env. The JVM's environment holds none of the three secrets, so Docker never sees the
#     application secrets, and the version probe and the build see none either. The application needs no
#     POSTGRES_PASSWORD: the Compose service connection reads it from the container (PostgresEnvironment).
#   - Both files are removed when the start ends (checked; a failure is reported). A crash of this script can leave
#     them in the gitignored .reviews/tmp/demo-run.<token>/ folder: the next demo start removes them first (checked,
#     failing closed) and says so; or remove them by hand.
#   - The caller's environment may not carry JWT_SECRET, SEED_USER_PASSWORD or POSTGRES_PASSWORD (any letter case),
#     nor any of the scripts' own variable names (lib.sh, the inherited-environment guard).
#   - spring.config.location=classpath:/ keeps out stray application*.yaml files; the packaged files still load.
#   - LABPLATFORM_SECRETS_DIR=<run folder>/secrets/ (plan M2.1, deferred item 21): application.yaml imports
#     optional:configtree:${LABPLATFORM_SECRETS_DIR:/run/secrets/}, a folder in which each file is one setting. Without
#     this pin a demo start would read \run\secrets\ on the current drive if such a folder existed (the variable cannot
#     come from the environment: LABPLATFORM_* names are refused). A command-line argument outranks every other source,
#     so the JVM reads only the run's own secrets folder, which the script creates empty and checks empty again just
#     before the JVM starts; it is removed with the run folder.
#
# Where the application connects (command-line arguments outrank every other property source):
#   - Compose is pinned on (enabled, absolute file, project via --project-name, host 127.0.0.1). Spring Boot 4.1.4
#     then registers a JdbcConnectionDetails for the rehearsal postgres service (spring-boot-jdbc,
#     PostgresJdbcDockerComposeConnectionDetailsFactory) and a FlywayConnectionDetails adapted from it
#     (spring-boot-flyway, JdbcAdaptingFlywayConnectionDetailsFactory). The property-based beans
#     (PropertiesJdbcConnectionDetails, PropertiesFlywayConnectionDetails) are @ConditionalOnMissingBean of those
#     types, so spring.datasource.url/username/password and spring.flyway.url/user/password are not used at all;
#     Flyway takes its JDBC URL from the FlywayConnectionDetails (FlywayConfiguration.getMigrationDataSource).
#   - The pool's own properties are covered too: spring.datasource.hikari.* is bound onto the pool after it is built
#     (DataSourceConfiguration.Hikari), but when the details are not property-based,
#     HikariJdbcConnectionDetailsBeanPostProcessor (via JdbcConnectionDetailsBeanPostProcessor) then sets the
#     pool's JDBC URL, username, password and driver from the Compose details again. There is no R2DBC.
#     (Read from the 4.1.2 jars' bytecode; throwaway starts with bogus spring.datasource.url, spring.flyway.url and
#     spring.datasource.hikari.jdbc-url connected to the Compose database regardless. Reread in the 4.1.4 sources,
#     plan Amendment 24: every class named here is unchanged apart from its licence header, except
#     PostgresJdbcDockerComposeConnectionDetailsFactory, which now URL-encodes the database name; the demo's name is
#     plain, and which details win is unchanged.)
#   - Not pinnable on the command line without breaking the pool: spring.datasource.hikari.data-source-class-name.
#     It cannot come from the environment (SPRING_* refused), an env file (never imported), stray files
#     (spring.config.location) or the packaged yaml (none sets it; ProfileConfigFilesTest), so it stays unset.
#
# Why java and not `./mvnw spring-boot:run`: the pom pins the plugin's profile to dev (<profiles>dev</profiles>), so
# -Dspring-boot.run.profiles=demo would be ignored and the dev database would start. The JVM is started directly
# from a classpath prepared in advance (runtime scope, without spring-boot-devtools, so there is no restart
# classloader and no LiveReload port). If the preparation marker target/demo-classpath.ok is missing, or any file
# under backend/src/main (or backend/pom.xml) is newer than it (or that cannot be checked), this script first runs,
# in backend/ and under the lock (log in .reviews/tmp/demo-build.log):
#   ./mvnw -B -ntp -q compile dependency:build-classpath -DincludeScope=runtime \
#     -DexcludeArtifactIds=spring-boot-devtools -Dmdep.outputFile=target/demo-classpath.txt
# and touches the marker when it succeeds. Run it the day before (the plan's "compile the backend" step) so that
# nothing compiles on the demo morning; on an unchanged checkout nothing is compiled.
#
# Refused before anything runs:
#   - any inherited variable that could redirect the start-up or Docker (names matching
#     ^(SPRING|SERVER|MANAGEMENT|LOGGING|LABPLATFORM|FLYWAY|HIBERNATE)[._], ^COMPOSE_, DOCKER_HOST, DOCKER_CONTEXT),
#     or carrying one of the three secret names, in any case; only the names are printed, never the values;
#   - E2E_ALLOW_REAL_FACILITY_WRITES set, even empty (check 6, D88);
#   - a missing or non-conforming repo-root .env (the rules above); Docker not running; a Java other than 21; port
#     8080 held.
# JAVA_TOOL_OPTIONS, JDK_JAVA_OPTIONS, _JAVA_OPTIONS, JAVA_OPTS, MAVEN_OPTS, MAVEN_ARGS and MAVEN_CONFIG are removed
# from the environment of every java and Maven run (the version probe and the build included), and MAVEN_SKIP_RC=1.
#
# Files, in the main checkout's .reviews/tmp (gitignored):
#   demo-backend.log       this run's backend log; its first line is "demo start run <token> anchor <anchor>" (or
#                          "... no-seed"); the previous log is kept as demo-backend.previous.log; no patient
#                          identifier and no secret
#   demo-backend.pid       the backend JVM's PID, from its "Starting ... with PID n" line (plan S3.7, item 2)
#   demo-backend.run       token=, pid= and identity= (start time and image from `ps -W`) of this run's JVM, which
#                          demo/check2-watcher.sh checks before it kills anything
#   demo-run.<token>/app   the JVM's empty working folder (removed when the run ends, if still empty)
#   demo-run.<token>/secrets  the run's empty secrets directory (LABPLATFORM_SECRETS_DIR; removed with the run folder)
#   empty.env              the empty file given to Compose as --env-file
#   maven.lock.1           the one-heavy-job lock, held from the start until the backend is stopped;
#                          maven.lock.1/demo-start.owner names this invocation's token (and, for information, the
#                          script's PID and start time)
#   maven.lock.1.transfer  present only while a takeover or a release is changing the lock's owner (lib.sh)
#
# The lock (plan S3.7, "If something fails", item 2):
#   - free: taken (mkdir decides); stale PID and run files are removed (and checked gone) before the owner file is
#     published.
#   - held, and this is a stopped demo start's lock (its owner file says kind=demo-start, demo-backend.pid names a
#     process that is not a live java.exe, nothing listens on port 8080, and no transfer is in progress): taken
#     over under the transfer mutex (lib.sh, take_over_lock): everything is checked again, the stopped run's PID and
#     run files are removed and checked gone, and only then is this run's owner file published; if the clean-up
#     fails, the old owner file stays and nothing is started.
#   - otherwise refused: another job holds it, or the recorded backend is still alive, or port 8080 is held.
#     "Alive": tasklist's output for that PID and image java.exe has a line that starts with "java.exe","<pid>".
# The lock is released only by the invocation that owns it, under the transfer mutex, and only once its state files
# are gone: on Ctrl-C once the JVM has ended, or when the JVM never started. If the backend ends without Ctrl-C
# (killed or crashed), the lock and the PID file are kept for the relaunch to take over; the message says how to
# release them by hand. A leftover maven.lock.1.transfer (a script killed while changing the owner) makes every
# takeover and release refuse; once no demo script runs, remove it by hand: rmdir .reviews/tmp/maven.lock.1.transfer
#
# DEMO_START_DRY_RUN=1 runs every check and prints the lock decision and the command, then exits without taking the
# lock, compiling or starting anything. Test mode (DEMO_TEST=1, lib.sh) is a dry run too, unless DEMO_TEST_LAUNCHER
# and DEMO_TEST_BUILDER replace java and Maven (and DEMO_TEST_BACKEND the backend folder); then the lock logic runs
# for real in the scratch state folder (demo/tests/run-demo-script-tests.sh).
# Privileged mode first (plan S3.7 review, final check). Run it as:  bash -p demo/start.sh ...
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

refuse_redirecting_env app
[ -z "${E2E_ALLOW_REAL_FACILITY_WRITES+set}" ] \
  || demo_fail "E2E_ALLOW_REAL_FACILITY_WRITES is set in this shell (check 6, D88); unset it and check the Windows environment."
build_clean_env

DRY_RUN="${DEMO_START_DRY_RUN:-}"
case "$DRY_RUN" in '' | 1) ;; *) demo_fail "DEMO_START_DRY_RUN must be 1 or unset." ;; esac
STATE="$(demo_state_dir)"
PORT="$DEMO_PORT"
BACKEND="$DEMO_ROOT/backend"
LAUNCHER=""
BUILDER=""
if [ "$DEMO_TEST" = 1 ]; then
  PORT="${DEMO_START_PORT:-$PORT}"
  if [ -n "${DEMO_TEST_LAUNCHER:-}" ]; then
    [ -n "${DEMO_TEST_BUILDER:-}" ] && [ -n "${DEMO_TEST_BACKEND:-}" ] \
      || demo_fail "DEMO_TEST_LAUNCHER needs DEMO_TEST_BUILDER and DEMO_TEST_BACKEND too."
    LAUNCHER="$DEMO_TEST_LAUNCHER"
    BUILDER="$DEMO_TEST_BUILDER"
    BACKEND="$DEMO_TEST_BACKEND"
  else
    DRY_RUN=1
  fi
fi

# The one argument: an anchor (YYYY-MM-DD, a real date, not after today), or --no-seed.
usage="usage: bash -p $DEMO_SCRIPT YYYY-MM-DD (the seed anchor, not after today) | bash -p $DEMO_SCRIPT --no-seed (check 2, step 1)"
[ $# -eq 1 ] || demo_fail "$usage"
if [ "$1" = --no-seed ]; then
  ANCHOR=""
  RUN_LABEL="no-seed"
  RELAUNCH="bash -p $DEMO_SCRIPT --no-seed"
else
  ANCHOR="$1"
  [[ "$ANCHOR" =~ ^[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || demo_fail "the anchor '$ANCHOR' is not a YYYY-MM-DD date. $usage"
  [ "$(date -d "$ANCHOR" +%F 2>/dev/null || true)" = "$ANCHOR" ] || demo_fail "the anchor '$ANCHOR' is not a calendar date."
  TODAY="$(date +%F)"
  [[ ! "$ANCHOR" > "$TODAY" ]] || demo_fail "the anchor $ANCHOR is after today ($TODAY); the seed refuses a future anchor."
  RUN_LABEL="anchor $ANCHOR"
  RELAUNCH="bash -p $DEMO_SCRIPT $ANCHOR"
fi

[ -f "$DEMO_ENV_FILE" ] || demo_fail "the repo-root .env is missing (see env.example)."
check_demo_secrets "$DEMO_ENV_FILE"
[ -f "$REHEARSAL_COMPOSE" ] && [ "$(compose_demo_name)" = "$REHEARSAL_PROJECT" ] \
  || demo_fail "backend/compose.demo.yaml is missing or does not declare 'name: $REHEARSAL_PROJECT'."
JAVA="java"
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then JAVA="$JAVA_HOME/bin/java"; fi
"${CLEAN_ENV[@]}" "$JAVA" -version 2>&1 | grep -q 'version "21' || demo_fail "Java 21 is needed ($JAVA; set JAVA_HOME)."
docker info >/dev/null 2>&1 || demo_fail "Docker is not running (start Docker Desktop and wait until it is ready)."

LOCK="$STATE/maven.lock.1"
OWNER="$LOCK/demo-start.owner"
PIDFILE="$STATE/demo-backend.pid"
RUNFILE="$STATE/demo-backend.run"
LOG="$STATE/demo-backend.log"
CLASSPATH_FILE="target/demo-classpath.txt"
MARKER="target/demo-classpath.ok"
COMPOSE_W="$(cygpath -w "$REHEARSAL_COMPOSE")" || demo_fail "could not resolve the compose file's path."

if port_listening "$PORT"; then
  demo_fail "something already listens on port $PORT (a backend still running?)."
fi

# Inspect the lock: free, a stopped demo start's (take over), or refused.
OLD_PID=""
OLD_TOKEN=""
if transfer_in_progress "$LOCK"; then
  demo_fail "the lock's owner is being changed by another demo script just now (or such a change was interrupted: see the header); try again."
elif [ ! -d "$LOCK" ]; then
  LOCK_MODE=free
else
  [ "$(state_value "$OWNER" kind)" = demo-start ] \
    || demo_fail "the one-heavy-job lock $LOCK is held by another job (Maven, a test stack or a volume recreate); wait until it is released."
  OLD_TOKEN="$(state_value "$OWNER" token)"
  [ -f "$PIDFILE" ] \
    || demo_fail "a demo start holds the lock but recorded no backend PID (still starting?). If no demo start is running, release it by hand: rm \"$OWNER\" && rmdir \"$LOCK\""
  OLD_PID="$(tr -d '\r\n ' <"$PIDFILE")"
  if java_pid_alive "$OLD_PID"; then
    demo_fail "the recorded demo backend (PID $OLD_PID) is still a live java.exe; stop it first: MSYS_NO_PATHCONV=1 taskkill /F /PID $OLD_PID"
  fi
  LOCK_MODE=takeover
fi

# Is the preparation missing or older than the sources? If find cannot tell (an error), it is treated as stale.
needs_build() {
  local newer
  [ -d "$BACKEND/target/classes" ] && [ -f "$BACKEND/$CLASSPATH_FILE" ] && [ -f "$BACKEND/$MARKER" ] || return 0
  newer="$(find "$BACKEND/src/main" "$BACKEND/pom.xml" -newer "$BACKEND/$MARKER" -type f -print -quit 2>/dev/null)" || return 0
  [ -n "$newer" ]
}
BUILD=(./mvnw -B -ntp -q compile dependency:build-classpath -DincludeScope=runtime
  -DexcludeArtifactIds=spring-boot-devtools "-Dmdep.outputFile=$CLASSPATH_FILE")
[ -z "$BUILDER" ] || BUILD=("$BUILDER")
run_args() { # <the run's compose env file, Windows form> <the run's empty secrets directory, mixed form, ending in />
  RUN_ARGS=(gy.gov.moh.nphrl.labplatform.LabPlatformApplication --spring.profiles.active=demo)
  if [ -n "$ANCHOR" ]; then RUN_ARGS+=(--labplatform.seed.enabled=true "--labplatform.seed.anchor=$ANCHOR"); fi
  RUN_ARGS+=(--spring.config.location=classpath:/ "--LABPLATFORM_SECRETS_DIR=$2"
    --spring.docker.compose.enabled=true "--spring.docker.compose.file=$COMPOSE_W"
    --spring.docker.compose.host=127.0.0.1
    "--spring.docker.compose.arguments[0]=--env-file" "--spring.docker.compose.arguments[1]=$1"
    "--spring.docker.compose.arguments[2]=--project-name" "--spring.docker.compose.arguments[3]=$REHEARSAL_PROJECT")
}

if [ "$DRY_RUN" = 1 ]; then
  run_args "<run folder>/compose.env" "<run folder>/secrets/"
  case "$LOCK_MODE" in
    free) demo_info "dry run: the lock is free; it would be taken." ;;
    takeover) demo_info "dry run: the lock would be taken over from the stopped demo run (PID $OLD_PID is not a live java.exe; port $PORT is free)." ;;
  esac
  if needs_build; then demo_info "dry run: would first run in backend/: ${BUILD[*]}"; fi
  demo_info "dry run: would write the run's secret files and run in its working folder: $JAVA -cp \"<backend classes and classpath>\" ${RUN_ARGS[*]}"
  exit 0
fi

TOKEN="$(new_token)"
[ "${#TOKEN}" -eq 32 ] || demo_fail "could not draw a run token."
RUNDIR="$STATE/demo-run.$TOKEN"
INTERRUPTED=0
WATCHER=""
OWNED=0
BARE=0
LOG_OURS=0

# The run's secret files go once the JVM is gone (Spring Boot's own "docker compose stop" at shutdown still reads
# compose.env). Returns 2 while the JVM lives, 1 (with a warning) if a file could not be removed.
remove_run_secrets() {
  local p=""
  [ -d "$RUNDIR" ] || return 0
  if [ "$LOG_OURS" = 1 ]; then p="$(logged_backend_pid "$LOG" 2>/dev/null)"; fi
  if [ -n "$p" ] && java_pid_alive "$p"; then return 2; fi
  if ! remove_run_secret_files "$RUNDIR"; then
    demo_info "WARNING: the run's secret files could not be removed; remove $RUNDIR/.env and $RUNDIR/compose.env by hand."
    return 1
  fi
  return 0
}

finish() {
  local code=$? run_pid="" status=0 waited=0
  set +e
  trap - EXIT
  if [ -n "$WATCHER" ]; then kill "$WATCHER" 2>/dev/null; fi
  remove_run_secrets
  if [ "$BARE" = 1 ]; then
    # Taken with mkdir, no owner file published yet: nobody else can have it, so it is simply removed.
    rmdir "$LOCK" 2>/dev/null
    exit "$code"
  fi
  [ "$OWNED" = 1 ] || exit "$code"
  if ! owns_lock "$LOCK" "$TOKEN"; then
    demo_info "the lock is no longer this run's (another job holds it now); nothing was released."
    exit "$code"
  fi
  if [ "$LOG_OURS" = 1 ]; then
    if ! run_pid="$(logged_backend_pid "$LOG")"; then
      demo_info "the backend log cannot be read, so whether the JVM started is unknown; the lock is kept. See $LOG"
      exit 1
    fi
  fi
  if [ -z "$run_pid" ]; then
    if release_owned_lock "$LOCK" "$TOKEN" "$RUNFILE" "$PIDFILE"; then
      demo_info "the backend JVM never started; the lock is released. Logs: $LOG, $STATE/demo-build.log"
    else
      demo_info "the backend JVM never started; the lock was NOT released (taken over meanwhile, a state file could not be removed, or the transfer mutex stayed busy). Log: $LOG"
    fi
    exit "$code"
  fi
  # The PID file names this run's JVM, also if the background watcher had not written it yet; written only while this
  # run still owns the lock (a start that took it over meanwhile has its own state).
  demo_test_pause finish-before-record
  record_pid_if_owner "$LOCK" "$TOKEN" "$PIDFILE" "$run_pid" || status=$?
  case "$status" in
    0) ;;
    1)
      demo_info "the lock is no longer this run's (another start took it over); nothing was written or released."
      exit "$code"
      ;;
    *)
      demo_info "the PID file could not be written; the lock is kept. Backend PID $run_pid; see $LOG"
      exit 1
      ;;
  esac
  if [ "$INTERRUPTED" = 1 ]; then
    while java_pid_alive "$run_pid" && [ "$waited" -lt 30 ]; do
      sleep 1
      waited=$((waited + 1))
    done
    if java_pid_alive "$run_pid"; then
      demo_info "the backend JVM (PID $run_pid) is still running; the lock and its secret files are kept. Stop it with: MSYS_NO_PATHCONV=1 taskkill /F /PID $run_pid (the next demo start removes the files)"
      exit 1
    fi
    remove_run_secrets
    if release_owned_lock "$LOCK" "$TOKEN" "$RUNFILE" "$PIDFILE"; then
      demo_info "stopped; the lock and the PID file are released."
      exit 0
    fi
    demo_info "stopped, but the lock was NOT released (taken over meanwhile, a state file could not be removed, or the transfer mutex stayed busy)."
    exit 1
  fi
  demo_info "the backend (PID $run_pid) ended without Ctrl-C. The lock and the PID file are kept so that"
  demo_info "running '$RELAUNCH' again takes them over. If no relaunch follows, release them by hand:"
  demo_info "  rm \"$PIDFILE\" \"$RUNFILE\" \"$OWNER\" && rmdir \"$LOCK\""
  exit "$code"
}
trap finish EXIT
trap 'INTERRUPTED=1' INT

mkdir -p "$STATE"
if [ "$LOCK_MODE" = free ]; then
  take_free_lock "$LOCK" \
    || demo_fail "the lock $LOCK was taken by another job just now; try again later."
  BARE=1
  # Stale state goes (and is checked gone) before the owner file is published, so no other start can see this lock
  # with an old PID file.
  remove_files_checked "$RUNFILE" "$PIDFILE" \
    || demo_fail "a stale PID or run file could not be removed; nothing was started."
  demo_test_pause free-before-publish
  write_owner "$LOCK" "$TOKEN" demo-start || demo_fail "could not write the lock's owner file."
  BARE=0
  OWNED=1
else
  demo_test_pause before-takeover
  take_over_lock "$LOCK" "$TOKEN" demo-start "$OLD_TOKEN" "$OLD_PID" "$PIDFILE" "$RUNFILE" "$PORT" \
    || demo_fail "the lock changed since it was inspected (another start is taking it over or took it over, it was released, the stopped run changed, port $PORT is held now, or the stopped run's files could not be removed); nothing was changed."
  OWNED=1
  demo_info "took over the lock left by the stopped demo run (PID $OLD_PID is not a live java.exe; port $PORT is free)."
fi
if [ -f "$LOG" ]; then mv -f "$LOG" "$STATE/demo-backend.previous.log" || demo_fail "could not keep the previous log."; fi
echo "demo start run $TOKEN $RUN_LABEL" >"$LOG" || demo_fail "could not write $LOG."
LOG_OURS=1

cd "$BACKEND"
if needs_build; then
  demo_info "preparing the classpath (compile, no tests; log $STATE/demo-build.log)..."
  "${CLEAN_ENV[@]}" "${BUILD[@]}" >"$STATE/demo-build.log" 2>&1 || demo_fail "the build failed; see $STATE/demo-build.log"
  [ "$INTERRUPTED" = 0 ] || exit 130
  [ -f "$CLASSPATH_FILE" ] || demo_fail "the build wrote no $CLASSPATH_FILE; see $STATE/demo-build.log"
  touch "$MARKER" || demo_fail "could not touch $MARKER."
fi
CP="$(cygpath -w "$BACKEND/target/classes");$(tr -d '\r\n' <"$CLASSPATH_FILE")" || demo_fail "could not read the classpath."

# The JVM's working folder: fresh and empty, with a parent that holds nothing else, so the profile's
# optional:file:../.env[.properties] import and its profile variants find nothing.
# Leftovers of earlier runs that ended without clean-up (a crash of this script): their secret files go first,
# checked; if one cannot be removed, nothing is started. (This run holds the lock, and any earlier run's JVM is gone.)
for d in "$STATE"/demo-run.*; do
  [ -d "$d" ] || continue
  if [ -e "$d/.env" ] || [ -e "$d/compose.env" ]; then
    remove_run_secret_files "$d"       || demo_fail "the secret files left by an earlier run in $d could not be removed; remove them by hand; nothing was started."
    demo_info "removed the secret files left in $d by an earlier run that ended without clean-up."
  else
    rmdir "$d/app" "$d/secrets" "$d" 2>/dev/null || true
  fi
done
mkdir "$RUNDIR" "$RUNDIR/app" "$RUNDIR/secrets" || demo_fail "could not create the run folder $RUNDIR."
[ -z "$(ls -A "$RUNDIR/app")" ] && [ -z "$(ls -A "$RUNDIR/secrets")" ] && [ "$(ls -A "$RUNDIR" | tr '
' ' ')" = "app secrets " ] || demo_fail "the run folder $RUNDIR is not empty."
write_run_secret_files "$RUNDIR" "$DEMO_ENV_FILE" || demo_fail "could not write the run's secret files; nothing was started."
[ "$(ls -A "$RUNDIR" | tr '
' ' ')" = ".env app compose.env secrets " ] || demo_fail "the run folder $RUNDIR holds something unexpected."
RUN_COMPOSE_ENV_W="$(cygpath -w "$RUNDIR/compose.env")" || demo_fail "could not resolve the run's compose env file path."
# The secrets directory the JVM is pinned to (plan M2.1, deferred item 21): forward slashes and a trailing "/", as
# Spring Boot requires of a config tree location.
RUN_SECRETS_DIR_M="$(cygpath -m "$RUNDIR/secrets")/" || demo_fail "could not resolve the run's secrets directory path."
run_args "$RUN_COMPOSE_ENV_W" "$RUN_SECRETS_DIR_M"

# In the background: the JVM's PID from its own "Starting ... with PID" line into the PID and run files, the lines
# that the morning checks read, and the time from the JVM start until readiness is UP (check 1's limits).
watch_start() {
  set +e
  local started=$SECONDS pid="" identity seen_seed="" seen_rollups="" seen_backfill="" body
  while [ $((SECONDS - started)) -lt 900 ]; do
    if [ -z "$pid" ]; then
      pid="$(logged_backend_pid "$LOG")"
      if [ -n "$pid" ]; then
        identity="$(process_identity "$pid")"
        if printf 'token=%s\npid=%s\nidentity=%s\n' "$TOKEN" "$pid" "$identity" >"$RUNFILE.tmp" \
          && mv -f "$RUNFILE.tmp" "$RUNFILE" && echo "$pid" >"$PIDFILE"; then
          demo_info "backend JVM PID $pid (written to $PIDFILE)"
        else
          demo_info "warning: the PID or run file could not be written (backend PID $pid); the check-2 watcher will refuse this run."
        fi
      fi
    fi
    if [ -z "$seen_seed" ] && grep -q 'Synthetic seed complete' "$LOG"; then
      seen_seed=1
      demo_info "$(grep -oE 'Synthetic seed complete in [0-9]+ ms' "$LOG" | tail -n 1) (limit: under 60 s)"
    fi
    if [ -z "$seen_rollups" ] && grep -Eq 'Daily rollups ready: [0-9]+ keys built' "$LOG"; then
      seen_rollups=1
      demo_info "$(grep -oE 'Daily rollups ready: [0-9]+ keys built' "$LOG" | tail -n 1)"
    fi
    if [ -z "$seen_backfill" ] && grep -q 'QC backfill complete' "$LOG"; then
      seen_backfill=1
      demo_info "QC backfill complete"
    fi
    if [ -n "$pid" ]; then
      body="$(curl -s --max-time 3 "http://127.0.0.1:$PORT/actuator/health/readiness" 2>/dev/null)"
      if [[ "$body" == *'"status":"UP"'* ]]; then
        demo_info "readiness UP $((SECONDS - started)) s after the JVM start (limit: 300 s). Log: $LOG"
        return 0
      fi
    fi
    sleep 1
  done
  demo_info "readiness was not UP within 900 s; see $LOG"
}
watch_start &
WATCHER=$!

demo_info "starting the demo profile on project $REHEARSAL_PROJECT, $RUN_LABEL. Log: $LOG"
rc=0
# No secret in the JVM's environment or arguments: it reads <run>/.env through the profile's import, and Compose gets
# <run>/compose.env.
# The run's secrets directory is still empty: the JVM reads no setting from it.
[ -d "$RUNDIR/secrets" ] && [ -z "$(ls -A "$RUNDIR/secrets")" ] \
  || demo_fail "the run's secrets directory $RUNDIR/secrets is missing or not empty; nothing was started."
(
  cd "$RUNDIR/app" || exit 1
  if [ -n "$LAUNCHER" ]; then
    exec "${CLEAN_ENV[@]}" "$LAUNCHER" "${RUN_ARGS[@]}"
  fi
  exec "${CLEAN_ENV[@]}" "$JAVA" -cp "$CP" "${RUN_ARGS[@]}"
) >>"$LOG" 2>&1 || rc=$?
exit "$rc"
else
  DEMO_REFUSED=()
  [[ -z ${DEMO_REFUSED[0]?refusing: run it in privileged mode: bash -p demo/start.sh ...} ]]
  [[ refused == run ]]
fi

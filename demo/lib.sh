# Shared by the demo scripts (sourced, not run): demo/start.sh, demo/recreate-volume.sh, demo/sentinel.sh and
# demo/check2-watcher.sh (plan S3.7, D109, D111).
#
# One rehearsal Compose project holds the rehearsal and demo database: backend/compose.demo.yaml, project
# nphrl-labplatform-rehearsal, volume nphrl-labplatform-rehearsal_rehearsal-pgdata, host port 5434. The dev database
# (backend/compose.yaml, project nphrl-labplatform, volume nphrl-labplatform_pgdata) is never touched by these
# scripts, except that demo/sentinel.sh writes and reads one sentinel row in it.
#
# Secrets: see "The secrets" below. The database is queried inside its container over the local socket (psql -U
# labplatform), so no password is needed there. The scripts print names, counts, sizes, times and process ids only:
# never an environment value, never a secret and never a patient identifier.

# ---- The inherited environment (plan S3.7 review, confirm round): this block runs first, before any script
# variable is assigned.
#   - allexport is switched off, so no assignment is ever exported by accident;
#   - refused (names only): exported shell functions (they would replace commands or builtins), BASH_ENV and ENV
#     (code bash would run before the script's first line), SHELLOPTS and BASHOPTS (inherited shell options). In
#     privileged mode, which the scripts require, bash already imports or runs none of them; this is a second layer;
#   - refused: every inherited DEMO_* variable except the documented inputs (DEMO_TEST, DEMO_START_DRY_RUN, and, in
#     test mode only, DEMO_STATE_DIR, DEMO_START_PORT and DEMO_TEST_*). The scripts' own DEMO_* names can therefore
#     never arrive exported;
#   - every other variable name the scripts use (DEMO_OWN_VARIABLES below; the script tests check that the list is
#     complete) is unset, which also drops an inherited export attribute, so an assignment can never be passed on to
#     a child process. Secrets are only ever held in local variables (lib.sh, The secrets).
# Sourced only from a script already in privileged mode (bash -p); refused otherwise (the else at the end of this
# file; the scripts' own first lines explain the test).
if [[ $- == *p* ]]; then
set +a
DEMO_SCRIPT="demo/${0##*/}"
demo_fail() {
  echo "${DEMO_SCRIPT:-demo}: refusing: $*" >&2
  exit 1
}

demo_info() {
  echo "${DEMO_SCRIPT:-demo}: $*"
}

# Every variable name the scripts use, globals and locals (the DEMO_* names are refused instead, see above). Names
# set only as a prefix of one command (MSYS_NO_PATHCONV=1 cmd, LC_ALL=C awk, POSTGRES_PASSWORD=... docker) are not
# listed: the prefix sets them for that command whatever was inherited.
DEMO_OWN_VARIABLES="ACTION AFTER ANCHOR APP_REDIRECT_PATTERN BACKEND BARE BUILD BUILDER CLASSPATH_FILE CLEAN_ENV
  COMPOSE_W CP CREATED DEADLINE DEV_COMPOSE DEV_CREATED DEV_PROJECT DEV_VOLUME DOCKER_REDIRECT_PATTERN DRY_RUN
  EMPTY_ENV INTERRUPTED JAVA JVM_OPTION_PATTERN LAUNCHER LOCK LOCK_MODE LOG LOG_OURS MARKER MODE OLD_PID OLD_TOKEN
  OWNED OWNER PID PIDFILE PLANTED_DEV PLANTED_REH PORT PROJECT REHEARSAL_COMPOSE REHEARSAL_PROJECT REHEARSAL_VOLUME
  REHEARSAL_VOLUME_KEY REH_CREATED REH_VOLUME RELAUNCH RUNDIR RUNFILE RUN_ARGS RUN_LABEL SECRET_NAMES
  SECRET_NAME_PATTERN SENT_COMPOSE SENT_ENV SENT_PROJECT SENT_VOLUME SNAP_IDENTITY SNAP_TOKEN STATE STATE_FILE
  TODAY TOKEN VOLUME WATCHER RUN_COMPOSE_ENV_W RUN_SECRETS_DIR_M CDPATH GLOBIGNORE
  allowed bad body c code common compose d dir empty p expected expected_compose expected_env file found given i
  identity jwt key kind labels line lines lock log
  logged name names newer ok out outcome outcome_status overrides owner pattern pg pid pidfile port problems rc rows
  run_pid runfile runner script_pid script_started secret seed seen_backfill seen_rollups seen_seed sessions size
  spec started status timeout tmp token tries typed usage users v value waited winpid"

demo_guard_inherited_environment() {
  local names bad allowed
  case "${DEMO_TEST:-}" in '' | 1) ;; *) demo_fail "DEMO_TEST must be 1 or unset." ;; esac
  names="$(env -0 | awk 'BEGIN { RS = "\0" } { n = index($0, "="); if (n > 1) print substr($0, 1, n - 1) }')" \
    || demo_fail "the environment could not be read."
  # (grep finding nothing is the normal case, not a failure.)
  bad="$(printf '%s\n' "$names" | { grep -E '^BASH_FUNC_|^(BASH_ENV|ENV|SHELLOPTS|BASHOPTS)$' || true; } | sed 's/%%$//' | tr '\n' ' ')"
  [ -z "$bad" ] || demo_fail "inherited shell hooks or exported functions are not allowed (names only; unset them): $bad"
  allowed='^(DEMO_TEST|DEMO_START_DRY_RUN)$'
  if [ "${DEMO_TEST:-}" = 1 ]; then
    allowed='^(DEMO_TEST|DEMO_START_DRY_RUN|DEMO_STATE_DIR|DEMO_START_PORT|DEMO_TEST_(ENV_FILE|LAUNCHER|BUILDER|BACKEND|REHEARSAL_VOLUME|PAUSE_AT))$'
  fi
  bad="$(printf '%s\n' "$names" | { grep -E '^DEMO_' || true; } | { grep -vE "$allowed" || true; } | tr '\n' ' ')"
  [ -z "$bad" ] || demo_fail "inherited variables in the demo scripts' own DEMO_* namespace are not allowed (names only; unset them): $bad"
}
demo_guard_inherited_environment
# shellcheck disable=SC2086
unset -v $DEMO_OWN_VARIABLES 2>/dev/null || demo_fail "a variable the scripts use could not be cleared (read-only?)."

DEMO_HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEMO_ROOT="$(cd "$DEMO_HERE/.." && pwd)"

REHEARSAL_PROJECT="nphrl-labplatform-rehearsal"
REHEARSAL_VOLUME_KEY="rehearsal-pgdata"
REHEARSAL_VOLUME="${REHEARSAL_PROJECT}_${REHEARSAL_VOLUME_KEY}"
REHEARSAL_COMPOSE="$DEMO_ROOT/backend/compose.demo.yaml"
DEV_PROJECT="nphrl-labplatform"
DEV_VOLUME="${DEV_PROJECT}_pgdata"
DEV_COMPOSE="$DEMO_ROOT/backend/compose.yaml"
# Docker reads this file for interpolation; the scripts only test that it exists.
DEMO_ENV_FILE="$DEMO_ROOT/.env"
DEMO_PORT=8080

# The shared state folder of the laptop: .reviews/tmp of the main checkout (also when a script runs from a git
# worktree), where the one-heavy-job lock maven.lock.1 lives. The demo log, PID and run files sit next to it.
demo_real_state_dir() {
  local common
  common="$(git -C "$DEMO_ROOT" rev-parse --path-format=absolute --git-common-dir 2>/dev/null || true)"
  if [ -n "$common" ] && [ -d "$common" ]; then
    echo "$(cd "$common/.." && pwd -P)/.reviews/tmp"
  else
    echo "$(cd "$DEMO_ROOT" && pwd -P)/.reviews/tmp"
  fi
}

# Tests only (demo/tests/run-demo-script-tests.sh). DEMO_TEST=1 requires an isolated scratch state folder
# (DEMO_STATE_DIR, an existing folder that is not a .reviews/tmp) and a fake env file (DEMO_TEST_ENV_FILE); every
# other DEMO_TEST_* or SENTINEL_* override is honoured in test mode only. In test mode no script touches the dev or
# rehearsal database, removes or creates a volume, or kills a process it did not start: demo/start.sh is a dry run
# unless DEMO_TEST_LAUNCHER and DEMO_TEST_BUILDER replace java and Maven, demo/recreate-volume.sh never recreates,
# demo/check2-watcher.sh never watches or kills, demo/sentinel.sh only plants into a named throwaway project.
DEMO_TEST="${DEMO_TEST:-}"
case "$DEMO_TEST" in '' | 1) ;; *) demo_fail "DEMO_TEST must be 1 or unset." ;; esac
demo_test_overrides() {
  env -0 | awk 'BEGIN { RS = "\0" } { n = index($0, "="); print substr($0, 1, n - 1) }' \
    | grep -E '^(DEMO_STATE_DIR|DEMO_TEST_.+|DEMO_START_PORT|SENTINEL_.+)$' || true
}
if [ "$DEMO_TEST" != 1 ]; then
  overrides="$(demo_test_overrides | tr '\n' ' ')"
  [ -z "$overrides" ] || demo_fail "test-only variables set outside test mode (DEMO_TEST=1): $overrides"
  unset overrides
else
  [ -n "${DEMO_STATE_DIR:-}" ] && [ -d "$DEMO_STATE_DIR" ] \
    || demo_fail "test mode needs DEMO_STATE_DIR, an existing scratch folder."
  case "$(cd "$DEMO_STATE_DIR" && pwd -P)" in
    "$(demo_real_state_dir)" | */.reviews/tmp | */.reviews/tmp/*)
      demo_fail "test mode never uses a .reviews/tmp state folder." ;;
  esac
  [ -n "${DEMO_TEST_ENV_FILE:-}" ] || demo_fail "test mode needs DEMO_TEST_ENV_FILE, a fake env file."
  DEMO_ENV_FILE="$DEMO_TEST_ENV_FILE"
fi

demo_state_dir() {
  if [ "$DEMO_TEST" = 1 ]; then
    echo "$DEMO_STATE_DIR"
  else
    demo_real_state_dir
  fi
}

# Names (never values) of the inherited variables that match an extended regular expression, case-insensitively
# (Windows variable names ignore case, and Spring Boot also binds lower-case names).
# Fails (status 1) if the environment cannot be read, so a caller never takes "could not read" for "none matched".
env_names_matching() {
  local names
  names="$(env -0 | awk 'BEGIN { RS = "\0" } { n = index($0, "="); if (n > 1) print substr($0, 1, n - 1) }')" \
    || return 1
  [ -n "$names" ] || return 1
  printf '%s\n' "$names" | grep -iE "$1" | sort -u
  return 0
}

# Variables that could point Docker or Compose elsewhere: another daemon, context, project name, compose file.
DOCKER_REDIRECT_PATTERN='^COMPOSE_|^DOCKER_(HOST|CONTEXT)$'
# ... and, for the backend, anything Spring Boot or the application would bind (a Compose file, a datasource, an
# address, an exposure, a log level, an application setting).
APP_REDIRECT_PATTERN='^(SPRING|SERVER|MANAGEMENT|LOGGING|LABPLATFORM|FLYWAY|HIBERNATE)[._]'
# The three secrets themselves. The scripts read them from the env file only (see The secrets); inherited from the
# caller, under any letter case, they are refused, so that no value from outside can reach the JVM or Compose.
SECRET_NAME_PATTERN='^(JWT_SECRET|SEED_USER_PASSWORD|POSTGRES_PASSWORD)$'

# Refuses if any inherited variable matches; prints the names only. $1: docker or app (app includes docker). Both
# also refuse the three secret names.
refuse_redirecting_env() {
  local pattern="$DOCKER_REDIRECT_PATTERN|$SECRET_NAME_PATTERN" names
  [ "$1" = app ] && pattern="$pattern|$APP_REDIRECT_PATTERN"
  names="$(env_names_matching "$pattern")" || demo_fail "the environment's variable names could not be read."
  names="$(printf '%s' "$names" | tr '\n' ' ')"
  [ -z "$names" ] || demo_fail "these inherited variables could redirect the start-up or Docker, or would compete with the secrets read from the env file; unset them (values not shown): $names"
}

# ---- The secrets (plan S3.7 review, round 3 and the confirm round). No secret is ever in a process environment or
# an argument list, and none is ever printed or logged. The env file (the repo-root .env) is read only by this
# script code, under deliberately strict rules (check_demo_secrets); single values are read into a caller's local
# variable (secret_value), never into a global.
#   - The backend: demo/start.sh writes, into the run's fresh private folder, <run>/.env holding only JWT_SECRET and
#     SEED_USER_PASSWORD, escaped so that Spring's properties loader reads them back exactly (props_escape), and
#     <run>/compose.env holding only POSTGRES_PASSWORD, single-quoted so that Compose's env-file reader takes it
#     literally. The JVM runs in <run>/app, so application-demo.yaml's optional:file:../.env[.properties] import
#     finds <run>/.env (and no profile variant: the folder is new and holds nothing else). Compose, which Spring
#     Boot runs as a child of the JVM, gets --env-file <run>/compose.env. The JVM's environment carries none of the
#     three, so Docker never sees the application secrets. Its secrets directory (application.yaml's config tree
#     import, plan M2.1) is pinned on the command line to <run>/secrets/, created empty and checked empty before the
#     JVM starts, so no file elsewhere (such as \run\secrets\ on the current drive) is read. The application itself needs no POSTGRES_PASSWORD: the
#     Compose service connection reads the password from the Postgres container's own environment
#     (PostgresEnvironment, Boot 4.1.4). Both files are removed when the start ends; a crash can leave them in the
#     gitignored .reviews/tmp/demo-run.<token>/ until the next demo start removes them (and says so) or they are
#     removed by hand.
#   - The scripts' own docker compose calls (lib.sh, rehearsal_compose; sentinel's dev_sql) give POSTGRES_PASSWORD,
#     and only it, to that one docker compose command through its environment, with an empty --env-file: Compose is
#     the program that needs it; no application secret is ever passed.
#
# The rules (anything else is refused, naming line numbers and reasons, never a value):
#   - no byte order mark; no carriage return except one directly before a line feed (CRLF lines are accepted, a
#     bare CR anywhere is refused, because Java's line reader would end a line there);
#   - every line is blank, a comment starting with '#' in its first column, or NAME=value where NAME is exactly
#     JWT_SECRET, SEED_USER_PASSWORD or POSTGRES_PASSWORD, written at the start of the line;
#   - each name once, all three present, no empty value, no value ending in a backslash;
#   - values hold printable ASCII only (space to '~'): a tab, another control character or a non-ASCII character
#     could not be passed on unchanged through both readers, so it is refused; POSTGRES_PASSWORD may not hold a
#     single quote (Compose's single-quoted form cannot carry one);
#   - JWT_SECRET and SEED_USER_PASSWORD may not hold "${" anywhere: Spring resolves placeholders in a bound value
#     after loading it, so ${...} (with or without a default) would be replaced, and the escape \${ loses its
#     backslash. Shown with Boot 4.1.2's Binder over the same property sources (demo/tests, BindEnv; reread for 4.1.4,
#     plan Amendment 24: the Binder and Spring's placeholder parser are unchanged apart from their licence headers, and
#     4.1.4's properties loader changed only how a key and a "#---" line are read, not a value): those bind to
#     something else; a bare $, $$, \$, #{...}, and also an unclosed ${ and an empty ${}, bind unchanged. The rule
#     still refuses the last two (every "${"): one simple rule, independent of how a Spring version parses an
#     incomplete placeholder. A bare $, $$, \$ and #{...} are accepted. POSTGRES_PASSWORD may hold "${": Compose
#     takes a single-quoted env-file value literally and does not interpolate it again when it substitutes it into
#     the compose file, and the application reads it from the container, never through Spring properties (shown on
#     a throwaway: the container's password equalled a value holding $HOME and ${X});
#   - values are taken literally (no quotes removed, nothing expanded).
SECRET_NAMES="JWT_SECRET SEED_USER_PASSWORD POSTGRES_PASSWORD"
secret_file_problems() {
  LC_ALL=C awk -v BINMODE=1 -v names=" $SECRET_NAMES " '
    BEGIN { RS = "\n" }
    {
      r = $0
      if (NR == 1 && substr(r, 1, 3) == "\357\273\277") { print "line 1: starts with a byte order mark"; next }
      if (substr(r, length(r), 1) == "\r") {
        if (RT != "\n") { print "line " NR ": a carriage return not followed by a line feed"; next }
        r = substr(r, 1, length(r) - 1)
      }
      if (index(r, "\r") > 0) { print "line " NR ": a carriage return inside the line"; next }
      if (r ~ /^[ \t]*$/) next
      if (substr(r, 1, 1) == "#") next
      eq = index(r, "=")
      name = (eq > 0) ? substr(r, 1, eq - 1) : ""
      if (name == "" || index(names, " " name " ") == 0) {
        if (name ~ /^[A-Za-z_][A-Za-z0-9_.-]*$/ && length(name) <= 64) print "line " NR ": " name " is not one of" names "(or not written as NAME=value)"
        else print "line " NR ": not NAME=value with an allowed name (line not shown)"
        next
      }
      if (seen[name]++) { print "line " NR ": " name " appears twice"; next }
      value = substr(r, eq + 1)
      if (value == "") print "line " NR ": " name " is empty"
      else if (value ~ /[^ -~]/) print "line " NR ": " name " holds a tab, a control or a non-ASCII character (printable ASCII only)"
      else if (substr(value, length(value), 1) == "\\") print "line " NR ": " name " ends with a backslash"
      else if (name != "POSTGRES_PASSWORD" && index(value, "${") > 0) print "line " NR ": " name " holds \"${\" (Spring would read a placeholder there)"
      else if (name == "POSTGRES_PASSWORD" && index(value, "\047") > 0) print "line " NR ": POSTGRES_PASSWORD holds a single quote"
      value = ""; r = ""
    }
    END {
      n = split(substr(names, 2, length(names) - 2), list, " ")
      for (i = 1; i <= n; i++) if (!(list[i] in seen)) print list[i] " is missing"
    }' "$1"
}

# Refuses unless the env file follows the rules. Reads no value into the shell.
check_demo_secrets() {
  local file="$1" problems
  [ -f "$file" ] && [ -r "$file" ] || demo_fail "the env file cannot be read."
  problems="$(secret_file_problems "$file")" || demo_fail "the env file could not be checked."
  [ -z "$problems" ] || demo_fail "the env file must hold exactly $SECRET_NAMES as NAME=value lines (values not shown): $(printf '%s' "$problems" | tr '\n' ';' | sed 's/;$//; s/;/; /g')"
}

# Prints one secret's value (to a command substitution of the caller, which assigns it to a local). Only builtins
# touch the value. The file must have passed check_demo_secrets.
secret_value() {
  local file="$1" name="$2" line
  while IFS= read -r line || [ -n "$line" ]; do
    line="${line%$'\r'}"
    case "$line" in
      "$name="*)
        printf '%s' "${line#"$name"=}"
        line=""
        return 0
        ;;
    esac
  done <"$file"
  line=""
  return 1
}

# A value escaped for Spring's properties loader: a backslash before every backslash, space, '#', '!', '=' and ':'
# (the loader turns "\x" back into "x" and keeps escaped spaces, leading and trailing ones included). Printable
# ASCII only (check_demo_secrets refuses anything else). Builtins only.
props_escape() {
  local v="$1" out="" c i
  for ((i = 0; i < ${#v}; i++)); do
    c="${v:i:1}"
    case "$c" in
      '\' | ' ' | '#' | '!' | '=' | ':') out+="\\$c" ;;
      *) out+="$c" ;;
    esac
  done
  printf '%s' "$out"
  v=""
  out=""
}

# Writes the run's two secret files into the fresh folder $1 from the env file $2 (see "The secrets"), with umask
# 077 and chmod 600 (on Windows, as far as Git Bash maps them to the file's permissions), and checks that each holds
# exactly what was meant. Returns 1, after removing whatever it wrote, if anything failed.
write_run_secret_files() {
  local dir="$1" file="$2" jwt seed pg expected_env expected_compose
  jwt="$(secret_value "$file" JWT_SECRET)" && seed="$(secret_value "$file" SEED_USER_PASSWORD)" \
    && pg="$(secret_value "$file" POSTGRES_PASSWORD)" || return 1
  expected_env="JWT_SECRET=$(props_escape "$jwt")"$'\n'"SEED_USER_PASSWORD=$(props_escape "$seed")"
  expected_compose="POSTGRES_PASSWORD='$pg'"
  jwt=""
  seed=""
  pg=""
  if ! (umask 077 && printf '%s\n' "$expected_env" >"$dir/.env" && printf '%s\n' "$expected_compose" >"$dir/compose.env") \
    || ! chmod 600 "$dir/.env" "$dir/compose.env" 2>/dev/null \
    || [ "$(<"$dir/.env")" != "$expected_env" ] || [ "$(<"$dir/compose.env")" != "$expected_compose" ]; then
    expected_env=""
    expected_compose=""
    remove_files_checked "$dir/.env" "$dir/compose.env" || true
    return 1
  fi
  expected_env=""
  expected_compose=""
  return 0
}

# Removes a run folder's secret files (checked) and then the folder itself if it is empty (with its empty working
# folder app and its empty secrets directory, plan M2.1). Returns 1 if a secret file could not be removed.
remove_run_secret_files() {
  local dir="$1"
  remove_files_checked "$dir/.env" "$dir/compose.env" || return 1
  rmdir "$dir/app" "$dir/secrets" "$dir" 2>/dev/null || true
  return 0
}

# An empty file for Compose's --env-file in the scripts' own docker compose calls, so Compose reads no .env from
# the project folder. Recreated empty each time; prints its path.
demo_empty_env_file() {
  local file
  file="$(demo_state_dir)/empty.env"
  mkdir -p "$(dirname "$file")" && : >"$file" && [ ! -s "$file" ] || demo_fail "could not create the empty env file."
  echo "$file"
}

# The JVM and Maven option variables. They are removed (not refused) from the environment of every java and Maven
# run, so no -D value in them can reach a log through Java's "Picked up ..." diagnostics or Maven's output.
JVM_OPTION_PATTERN='^(JAVA_TOOL_OPTIONS|JDK_JAVA_OPTIONS|_JAVA_OPTIONS|JAVA_OPTS|MAVEN_OPTS|MAVEN_ARGS|MAVEN_CONFIG)$'
# Sets CLEAN_ENV, a command prefix: env -u <each such name> MAVEN_SKIP_RC=1 (no ~/.mavenrc either).
build_clean_env() {
  local name names
  names="$(env_names_matching "$JVM_OPTION_PATTERN")" || demo_fail "the environment's variable names could not be read."
  CLEAN_ENV=(env)
  while IFS= read -r name; do
    if [ -n "$name" ]; then CLEAN_ENV+=(-u "$name"); fi
  done <<<"$names"
  CLEAN_ENV+=(MAVEN_SKIP_RC=1)
}

# "Alive" (plan S3.7, plan review round 3, finding 4; round 4, suggestion 3): tasklist's output, filtered by PID and
# image name, has a line that starts with "java.exe","<pid>". Decided from the output, not the exit status (with
# no match tasklist prints an "INFO:" line and exits 0). A recorded PID that Windows has reused for another program
# is not a java.exe, so it does not count as alive.
# If tasklist itself fails, the script stops (demo_fail): "could not tell" must never read as "not alive", which
# would allow a takeover or a recreate.
java_pid_alive() {
  local pid="$1" out
  case "$pid" in '' | *[!0-9]*) return 1 ;; esac
  out="$(MSYS_NO_PATHCONV=1 tasklist /NH /FO CSV /FI "PID eq $pid" /FI "IMAGENAME eq java.exe" 2>/dev/null)" \
    || demo_fail "tasklist failed, so whether PID $pid is alive is unknown; nothing was changed."
  printf '%s\n' "$out" | tr -d '\r' | grep -q "^\"java.exe\",\"$pid\""
}

# One Windows process's identity from Git Bash's `ps -W`: "<start time>|<image path>" (start time as ps shows it:
# hh:mm:ss for a process started today), or nothing if there is no such process. The run file records it when the
# backend starts; a PID that Windows later reuses has another start time. (`ps -W` shows the image, not the
# arguments; the arguments cannot be read here without PowerShell or wmic.)
process_identity() {
  local pid="$1"
  case "$pid" in '' | *[!0-9]*) return 0 ;; esac
  ps -W 2>/dev/null | awk -v p="$pid" 'NR > 1 && $4 == p {
      if ($7 ~ /^[0-9][0-9]:[0-9][0-9]:[0-9][0-9]$/) { t = $7; s = 8 } else { t = $7 " " $8; s = 9 }
      c = $s; for (i = s + 1; i <= NF; i++) c = c " " $i
      print t "|" c; exit }'
}

# True if something listens on <port> on this machine (the plan's `netstat -ano | grep ':<port> .*LISTENING'`).
# If netstat itself fails, the script stops: "could not tell" must never read as "the port is free".
port_listening() {
  local out
  out="$(netstat -ano 2>/dev/null)" || demo_fail "netstat failed, so whether port $1 is in use is unknown; nothing was changed."
  printf '%s\n' "$out" | tr -d '\r' | grep -q ":$1 .*LISTENING"
}

# The PID of the newest "Starting <App> using Java <v> with PID <n>" line in a backend log. No such line yet, or no
# log yet, is a successful empty answer; only a log that exists but cannot be read is a failure.
logged_backend_pid() {
  local log="$1" lines status=0
  [ -e "$log" ] || return 0
  [ -r "$log" ] || return 1
  lines="$(grep -oE 'Starting [A-Za-z]+ using Java [^ ]+ with PID [0-9]+' "$log")" || status=$?
  [ "$status" -le 1 ] || return 1
  [ -n "$lines" ] || return 0
  printf '%s\n' "$lines" | tail -n 1 | awk '{print $NF}'
}

new_token() {
  od -An -N16 -tx1 /dev/urandom | tr -d ' \n'
}

# The run token on a demo log's first line ("demo start run <token> ..."), or nothing.
log_run_token() {
  [ -f "$1" ] || return 0
  head -n 1 "$1" | sed -n 's/^demo start run \([0-9a-f]*\) .*/\1/p'
}

# One key=value line of a small state file (owner or run file), or nothing.
state_value() {
  [ -f "$1" ] || return 0
  sed -n "s/^$2=//p" "$1" | head -n 1
}

# ---- The one-heavy-job lock (maven.lock.1). An owner file inside it (demo-start.owner) names who holds it:
# token=<per-invocation token>, kind=<demo-start|recreate>, and, for information only, script_pid= and
# script_started= (the Windows PID and `ps -W` start time of the script that wrote it). Jobs that do not write an
# owner file (Maven, a test stack) are never taken over. Owner files are written whole and renamed into place.
#
# Every change of ownership of an existing lock (a takeover, a release) happens while holding the transfer mutex:
# the folder maven.lock.1.transfer NEXT TO the lock (never inside another job's lock folder), taken with mkdir and
# removed with rmdir. A takeover holds it from its revalidation through the removal of the stopped run's PID and
# run files, and publishes its own owner file last; so no other start can inspect a half-done takeover and take
# over again. If a script is killed while holding it, the folder stays: every later takeover and release then
# refuses; after making sure no demo script runs, remove it by hand (rmdir .reviews/tmp/maven.lock.1.transfer).

# Tests only: DEMO_TEST_PAUSE_AT=<stage>:<seconds> makes a script pause at that stage (after writing the marker
# file paused.<stage>.<pid> in the scratch state folder), so a test can bring in a second script at that moment.
demo_test_pause() {
  [ "$DEMO_TEST" = 1 ] || return 0
  local spec="${DEMO_TEST_PAUSE_AT:-}"
  [ -n "$spec" ] && [ "${spec%%:*}" = "$1" ] || return 0
  : >"$DEMO_STATE_DIR/paused.$1.$$"
  sleep "${spec#*:}"
}

# This script's Windows PID (for the owner file's information lines).
own_winpid() {
  cat "/proc/$$/winpid" 2>/dev/null || echo "$$"
}

write_owner() {
  local lock="$1" token="$2" kind="$3" tmp="$1/.owner.$2.tmp" winpid
  winpid="$(own_winpid)"
  printf 'token=%s\nkind=%s\nscript_pid=%s\nscript_started=%s\n' "$token" "$kind" "$winpid" \
    "$(process_identity "$winpid" | cut -d'|' -f1)" >"$tmp" && mv -f "$tmp" "$lock/demo-start.owner"
}

# True if this invocation (token) owns the lock.
owns_lock() {
  [ "$(state_value "$1/demo-start.owner" token)" = "$2" ]
}

# Takes a free lock: mkdir is the deciding step. The caller removes stale state, then publishes with write_owner;
# until then the lock has no owner file, so every other demo script refuses it as another job's.
take_free_lock() {
  mkdir "$1" 2>/dev/null
}

# The transfer mutex. $2: seconds to wait for it (0: try once). Fails if it cannot be had in time.
take_transfer() {
  local lock="$1" tries=$((${2:-0} * 5))
  until mkdir "$lock.transfer" 2>/dev/null; do
    [ "$tries" -gt 0 ] || return 1
    tries=$((tries - 1))
    sleep 0.2
  done
}
drop_transfer() {
  if ! rmdir "$1.transfer" 2>/dev/null && [ -d "$1.transfer" ]; then
    echo "${DEMO_SCRIPT:-demo}: warning: could not remove $1.transfer; every takeover and release will refuse until it is removed by hand (see demo/start.sh's header)." >&2
    return 1
  fi
  return 0
}
transfer_in_progress() {
  [ -d "$1.transfer" ]
}

# Removes files one at a time, in the order given, and checks each is gone before going on (inside a condition
# errexit does not apply, so a failed rm would otherwise pass unnoticed). Stops at the first file that cannot be
# removed and returns 1, so the files after it are left as they were.
remove_files_checked() {
  local file
  for file in "$@"; do
    rm -f "$file" 2>/dev/null
    [ ! -e "$file" ] || return 1
  done
  return 0
}

# Takes over a stopped demo start's lock: $1 lock, $2 new token, $3 kind, $4 the inspected owner token, $5 the
# inspected PID, $6 the PID file, $7 the run file, $8 the port. Under the transfer mutex it revalidates everything
# (the owner file still carries the inspected token and kind demo-start, the PID file still names the inspected PID,
# which is not a live java.exe, and the port is free), removes the stopped run's PID and run files and checks that
# they are gone, and only then replaces the owner file with its own (the publication). If anything changed or the
# clean-up failed, the owner file is not touched: the captured owner file stays exactly as it was, and the mutex is
# released. Returns 1 then (or if the mutex is busy).
take_over_lock() {
  local lock="$1" token="$2" kind="$3" expected="$4" pid="$5" pidfile="$6" runfile="$7" port="$8"
  take_transfer "$lock" 0 || return 1
  demo_test_pause takeover-holding
  if [ "$(state_value "$lock/demo-start.owner" kind)" != demo-start ] \
    || [ "$(state_value "$lock/demo-start.owner" token)" != "$expected" ] \
    || [ "$(tr -d '\r\n ' <"$pidfile" 2>/dev/null)" != "$pid" ] \
    || java_pid_alive "$pid" || port_listening "$port"; then
    drop_transfer "$lock"
    return 1
  fi
  # The run file first: if it cannot be removed, the PID file (the stopped run's record) is still untouched.
  if ! remove_files_checked "$runfile" "$pidfile"; then
    echo "${DEMO_SCRIPT:-demo}: the stopped run's PID or run file could not be removed; the lock was left as it was." >&2
    drop_transfer "$lock"
    return 1
  fi
  demo_test_pause takeover-before-publish
  if ! write_owner "$lock" "$token" "$kind" || ! owns_lock "$lock" "$token"; then
    drop_transfer "$lock"
    return 1
  fi
  drop_transfer "$lock" || true
  return 0
}

# Writes a PID into the PID file only if this invocation still owns the lock, under the transfer mutex (waiting up
# to 10 s for it): a run whose lock was taken over meanwhile never writes into the new owner's state. Returns 1 if
# it is not the owner (or the mutex could not be had), 2 if the write failed.
record_pid_if_owner() {
  local lock="$1" token="$2" pidfile="$3" pid="$4"
  take_transfer "$lock" 10 || return 1
  if ! owns_lock "$lock" "$token"; then
    drop_transfer "$lock"
    return 1
  fi
  if ! { echo "$pid" >"$pidfile"; } 2>/dev/null || [ "$(tr -d '\r\n ' <"$pidfile" 2>/dev/null)" != "$pid" ]; then
    drop_transfer "$lock"
    return 2
  fi
  drop_transfer "$lock" || true
  return 0
}

# Releases the lock only if this invocation owns it, under the transfer mutex (waiting up to 10 s for it), and
# removes the given files with it. Fails closed: if the given files cannot be removed, the lock stays held (owner
# file kept) and 1 is returned; also 1, changing nothing, if the lock is not this invocation's (taken over meanwhile)
# or the mutex could not be had.
release_owned_lock() {
  local lock="$1" token="$2" status=0
  shift 2
  take_transfer "$lock" 10 || return 1
  demo_test_pause release-holding
  if ! owns_lock "$lock" "$token"; then
    drop_transfer "$lock"
    return 1
  fi
  if ! remove_files_checked "$@"; then
    echo "${DEMO_SCRIPT:-demo}: a state file could not be removed; the lock stays held (see the header to release it by hand)." >&2
    drop_transfer "$lock"
    return 1
  fi
  remove_files_checked "$lock"/.owner.*.tmp "$lock/demo-start.owner" && rmdir "$lock" 2>/dev/null || status=1
  drop_transfer "$lock" || status=1
  return "$status"
}

# ---- The rehearsal Compose project.
# The project name declared by compose.demo.yaml ("name: ..."), so the scripts and the file cannot drift apart.
compose_demo_name() {
  sed -n 's/^name:[[:space:]]*\([A-Za-z0-9_.-]*\)[[:space:]]*$/\1/p' "$REHEARSAL_COMPOSE" | head -n 1
}

# The rehearsal project, and only it, named explicitly (never the dev project). Refuses if the file's own name has
# drifted from the scripts' constant.
require_rehearsal_project() {
  local given="$1"
  [ -f "$REHEARSAL_COMPOSE" ] || demo_fail "backend/compose.demo.yaml is missing."
  [ "$(compose_demo_name)" = "$REHEARSAL_PROJECT" ] \
    || demo_fail "backend/compose.demo.yaml does not declare 'name: $REHEARSAL_PROJECT'."
  [ "$given" != "$DEV_PROJECT" ] || demo_fail "'$given' is the dev database's project; only $REHEARSAL_PROJECT is accepted."
  [ "$given" = "$REHEARSAL_PROJECT" ] || demo_fail "project '$given' is not the rehearsal project $REHEARSAL_PROJECT."
}

# docker compose for the rehearsal project (-p <project> -f compose.demo.yaml). The env file is not given to
# Compose: --env-file names an empty file (so Compose reads no .env of its own), and POSTGRES_PASSWORD, which the
# compose file interpolates, comes only through this one command's environment, read from the checked env file
# into a local variable.
rehearsal_compose() {
  local empty pg
  empty="$(demo_empty_env_file)" && [ -n "$empty" ] || demo_fail "could not create the empty env file."
  pg="$(secret_value "$DEMO_ENV_FILE" POSTGRES_PASSWORD)" || demo_fail "POSTGRES_PASSWORD could not be read from the env file."
  POSTGRES_PASSWORD="$pg" docker compose --env-file "$empty" -p "$REHEARSAL_PROJECT" -f "$REHEARSAL_COMPOSE" "$@"
}

# One read-only value from the rehearsal database, through psql inside its container (local socket, no password).
rehearsal_sql() {
  rehearsal_compose exec -T postgres psql -U labplatform -d labplatform -At -v ON_ERROR_STOP=1 -c "$1" | tr -d '\r'
}

# True if the project's postgres service has a running container.
rehearsal_postgres_running() {
  [ -n "$(docker ps -q --filter "label=com.docker.compose.project=$REHEARSAL_PROJECT" \
    --filter 'label=com.docker.compose.service=postgres' 2>/dev/null)" ]
}

# A volume's creation time; "absent" only when Docker answers that there is no such volume; "error" for any other
# failure (Docker not answering, for example), which callers treat as a refusal, never as absence.
volume_created_at() {
  local out status=0
  out="$(docker volume inspect --format '{{.CreatedAt}}' "$1" 2>&1)" || status=$?
  out="$(printf '%s' "$out" | tr -d '\r')"
  if [ "$status" = 0 ] && [ -n "$out" ]; then
    echo "$out"
  elif printf '%s' "$out" | grep -qi 'no such volume'; then
    echo absent
  else
    echo error
  fi
}

# Check 2 (plan S3.7): after the backend JVM was killed, whether the seed's transaction rolled back. $1 is a
# function that runs one read-only SQL statement and prints its value; $2 a timeout in seconds. First waits until
# no JDBC session (pgjdbc's default application name) is left in the database, since a surviving session would
# still hold the seed's transaction; then counts the seed's first tables. Prints a short line and returns:
#   0 rolled back (patient and sample are empty), 1 committed (rows present), 2 sessions still open at the timeout,
#   3 the database could not be read.
seed_outcome_after_kill() {
  local runner="$1" timeout="$2" waited=0 sessions rows
  while :; do
    sessions="$("$runner" "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND pid <> pg_backend_pid() AND backend_type = 'client backend' AND application_name = 'PostgreSQL JDBC Driver'" 2>/dev/null)" \
      || { echo "the database could not be read"; return 3; }
    case "$sessions" in '' | *[!0-9]*) echo "the database could not be read"; return 3 ;; esac
    [ "$sessions" = 0 ] && break
    if [ "$waited" -ge "$timeout" ]; then
      echo "$sessions JDBC session(s) still open after ${timeout} s"
      return 2
    fi
    sleep 1
    waited=$((waited + 1))
  done
  rows="$("$runner" "SELECT (SELECT count(*) FROM patient) + (SELECT count(*) FROM sample)" 2>/dev/null)" \
    || { echo "the database could not be read"; return 3; }
  case "$rows" in '' | *[!0-9]*) echo "the database could not be read"; return 3 ;; esac
  if [ "$rows" = 0 ]; then
    echo "rolled back: patient and sample are empty"
    return 0
  fi
  echo "committed: patient and sample hold $rows rows"
  return 1
}
else
  # Sourced outside privileged mode: refused, running no command (return, exit or echo may be exported functions
  # here). The ${...?message} expansion of the unset first element of the just emptied array DEMO_REFUSED makes bash
  # print the message and exit the shell that is sourcing this file, at this line, whatever set -e says and also
  # inside a function or a condition: the sourcing script stops (bash 5.2 here: status 1 for a script, 127 for
  # bash -c). Should it ever go on, the false keyword test below makes the source return 1. Nothing follows fi.
  DEMO_REFUSED=()
  [[ -z ${DEMO_REFUSED[0]?refusing: demo/lib.sh is sourced only from a script run as bash -p} ]]
  [[ refused == run ]]
fi

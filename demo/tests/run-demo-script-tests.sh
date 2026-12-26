#!/usr/bin/env bash
# Tests of the demo scripts' guards (plan S3.7), run from Git Bash on the laptop with Docker running:
#   bash demo/tests/run-demo-script-tests.sh
# (This runner is plain bash; every demo script it starts runs as bash -p, as the scripts require, except the cases
# marked "deliberately without -p", which check the refusal.)
# Everything runs in test mode (DEMO_TEST=1, demo/lib.sh) against a scratch state folder and a fake env file, so no
# script touches the shared .reviews/tmp, the dev or the rehearsal database: no volume is removed, no real backend
# is started, no process is killed but the test's own stand-ins. demo/start.sh's real lock, release, sanitising and
# preparation paths run with a fake backend (a small compiled Java class that prints Spring's "Starting ... with
# PID" line) and a fake builder in place of java and Maven. The destructive paths (the recreate itself, the
# watcher's kill, a real demo start) are run by Matthias only; see each script's header.
#
# Needs: Docker running (the scripts refuse without it), node (a test port listener), JAVA_HOME or java on the
# PATH being Java 21 (javac too). The rehearsal project must not be running and its volume need not exist.
#
# Optional, DEMO_TESTS_SENTINEL_PROJECT=<throwaway project>: also runs the sentinel and the check-2 outcome query on a
# throwaway database (a postgres:17 container of that Compose project, no host port, fake password), started and
# stopped here, plus a throwaway stand-in volume <project>-standin created with `docker volume create`. The
# containers and both volumes are left in place (nothing here deletes data). Take the one-heavy-job lock first.
# The sentinel's pass needs a real replacement of the rehearsal volume, which only Matthias runs.
set -uo pipefail
# The scripts refuse inherited DEMO_* names, so the optional throwaway project is taken into a local name here.
SENTINEL_TEST_PROJECT="${DEMO_TESTS_SENTINEL_PROJECT:-}"
unset DEMO_TESTS_SENTINEL_PROJECT

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEMO="$(cd "$HERE/.." && pwd)"
SCRATCH="$(mktemp -d "${TMPDIR:-/tmp}/demo-script-tests.XXXXXX")"
SCRATCH="$(cygpath -u "$SCRATCH" 2>/dev/null || echo "$SCRATCH")"
MARK="S37FAKESECRETMARKER"
# The fake secrets carry markers, so any leak into an output, a log or an argument list is seen. A value may hold
# '=' and '#' (taken literally).
# Awkward printable ASCII on purpose: leading and trailing spaces, backslashes, '#', '!', '=', ':', '$', quotes.
FAKE_JWT=' S37JWTMARKER\a\\b#c!d=e:f g ~^`{}= '
FAKE_SEED='S37SEEDMARKER #h !b =e :c \x "q" '
FAKE_PG='fake-test-only-password $HOME ${X} "dq" \bs #h =e : '
FAKE_ENV="$SCRATCH/fake.env"
printf '%s\n' "# fake, test only" "JWT_SECRET=$FAKE_JWT" "" "SEED_USER_PASSWORD=$FAKE_SEED" "POSTGRES_PASSWORD=$FAKE_PG" >"$FAKE_ENV"
STATE="$SCRATCH/state"
mkdir -p "$STATE"
export DEMO_TEST=1 DEMO_STATE_DIR="$STATE" DEMO_TEST_ENV_FILE="$FAKE_ENV"
unset E2E_ALLOW_REAL_FACILITY_WRITES
# Decoys where Spring would look if the JVM ran from the fake backend folder: ../.env and the profile variant
# ../.env-demo, each with a property that would copy a secret into the log. They must never be read.
printf '%s\n' "logging.pattern.console=DECOYLEAK-%n" "JWT_SECRET=DECOYMARKER" >"$SCRATCH/.env"
printf '%s\n' "logging.pattern.console=DECOYLEAK-%n" "spring.datasource.url=jdbc:postgresql://127.0.0.1:5433/x" >"$SCRATCH/.env-demo"

passed=0
failed=0
# Conditional sections that did not run here, and why; listed once more at the end, so a gap is never silent.
SKIPPED=()
skipped() { SKIPPED+=("$1"); echo "note skipped: $1"; }
OUT=""
CODE=0

run() {
  OUT="$("$@" 2>&1)"
  CODE=$?
}
pass() { passed=$((passed + 1)); echo "ok   $1"; }
fail() { failed=$((failed + 1)); echo "FAIL $1"; [ -z "${2:-}" ] || echo "$2" | sed 's/^/       /'; }
check() { if eval "$2"; then pass "$1"; else fail "$1" "${3:-}"; fi; }

# expect <name> <exit code> <text in the output> -- <command...>
expect() {
  local name="$1" code="$2" text="$3"
  shift 4
  run "$@"
  if [ "$CODE" = "$code" ] && [[ "$OUT" == *"$text"* ]]; then
    pass "$name"
  else
    fail "$name (exit $CODE, wanted $code with '$text'):" "$OUT"
  fi
}

TODAY="$(date +%F)"
TOMORROW="$(date -d tomorrow +%F)"
YESTERDAY="$(date -d yesterday +%F)"
FREE_PORT=59187
BUSY_PORT=59188
RP=nphrl-labplatform-rehearsal
RV=nphrl-labplatform-rehearsal_rehearsal-pgdata

JAVA_BIN="java"
JAVAC_BIN="javac"
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
  JAVA_BIN="$JAVA_HOME/bin/java"
  JAVAC_BIN="$JAVA_HOME/bin/javac"
fi

# ---- Stand-ins: a port listener, a sleeping java.exe, a fake backend and a fake builder.
node -e "require('net').createServer().listen($BUSY_PORT, '127.0.0.1')" &
LISTENER=$!
mkdir -p "$SCRATCH/fake"
cat >"$SCRATCH/fake/Sleep.java" <<'EOF'
public class Sleep { public static void main(String[] a) throws Exception { Thread.sleep(1_800_000); } }
EOF
# The fake backend and the round-trip reader use Spring Boot's own properties loader (the one the profile's
# ../.env[.properties] import uses), from the backend's prepared runtime classpath.
FAKE_SPRING_CP_FILE="$(cd "$DEMO/.." && pwd)/backend/target/demo-classpath.txt"
[ -f "$FAKE_SPRING_CP_FILE" ] || { echo "needs backend/target/demo-classpath.txt (run demo/start.sh's build command once)"; exit 1; }
FAKE_SPRING_CP="$(tr -d '\r\n' <"$FAKE_SPRING_CP_FILE")"
cat >"$SCRATCH/fake/FakeBackend.java" <<'EOF'
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;

/** Stands in for the backend JVM in the demo script tests: no Spring application, no database, no port. */
public class FakeBackend {
    private static final List<String> MARKERS = List.of("S37JWTMARKER", "S37SEEDMARKER", "fake-test-only-password");
    private static final List<String> SECRET_NAMES = List.of("JWT_SECRET", "SEED_USER_PASSWORD", "POSTGRES_PASSWORD");

    public static void main(String[] args) throws Exception {
        String argsFile = System.getenv("FAKE_ARGS_FILE");
        if (argsFile != null) {
            Files.write(Path.of(argsFile), List.of(args));
        }
        // Its own environment: no secret name, no secret value.
        long namesInEnv = System.getenv().keySet().stream()
                .filter(k -> SECRET_NAMES.stream().anyMatch(k::equalsIgnoreCase)).count();
        long valuesInEnv = System.getenv().values().stream()
                .filter(v -> MARKERS.stream().anyMatch(v::contains)).count();
        // A child started as Spring Boot's ProcessRunner starts docker (new ProcessBuilder(cmd).start(): the JVM's
        // whole environment is inherited).
        Process child = new ProcessBuilder("bash", "-c", "env").redirectErrorStream(true).start();
        String childEnv = new String(child.getInputStream().readAllBytes());
        child.waitFor();
        long childMarkers = MARKERS.stream().filter(childEnv::contains).count();
        // ../.env, read by Spring Boot's own properties loader as the profile's import reads it, against the
        // expected values; ../compose.env against its expected line.
        Path parent = Path.of("").toAbsolutePath().getParent();
        List<String> expected = Files.readAllLines(Path.of(System.getenv("FAKE_EXPECT_FILE")));
        PropertySource<?> env = new PropertiesPropertySourceLoader()
                .load("run-env", new FileSystemResource(parent.resolve(".env"))).get(0);
        int keys = ((EnumerablePropertySource<?>) env).getPropertyNames().length;
        boolean jwt = expected.get(0).equals(String.valueOf(env.getProperty("JWT_SECRET")));
        boolean seed = expected.get(1).equals(String.valueOf(env.getProperty("SEED_USER_PASSWORD")));
        boolean compose = Files.readAllLines(parent.resolve("compose.env")).equals(List.of(expected.get(2)));
        // The FINAL bound values, as the application binds them: application.yaml's ${JWT_SECRET:} and
        // ${SEED_USER_PASSWORD:} over the run .env, through Binder.get(environment) (placeholders resolved).
        org.springframework.core.env.StandardEnvironment app = new org.springframework.core.env.StandardEnvironment();
        java.util.Map<String, Object> yaml = new java.util.LinkedHashMap<>();
        yaml.put("spring.application.name", "lab-platform");
        yaml.put("labplatform.security.jwt-secret", "${JWT_SECRET:}");
        yaml.put("labplatform.seed.user-password", "${SEED_USER_PASSWORD:}");
        app.getPropertySources().addLast(new org.springframework.core.env.MapPropertySource("application.yaml", yaml));
        app.getPropertySources().addLast(env);
        var binder = org.springframework.boot.context.properties.bind.Binder.get(app);
        boolean boundJwt = expected.get(0).equals(binder.bind("labplatform.security.jwt-secret", String.class).orElse(null));
        boolean boundSeed = expected.get(1).equals(binder.bind("labplatform.seed.user-password", String.class).orElse(null));
        long variants;
        try (var siblings = Files.list(parent)) {
            variants = siblings.map(p -> p.getFileName().toString())
                    .filter(n -> n.startsWith(".env") && !n.equals(".env")).count();
        }
        // The secrets directory (plan M2.1, deferred item 21): pinned once on the command line, ending in "/" as a
        // config tree location must, to the run's own <run>/secrets folder, which is an empty directory now.
        List<String> secretsArgs = java.util.Arrays.stream(args)
                .filter(a -> a.startsWith("--LABPLATFORM_SECRETS_DIR=")).toList();
        boolean secretsPinned = false;
        if (secretsArgs.size() == 1) {
            String dir = secretsArgs.get(0).substring("--LABPLATFORM_SECRETS_DIR=".length());
            Path secrets = Path.of(dir);
            if (dir.endsWith("/") && Files.isDirectory(secrets)
                    && secrets.toRealPath().equals(parent.resolve("secrets").toRealPath())) {
                try (var entries = Files.list(secrets)) {
                    secretsPinned = entries.findAny().isEmpty();
                }
            }
        }
        System.out.println("fake backend: secret names in environment " + namesInEnv + "; secret values in environment "
                + valuesInEnv + "; secret values in a child's environment " + childMarkers + "; ../.env keys " + keys
                + ", JWT_SECRET round trip " + jwt + ", SEED_USER_PASSWORD round trip " + seed
                + ", bound JWT_SECRET equal " + boundJwt + ", bound SEED_USER_PASSWORD equal " + boundSeed
                + "; compose.env as expected " + compose + "; .env variants " + variants
                + "; secrets directory the run's own and empty " + secretsPinned);
        Thread.sleep(Long.parseLong(System.getenv().getOrDefault("FAKE_DELAY_MS", "0")));
        if ("fail-before-start".equals(System.getenv("FAKE_MODE"))) {
            System.out.println("fake backend: failing before start");
            System.exit(1);
        }
        System.out.println("INFO Starting LabPlatformApplication using Java 21.0.13 with PID "
                + ProcessHandle.current().pid() + " (fake)");
        System.out.flush();
        Thread.sleep(Long.parseLong(System.getenv().getOrDefault("FAKE_LIFE_MS", "500")));
        System.exit(Integer.parseInt(System.getenv().getOrDefault("FAKE_EXIT", "1")));
    }
}
EOF
cat >"$SCRATCH/fake/LoadEnv.java" <<'EOF'
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;

/** Reads a written run .env with Spring Boot's properties loader and compares it with the expected two values. */
public class LoadEnv {
    public static void main(String[] args) throws Exception {
        List<String> expected = Files.readAllLines(Path.of(args[1]));
        PropertySource<?> env = new PropertiesPropertySourceLoader().load("run-env", new FileSystemResource(Path.of(args[0]))).get(0);
        System.out.println("round trip JWT_SECRET " + expected.get(0).equals(String.valueOf(env.getProperty("JWT_SECRET")))
                + " SEED_USER_PASSWORD " + expected.get(1).equals(String.valueOf(env.getProperty("SEED_USER_PASSWORD"))));
    }
}
EOF
cat >"$SCRATCH/fake/BindEnv.java" <<'EOF'
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.FileSystemResource;

/**
 * Binds labplatform.security.jwt-secret and labplatform.seed.user-password the way the application does
 * (application.yaml's ${JWT_SECRET:} and ${SEED_USER_PASSWORD:} over the run's .env, read by Spring Boot's
 * properties loader; @ConfigurationProperties binding through Binder.get(environment), which resolves placeholders),
 * and compares the bound values with the expected ones: whole value, length and SHA-256. Prints only those three
 * booleans, never a value, a length or a hash. A binding that fails prints "error" and the exception's class name
 * only (its message could quote the value).
 * args: <run .env> <expected file: line 1 JWT_SECRET, line 2 SEED_USER_PASSWORD>
 */
public class BindEnv {
    public static void main(String[] args) throws Exception {
        List<String> expected = Files.readAllLines(Path.of(args[1]));
        StandardEnvironment env = new StandardEnvironment();
        Map<String, Object> yaml = new LinkedHashMap<>();
        yaml.put("spring.application.name", "lab-platform");
        yaml.put("labplatform.security.jwt-secret", "${JWT_SECRET:}");
        yaml.put("labplatform.seed.user-password", "${SEED_USER_PASSWORD:}");
        env.getPropertySources().addLast(new MapPropertySource("application.yaml (the two placeholders)", yaml));
        env.getPropertySources().addLast(
                new PropertiesPropertySourceLoader().load("run .env", new FileSystemResource(Path.of(args[0]))).get(0));
        Binder binder = Binder.get(env);
        System.out.println(report(binder, "JWT_SECRET", "labplatform.security.jwt-secret", expected.get(0)) + "; "
                + report(binder, "SEED_USER_PASSWORD", "labplatform.seed.user-password", expected.get(1)));
    }

    private static String report(Binder binder, String label, String property, String expected) throws Exception {
        String bound;
        try {
            bound = binder.bind(property, String.class).orElse(null);
        } catch (RuntimeException e) {
            return "bound " + label + " error " + e.getClass().getSimpleName();
        }
        return "bound " + label + " equal " + expected.equals(bound) + " (length equal "
                + (bound != null && bound.length() == expected.length()) + ", sha256 equal "
                + java.util.Arrays.equals(sha(expected), sha(bound)) + ")";
    }

    private static byte[] sha(String s) throws Exception {
        return s == null ? null : java.security.MessageDigest.getInstance("SHA-256")
                .digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
EOF
"$JAVAC_BIN" -proc:none -cp "$FAKE_SPRING_CP" -d "$SCRATCH/fake" "$SCRATCH/fake/Sleep.java" "$SCRATCH/fake/FakeBackend.java" \
  "$SCRATCH/fake/LoadEnv.java" "$SCRATCH/fake/BindEnv.java" || { echo "javac failed"; exit 1; }
FAKE_CP="$(cygpath -w "$SCRATCH/fake" 2>/dev/null || echo "$SCRATCH/fake");$FAKE_SPRING_CP"
# What the fake backend expects to read: the two values from ../.env and compose.env's one line (fake, test only).
FAKE_EXPECT_FILE="$SCRATCH/expected.txt"
printf '%s\n' "$FAKE_JWT" "$FAKE_SEED" "POSTGRES_PASSWORD='$FAKE_PG'" >"$FAKE_EXPECT_FILE"
FAKE_EXPECT_FILE="$(cygpath -w "$FAKE_EXPECT_FILE")"
export JAVA_BIN FAKE_CP FAKE_EXPECT_FILE
cat >"$SCRATCH/fake-launcher.sh" <<'EOF'
#!/usr/bin/env bash
exec "$JAVA_BIN" -cp "$FAKE_CP" FakeBackend "$@"
EOF
cat >"$SCRATCH/fake-builder.sh" <<'EOF'
#!/usr/bin/env bash
# Counts its runs, shows what a real build would see, and writes the classpath file only if it is missing (as
# dependency:build-classpath may leave an unchanged file untouched).
echo x >>"$FAKE_BUILD_COUNT"
"$JAVA_BIN" -version
echo "MAVEN_OPTS=${MAVEN_OPTS:-unset} JAVA_TOOL_OPTIONS=${JAVA_TOOL_OPTIONS:-unset} MAVEN_SKIP_RC=${MAVEN_SKIP_RC:-unset}"
echo "builder: secret values in environment $(env | grep -cE 'S37JWTMARKER|S37SEEDMARKER|fake-test-only-password')"
mkdir -p target/classes
[ -f target/demo-classpath.txt ] || echo "fake-classpath" >target/demo-classpath.txt
EOF
chmod +x "$SCRATCH/fake-launcher.sh" "$SCRATCH/fake-builder.sh"
FAKE_BACKEND_DIR="$SCRATCH/backend"
mkdir -p "$FAKE_BACKEND_DIR/src/main"
echo "class A {}" >"$FAKE_BACKEND_DIR/src/main/A.java"
echo "<project/>" >"$FAKE_BACKEND_DIR/pom.xml"
export FAKE_BUILD_COUNT="$SCRATCH/builds"
: >"$FAKE_BUILD_COUNT"

"$JAVA_BIN" -cp "$FAKE_CP" Sleep &
SLEEPER=$!
cleanup() {
  kill "$LISTENER" 2>/dev/null
  [ -n "${JAVA_WINPID:-}" ] && MSYS_NO_PATHCONV=1 taskkill /F /PID "$JAVA_WINPID" >/dev/null 2>&1
  kill "$SLEEPER" 2>/dev/null
}
trap cleanup EXIT
JAVA_WINPID=""
for _ in $(seq 1 40); do
  JAVA_WINPID="$(cat "/proc/$SLEEPER/winpid" 2>/dev/null || true)"
  [ -n "$JAVA_WINPID" ] && MSYS_NO_PATHCONV=1 tasklist /NH /FO CSV /FI "PID eq $JAVA_WINPID" /FI "IMAGENAME eq java.exe" \
    | tr -d '\r' | grep -q "^\"java.exe\",\"$JAVA_WINPID\"" && break
  sleep 0.25
done
BASH_WINPID="$(cat /proc/$$/winpid)"
sleep 1

# Runs demo/start.sh for real (not a dry run) with the fake backend and builder.
START_REAL=(env DEMO_START_PORT=$FREE_PORT DEMO_TEST_LAUNCHER="$SCRATCH/fake-launcher.sh"
  DEMO_TEST_BUILDER="$SCRATCH/fake-builder.sh" DEMO_TEST_BACKEND="$FAKE_BACKEND_DIR" bash -p "$DEMO/start.sh")
LOCK="$STATE/maven.lock.1"
OWNER="$LOCK/demo-start.owner"
stale_demo_lock() { # <token> <pid>: a stopped demo start's lock, PID file and run file
  mkdir -p "$LOCK"
  printf 'token=%s\nkind=demo-start\n' "$1" >"$OWNER"
  echo "$2" >"$STATE/demo-backend.pid"
  printf 'token=%s\npid=%s\nidentity=x\n' "$1" "$2" >"$STATE/demo-backend.run"
}
# Waits (at most 30 s) until a file matching the argument exists.
wait_for() {
  local _
  for _ in $(seq 1 120); do
    compgen -G "$1" >/dev/null && return 0
    sleep 0.25
  done
  return 1
}
clear_state() {
  local d
  rm -f "$STATE"/paused.* "$OWNER" "$LOCK"/.owner.* "$STATE"/demo-backend.* "$STATE"/demo-build.log 2>/dev/null
  for d in "$STATE"/demo-backend.*; do [ ! -d "$d" ] || rmdir "$d"; done
  for d in "$STATE"/demo-run.*; do [ ! -d "$d" ] || rmdir "$d/app" "$d/secrets" "$d" 2>/dev/null; done
  [ ! -d "$LOCK" ] || rmdir "$LOCK"
  [ ! -d "$LOCK.transfer" ] || rmdir "$LOCK.transfer"
}
# Every marker that must never appear in any output, log, argument list or state file.
no_leak() { # <text...>: true if none of the texts holds a secret or decoy marker
  ! printf '%s' "$*" | grep -qE 'S37JWTMARKER|S37SEEDMARKER|DECOYLEAK|DECOYMARKER|fake-test-only-password'
}
state_clean() { # no marker in any file under the scratch state folder
  ! grep -rqE 'S37JWTMARKER|S37SEEDMARKER|DECOYLEAK|DECOYMARKER|fake-test-only-password' "$STATE" 2>/dev/null
}
# The arguments demo/start.sh passes to the backend, in order (the pins of findings 1 and 2a; absolute paths, since
# the JVM runs in an empty working folder). The dry run names the empty env file symbolically.
COMPOSE_W="$(cygpath -w "$(cd "$DEMO/.." && pwd)/backend/compose.demo.yaml")"
# The secrets directory is pinned to the run's own empty folder (plan M2.1, deferred item 21).
expected_args() { # <seed args or ""> <env-file argument> <secrets directory argument>
  local seed="$1"
  printf '%s' "gy.gov.moh.nphrl.labplatform.LabPlatformApplication --spring.profiles.active=demo ${seed:+$seed }--spring.config.location=classpath:/ --LABPLATFORM_SECRETS_DIR=$3 --spring.docker.compose.enabled=true --spring.docker.compose.file=$COMPOSE_W --spring.docker.compose.host=127.0.0.1 --spring.docker.compose.arguments[0]=--env-file --spring.docker.compose.arguments[1]=$2 --spring.docker.compose.arguments[2]=--project-name --spring.docker.compose.arguments[3]=nphrl-labplatform-rehearsal"
}
SEED_ARGS="--labplatform.seed.enabled=true --labplatform.seed.anchor=$TODAY"
EXPECTED_DRY_ARGS="$(expected_args "$SEED_ARGS" "<run folder>/compose.env" "<run folder>/secrets/")"
RUN_COMPOSE_ENV_W="$(cygpath -w "$STATE")\\demo-run.TOKEN\\compose.env"
RUN_SECRETS_DIR_M="$(cygpath -m "$STATE")/demo-run.TOKEN/secrets/"
EXPECTED_REAL_ARGS="$(expected_args "$SEED_ARGS" "$RUN_COMPOSE_ENV_W" "$RUN_SECRETS_DIR_M")"
EXPECTED_NOSEED_REAL_ARGS="$(expected_args "" "$RUN_COMPOSE_ENV_W" "$RUN_SECRETS_DIR_M")"
# The arguments a real run recorded, with its run token replaced by TOKEN.
recorded_args() { tr -d '\r' <"$1" | sed -E 's/demo-run\.[0-9a-f]{32}/demo-run.TOKEN/' | tr '\n' ' '; }
FAKE_OK="secret names in environment 0; secret values in environment 0; secret values in a child's environment 0; ../.env keys 2, JWT_SECRET round trip true, SEED_USER_PASSWORD round trip true, bound JWT_SECRET equal true, bound SEED_USER_PASSWORD equal true; compose.env as expected true; .env variants 0; secrets directory the run's own and empty true"
# Starts demo/start.sh for real in the background; output to $SCRATCH/<name>.out. Extra env assignments first.
start_bg() { # <name> [VAR=value ...]
  local name="$1"
  shift
  env "$@" "${START_REAL[@]}" "$TODAY" >"$SCRATCH/$name.out" 2>&1 &
  BG_PID=$!
}

echo "== lib.sh"
expect "test overrides refused outside test mode" 1 "own DEMO_* namespace are not allowed" -- \
  env -u DEMO_TEST bash -p "$DEMO/start.sh" "$TODAY"
expect "DEMO_TEST only takes 1" 1 "DEMO_TEST must be 1" -- env DEMO_TEST=yes bash -p "$DEMO/start.sh" "$TODAY"
expect "test mode without a scratch state folder" 1 "test mode needs DEMO_STATE_DIR" -- \
  env -u DEMO_STATE_DIR bash -p "$DEMO/start.sh" "$TODAY"
REAL_STATE="$(bash -p -c "DEMO_TEST= DEMO_STATE_DIR= DEMO_TEST_ENV_FILE= ; unset DEMO_TEST DEMO_STATE_DIR DEMO_TEST_ENV_FILE; . '$DEMO/lib.sh'; demo_real_state_dir")"
if [ -d "$REAL_STATE" ]; then
  expect "test mode never uses the real .reviews/tmp" 1 "never uses a .reviews/tmp" -- \
    env DEMO_STATE_DIR="$REAL_STATE" bash -p "$DEMO/start.sh" "$TODAY"
else
  skipped "test mode refusing the real .reviews/tmp as its state folder (that folder does not exist here)"
fi
mkdir -p "$SCRATCH/x/.reviews/tmp"
expect "test mode never uses any .reviews/tmp" 1 "never uses a .reviews/tmp" -- \
  env DEMO_STATE_DIR="$SCRATCH/x/.reviews/tmp" bash -p "$DEMO/start.sh" "$TODAY"
expect "test mode without a fake env file" 1 "test mode needs DEMO_TEST_ENV_FILE" -- \
  env -u DEMO_TEST_ENV_FILE bash -p "$DEMO/start.sh" "$TODAY"
run bash -p -c ". '$DEMO/lib.sh'; java_pid_alive '$JAVA_WINPID' && echo alive"
check "a live java.exe counts as alive" '[[ "$OUT" == *alive* ]]' "$OUT"
run bash -p -c ". '$DEMO/lib.sh'; java_pid_alive '$BASH_WINPID' || echo not-alive"
check "a live non-java PID does not count as alive" '[[ "$OUT" == *not-alive* ]]' "$OUT"
run bash -p -c ". '$DEMO/lib.sh'; port_listening $BUSY_PORT && echo busy; port_listening $FREE_PORT || echo free"
check "port_listening tells a held port from a free one" '[[ "$OUT" == *busy*free* ]]' "$OUT"
run bash -p -c ". '$DEMO/lib.sh'; process_identity '$JAVA_WINPID'"
check "process_identity gives a start time and the java image" '[[ "$OUT" == *"|"*"/bin/java"* ]]' "$OUT"
SLEEPER_IDENTITY="$OUT"
: >"$SCRATCH/empty.log"
printf 'x\nINFO Starting LabPlatformApplication using Java 21 with PID 11 (a)\nINFO Starting LabPlatformApplication using Java 21 with PID 22 (b)\n' >"$SCRATCH/two.log"
run bash -p -c "set -euo pipefail; . '$DEMO/lib.sh'; a=\"\$(logged_backend_pid '$SCRATCH/empty.log')\"; b=\"\$(logged_backend_pid '$SCRATCH/none.log')\"; c=\"\$(logged_backend_pid '$SCRATCH/two.log')\"; echo \"[\$a][\$b][\$c]\""
check "logged_backend_pid: empty log and missing log are empty successes under pipefail; newest PID wins" \
  '[ "$OUT" = "[][][22]" ]' "$OUT"
# volume_created_at with a fake docker: absent only for Docker's "no such volume", error for anything else.
mkdir -p "$SCRATCH/fakedocker"
cat >"$SCRATCH/fakedocker/docker" <<'EOF'
#!/usr/bin/env bash
case "$FAKE_DOCKER" in
  absent) echo "Error response from daemon: get v: no such volume" >&2; exit 1 ;;
  down) echo "Cannot connect to the Docker daemon. Is the docker daemon running?" >&2; exit 1 ;;
  *) echo "2026-01-01T00:00:00Z" ;;
esac
EOF
chmod +x "$SCRATCH/fakedocker/docker"
run bash -p -c ". '$DEMO/lib.sh'; PATH='$SCRATCH/fakedocker':\$PATH; for m in absent down ok; do FAKE_DOCKER=\$m volume_created_at v; done | tr '\n' ' '"
check "volume_created_at tells absent from an inspection error" '[ "$OUT" = "absent error 2026-01-01T00:00:00Z " ]' "$OUT"
# Audit (finding 4): a failing netstat or tasklist stops the script; it never reads as "port free" or "not alive".
mkdir -p "$SCRATCH/failbin"
printf '#!/usr/bin/env bash\necho "fake failure" >&2\nexit 1\n' >"$SCRATCH/failbin/netstat"
printf '#!/usr/bin/env bash\necho "fake failure" >&2\nexit 1\n' >"$SCRATCH/failbin/tasklist"
chmod +x "$SCRATCH/failbin/netstat" "$SCRATCH/failbin/tasklist"
run bash -p -c ". '$DEMO/lib.sh'; PATH='$SCRATCH/failbin':\$PATH; port_listening 1 && echo busy || echo free"
check "a failing netstat stops the script (never 'free')" '[ "$CODE" = 1 ] && [[ "$OUT" == *"netstat failed"* ]] && [[ "$OUT" != *free* ]]' "$OUT"
run bash -p -c ". '$DEMO/lib.sh'; PATH='$SCRATCH/failbin':\$PATH; java_pid_alive 4242 && echo alive || echo dead"
check "a failing tasklist stops the script (never 'not alive')" '[ "$CODE" = 1 ] && [[ "$OUT" == *"tasklist failed"* ]] && [[ "$OUT" != *dead* ]]' "$OUT"
expect "start: a failing netstat refuses" 1 "netstat failed" -- env PATH="$SCRATCH/failbin:$PATH" DEMO_START_PORT=$FREE_PORT bash -p "$DEMO/start.sh" "$TODAY"
# The check-2 outcome after the kill, with canned answers.
outcome_case() { # <sessions answers...> -- <rows answer> : prints status and line
  bash -p -c ". '$DEMO/lib.sh'; n=0; runner() { case \"\$1\" in *pg_stat_activity*) n=\$((n+1)); [ \"$1\" = fail ] && return 1; [ \"$1\" = open ] && { echo 1; return 0; }; echo 0 ;; *) [ \"$2\" = fail ] && return 1; echo $2 ;; esac; }; out=\"\$(seed_outcome_after_kill runner 1)\"; echo \"\$? \$out\""
}
run outcome_case closed 0
check "outcome: no session left and empty tables is a rollback (0)" '[[ "$OUT" == "0 rolled back"* ]]' "$OUT"
run outcome_case closed 7
check "outcome: a commit between the last log check and the kill is 'committed' (1)" '[[ "$OUT" == "1 committed"* ]]' "$OUT"
run outcome_case open 0
check "outcome: a session still open at the timeout is undetermined (2)" '[[ "$OUT" == "2 1 JDBC session"* ]]' "$OUT"
run outcome_case fail 0
check "outcome: an unreadable database is undetermined (3)" '[[ "$OUT" == "3 the database could not be read"* ]]' "$OUT"

echo "== start.sh, refusals and dry runs"
S=(env DEMO_START_PORT=$FREE_PORT bash -p "$DEMO/start.sh")
expect "no argument" 1 "usage:" -- "${S[@]}"
expect "two arguments" 1 "usage:" -- "${S[@]}" "$TODAY" extra
expect "not YYYY-MM-DD" 1 "is not a YYYY-MM-DD date" -- "${S[@]}" 2026-1-01
expect "an option instead of a date" 1 "is not a YYYY-MM-DD date" -- "${S[@]}" --spring.profiles.active=dev
expect "not a calendar date" 1 "is not a calendar date" -- "${S[@]}" 2026-02-30
expect "after today" 1 "is after today" -- "${S[@]}" "$TOMORROW"
expect "E2E_ALLOW_REAL_FACILITY_WRITES set (even empty)" 1 "E2E_ALLOW_REAL_FACILITY_WRITES is set" -- \
  env E2E_ALLOW_REAL_FACILITY_WRITES= "${S[@]}" "$TODAY"
for var in SPRING_DOCKER_COMPOSE_FILE SPRING_PROFILES_ACTIVE SPRING_DATASOURCE_URL spring_docker_compose_file \
  spring.docker.compose.file SERVER_ADDRESS MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE LOGGING_LEVEL_ROOT \
  LABPLATFORM_ASSISTANT_ENABLED FLYWAY_URL HIBERNATE_DIALECT COMPOSE_PROJECT_NAME COMPOSE_FILE DOCKER_HOST \
  DOCKER_CONTEXT; do
  run env "$var=$MARK" "${S[@]}" "$TODAY"
  check "inherited $var refused, by name only" \
    '[ "$CODE" = 1 ] && [[ "$OUT" == *"could redirect"*"$var"* ]] && [[ "$OUT" != *"$MARK"* ]]' "$OUT"
done
expect "DEMO_START_PORT outside test mode" 1 "own DEMO_* namespace are not allowed" -- \
  env -u DEMO_TEST -u DEMO_STATE_DIR -u DEMO_TEST_ENV_FILE DEMO_START_PORT=$FREE_PORT bash -p "$DEMO/start.sh" "$TODAY"
expect "missing .env" 1 "the repo-root .env is missing" -- env DEMO_TEST_ENV_FILE="$SCRATCH/none.env" "${S[@]}" "$TODAY"
expect "port held" 1 "already listens on port $BUSY_PORT" -- env DEMO_START_PORT=$BUSY_PORT bash -p "$DEMO/start.sh" "$TODAY"
expect "lock free: taken; today" 0 "the lock is free; it would be taken" -- "${S[@]}" "$TODAY"
expect "lock free: yesterday (early case)" 0 "--labplatform.seed.anchor=$YESTERDAY" -- "${S[@]}" "$YESTERDAY"
run "${S[@]}" "$TODAY"
check "the dry-run command passes exactly the pinned arguments, nothing else, no secret" \
  '[[ "$OUT" == *"$EXPECTED_DRY_ARGS" ]] && [[ "$OUT" != *assistant* ]] && no_leak "$OUT"' "$OUT"
# The three secret names may only come from the env file: inherited, in any case, they are refused by name.
for var in JWT_SECRET jwt_secret SEED_USER_PASSWORD Seed_User_Password POSTGRES_PASSWORD postgres_password; do
  run env "$var=$MARK" "${S[@]}" "$TODAY"
  check "inherited secret name $var refused, by name only" \
    '[ "$CODE" = 1 ] && [[ "$OUT" == *"$var"* ]] && [[ "$OUT" != *"$MARK"* ]]' "$OUT"
done
# --no-seed: the same guarded start without the seed flag and anchor.
expect "--no-seed with an extra argument" 1 "usage:" -- "${S[@]}" --no-seed "$TODAY"
expect "--seed is not an option" 1 "is not a YYYY-MM-DD date" -- "${S[@]}" --seed
run "${S[@]}" --no-seed
check "--no-seed dry run: the same pinned arguments without the seed flag and anchor" \
  '[ "$CODE" = 0 ] && [[ "$OUT" == *"$(expected_args "" "<run folder>/compose.env" "<run folder>/secrets/")" ]] && [[ "$OUT" != *labplatform.seed* ]]' "$OUT"
for var in SPRING_DOCKER_COMPOSE_FILE spring.datasource.url LOGGING_PATTERN_CONSOLE COMPOSE_PROJECT_NAME DOCKER_HOST JWT_SECRET; do
  run env "$var=$MARK" "${S[@]}" --no-seed
  check "--no-seed: inherited $var refused, by name only" \
    '[ "$CODE" = 1 ] && [[ "$OUT" == *"$var"* ]] && [[ "$OUT" != *"$MARK"* ]]' "$OUT"
done
expect "--no-seed: E2E_ALLOW_REAL_FACILITY_WRITES refused" 1 "E2E_ALLOW_REAL_FACILITY_WRITES is set" -- \
  env E2E_ALLOW_REAL_FACILITY_WRITES=1 "${S[@]}" --no-seed
printf '%s\n' "JWT_SECRET=x" "SEED_USER_PASSWORD=y" "POSTGRES_PASSWORD=z" "spring.datasource.url=x" >"$SCRATCH/bad-ns.env"
expect "--no-seed: the env file's rules apply" 1 "is not one of" -- \
  env DEMO_TEST_ENV_FILE="$SCRATCH/bad-ns.env" "${S[@]}" --no-seed
expect "--no-seed: port held" 1 "already listens on port $BUSY_PORT" -- \
  env DEMO_START_PORT=$BUSY_PORT bash -p "$DEMO/start.sh" --no-seed
mkdir "$LOCK"
expect "lock held by another job (no owner file)" 1 "held by another job" -- "${S[@]}" "$TODAY"
printf 'token=%s\nkind=recreate\n' 0123 >"$OWNER"
expect "lock held by a volume recreate" 1 "held by another job" -- "${S[@]}" "$TODAY"
printf 'token=%s\nkind=demo-start\n' 0123 >"$OWNER"
expect "demo lock without a PID file" 1 "recorded no backend PID" -- "${S[@]}" "$TODAY"
echo "$JAVA_WINPID" >"$STATE/demo-backend.pid"
expect "recorded PID still a live java.exe" 1 "still a live java.exe" -- "${S[@]}" "$TODAY"
echo "$BASH_WINPID" >"$STATE/demo-backend.pid"
expect "recorded PID reused by a non-java program: take over" 0 "would be taken over" -- "${S[@]}" "$TODAY"
echo 4194300 >"$STATE/demo-backend.pid"
expect "recorded PID gone: take over" 0 "would be taken over" -- "${S[@]}" "$TODAY"
expect "takeover refused while the port is held" 1 "already listens on port $BUSY_PORT" -- \
  env DEMO_START_PORT=$BUSY_PORT bash -p "$DEMO/start.sh" "$TODAY"
mkdir "$LOCK.transfer"
expect "refused while an ownership transfer is in progress" 1 "being changed by another demo script" -- "${S[@]}" "$TODAY"
rmdir "$LOCK.transfer"
check "dry runs left the lock and the PID file as they were" \
  '[ "$(sed -n "s/^token=//p" "$OWNER")" = 0123 ] && [ "$(cat "$STATE/demo-backend.pid")" = 4194300 ]'
clear_state

echo "== the env file's strict rules (read_demo_secrets)"
GOOD1="JWT_SECRET=$FAKE_JWT"
GOOD2="SEED_USER_PASSWORD=$FAKE_SEED"
GOOD3="POSTGRES_PASSWORD=$FAKE_PG"
envfile() { # <printf format> <args...>: writes $SCRATCH/case.env byte for byte
  local format="$1"
  shift
  # shellcheck disable=SC2059
  printf "$format" "$@" >"$SCRATCH/case.env"
}
envrun() { # a dry-run start with $SCRATCH/case.env
  run env DEMO_TEST_ENV_FILE="$SCRATCH/case.env" "${S[@]}" "$TODAY"
}
refused() { # <name> <text in the refusal>
  REFUSED_TEXT="$2"
  check "$1" '[ "$CODE" = 1 ] && [[ "$OUT" == *"must hold exactly"* ]] && [[ "$OUT" == *"$REFUSED_TEXT"* ]] && no_leak "$OUT"' "$OUT"
}
envfile '%s\n' "# a comment" "" "$GOOD1" "$GOOD2" "$GOOD3"
envrun
check "the three secrets as NAME=value lines, with a comment and a blank line: accepted, nothing shown" \
  '[ "$CODE" = 0 ] && no_leak "$OUT"' "$OUT"
envfile '%s\r\n' "$GOOD1" "$GOOD2" "$GOOD3"
envrun
check "CRLF line ends: accepted" '[ "$CODE" = 0 ] && no_leak "$OUT"' "$OUT"
envfile '%s\n%s\n%s' "$GOOD1" "$GOOD2" "$GOOD3"
envrun
check "no final newline: accepted" '[ "$CODE" = 0 ]' "$OUT"
# Bare carriage returns: Java's line reader ends a line at a bare CR, so these would hide a property from a
# line-feed reader. Refused.
envfile '%s\r%s\n%s\n%s\n%s\n' "# comment" 'logging.pattern.console=${JWT_SECRET}%n' "$GOOD1" "$GOOD2" "$GOOD3"
envrun
refused "a property hidden after a comment by a bare CR: refused" "line 1: a carriage return inside the line"
envfile '%s\r%s\n%s\n%s\n' "$GOOD1" 'logging.pattern.console=${JWT_SECRET}%n' "$GOOD2" "$GOOD3"
envrun
refused "a property hidden after an allowed value by a bare CR: refused" "line 1: a carriage return inside the line"
envfile '%s\n%s\n%s\r' "$GOOD1" "$GOOD2" "$GOOD3"
envrun
refused "a bare CR at the end of the file: refused" "a carriage return not followed by a line feed"
envfile '\357\273\277%s\n%s\n%s\n' "$GOOD1" "$GOOD2" "$GOOD3"
envrun
refused "a byte order mark: refused" "byte order mark"
envfile '%s\n' "$GOOD1" "$GOOD2" "$GOOD3" "spring.docker.compose.enabled=false"
envrun
refused "spring.docker.compose.enabled=false: refused by name" "spring.docker.compose.enabled is not one of"
envfile '%s\n' "$GOOD1" "$GOOD2" "$GOOD3" "SPRING_DATASOURCE_URL=jdbc:postgresql://127.0.0.1:5433/labplatform"
envrun
refused "SPRING_DATASOURCE_URL: refused by name, its value not shown" "SPRING_DATASOURCE_URL is not one of"
check "... the refused value does not appear" '[[ "$OUT" != *5433* ]]' "$OUT"
envfile '%s\n' "$GOOD1" "$GOOD2" "$GOOD3" 'logging.pattern.console=${JWT_SECRET}%n'
envrun
refused "a logging pattern that would print a secret: refused" "logging.pattern.console is not one of"
envfile '%s\n' "$GOOD1" "$GOOD2" "$GOOD3" "UNKNOWN_KEY=$MARK"
envrun
refused "an unknown plain key: refused by name" "UNKNOWN_KEY is not one of"
check "... its value not shown" '[[ "$OUT" != *"$MARK"* ]]' "$OUT"
envfile '%s\n' "$GOOD1" "$GOOD2" "$GOOD3" "$MARK lower case $MARK"
envrun
refused "a line that is not NAME=value: refused by line number, not shown" "line 4: not NAME=value with an allowed name (line not shown)"
check "... its content not shown" '[[ "$OUT" != *"$MARK"* ]]' "$OUT"
envfile '%s\n' "  $GOOD1" "$GOOD2" "$GOOD3"
envrun
refused "leading whitespace before a name: refused" "line 1"
envfile '%s\n' "JWT_SECRET : $FAKE_JWT" "$GOOD2" "$GOOD3"
envrun
refused "a ':' separator: refused" "line 1"
envfile '%s\n' "export $GOOD1" "$GOOD2" "$GOOD3"
envrun
refused "'export NAME=value': refused" "line 1"
envfile '%s\n' "jwt_secret=$FAKE_JWT" "$GOOD2" "$GOOD3"
envrun
refused "a secret name in another case: refused" "jwt_secret is not one of"
envfile '%s\n' "$GOOD1" "$GOOD2" "$GOOD3" "JWT_SECRET=second"
envrun
refused "a duplicate name: refused" "JWT_SECRET appears twice"
envfile '%s\n' "$GOOD1" "$GOOD3"
envrun
refused "a missing name: refused" "SEED_USER_PASSWORD is missing"
envfile '%s\n' "JWT_SECRET=" "$GOOD2" "$GOOD3"
envrun
refused "an empty value: refused" "JWT_SECRET is empty"
envfile '%s\n' 'JWT_SECRET=abc\' "spring.docker.compose.enabled=false" "$GOOD2" "$GOOD3"
envrun
refused "a value ending in a backslash (a properties continuation): refused" "JWT_SECRET ends with a backslash"
envfile '%s\n' "! $GOOD1" "$GOOD1" "$GOOD2" "$GOOD3"
envrun
refused "a '!' line (a properties comment) is not a comment here: refused" "line 1"
printf '%s\n' "$GOOD1" "$GOOD2" "$GOOD3" "COMPOSE_PROJECT_NAME=nphrl-labplatform" >"$SCRATCH/bad.env"
expect "recreate: the env file's rules apply" 1 "COMPOSE_PROJECT_NAME is not one of" -- \
  env DEMO_TEST_ENV_FILE="$SCRATCH/bad.env" bash -p "$DEMO/recreate-volume.sh" "$RP" "$RV" --check
expect "sentinel: the env file's rules apply" 1 "COMPOSE_PROJECT_NAME is not one of" -- \
  env SENTINEL_DEV_PROJECT=nphrl-s37-throwaway SENTINEL_DEV_COMPOSE_FILE="$SCRATCH/bad.env" \
  SENTINEL_ENV_FILE="$SCRATCH/bad.env" DEMO_TEST_REHEARSAL_VOLUME=nphrl-s37-throwaway-standin bash -p "$DEMO/sentinel.sh" plant
for var in JWT_SECRET POSTGRES_PASSWORD; do
  expect "recreate: inherited $var refused" 1 "$var" -- env "$var=$MARK" bash -p "$DEMO/recreate-volume.sh" "$RP" "$RV" --check
done

echo "== start.sh, real runs with the fake backend and builder"
# JVM option variables carry a fake secret marker; it must reach no output, log or build log.
run env FAKE_MODE=fail-before-start JAVA_TOOL_OPTIONS="-Dfake.secret=$MARK" JDK_JAVA_OPTIONS="-Dfake.secret=$MARK" \
  _JAVA_OPTIONS="-Dfake.secret=$MARK" MAVEN_OPTS="-Dfake.secret=$MARK" MAVEN_ARGS="-Dfake.secret=$MARK" \
  "${START_REAL[@]}" "$TODAY"
check "failure before 'Starting': lock released, 'never started'" \
  '[ "$CODE" != 0 ] && [[ "$OUT" == *"never started; the lock is released"* ]] && [ ! -d "$LOCK" ] && [ ! -d "$LOCK.transfer" ]' "$OUT"
check "the log's first line names this run's token" \
  'head -n 1 "$STATE/demo-backend.log" | grep -Eq "^demo start run [0-9a-f]{32} anchor $TODAY$"'
check "no fake secret in the output, the log or the build log (JVM and Maven option variables removed)" \
  '! grep -rq "$MARK" "$STATE" && [[ "$OUT" != *"$MARK"* ]] && grep -q "MAVEN_OPTS=unset JAVA_TOOL_OPTIONS=unset MAVEN_SKIP_RC=1" "$STATE/demo-build.log" && ! grep -q "Picked up" "$STATE/demo-build.log" "$STATE/demo-backend.log"' \
  "$(cat "$STATE/demo-build.log" 2>/dev/null)"
check "the first start built (no preparation marker yet)" '[ "$(wc -l <"$FAKE_BUILD_COUNT")" -eq 1 ] && [ -f "$FAKE_BACKEND_DIR/target/demo-classpath.ok" ]'
run env FAKE_MODE=fail-before-start "${START_REAL[@]}" "$TODAY"
check "a second start on unchanged sources does not build" '[ "$(wc -l <"$FAKE_BUILD_COUNT")" -eq 1 ]' "$OUT"
sleep 1.1
touch "$FAKE_BACKEND_DIR/src/main/A.java"
run env FAKE_MODE=fail-before-start "${START_REAL[@]}" "$TODAY"
check "a source change builds once (the classpath file itself left untouched)" '[ "$(wc -l <"$FAKE_BUILD_COUNT")" -eq 2 ]' "$OUT"
run env FAKE_MODE=fail-before-start "${START_REAL[@]}" "$TODAY"
check "... and the start after it does not build again" '[ "$(wc -l <"$FAKE_BUILD_COUNT")" -eq 2 ]' "$OUT"
clear_state

# A delayed start: the PID and run files appear only once the backend has logged "Starting".
start_bg delayed FAKE_DELAY_MS=3000 FAKE_LIFE_MS=4000 FAKE_ARGS_FILE="$(cygpath -w "$SCRATCH/args.txt")"
DELAYED=$BG_PID
wait_for "$STATE/demo-backend.log"
check "delayed start: the lock is held and no PID file exists before 'Starting'" '[ -d "$LOCK" ] && [ ! -f "$STATE/demo-backend.pid" ]'
for _ in $(seq 1 40); do [ -f "$STATE/demo-backend.run" ] && break; sleep 0.25; done
FAKE_PID="$(cat "$STATE/demo-backend.pid" 2>/dev/null)"
check "delayed start: the PID file names the backend's own PID, which is a live java.exe" \
  '[ -n "$FAKE_PID" ] && grep -q "with PID $FAKE_PID " "$STATE/demo-backend.log" && bash -p -c ". \"$DEMO/lib.sh\"; java_pid_alive $FAKE_PID"'
check "delayed start: the run file carries the log's token, the PID and the ps -W identity" \
  '[ "$(sed -n "s/^token=//p" "$STATE/demo-backend.run")" = "$(head -n 1 "$STATE/demo-backend.log" | cut -d" " -f4)" ] && grep -qx "pid=$FAKE_PID" "$STATE/demo-backend.run" && grep -q "^identity=.*|.*/bin/java" "$STATE/demo-backend.run"' \
  "$(cat "$STATE/demo-backend.run" 2>/dev/null)"
check "the owner file records the start script's PID and start time (information only)" \
  'grep -Eq "^script_pid=[0-9]+$" "$OWNER" && grep -Eq "^script_started=.+" "$OWNER"' "$(cat "$OWNER" 2>/dev/null)"
wait "$DELAYED"
OUT="$(cat "$SCRATCH/delayed.out")"
check "a backend that ends without Ctrl-C keeps the lock and the PID file for the relaunch" \
  '[[ "$OUT" == *"ended without Ctrl-C"* ]] && [ -d "$LOCK" ] && [ "$(cat "$STATE/demo-backend.pid")" = "$FAKE_PID" ]' "$OUT"
check "the backend got exactly the pinned arguments" \
  '[ "$(recorded_args "$SCRATCH/args.txt")" = "$EXPECTED_REAL_ARGS " ]' "$(cat "$SCRATCH/args.txt" 2>/dev/null)"
check "the backend read both application secrets from <run>/.env exactly (Spring's loader), none in its or a child's environment; compose.env exact; no variant; its secrets directory the run's own, empty" \
  'grep -qF "$FAKE_OK" "$STATE/demo-backend.log"' "$(grep "fake backend" "$STATE/demo-backend.log" 2>/dev/null)"
check "no secret or decoy marker in the arguments, the script output, the log or any state file" \
  'no_leak "$(cat "$SCRATCH/args.txt")" "$OUT" && state_clean' "$OUT"
check "the run's working folder was removed after the run" '[ -z "$(ls -d "$STATE"/demo-run.* 2>/dev/null)" ]' "$(ls -la "$STATE")"
run env FAKE_MODE=fail-before-start "${START_REAL[@]}" "$TODAY"
check "the relaunch takes over the stopped run's lock, then releases it" \
  '[[ "$OUT" == *"took over the lock"* ]] && [[ "$OUT" == *"lock is released"* ]] && [ ! -d "$LOCK" ] && [ ! -d "$LOCK.transfer" ]' "$OUT"
clear_state

echo "== start.sh, arrival orders around the lock (finding 1)"
owner_token() { sed -n 's/^token=//p' "$OWNER" 2>/dev/null; }
REFUSED_CHANGED="the lock changed since it was inspected"
REFUSED_TRANSFER="being changed by another demo script"

# 1. Two takeovers inspect the same stopped run at once: exactly one wins.
stale_demo_lock aaaa 4194300
start_bg take-a DEMO_TEST_PAUSE_AT=before-takeover:2 FAKE_MODE=fail-before-start
RA=$BG_PID
start_bg take-b DEMO_TEST_PAUSE_AT=before-takeover:2 FAKE_MODE=fail-before-start
RB=$BG_PID
wait "$RA" "$RB"
TA="$(cat "$SCRATCH/take-a.out")"
TB="$(cat "$SCRATCH/take-b.out")"
WINS=0
LOSSES=0
for o in "$TA" "$TB"; do
  [[ "$o" == *"took over the lock"* ]] && WINS=$((WINS + 1))
  [[ "$o" == *"$REFUSED_CHANGED"* ]] && LOSSES=$((LOSSES + 1))
done
check "two takeovers at once: one wins, the other refuses" '[ "$WINS" = 1 ] && [ "$LOSSES" = 1 ]' "$TA
---
$TB"
clear_state

# 2. B arrives while A holds the transfer, before A removed the stopped run's files.
stale_demo_lock aaaa 4194300
start_bg a2 DEMO_TEST_PAUSE_AT=takeover-holding:10 FAKE_MODE=fail-before-start
RA=$BG_PID
wait_for "$STATE"/paused.takeover-holding.*
check "A paused inside the takeover, the stopped run's PID file still present" '[ -f "$STATE/demo-backend.pid" ] && [ "$(owner_token)" = aaaa ]'
run env FAKE_MODE=fail-before-start "${START_REAL[@]}" "$TODAY"
check "B arriving before A's clean-up refuses (transfer in progress)" '[ "$CODE" = 1 ] && [[ "$OUT" == *"$REFUSED_TRANSFER"* ]]' "$OUT"
wait "$RA"
check "... and A completes its takeover" '[[ "$(cat "$SCRATCH/a2.out")" == *"took over the lock"* ]]' "$(cat "$SCRATCH/a2.out")"
clear_state

# 3. B arrives after A removed the stopped run's files but before A published its owner file.
stale_demo_lock aaaa 4194300
start_bg a3 DEMO_TEST_PAUSE_AT=takeover-before-publish:10 FAKE_MODE=fail-before-start
RA=$BG_PID
wait_for "$STATE"/paused.takeover-before-publish.*
check "A paused after its clean-up: no PID or run file, the old owner file not yet replaced" \
  '[ ! -f "$STATE/demo-backend.pid" ] && [ ! -f "$STATE/demo-backend.run" ] && [ "$(owner_token)" = aaaa ]'
run env FAKE_MODE=fail-before-start "${START_REAL[@]}" "$TODAY"
check "B arriving between A's clean-up and A's publication refuses" '[ "$CODE" = 1 ] && [[ "$OUT" == *"$REFUSED_TRANSFER"* ]]' "$OUT"
wait "$RA"
check "... and A completes its takeover" '[[ "$(cat "$SCRATCH/a3.out")" == *"took over the lock"* ]]' "$(cat "$SCRATCH/a3.out")"
clear_state

# 4. B inspected the stopped run before A took over, and tries only after A published: B refuses.
stale_demo_lock aaaa 4194300
start_bg b4 DEMO_TEST_PAUSE_AT=before-takeover:8 FAKE_MODE=fail-before-start
RB=$BG_PID
wait_for "$STATE"/paused.before-takeover.*
start_bg a4 FAKE_DELAY_MS=12000 FAKE_MODE=fail-before-start
RA=$BG_PID
for _ in $(seq 1 120); do [ -n "$(owner_token)" ] && [ "$(owner_token)" != aaaa ] && break; sleep 0.25; done
A_TOKEN="$(owner_token)"
check "A took over first and published its owner file" '[ -n "$A_TOKEN" ] && [ "$A_TOKEN" != aaaa ]' "$(cat "$SCRATCH/a4.out")"
wait "$RB"
check "B, which inspected the old owner, refuses after A's publication; A still owns the lock" \
  '[[ "$(cat "$SCRATCH/b4.out")" == *"$REFUSED_CHANGED"* ]] && [ "$(owner_token)" = "$A_TOKEN" ]' "$(cat "$SCRATCH/b4.out")"
wait "$RA"
clear_state

# 5. B arrives after A published, while A's backend is still starting (no PID file yet): B refuses.
stale_demo_lock aaaa 4194300
start_bg a5 FAKE_DELAY_MS=8000 FAKE_MODE=fail-before-start
RA=$BG_PID
for _ in $(seq 1 120); do [ -n "$(owner_token)" ] && [ "$(owner_token)" != aaaa ] && break; sleep 0.25; done
run env FAKE_MODE=fail-before-start "${START_REAL[@]}" "$TODAY"
check "B arriving after A's publication (A still starting) refuses: no PID recorded" \
  '[ "$CODE" = 1 ] && [[ "$OUT" == *"recorded no backend PID"* ]]' "$OUT"
wait "$RA"
clear_state

# 6. A free lock: B arrives after A's mkdir and clean-up, before A's owner file: B refuses; A removed the stale PID file first.
echo 4194300 >"$STATE/demo-backend.pid"
start_bg a6 DEMO_TEST_PAUSE_AT=free-before-publish:10 FAKE_MODE=fail-before-start
RA=$BG_PID
wait_for "$STATE"/paused.free-before-publish.*
check "A (free lock) removed the stale PID file before publishing" '[ -d "$LOCK" ] && [ ! -f "$OWNER" ] && [ ! -f "$STATE/demo-backend.pid" ]'
run env FAKE_MODE=fail-before-start "${START_REAL[@]}" "$TODAY"
check "B arriving before A's owner file refuses (held by another job)" '[ "$CODE" = 1 ] && [[ "$OUT" == *"held by another job"* ]]' "$OUT"
wait "$RA"
check "... and A released its lock at the end" '[ ! -d "$LOCK" ]' "$(cat "$SCRATCH/a6.out")"
clear_state

# 7. The lock released and taken by another job (no owner file) while B paused before its takeover.
stale_demo_lock bbbb 4194300
start_bg b7 DEMO_TEST_PAUSE_AT=before-takeover:3
RB=$BG_PID
wait_for "$STATE"/paused.before-takeover.*
rm -f "$OWNER" "$STATE/demo-backend.pid" "$STATE/demo-backend.run"
rmdir "$LOCK"
mkdir "$LOCK"
wait "$RB"
check "lock taken by another job meanwhile: B refuses; that job's lock folder untouched; no transfer left" \
  '[[ "$(cat "$SCRATCH/b7.out")" == *"$REFUSED_CHANGED"* ]] && [ -d "$LOCK" ] && [ -z "$(ls -A "$LOCK")" ] && [ ! -d "$LOCK.transfer" ]' \
  "$(cat "$SCRATCH/b7.out")"
clear_state

# 8. Release versus takeover, the release first: A holds the transfer while releasing; B refuses.
release_bg() { # <name> <token> [VAR=value ...]: lib.sh's release_owned_lock in the background, prints released=<status>
  local name="$1" token="$2"
  shift 2
  env "$@" bash -p -c ". '$DEMO/lib.sh'; release_owned_lock '$LOCK' '$token' '$STATE/demo-backend.pid' '$STATE/demo-backend.run'; echo released=\$?" \
    >"$SCRATCH/$name.out" 2>&1 &
  BG_PID=$!
}
stale_demo_lock rrrr 4194300
release_bg r8 rrrr DEMO_TEST_PAUSE_AT=release-holding:10
RA=$BG_PID
wait_for "$STATE"/paused.release-holding.*
run env FAKE_MODE=fail-before-start "${START_REAL[@]}" "$TODAY"
check "a takeover while the owner is releasing refuses (transfer in progress)" '[ "$CODE" = 1 ] && [[ "$OUT" == *"$REFUSED_TRANSFER"* ]]' "$OUT"
wait "$RA"
check "... and the release completes: no lock, no transfer, no PID file" \
  '[[ "$(cat "$SCRATCH/r8.out")" == *"released=0"* ]] && [ ! -d "$LOCK" ] && [ ! -d "$LOCK.transfer" ] && [ ! -f "$STATE/demo-backend.pid" ]' \
  "$(cat "$SCRATCH/r8.out")"
clear_state
# ... and a takeover that inspected before the release, trying after it: refuses, leaves nothing behind.
stale_demo_lock rrrr 4194300
start_bg b8 DEMO_TEST_PAUSE_AT=before-takeover:4 FAKE_MODE=fail-before-start
RB=$BG_PID
wait_for "$STATE"/paused.before-takeover.*
release_bg r8b rrrr
wait "$BG_PID"
wait "$RB"
check "a takeover after the owner's release refuses and leaves no lock or transfer behind" \
  '[[ "$(cat "$SCRATCH/r8b.out")" == *"released=0"* ]] && [[ "$(cat "$SCRATCH/b8.out")" == *"$REFUSED_CHANGED"* ]] && [ ! -d "$LOCK" ] && [ ! -d "$LOCK.transfer" ]' \
  "$(cat "$SCRATCH/b8.out")"
clear_state

# 9. Release versus takeover, the takeover first: the old owner's release waits, then finds it is no longer the owner.
stale_demo_lock rrrr 4194300
start_bg b9 DEMO_TEST_PAUSE_AT=takeover-holding:3 FAKE_MODE=fail-before-start FAKE_DELAY_MS=6000
RB=$BG_PID
wait_for "$STATE"/paused.takeover-holding.*
release_bg r9 rrrr
RA=$BG_PID
wait "$RA"
check "the old owner's release, arriving during a takeover, waits and then releases nothing" \
  '[[ "$(cat "$SCRATCH/r9.out")" == *"released=1"* ]] && [ -d "$LOCK" ] && [ -n "$(owner_token)" ] && [ "$(owner_token)" != rrrr ]' \
  "$(cat "$SCRATCH/r9.out")"
wait "$RB"
check "... and the takeover went through" '[[ "$(cat "$SCRATCH/b9.out")" == *"took over the lock"* ]]' "$(cat "$SCRATCH/b9.out")"
clear_state

# 10. Release only by the owner: the owner file changes while the run fails before "Starting".
start_bg owned FAKE_MODE=fail-before-start FAKE_DELAY_MS=3000
RA=$BG_PID
wait_for "$STATE/demo-backend.log"
printf 'token=%s\nkind=demo-start\n' eeee >"$OWNER"
wait "$RA"
OUT="$(cat "$SCRATCH/owned.out")"
check "a run that no longer owns the lock does not release it" \
  '[[ "$OUT" == *"no longer this run"* ]] && [ "$(owner_token)" = eeee ]' "$OUT"
clear_state

# 11. A's backend ends without Ctrl-C; B takes the lock over before A's finish records the PID: A writes nothing.
start_bg a11 DEMO_TEST_PAUSE_AT=finish-before-record:10 FAKE_LIFE_MS=3000
RA=$BG_PID
wait_for "$STATE"/paused.finish-before-record.*
A_PID="$(cat "$STATE/demo-backend.pid" 2>/dev/null)"
start_bg b11 FAKE_DELAY_MS=15000 FAKE_MODE=fail-before-start
RB=$BG_PID
for _ in $(seq 1 120); do grep -q "took over the lock" "$SCRATCH/b11.out" 2>/dev/null && break; sleep 0.25; done
B_TOKEN="$(owner_token)"
wait "$RA"
check "A, taken over while finishing, writes no PID into B's state and releases nothing" \
  '[ -n "$A_PID" ] && grep -q "took over the lock" "$SCRATCH/b11.out" && [[ "$(cat "$SCRATCH/a11.out")" == *"another start took it over"* ]] && [ ! -f "$STATE/demo-backend.pid" ] && [ "$(owner_token)" = "$B_TOKEN" ] && [ -d "$LOCK" ]' \
  "$(cat "$SCRATCH/a11.out")
---
$(cat "$SCRATCH/b11.out")"
wait "$RB"
clear_state

echo "== start.sh --no-seed, real run (finding 3)"
rm -f "$SCRATCH/args-ns.txt"
run env FAKE_MODE=fail-before-start FAKE_ARGS_FILE="$(cygpath -w "$SCRATCH/args-ns.txt")" "${START_REAL[@]}" --no-seed
check "--no-seed: the guarded start runs with exactly the pinned arguments, no seed flag or anchor" \
  '[ "$(recorded_args "$SCRATCH/args-ns.txt")" = "$EXPECTED_NOSEED_REAL_ARGS " ]' "$(cat "$SCRATCH/args-ns.txt" 2>/dev/null)"
check "--no-seed: the log's first line says no-seed; secrets through the environment; nothing leaked; lock released" \
  'head -n 1 "$STATE/demo-backend.log" | grep -Eq "^demo start run [0-9a-f]{32} no-seed$" && grep -qF "$FAKE_OK" "$STATE/demo-backend.log" && no_leak "$OUT" && state_clean && [ ! -d "$LOCK" ]' "$OUT"
clear_state

echo "== clean-up that fails (finding 4)"
# A takeover whose stale run file cannot be removed (it is a folder here): refused, ownership unchanged, nothing
# launched, the mutex released.
stale_demo_lock ffff 4194300
rm -f "$STATE/demo-backend.run"
mkdir "$STATE/demo-backend.run"
rm -f "$SCRATCH/args-f4.txt"
run env FAKE_ARGS_FILE="$(cygpath -w "$SCRATCH/args-f4.txt")" "${START_REAL[@]}" "$TODAY"
check "takeover with a stale file that cannot be removed: refused, owner unchanged, no launch, no mutex left" \
  '[ "$CODE" = 1 ] && [[ "$OUT" == *"could not be removed"* ]] && [ "$(owner_token)" = ffff ] && [ ! -f "$SCRATCH/args-f4.txt" ] && [ ! -d "$LOCK.transfer" ] && [ -f "$STATE/demo-backend.pid" ]' "$OUT"
clear_state
# The free path: a stale run file that cannot be removed: refused before the owner file is published; the bare lock
# is removed again; nothing launched.
mkdir "$STATE/demo-backend.run"
run env FAKE_ARGS_FILE="$(cygpath -w "$SCRATCH/args-f4.txt")" "${START_REAL[@]}" "$TODAY"
check "free lock with a stale file that cannot be removed: refused, no lock left, no launch" \
  '[ "$CODE" = 1 ] && [[ "$OUT" == *"stale PID or run file could not be removed"* ]] && [ ! -d "$LOCK" ] && [ ! -f "$SCRATCH/args-f4.txt" ]' "$OUT"
clear_state
# A release whose state file cannot be removed: fails closed (lock and owner kept), the mutex released.
stale_demo_lock gggg 4194300
rm -f "$STATE/demo-backend.run"
mkdir "$STATE/demo-backend.run"
release_bg r-f4 gggg
wait "$BG_PID"
check "a release whose state file cannot be removed keeps the lock and its owner" \
  '[[ "$(cat "$SCRATCH/r-f4.out")" == *"released=1"* ]] && [ "$(owner_token)" = gggg ] && [ ! -d "$LOCK.transfer" ]' "$(cat "$SCRATCH/r-f4.out")"
clear_state
# record_pid_if_owner when the PID file cannot be written (it is a folder here): 2, nothing claimed.
mkdir -p "$LOCK"
printf 'token=%s\nkind=demo-start\n' hhhh >"$OWNER"
mkdir "$STATE/demo-backend.pid"
run bash -p -c ". '$DEMO/lib.sh'; record_pid_if_owner '$LOCK' hhhh '$STATE/demo-backend.pid' 4242; echo status=\$?"
check "a PID file that cannot be written is reported (status 2), the mutex released" \
  '[[ "$OUT" == *"status=2"* ]] && [ ! -d "$LOCK.transfer" ]' "$OUT"
clear_state

echo "== the run's secret files (confirm round, finding 1)"
# Leftovers of a crashed run: removed first (checked), and said; nothing of them stays.
mkdir -p "$STATE/demo-run.0123456789abcdef0123456789abcdef/app"
printf '%s\n' "JWT_SECRET=S37JWTMARKER-left" >"$STATE/demo-run.0123456789abcdef0123456789abcdef/.env"
printf '%s\n' "POSTGRES_PASSWORD='fake-test-only-password-left'" >"$STATE/demo-run.0123456789abcdef0123456789abcdef/compose.env"
run env FAKE_MODE=fail-before-start "${START_REAL[@]}" "$TODAY"
check "a start removes the secret files a crashed run left, and says so" \
  '[[ "$OUT" == *"removed the secret files left in"*"by an earlier run"* ]] && [ ! -e "$STATE/demo-run.0123456789abcdef0123456789abcdef" ] && state_clean && no_leak "$OUT"' "$OUT"
clear_state
# A leftover that cannot be removed (a folder named .env here): nothing is started.
mkdir -p "$STATE/demo-run.fedcba9876543210fedcba9876543210/.env"
rm -f "$SCRATCH/args-left.txt"
run env FAKE_ARGS_FILE="$(cygpath -w "$SCRATCH/args-left.txt")" "${START_REAL[@]}" "$TODAY"
check "a leftover secret file that cannot be removed stops the start; nothing launched; lock released" \
  '[ "$CODE" = 1 ] && [[ "$OUT" == *"could not be removed; remove them by hand; nothing was started"* ]] && [ ! -f "$SCRATCH/args-left.txt" ] && [ ! -d "$LOCK" ]' "$OUT"
rmdir "$STATE/demo-run.fedcba9876543210fedcba9876543210/.env" "$STATE/demo-run.fedcba9876543210fedcba9876543210"
clear_state
# A build run: the Maven stand-in's environment holds no secret either.
sleep 1.1
touch "$FAKE_BACKEND_DIR/src/main/A.java"
run env FAKE_MODE=fail-before-start "${START_REAL[@]}" "$TODAY"
check "the build's environment holds no secret (the java version probe runs with the same environment)" \
  'grep -q "builder: secret values in environment 0" "$STATE/demo-build.log" && grep -qF "$FAKE_OK" "$STATE/demo-backend.log"' \
  "$(cat "$STATE/demo-build.log" 2>/dev/null)"
check "... and the run's secret files are gone after the run" '[ -z "$(ls -d "$STATE"/demo-run.* 2>/dev/null)" ] && state_clean'
clear_state

echo "== values that cannot pass through unchanged are refused (confirm round, finding 1)"
envfile '%s\n' "JWT_SECRET=abc	tab" "$GOOD2" "$GOOD3"
envrun
refused "a tab in a value: refused" "JWT_SECRET holds a tab, a control or a non-ASCII character"
envfile '%s\n' "$GOOD1" "SEED_USER_PASSWORD=caf$(printf '\303\251')-password" "$GOOD3"
envrun
refused "a non-ASCII character: refused" "SEED_USER_PASSWORD holds a tab, a control or a non-ASCII character"
envfile '%s\n' "$GOOD1" "$GOOD2" "POSTGRES_PASSWORD=it's"
envrun
refused "a single quote in POSTGRES_PASSWORD: refused" "POSTGRES_PASSWORD holds a single quote"

echo "== round trips of awkward values through both readers (confirm round, finding 1)"
RT_DIR="$SCRATCH/rt"
mkdir -p "$RT_DIR"
RT_JWT='   \\\ lead, back\slashes \ # ! = : ~ ` trail   '
RT_SEED='!#=:\ =a: #b !c \u0041 \n'
RT_PG='x $Y ${Z} `w` "q" \ #c = : ; \n'
printf '%s\n' "JWT_SECRET=$RT_JWT" "SEED_USER_PASSWORD=$RT_SEED" "POSTGRES_PASSWORD=$RT_PG" >"$SCRATCH/rt.env"
printf '%s\n' "$RT_JWT" "$RT_SEED" >"$SCRATCH/rt-expected.txt"
printf '%s' "$RT_PG" >"$SCRATCH/rt-expected-pg.txt"
run bash -p -c ". '$DEMO/lib.sh'; check_demo_secrets '$SCRATCH/rt.env' && write_run_secret_files '$RT_DIR' '$SCRATCH/rt.env' && echo written"
check "awkward printable values pass the strict rules and are written" '[[ "$OUT" == *written* ]] && no_leak "$OUT"' "$OUT"
run "$JAVA_BIN" -cp "$FAKE_CP" LoadEnv "$(cygpath -w "$RT_DIR/.env")" "$(cygpath -w "$SCRATCH/rt-expected.txt")"
check "Spring's properties loader reads both values back exactly (spaces, backslashes, #, !, =, :, \\u, \\n literally)" \
  '[ "$OUT" = "round trip JWT_SECRET true SEED_USER_PASSWORD true" ]' "$OUT"
printf '%s\n' 'services:' '  rt:' '    image: busybox' '    environment:' '      P: "${POSTGRES_PASSWORD}"' >"$SCRATCH/rt-compose.yaml"
run bash -p -c "docker compose -p nphrl-s37-roundtrip --env-file '$RT_DIR/compose.env' -f '$SCRATCH/rt-compose.yaml' config --format json \
  | node -e \"let s='';process.stdin.on('data',d=>s+=d).on('end',()=>{const D=String.fromCharCode(36);const v=JSON.parse(s).services.rt.environment.P.split(D+D).join(D);const e=require('fs').readFileSync(process.argv[1],'utf8');console.log(v===e?'compose round trip true':'compose round trip false');});\" '$(cygpath -w "$SCRATCH/rt-expected-pg.txt")'"
check "Compose's env-file reader takes POSTGRES_PASSWORD literally (\$, \${}, backquotes, quotes, backslash, #, =)" \
  '[ "$OUT" = "compose round trip true" ]' "$OUT"
echo "note file modes as Git Bash reports them (600 means owner only; with the usual noacl mount it cannot apply Unix modes): $(stat -c %a "$RT_DIR/.env") $(stat -c %a "$RT_DIR/compose.env")"
run bash -p -c ". '$DEMO/lib.sh'; remove_run_secret_files '$RT_DIR' && echo removed"
check "remove_run_secret_files removes both" '[[ "$OUT" == *removed* ]] && [ ! -e "$RT_DIR/.env" ] && [ ! -e "$RT_DIR/compose.env" ]' "$OUT"

echo "== the inherited environment (confirm round, finding 2)"
for var in DEMO_SECRET_JWT DEMO_SECRET_SEED DEMO_SECRET_PG DEMO_SCRIPT DEMO_ROOT DEMO_HERE DEMO_ENV_FILE DEMO_PORT \
  DEMO_OWN_VARIABLES DEMO_ANYTHING_ELSE; do
  run env "$var=$MARK" "${S[@]}" "$TODAY"
  check "inherited $var refused (the scripts' own DEMO_* namespace), by name only" \
    '[ "$CODE" = 1 ] && [[ "$OUT" == *"own DEMO_* namespace"*"$var"* ]] && [[ "$OUT" != *"$MARK"* ]]' "$OUT"
done
expect "recreate: an inherited DEMO_SECRET_PG refused" 1 "DEMO_SECRET_PG" -- \
  env DEMO_SECRET_PG=unused bash -p "$DEMO/recreate-volume.sh" "$RP" "$RV" --check
expect "watcher: an inherited DEMO_SCRIPT refused" 1 "DEMO_SCRIPT" -- \
  env DEMO_SCRIPT=unused bash -p "$DEMO/check2-watcher.sh" "$RP" 123 after-commit
expect "sentinel: an inherited DEMO_SECRET_JWT refused" 1 "DEMO_SECRET_JWT" -- \
  env DEMO_SECRET_JWT=unused bash -p "$DEMO/sentinel.sh" plant
expect "test inputs outside test mode refused" 1 "own DEMO_* namespace" -- \
  env -u DEMO_TEST DEMO_TEST_LAUNCHER=x bash -p "$DEMO/start.sh" "$TODAY"
expect "inherited shell options (allexport) refused" 1 "SHELLOPTS" -- env SHELLOPTS=allexport "${S[@]}" "$TODAY"
run env 'BASH_FUNC_printf%%=() { builtin printf "$@"; }' "${S[@]}" "$TODAY"
check "an exported function (here one replacing printf) refused, by name" \
  '[ "$CODE" = 1 ] && [[ "$OUT" == *"exported functions"*"BASH_FUNC_printf"* ]]' "$OUT"
printf ': >"%s"\n' "$SCRATCH/bash-env-ran" >"$SCRATCH/bash-env.sh"
run env BASH_ENV="$SCRATCH/bash-env.sh" "${S[@]}" "$TODAY"
check "BASH_ENV: ignored by privileged mode (its code never ran), and still refused by name" \
  '[ "$CODE" = 1 ] && [[ "$OUT" == *"BASH_ENV"* ]] && [ ! -e "$SCRATCH/bash-env-ran" ]' "$OUT"
# Every variable name the scripts use, inherited and exported with a marker: the run works, and the build, the
# backend and a child of the backend see no secret value (the inherited ones were cleared, so no assignment of a
# secret could be exported).
INHERITED=()
for v in $(bash -p -c ". '$DEMO/lib.sh'; echo \$DEMO_OWN_VARIABLES" 2>/dev/null); do
  case "$v" in CDPATH | GLOBIGNORE) continue ;; esac
  INHERITED+=("$v=S37INHERITED")
done
check "the own-variable list was read" '[ "${#INHERITED[@]}" -gt 100 ]' "${#INHERITED[@]}"
sleep 1.1
touch "$FAKE_BACKEND_DIR/src/main/A.java"
run env "${INHERITED[@]}" FAKE_MODE=fail-before-start "${START_REAL[@]}" "$TODAY"
check "every own variable name inherited: the start still runs; no secret in the build's, the backend's or its child's environment" \
  '[[ "$OUT" == *"never started; the lock is released"* ]] && grep -q "builder: secret values in environment 0" "$STATE/demo-build.log" && grep -qF "$FAKE_OK" "$STATE/demo-backend.log" && no_leak "$OUT" && state_clean' \
  "$OUT"
clear_state
# The list is complete: every name the scripts assign is on it (or is a DEMO_* name, refused instead, or only a
# prefix of one command).
ASSIGNED="$(cd "$DEMO" && cat lib.sh start.sh recreate-volume.sh check2-watcher.sh sentinel.sh | grep -vE '^[[:space:]]*#' | {
  code="$(cat)"
  printf '%s\n' "$code" | grep -oE '(^|[[:space:];(])[A-Za-z_][A-Za-z0-9_]*\+?=' | sed -E 's/^[[:space:];(]//; s/\+?=$//'
  printf '%s\n' "$code" | grep -oE '(^|[[:space:];])local [A-Za-z_][A-Za-z0-9_ ]*' | sed -E 's/^[[:space:];]?local //' | tr ' ' '\n'
  printf '%s\n' "$code" | grep -oE 'for [A-Za-z_][A-Za-z0-9_]* in' | sed -E 's/^for //; s/ in$//'
  printf '%s\n' "$code" | grep -oE 'read -r [A-Za-z_][A-Za-z0-9_ ]*' | sed -E 's/^read -r //' | tr ' ' '\n'
} | grep -E '^[A-Za-z_][A-Za-z0-9_]*$' | sort -u)"
OWN=" $(bash -p -c ". '$DEMO/lib.sh'; echo \$DEMO_OWN_VARIABLES" | tr '\n' ' ') "
MISSING=""
for v in $ASSIGNED; do
  case "$v" in
    DEMO_* | in | MSYS_NO_PATHCONV | LC_ALL | POSTGRES_PASSWORD | MAVEN_SKIP_RC | BINMODE | ON_ERROR_STOP | IFS | JWT_SECRET \
      | SEED_USER_PASSWORD | NAME | Compose | RS | n | names | list | seen | eq | r | t | s | k | ch) continue ;;
  esac
  [[ "$OWN" == *" $v "* ]] || MISSING="$MISSING $v"
done
check "every variable name the scripts assign is on DEMO_OWN_VARIABLES" '[ -z "$MISSING" ]' "missing:$MISSING"

echo "== privileged mode (final check, finding 1)"
# Exported functions that would subvert a script. Each leaves a marker file in its own folder if it ever runs and then
# tries to end the script with status 0 (exec true), so that a refusal would look like success: echo, printf, awk,
# exit, return, source, command, builtin, unset (the first command of every script's body), declare, set (the first
# command of lib.sh's body), trap, cd and dirname; and an env that only hides itself from env -0.
fn_env() { # <marker folder>: sets FN_ENV, the exported functions writing their markers there
  local dir="$1" fn
  mkdir -p "$dir"
  FN_ENV=()
  for fn in echo printf awk exit return source command builtin unset declare set trap cd dirname; do
    FN_ENV+=("BASH_FUNC_${fn}%%=() { : >\"$dir/$fn\"; exec true; }")
  done
  FN_ENV+=("BASH_FUNC_env%%=() { : >\"$dir/env\"; if [ \"\$1\" = -0 ]; then printf 'PATH=x\\0'; fi; }")
}
# Positive control: the functions do forge success. The earlier refusal form (echo, then exit 1) ends with status 0
# under them, and their markers show they ran.
CONTROL_DIR="$SCRATCH/fn-control"
fn_env "$CONTROL_DIR"
printf '%s\n' 'if [[ $- == *p* ]]; then' '  : body' 'else' '  echo "refusing" >&2' '  exit 1' 'fi' >"$SCRATCH/old-refusal.sh"
run env "${FN_ENV[@]}" bash "$SCRATCH/old-refusal.sh" # deliberately without -p
check "control: the planted functions make the earlier refusal form (echo; exit 1) end with status 0" \
  '[ "$CODE" = 0 ] && [ -e "$CONTROL_DIR/echo" ]' "$OUT"
printf 'readonly DEMO_REFUSED=run\n' >"$SCRATCH/readonly-refused.sh"
for script in "start.sh $TODAY" "recreate-volume.sh $RP $RV --check" "check2-watcher.sh $RP 123 after-commit" "sentinel.sh plant"; do
  set -- $script
  name="$1"
  shift
  FN_DIR="$SCRATCH/fn-p-$name"
  fn_env "$FN_DIR"
  run env "${FN_ENV[@]}" DEMO_START_PORT=$FREE_PORT bash -p "$DEMO/$name" "$@"
  check "bash -p $name: none of the exported functions ran (the concealing env included); the guard still refuses their names" \
    '[ -z "$(ls -A "$FN_DIR")" ] && [ "$CODE" = 1 ] && [[ "$OUT" == *"exported functions"*"BASH_FUNC_env"* ]]' "$OUT
$(ls "$FN_DIR")"
  # Without -p: the refusal runs no command, so none of the planted functions can turn it into a success; the body's
  # first command (unset) never ran and nothing was written to the state folder.
  FN_DIR="$SCRATCH/fn-nop-$name"
  fn_env "$FN_DIR"
  BEFORE="$(ls -A "$STATE")"
  run env "${FN_ENV[@]}" DEMO_START_PORT=$FREE_PORT bash "$DEMO/$name" "$@" # deliberately without -p
  check "bash $name without -p, under functions that forge success: status 1, the message, no function and no body line ran, no state written" \
    '[ "$CODE" = 1 ] && [[ "$OUT" == *"DEMO_REFUSED[0]: refusing: run it in privileged mode: bash -p demo/$name ..."* ]] && [ -z "$(ls -A "$FN_DIR")" ] && [ "$(ls -A "$STATE")" = "$BEFORE" ]' "$OUT
$(ls "$FN_DIR")"
  run env "${FN_ENV[@]}" DEMO_REFUSED=run bash "$DEMO/$name" "$@" # deliberately without -p
  check "bash $name without -p, DEMO_REFUSED inherited: still status 1, no function ran" \
    '[ "$CODE" = 1 ] && [[ "$OUT" == *"refusing: run it in privileged mode"* ]] && [ -z "$(ls -A "$FN_DIR")" ]' "$OUT"
  # The fallback: a BASH_ENV file (run before line 1 without -p) makes DEMO_REFUSED read-only and set, so the
  # expansion does not stop bash; the closing false keyword test still gives status 1.
  run env "${FN_ENV[@]}" BASH_ENV="$SCRATCH/readonly-refused.sh" bash "$DEMO/$name" "$@" # deliberately without -p
  check "bash $name without -p, the expansion bypassed: the final [[ refused == run ]] gives status 1, no function ran" \
    '[ "$CODE" = 1 ] && [[ "$OUT" == *"readonly variable"* ]] && [ -z "$(ls -A "$FN_DIR")" ] && [ "$(ls -A "$STATE")" = "$BEFORE" ]' "$OUT"
  run bash "$DEMO/$name" "$@" # deliberately without -p
  check "bash $name without -p and without functions: refused, exit 1" \
    '[ "$CODE" = 1 ] && [[ "$OUT" == *"run it in privileged mode"* ]] && [[ "$OUT" != *"dry run"* ]]' "$OUT"
done
# lib.sh sourced outside privileged mode: the sourcing shell stops at the refusal, without set -e, inside a function
# and inside a condition, and no planted function runs.
LIB_DIR="$SCRATCH/fn-lib"
fn_env "$LIB_DIR"
run env "${FN_ENV[@]}" bash -c "f() { . '$DEMO/lib.sh'; : >'$SCRATCH/lib-after-f'; }; if f; then : >'$SCRATCH/lib-cond'; fi; : >'$SCRATCH/lib-after'" # deliberately without -p
check "lib.sh sourced without -p (in a function, in a condition, no set -e): the sourcing shell stops, nothing after it ran, no function ran" \
  '[ "$CODE" != 0 ] && [[ "$OUT" == *"DEMO_REFUSED[0]: refusing: demo/lib.sh is sourced only from a script run as bash -p"* ]] && [ ! -e "$SCRATCH/lib-after-f" ] && [ ! -e "$SCRATCH/lib-cond" ] && [ ! -e "$SCRATCH/lib-after" ] && [ -z "$(ls -A "$LIB_DIR")" ]' "$OUT
$(ls "$LIB_DIR")"
printf '%s\n' ". '$DEMO/lib.sh'" ": >'$SCRATCH/lib-after-script'" >"$SCRATCH/sources-lib.sh" # deliberately without -p
run bash "$SCRATCH/sources-lib.sh" # deliberately without -p
check "lib.sh sourced from a script run without -p: the script stops with status 1 at the source" \
  '[ "$CODE" = 1 ] && [ ! -e "$SCRATCH/lib-after-script" ]' "$OUT"
run env BASH_ENV="$SCRATCH/readonly-refused.sh" bash -c ". '$DEMO/lib.sh'; : >'$SCRATCH/lib-status-'\$?" # deliberately without -p
check "lib.sh, the expansion bypassed: the source returns 1 (a caller under set -e stops; lib.sh defined nothing)" \
  '[ -e "$SCRATCH/lib-status-1" ]' "$OUT"
# The form: the test of $- is the first statement of each file; the refusal after the last else is exactly the
# command-free one; nothing follows the closing fi.
FORM_BAD=""
for f in start.sh recreate-volume.sh sentinel.sh check2-watcher.sh lib.sh; do
  first="$(awk 'NR > 1 && !/^[[:space:]]*(#|$)/ { print; exit }' "$DEMO/$f")"
  tail_code="$(awk '/^else$/ { buf = ""; f = 1; next } f && !/^[[:space:]]*#/ { sub(/^[[:space:]]+/, ""); buf = buf $0 "|" } END { print buf }' "$DEMO/$f")"
  [ "$first" = 'if [[ $- == *p* ]]; then' ] || FORM_BAD+=" $f:first"
  [[ "$tail_code" == 'DEMO_REFUSED=()|[[ -z ${DEMO_REFUSED[0]?refusing: '*'} ]]|[[ refused == run ]]|fi|' ]] || FORM_BAD+=" $f:refusal"
  [ "$(tail -c 3 "$DEMO/$f")" = "fi" ] && [ "$(tail -c 1 "$DEMO/$f" | od -An -c | tr -d ' ')" = '\n' ] || FORM_BAD+=" $f:end"
done
check "each file: the \$- test first, the command-free refusal after the last else, nothing after fi" '[ -z "$FORM_BAD" ]' "bad:$FORM_BAD"
check "the scripts start with #!/bin/bash -p (run directly, they are privileged too)" \
  '[ "$(head -n 1 "$DEMO/start.sh")" = "#!/bin/bash -p" ] && [ "$(head -n 1 "$DEMO/recreate-volume.sh")" = "#!/bin/bash -p" ] && [ "$(head -n 1 "$DEMO/sentinel.sh")" = "#!/bin/bash -p" ] && [ "$(head -n 1 "$DEMO/check2-watcher.sh")" = "#!/bin/bash -p" ]'
# Run directly (the shebang): privileged, so an exported function is not imported (the guard refuses it by name).
run env "BASH_FUNC_unset%%=() { : >\"$SCRATCH/shebang-fn\"; exec true; }" DEMO_START_PORT=$FREE_PORT "$DEMO/start.sh" "$TODAY"
check "start.sh run directly (#!/bin/bash -p): privileged, the planted function never ran, the guard refuses it" \
  '[ "$CODE" = 1 ] && [[ "$OUT" == *"exported functions"*"BASH_FUNC_unset"* ]] && [ ! -e "$SCRATCH/shebang-fn" ]' "$OUT"
# Every start of a demo script, here and in the scripts' messages, uses bash -p (the refusal cases above are marked
# "deliberately without -p").
SCRIPTS_RE='(start|recreate-volume|sentinel|check2-watcher|lib)\.sh'
NOP_TESTS="$(grep -nE "(bash|\\. )[^|;&]*\\\$DEMO/($SCRIPTS_RE|\\\$name)" "$HERE/run-demo-script-tests.sh" \
  | grep -vE 'bash -p|deliberately without -p|NOP_TESTS' || true)"
check "every demo script or lib.sh the tests start runs under bash -p (except the marked refusal cases)" '[ -z "$NOP_TESTS" ]' "$NOP_TESTS"
NOP_CODE="$(cd "$DEMO" && cat start.sh recreate-volume.sh sentinel.sh check2-watcher.sh lib.sh | grep -vE '^[[:space:]]*#' \
  | grep -oE ".{0,8}(\\\$DEMO_SCRIPT|demo/(start|recreate-volume|sentinel|check2-watcher)\\.sh) +[-<A-Za-z0-9\$]" \
  | grep -vE '^bash -p ' || true)"
check "every command line the scripts print for a demo script reads bash -p ..." '[ -z "$NOP_CODE" ]' "$NOP_CODE"
run env CDPATH="$SCRATCH" GLOBIGNORE='*' DEMO_START_PORT=$FREE_PORT bash -p "$DEMO/start.sh" "$TODAY"
check "CDPATH and GLOBIGNORE (still imported in privileged mode) are cleared first: the dry run works" \
  '[ "$CODE" = 0 ] && [[ "$OUT" == *"the lock is free"* ]]' "$OUT"

echo "== placeholders and the final bound values (final check, finding 2)"
# "${" anywhere in JWT_SECRET or SEED_USER_PASSWORD is refused: placeholders with and without a default, the escaped
# form, and also an unclosed and an empty one (which bind unchanged, see below; refused all the same). The refusal
# names the line and the reason only: every value carries a marker, and the whole output is compared.
PLACEHOLDER_REFUSAL="demo/start.sh: refusing: the env file must hold exactly JWT_SECRET SEED_USER_PASSWORD POSTGRES_PASSWORD as NAME=value lines (values not shown):"
for value in 'a${spring.application.name}b' 'a\${x}b' 'a${nope:zz}b' '${JWT_SECRET}' 'abc${' 'abc${def' 'a${}b' '${'; do
  envfile '%s\n' "JWT_SECRET=S37JWTMARKER-$value" "$GOOD2" "$GOOD3"
  envrun
  check "JWT_SECRET holding '\${' refused, naming the line and the reason only ($value)" \
    '[ "$CODE" = 1 ] && [ "$OUT" = "$PLACEHOLDER_REFUSAL line 1: JWT_SECRET holds \"\${\" (Spring would read a placeholder there)" ] && no_leak "$OUT"' "$OUT"
  envfile '%s\n' "$GOOD1" "SEED_USER_PASSWORD=S37SEEDMARKER-$value" "$GOOD3"
  envrun
  check "SEED_USER_PASSWORD holding '\${' refused, naming the line and the reason only ($value)" \
    '[ "$CODE" = 1 ] && [ "$OUT" = "$PLACEHOLDER_REFUSAL line 2: SEED_USER_PASSWORD holds \"\${\" (Spring would read a placeholder there)" ] && no_leak "$OUT"' "$OUT"
done
envfile '%s\n' 'JWT_SECRET=S37JWTMARKER a$b $$ \$c #{1+1} $}' 'SEED_USER_PASSWORD=S37SEEDMARKER x$y #{z}' 'POSTGRES_PASSWORD=fake-test-only-password ${X} $Y'
envrun
check "a bare \$, \$\$, \\\$, #{...} and \$} are accepted (they bind unchanged); \${ in POSTGRES_PASSWORD is accepted" \
  '[ "$CODE" = 0 ] && no_leak "$OUT"' "$OUT"
# The final bound values, through the application's own binding (BindEnv: application.yaml's placeholders over the
# run .env, Binder.get(environment)), for the fake, the round-trip and the dollar sets above.
bound_case() { # <label> <jwt> <seed>: write with the scripts' writer, bind, compare (booleans only)
  local dir="$SCRATCH/bound-$1"
  mkdir -p "$dir/run"
  printf '%s\n' "JWT_SECRET=$2" "SEED_USER_PASSWORD=$3" "POSTGRES_PASSWORD=x" >"$dir/in.env"
  printf '%s\n' "$2" "$3" >"$dir/expected.txt"
  bash -p -c ". '$DEMO/lib.sh'; write_run_secret_files '$dir/run' '$dir/in.env'" >/dev/null 2>&1 || { OUT="write failed"; return; }
  run "$JAVA_BIN" -cp "$FAKE_CP" BindEnv "$(cygpath -w "$dir/run/.env")" "$(cygpath -w "$dir/expected.txt")"
}
BOUND_EQUAL="bound JWT_SECRET equal true (length equal true, sha256 equal true); bound SEED_USER_PASSWORD equal true (length equal true, sha256 equal true)"
BOUND_DIFFERENT="bound JWT_SECRET equal false (length equal false, sha256 equal false); bound SEED_USER_PASSWORD equal false (length equal false, sha256 equal false)"
bound_case fake "$FAKE_JWT" "$FAKE_SEED"
check "bound values equal the file's for the fake set" '[ "$OUT" = "$BOUND_EQUAL" ]' "$OUT"
bound_case awkward "$RT_JWT" "$RT_SEED"
check "bound values equal the file's for the awkward set (spaces, backslashes, #, !, =, :, \\u, \\n)" \
  '[ "$OUT" = "$BOUND_EQUAL" ]' "$OUT"
bound_case dollars 'a$b $$ \$c #{1+1} $}-0123456789abcdef' 'x$y #{z} \$w'
check "bound values equal the file's for the accepted dollar forms" \
  '[ "$OUT" = "$BOUND_EQUAL" ]' "$OUT"
bound_case singles '$' '\$'
check "bound values equal the file's for a bare \$ and \\\$ alone" \
  '[ "$OUT" = "$BOUND_EQUAL" ]' "$OUT"
bound_case singles2 '$$' '#{x}'
check "bound values equal the file's for \$\$ and #{...} alone" '[ "$OUT" = "$BOUND_EQUAL" ]' "$OUT"
# Written anyway (bypassing the reader): what Spring makes of "${".
bound_case incomplete 'abc${def-0123456789' 'a${}b-0123456789'
check "shown: an unclosed \${ and an empty \${} bind unchanged (the reader refuses them anyway, with every \${)" \
  '[ "$OUT" = "$BOUND_EQUAL" ]' "$OUT"
bound_case incomplete2 '${' 'abc${'
check "shown: \${ alone and a trailing \${ bind unchanged (refused anyway)" '[ "$OUT" = "$BOUND_EQUAL" ]' "$OUT"
bound_case placeholder 'Demo-${spring.application.name}-secret-0123456789' 'pw-\${x}-0123456789'
check "why \${ is refused: a placeholder and the escaped \\\${ bind to something else (whole value, length and hash differ)" \
  '[ "$OUT" = "$BOUND_DIFFERENT" ]' "$OUT"
bound_case defaulted 'a${nope:zz}b' '${JWT_SECRET}'
check "why \${ is refused: a placeholder with a default, and one naming another secret, bind to something else" \
  '[ "$OUT" = "$BOUND_DIFFERENT" ]' "$OUT"

echo "== recreate-volume.sh"
R=(bash -p "$DEMO/recreate-volume.sh")
expect "no arguments" 1 "usage:" -- "${R[@]}"
expect "project only" 1 "usage:" -- "${R[@]}" "$RP"
expect "the dev project" 1 "is the dev database's project" -- "${R[@]}" nphrl-labplatform "$RV" --check
expect "a throwaway project" 1 "is not the rehearsal project" -- "${R[@]}" nphrl-s37-throwaway "$RV" --check
expect "the dev volume" 1 "is the dev database's volume" -- "${R[@]}" "$RP" nphrl-labplatform_pgdata --check
expect "another volume" 1 "is not the rehearsal volume" -- "${R[@]}" "$RP" nphrl-s37-throwaway_pgdata --check
expect "an unknown option" 1 "unknown option" -- "${R[@]}" "$RP" "$RV" --force
for var in DOCKER_HOST DOCKER_CONTEXT COMPOSE_PROJECT_NAME COMPOSE_FILE; do
  run env "$var=$MARK" "${R[@]}" "$RP" "$RV" --check
  check "recreate: inherited $var refused, by name only" '[ "$CODE" = 1 ] && [[ "$OUT" == *"$var"* ]] && [[ "$OUT" != *"$MARK"* ]]' "$OUT"
done
expect "missing .env" 1 "the repo-root .env is missing" -- env DEMO_TEST_ENV_FILE="$SCRATCH/none.env" "${R[@]}" "$RP" "$RV" --check
# A docker ps that fails must not read as "no container uses the volume" (audit for finding 4): a fake docker that
# answers info and the volume's labels but fails ps.
mkdir -p "$SCRATCH/fakedocker2"
cat >"$SCRATCH/fakedocker2/docker" <<'EOF'
#!/usr/bin/env bash
case "$1" in
  info) exit 0 ;;
  volume) if [[ "$*" == *CreatedAt* ]]; then echo "2026-01-01T00:00:00Z"; else echo "nphrl-labplatform-rehearsal rehearsal-pgdata"; fi ;;
  ps) echo "Cannot connect to the Docker daemon" >&2; exit 1 ;;
  *) exit 1 ;;
esac
EOF
chmod +x "$SCRATCH/fakedocker2/docker"
if ! bash -p -c ". '$DEMO/lib.sh'; port_listening 8080"; then
  expect "recreate --check: a failing docker ps refuses (never read as 'no container')" 1 "could not be listed" -- \
    env PATH="$SCRATCH/fakedocker2:$PATH" "${R[@]}" "$RP" "$RV" --check
  check "... and the lock it took is released" '[ ! -d "$LOCK" ] && [ ! -d "$LOCK.transfer" ]'
else
  skipped "recreate --check with a failing docker ps (port 8080 busy)"
fi
# The docker ps template (first real run, 30 Nov 2026): recreate-volume.sh read the Compose project of each container
# using the volume with `index .Labels`, but in `docker ps` a container's .Labels is one string (it is a map only in
# `docker volume inspect`), so Docker 28 refused the template and --check refused. No test reached that line: with
# the rehearsal volume absent, check_everything returns before it, and the fake above fails ps before any template.
# The templates are read from the script itself, so these tests follow any later change to them.
PS_FORMAT="$(awk -v q="'" 'f { n = index($0, "--format " q); if (n) { s = substr($0, n + 10); print substr(s, 1, index(s, q) - 1) } exit }
  /docker ps -a --filter "volume=\$VOLUME"/ { f = 1 }' "$DEMO/recreate-volume.sh")"
VOLUME_FORMAT="$(awk -v q="'" 'f { n = index($0, q); s = substr($0, n + 1); print substr(s, 1, index(s, q) - 1); exit }
  /labels="\$\(docker volume inspect --format \\$/ { f = 1 }' "$DEMO/recreate-volume.sh")"
check "the docker ps and volume inspect templates are found in recreate-volume.sh" \
  '[[ "$PS_FORMAT" == *"{{"* ]] && [[ "$VOLUME_FORMAT" == *"{{"* ]]' "ps: [$PS_FORMAT] volume: [$VOLUME_FORMAT]"
OLD_PS_FORMAT='{{.Names}} {{ index .Labels "com.docker.compose.project" }}'
# (1) Against the real Docker, read-only, creating nothing: Docker 28.1.1 checks a docker ps --format template before
# it lists anything, so a filter that matches no container still validates the template. The filter names a volume
# that cannot exist (never the dev or rehearsal project). The docker volume inspect template cannot be checked this
# way: Docker looks the volume up first and answers "no such volume" before reading the template (also for an
# invalid one), so it is left to the honest fake below and to the rehearsal-names case further down.
NO_VOLUME="nphrl-s37-no-such-volume-$(od -An -N8 -tx1 /dev/urandom | tr -d ' \n')"
run docker ps -a --filter "volume=$NO_VOLUME" --format "$PS_FORMAT"
check "real Docker: the script's docker ps template is valid (exit 0, nothing listed for a volume that cannot exist)" \
  '[ "$CODE" = 0 ] && [ -z "$(printf "%s" "$OUT" | tr -d "\r\n")" ]' "$OUT"
run docker ps -a --filter "volume=$NO_VOLUME" --format "$OLD_PS_FORMAT"
check "real Docker (control): the earlier template fails, with nothing listed (.Labels is a string in docker ps)" \
  '[ "$CODE" = 1 ] && [[ "$OUT" == *"cannot index slice/array with type string"* ]]' "$OUT"
REAL_INDEX_ERROR="$(printf '%s' "$OUT" | tr -d '\r')"
run docker ps -a --filter "volume=$NO_VOLUME" --format '{{.NotAField}}'
check "real Docker: an unknown field fails too, with nothing listed" \
  '[ "$CODE" = 1 ] && [[ "$OUT" == *"can'"'"'t evaluate field NotAField"* ]]' "$OUT"
run docker volume inspect --format '{{.NotAField}}' "$NO_VOLUME"
check "real Docker: docker volume inspect looks the volume up before the template (why its template is left to the fake)" \
  '[ "$CODE" = 1 ] && [[ "$OUT" == *"no such volume"* ]] && [[ "$OUT" != *NotAField* ]]' "$OUT"
# (2) An honest fake docker for recreate-volume.sh --check: it renders --format templates the way Docker 28.1.1 does
# for the fields the script uses, and fails like Docker for anything else: `index .Labels` in docker ps (a string
# there), .Label in docker volume inspect (no such field on a volume), and any field it does not know. Rows of
# docker ps come from FAKE_PS_ROWS ("name|project" separated by ";"; an empty project means no label).
mkdir -p "$SCRATCH/fakedocker3"
cat >"$SCRATCH/fakedocker3/docker" <<'EOF'
#!/usr/bin/env bash
fmt=""
args=("$@")
for ((i = 0; i < ${#args[@]}; i++)); do [ "${args[i]}" = --format ] && fmt="${args[i + 1]}"; done
unknown() { echo "failed to execute template: template: :1:2: executing \"\" at <$1>: can't evaluate field ${1#.} (fake docker: not a field it renders)" >&2; exit 1; }
case "$1" in
  info) exit 0 ;;
  volume)
    [ "$2" = inspect ] || exit 1
    out="$fmt"
    [[ "$out" != *".Label "* ]] || { echo 'template parsing error: template: :1:2: executing "" at <.Label>: can'"'"'t evaluate field Label in type volume.Volume' >&2; exit 1; }
    re='\{\{ *index \.Labels "([^"]*)" *\}\}'
    while [[ "$out" =~ $re ]]; do
      case "${BASH_REMATCH[1]}" in
        com.docker.compose.project) v=nphrl-labplatform-rehearsal ;;
        com.docker.compose.volume) v=rehearsal-pgdata ;;
        *) v="" ;;
      esac
      out="${out/"${BASH_REMATCH[0]}"/$v}"
    done
    out="${out//'{{.CreatedAt}}'/2026-01-01T00:00:00Z}"
    [[ "$out" != *"{{"* ]] || unknown "$(printf '%s' "$out" | sed -E 's/.*\{\{ *([^ }]*).*/\1/')"
    printf '%s\n' "$out"
    ;;
  ps)
    if [[ "$fmt" =~ index\ +\.Labels ]]; then
      echo 'failed to execute template: template: :1:14: executing "" at <index .Labels "com.docker.compose.project">: error calling index: cannot index slice/array with type string' >&2
      exit 1
    fi
    # Like Docker, the template is checked before any container is listed, so it also fails when no row matches.
    probe="${fmt//'{{.Names}}'/}"
    probe="${probe//'{{.Label "com.docker.compose.project"}}'/}"
    [[ "$probe" != *"{{"* ]] || unknown "$(printf '%s' "$probe" | sed -E 's/.*\{\{ *([^ }]*).*/\1/')"
    IFS=';' read -r -a rows <<<"${FAKE_PS_ROWS:-}"
    for row in "${rows[@]}"; do
      [ -n "$row" ] || continue
      out="$fmt"
      out="${out//'{{.Names}}'/${row%%|*}}"
      out="${out//'{{.Label "com.docker.compose.project"}}'/${row#*|}}"
      printf '%s\n' "$out"
    done
    ;;
  *) exit 1 ;;
esac
EOF
chmod +x "$SCRATCH/fakedocker3/docker"
run env "PATH=$SCRATCH/fakedocker3:$PATH" FAKE_PS_ROWS="a|b" docker ps -a --filter volume=v --format "$OLD_PS_FORMAT"
check "the fake fails the earlier docker ps template, with Docker's own message" \
  '[ "$CODE" = 1 ] && { [ -z "$REAL_INDEX_ERROR" ] || [ "$(printf "%s" "$OUT" | tr -d "\r")" = "$REAL_INDEX_ERROR" ]; } && [[ "$OUT" == *"cannot index slice/array with type string"* ]]' "$OUT"
run env "PATH=$SCRATCH/fakedocker3:$PATH" docker volume inspect --format '{{.Label "com.docker.compose.project"}}' v
check "the fake fails .Label in docker volume inspect, as Docker does" '[ "$CODE" = 1 ] && [[ "$OUT" == *"can'"'"'t evaluate field Label in type volume.Volume"* ]]' "$OUT"
run env "PATH=$SCRATCH/fakedocker3:$PATH" FAKE_PS_ROWS="a|b" docker ps -a --format '{{.Names}} {{.Status}}'
check "the fake fails any field it does not render (never prints a template back)" '[ "$CODE" = 1 ] && [[ "$OUT" == *"can'"'"'t evaluate field"* ]]' "$OUT"
run env "PATH=$SCRATCH/fakedocker3:$PATH" FAKE_PS_ROWS="a|b" docker ps -a --format '{{.NotAField}}'
check "the fake fails an invalid template with rows" \
  '[ "$CODE" = 1 ] && [[ "$OUT" == *"can'"'"'t evaluate field NotAField"* ]] && [[ "$OUT" != *"{{"* ]]' "$OUT"
run env "PATH=$SCRATCH/fakedocker3:$PATH" FAKE_PS_ROWS="" docker ps -a --format '{{.NotAField}}'
check "the fake fails an invalid template with no rows too, as Docker 28 does" \
  '[ "$CODE" = 1 ] && [[ "$OUT" == *"can'"'"'t evaluate field NotAField"* ]]' "$OUT"
run env "PATH=$SCRATCH/fakedocker3:$PATH" FAKE_PS_ROWS="" docker ps -a --format "$PS_FORMAT"
check "the fake accepts the script's template with no rows (empty output)" '[ "$CODE" = 0 ] && [ -z "$OUT" ]' "$OUT"
if ! bash -p -c ". '$DEMO/lib.sh'; port_listening 8080"; then
  F3=(env "PATH=$SCRATCH/fakedocker3:$PATH")
  RVC="nphrl-labplatform-rehearsal-postgres-1"
  expect "recreate --check (fake docker): the project's own container uses the volume: every guard passes" 0 \
    "check only: every guard passed" -- "${F3[@]}" FAKE_PS_ROWS="$RVC|$RP" "${R[@]}" "$RP" "$RV" --check
  expect "recreate --check (fake docker): no container uses the volume: every guard passes" 0 \
    "check only: every guard passed" -- "${F3[@]}" FAKE_PS_ROWS="" "${R[@]}" "$RP" "$RV" --check
  expect "recreate --check (fake docker): a container of another project uses the volume: refused, naming it and its project" 1 \
    "container nphrl-s37-other-postgres-1 (project 'nphrl-s37-other') uses $RV; refusing." -- \
    "${F3[@]}" FAKE_PS_ROWS="$RVC|$RP;nphrl-s37-other-postgres-1|nphrl-s37-other" "${R[@]}" "$RP" "$RV" --check
  expect "recreate --check (fake docker): a container without a Compose project uses the volume: refused" 1 \
    "container nphrl-s37-stray (project 'none') uses $RV; refusing." -- \
    "${F3[@]}" FAKE_PS_ROWS="nphrl-s37-stray|" "${R[@]}" "$RP" "$RV" --check
  check "... and every one released the lock it took" '[ ! -d "$LOCK" ] && [ ! -d "$LOCK.transfer" ]'
  # Mutation control: a copy of the scripts with the earlier template refuses against the honest fake, so the fake
  # would have caught the fault.
  mkdir -p "$SCRATCH/mut/demo" "$SCRATCH/mut/backend"
  cp "$DEMO/lib.sh" "$SCRATCH/mut/demo/lib.sh"
  cp "$DEMO/../backend/compose.demo.yaml" "$SCRATCH/mut/backend/compose.demo.yaml"
  awk -v old="$OLD_PS_FORMAT" -v new="$PS_FORMAT" '{ n = index($0, new); if (n) $0 = substr($0, 1, n - 1) old substr($0, n + length(new)); print }' \
    "$DEMO/recreate-volume.sh" >"$SCRATCH/mut/demo/recreate-volume.sh"
  expect "mutation control: the earlier template, against the honest fake, refuses as on the first real run" 1 \
    "the containers using $RV could not be listed" -- \
    "${F3[@]}" FAKE_PS_ROWS="$RVC|$RP" bash -p "$SCRATCH/mut/demo/recreate-volume.sh" "$RP" "$RV" --check
  clear_state
else
  skipped "recreate --check against the honest fake docker, and the mutation control (port 8080 busy)"
fi
mkdir "$LOCK"
expect "the lock held by another job" 1 "held by another job" -- "${R[@]}" "$RP" "$RV" --check
clear_state
# A demo start whose JVM has not logged "Starting" or opened a port yet holds the lock: the recreate refuses.
env FAKE_DELAY_MS=6000 FAKE_MODE=fail-before-start "${START_REAL[@]}" "$TODAY" >/dev/null 2>&1 &
STARTING=$!
for _ in $(seq 1 40); do [ -f "$OWNER" ] && break; sleep 0.25; done
expect "a concurrent demo start, still starting (no PID file, no port)" 1 "a demo start holds the lock" -- \
  "${R[@]}" "$RP" "$RV" --check
wait "$STARTING"
clear_state
if bash -p -c ". '$DEMO/lib.sh'; port_listening 8080"; then
  expect "--check refused while port 8080 is held" 1 "listens on port 8080" -- "${R[@]}" "$RP" "$RV" --check
  skipped "the remaining recreate cases, including --check with the rehearsal names (port 8080 busy)"
else
  echo "$JAVA_WINPID" >"$STATE/demo-backend.pid"
  expect "--check refused while the demo backend is alive" 1 "still running" -- "${R[@]}" "$RP" "$RV" --check
  rm -f "$STATE/demo-backend.pid"
  if [ "$(docker volume inspect --format '{{.Name}}' "$RV" 2>/dev/null)" = "$RV" ]; then
    echo "note ran: --check with the rehearsal names against the existing rehearsal volume (read-only: its labels and the real docker ps output of the containers using it)"
    expect "--check with the rehearsal names" 0 "check only: every guard passed" -- "${R[@]}" "$RP" "$RV" --check
  else
    skipped "--check with the rehearsal names past the volume lookup, i.e. its label and real docker ps checks (rehearsal volume absent: only its 'does not exist' path ran)"
    expect "--check with the rehearsal names" 0 "does not exist; a recreate would create it empty" -- "${R[@]}" "$RP" "$RV" --check
  fi
  check "--check released the lock it took" '[ ! -d "$LOCK" ]'
  expect "recreate without a terminal" 1 "runs only in a terminal" -- bash -p -c "bash -p '$DEMO/recreate-volume.sh' '$RP' '$RV' </dev/null"
  check "the refused recreate released the lock it took" '[ ! -d "$LOCK" ]'
fi
clear_state

echo "== check2-watcher.sh"
W=(bash -p "$DEMO/check2-watcher.sh")
WT=0123456789abcdef0123456789abcdef
watcher_run() { # <token in the log> <token in the run file> <pid> <identity>
  printf 'demo start run %s anchor %s\nINFO Starting LabPlatformApplication using Java 21.0.13 with PID %s (x)\n' "$1" "$TODAY" "$3" >"$STATE/demo-backend.log"
  printf 'token=%s\npid=%s\nidentity=%s\n' "$2" "$3" "$4" >"$STATE/demo-backend.run"
  echo "$3" >"$STATE/demo-backend.pid"
}
expect "wrong argument count" 1 "usage:" -- "${W[@]}" "$RP" 123
expect "an unknown mode" 1 "unknown mode" -- "${W[@]}" "$RP" 123 now
expect "the dev project" 1 "is the dev database's project" -- "${W[@]}" nphrl-labplatform 123 before-commit
expect "a throwaway project" 1 "is not the rehearsal project" -- "${W[@]}" nphrl-s37-throwaway 123 after-commit
expect "a PID that is not a number" 1 "is not a number" -- "${W[@]}" "$RP" 12x before-commit
run env DOCKER_CONTEXT="$MARK" "${W[@]}" "$RP" 123 before-commit
check "watcher: inherited DOCKER_CONTEXT refused, by name only" '[ "$CODE" = 1 ] && [[ "$OUT" == *DOCKER_CONTEXT* ]] && [[ "$OUT" != *"$MARK"* ]]' "$OUT"
expect "no demo log" 1 "no demo backend log" -- "${W[@]}" "$RP" 123 before-commit
watcher_run "$WT" "$WT" "$JAVA_WINPID" "$SLEEPER_IDENTITY"
rm -f "$STATE/demo-backend.run"
expect "no run file (a run not started by demo/start.sh)" 1 "no run file" -- "${W[@]}" "$RP" "$JAVA_WINPID" before-commit
watcher_run "$WT" fedcba9876543210fedcba9876543210 "$JAVA_WINPID" "$SLEEPER_IDENTITY"
expect "a run file from another run (stale)" 1 "belong to different runs" -- "${W[@]}" "$RP" "$JAVA_WINPID" before-commit
watcher_run "$WT" "$WT" "$JAVA_WINPID" "$SLEEPER_IDENTITY"
printf 'demo start run %s anchor %s\nINFO Starting LabPlatformApplication using Java 21.0.13 with PID 111 (x)\nINFO Starting LabPlatformApplication using Java 21.0.13 with PID %s (y)\n' "$WT" "$TODAY" "$JAVA_WINPID" >"$STATE/demo-backend.log"
expect "a PID from an earlier Starting line" 1 "does not name PID 111" -- "${W[@]}" "$RP" 111 before-commit
echo 222 >"$STATE/demo-backend.pid"
expect "PID file names another PID" 1 "demo-backend.pid does not name" -- "${W[@]}" "$RP" "$JAVA_WINPID" before-commit
watcher_run "$WT" "$WT" "$JAVA_WINPID" "00:00:01|/c/x/bin/java"
expect "a live java.exe with another start time (a reused PID)" 1 "is not the process this run started" -- \
  "${W[@]}" "$RP" "$JAVA_WINPID" before-commit
watcher_run "$WT" "$WT" "$BASH_WINPID" "$(bash -p -c ". '$DEMO/lib.sh'; process_identity $BASH_WINPID")"
expect "a PID that is not a java.exe" 1 "is not a live java.exe" -- "${W[@]}" "$RP" "$BASH_WINPID" before-commit
watcher_run "$WT" "$WT" "$JAVA_WINPID" "$SLEEPER_IDENTITY"
echo "INFO Synthetic seed complete in 1 ms" >>"$STATE/demo-backend.log"
expect "the moment already passed: 'fault not reached' (2)" 2 "fault not reached" -- "${W[@]}" "$RP" "$JAVA_WINPID" before-commit
watcher_run "$WT" "$WT" "$JAVA_WINPID" "$SLEEPER_IDENTITY"
expect "test mode does not watch before-commit (that needs the rehearsal database)" 1 "after-commit mode only" -- \
  "${W[@]}" "$RP" "$JAVA_WINPID" before-commit
printf '%s\n' "POSTGRES_PASSWORD=x" "spring.datasource.url=x" >"$SCRATCH/bad-w.env"
expect "watcher: the env file's keys are checked" 1 "spring.datasource.url" -- \
  env DEMO_TEST_ENV_FILE="$SCRATCH/bad-w.env" "${W[@]}" "$RP" "$JAVA_WINPID" after-commit
# The kill boundary (test mode stops there with exit 3, killing nothing). Positive control: the same run throughout.
watcher_bg() { # <name>: the watcher in the background, after-commit, on the stand-in java.exe
  "${W[@]}" "$RP" "$JAVA_WINPID" after-commit >"$SCRATCH/$1.out" 2>&1 &
  BG_PID=$!
  for _ in $(seq 1 120); do grep -q "watching" "$SCRATCH/$1.out" 2>/dev/null && return 0; sleep 0.25; done
  return 1
}
watcher_run "$WT" "$WT" "$JAVA_WINPID" "$SLEEPER_IDENTITY"
watcher_bg w-same
echo "INFO Synthetic seed complete in 1 ms" >>"$STATE/demo-backend.log"
wait "$BG_PID"
CODE=$?
check "same run at the kill boundary: the snapshot holds (test mode: would kill, exit 3)" \
  '[ "$CODE" = 3 ] && grep -q "would kill PID $JAVA_WINPID" "$SCRATCH/w-same.out"' "$(cat "$SCRATCH/w-same.out")"
# A new start replaces the log, run and PID files while the watcher polls; its JVM got the same PID (reused) and
# its run file records that process's real identity, so everything is consistent except the snapshot's token.
watcher_run "$WT" "$WT" "$JAVA_WINPID" "$SLEEPER_IDENTITY"
watcher_bg w-replaced
watcher_run fedcba9876543210fedcba9876543210 fedcba9876543210fedcba9876543210 "$JAVA_WINPID" "$SLEEPER_IDENTITY"
echo "INFO Synthetic seed complete in 1 ms" >>"$STATE/demo-backend.log"
wait "$BG_PID"
CODE=$?
check "files replaced by a new run (same PID) between the first check and the kill: refused, nothing killed" \
  '[ "$CODE" = 1 ] && grep -q "the run changed while watching" "$SCRATCH/w-replaced.out" && ! grep -q "would kill" "$SCRATCH/w-replaced.out"' \
  "$(cat "$SCRATCH/w-replaced.out")"
# The same with only the recorded identity changed (token kept): refused too.
watcher_run "$WT" "$WT" "$JAVA_WINPID" "$SLEEPER_IDENTITY"
watcher_bg w-identity
watcher_run "$WT" "$WT" "$JAVA_WINPID" "00:00:02|/c/other/bin/java"
echo "INFO Synthetic seed complete in 1 ms" >>"$STATE/demo-backend.log"
wait "$BG_PID"
CODE=$?
check "a recorded identity changed while watching: refused, nothing killed" \
  '[ "$CODE" = 1 ] && grep -q "the run changed while watching" "$SCRATCH/w-identity.out"' "$(cat "$SCRATCH/w-identity.out")"
run bash -p -c "MSYS_NO_PATHCONV=1 tasklist /NH /FO CSV /FI \"PID eq $JAVA_WINPID\" | tr -d '\r'"
check "the stand-in java.exe was not killed" '[[ "$OUT" == "\"java.exe\",\"$JAVA_WINPID\""* ]]' "$OUT"
clear_state

echo "== sentinel.sh"
SENT=(env SENTINEL_DEV_PROJECT=nphrl-s37-throwaway SENTINEL_DEV_COMPOSE_FILE="$SCRATCH/none-compose.yaml"
  SENTINEL_ENV_FILE="$FAKE_ENV" DEMO_TEST_REHEARSAL_VOLUME=nphrl-s37-throwaway-standin)
expect "no argument" 1 "usage:" -- bash -p "$DEMO/sentinel.sh"
expect "an unknown action" 1 "usage:" -- bash -p "$DEMO/sentinel.sh" drop
expect "test mode without the throwaway overrides never reaches SQL" 1 "test mode needs SENTINEL_DEV_PROJECT" -- \
  bash -p "$DEMO/sentinel.sh" plant
expect "test mode without a stand-in volume" 1 "test mode needs" -- \
  env SENTINEL_DEV_PROJECT=nphrl-s37-throwaway SENTINEL_DEV_COMPOSE_FILE="$SCRATCH/none-compose.yaml" \
  SENTINEL_ENV_FILE="$FAKE_ENV" bash -p "$DEMO/sentinel.sh" plant
expect "test mode refuses the dev project" 1 "never plants into 'nphrl-labplatform'" -- \
  "${SENT[@]}" SENTINEL_DEV_PROJECT=nphrl-labplatform bash -p "$DEMO/sentinel.sh" plant
expect "test mode refuses the rehearsal project" 1 "never plants into '$RP'" -- \
  "${SENT[@]}" SENTINEL_DEV_PROJECT=$RP bash -p "$DEMO/sentinel.sh" plant
expect "test mode refuses the dev volume as the stand-in" 1 "never uses 'nphrl-labplatform_pgdata'" -- \
  "${SENT[@]}" DEMO_TEST_REHEARSAL_VOLUME=nphrl-labplatform_pgdata bash -p "$DEMO/sentinel.sh" plant
expect "test mode refuses the rehearsal volume as the stand-in" 1 "never uses '$RV'" -- \
  "${SENT[@]}" DEMO_TEST_REHEARSAL_VOLUME=$RV bash -p "$DEMO/sentinel.sh" plant
expect "test mode refuses backend/compose.yaml" 1 "never uses compose.yaml" -- \
  "${SENT[@]}" SENTINEL_DEV_COMPOSE_FILE="$DEMO/../backend/compose.yaml" bash -p "$DEMO/sentinel.sh" plant
expect "test mode refuses backend/compose.demo.yaml" 1 "never uses compose.demo.yaml" -- \
  "${SENT[@]}" SENTINEL_DEV_COMPOSE_FILE="$DEMO/../backend/compose.demo.yaml" bash -p "$DEMO/sentinel.sh" plant
expect "sentinel overrides refused outside test mode" 1 "test-only variables" -- \
  env -u DEMO_TEST -u DEMO_STATE_DIR -u DEMO_TEST_ENV_FILE SENTINEL_DEV_PROJECT=x bash -p "$DEMO/sentinel.sh" plant
run env COMPOSE_PROJECT_NAME="$MARK" "${SENT[@]}" bash -p "$DEMO/sentinel.sh" plant
check "sentinel: inherited COMPOSE_PROJECT_NAME refused, by name only" '[ "$CODE" = 1 ] && [[ "$OUT" == *COMPOSE_PROJECT_NAME* ]] && [[ "$OUT" != *"$MARK"* ]]' "$OUT"
echo "services: {}" >"$SCRATCH/none-compose.yaml"
expect "dev database not running" 1 "is not running" -- "${SENT[@]}" bash -p "$DEMO/sentinel.sh" verify

if [ -n "$SENTINEL_TEST_PROJECT" ]; then
  P="$SENTINEL_TEST_PROJECT"
  case "$P" in nphrl-labplatform | nphrl-labplatform-rehearsal) echo "FAIL refusing to use $P as a throwaway"; exit 1 ;; esac
  STANDIN="$P-standin"
  cat >"$SCRATCH/throwaway-compose.yaml" <<'EOF'
services:
  postgres:
    image: 'postgres:17'
    environment:
      POSTGRES_DB: labplatform
      POSTGRES_USER: labplatform
      POSTGRES_PASSWORD: ${POSTGRES_PASSWORD:?}
    volumes:
      - pgdata:/var/lib/postgresql/data
    healthcheck:
      test: ['CMD-SHELL', 'pg_isready -U labplatform -d labplatform']
      interval: 2s
      timeout: 5s
      retries: 30
volumes:
  pgdata:
EOF
  TC=(docker compose --env-file "$FAKE_ENV" -p "$P" -f "$SCRATCH/throwaway-compose.yaml")
  "${TC[@]}" up -d --wait >/dev/null 2>&1 || { echo "FAIL could not start the throwaway database $P"; exit 1; }
  SE=(env SENTINEL_DEV_PROJECT="$P" SENTINEL_DEV_COMPOSE_FILE="$SCRATCH/throwaway-compose.yaml"
    SENTINEL_ENV_FILE="$FAKE_ENV" DEMO_TEST_REHEARSAL_VOLUME="$STANDIN")
  if [ "$(docker volume inspect --format '{{.Name}}' "$STANDIN" 2>/dev/null)" != "$STANDIN" ]; then
    expect "plant refuses without an existing stand-in rehearsal volume (no baseline)" 1 "does not exist yet" -- \
      "${SE[@]}" bash -p "$DEMO/sentinel.sh" plant
    docker volume create "$STANDIN" >/dev/null
  fi
  expect "plant on the throwaway, with the stand-in volume as the baseline" 0 "planted a sentinel" -- \
    "${SE[@]}" bash -p "$DEMO/sentinel.sh" plant
  expect "verify without a replacement of the stand-in fails" 1 "FAIL no rehearsal reset since the plant" -- \
    "${SE[@]}" bash -p "$DEMO/sentinel.sh" verify
  check "verify finds the row and the unchanged dev volume" \
    '[[ "$OUT" == *"PASS dev volume ${P}_pgdata unchanged"* ]] && [[ "$OUT" == *"PASS sentinel row still in the dev database"* ]]' "$OUT"
  SF="$STATE/rehearsal-sentinel.$P.state"
  sed -i 's/^rehearsal_volume_created=.*/rehearsal_volume_created=absent/' "$SF"
  expect "a plant whose baseline was 'absent' (a first creation) never passes" 1 "no existing rehearsal volume as its baseline" -- \
    "${SE[@]}" bash -p "$DEMO/sentinel.sh" verify
  sed -i 's/^rehearsal_volume_created=.*/rehearsal_volume_created=error/' "$SF"
  expect "a plant whose baseline was an inspection error never passes" 1 "no existing rehearsal volume as its baseline" -- \
    "${SE[@]}" bash -p "$DEMO/sentinel.sh" verify
  # The check-2 outcome query against PostgreSQL, in a fresh schema of the throwaway database.
  SCHEMA="s37_$(od -An -N4 -tx1 /dev/urandom | tr -d ' \n')"
  tsql() { "${TC[@]}" exec -T -e "PGOPTIONS=-c search_path=$SCHEMA" postgres psql -U labplatform -d labplatform -At -v ON_ERROR_STOP=1 -c "$1" | tr -d '\r'; }
  tsql "CREATE SCHEMA $SCHEMA; CREATE TABLE $SCHEMA.patient (id int); CREATE TABLE $SCHEMA.sample (id int);" >/dev/null
  run bash -p -c ". '$DEMO/lib.sh'; $(declare -p TC SCHEMA); $(declare -f tsql); out=\"\$(seed_outcome_after_kill tsql 5)\"; echo \"\$? \$out\""
  check "outcome on PostgreSQL: empty tables read as rolled back" '[[ "$OUT" == "0 rolled back"* ]]' "$OUT"
  tsql "INSERT INTO $SCHEMA.sample VALUES (1);" >/dev/null
  run bash -p -c ". '$DEMO/lib.sh'; $(declare -p TC SCHEMA); $(declare -f tsql); out=\"\$(seed_outcome_after_kill tsql 5)\"; echo \"\$? \$out\""
  check "outcome on PostgreSQL: a committed row reads as committed (fault not reached)" '[[ "$OUT" == "1 committed"* ]]' "$OUT"
  "${TC[@]}" stop >/dev/null 2>&1
  echo "note the throwaway project $P is stopped; its container, volume ${P}_pgdata and volume $STANDIN are left in place"
else
  skipped "the sentinel and the check-2 outcome query on a throwaway database (optional: DEMO_TESTS_SENTINEL_PROJECT not set)"
fi

clear_state
rm -rf "$SCRATCH"
if [ "${#SKIPPED[@]}" = 0 ]; then
  echo "== skipped: none"
else
  echo "== skipped (${#SKIPPED[@]}): $(printf '%s; ' "${SKIPPED[@]}" | sed 's/; $//')"
fi
echo "== $passed passed, $failed failed"
[ "$failed" = 0 ]

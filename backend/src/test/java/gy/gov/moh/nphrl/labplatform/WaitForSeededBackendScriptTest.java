package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The CI wait script, {@code .github/scripts/wait-for-seeded-backend.sh} (main-application plan, Amendment 16, D209),
 * run for real with {@code bash} and {@code curl} against a stub HTTP server of the JDK on a free loopback port. The
 * script reads READINESS, not the overall {@code /actuator/health}, which answers DOWN for a day after a background job
 * was given up; and its eight sign-ins are its database check.
 *
 * <ul>
 *   <li>A failed job is present (overall 503 DOWN), readiness 200 UP, every sign-in 200: exit code 0, every login named.
 *   <li>Readiness 503 OUT_OF_SERVICE, overall 200 UP, {@code WAIT_DEADLINE_SECONDS=6}: exit code 1 and the "not ready"
 *       message. This fails if the script still reads the overall status.
 *   <li>Readiness 200, every sign-in 500 (the database unreachable): exit code 1, naming the first login.
 * </ul>
 *
 * <p>The backend log is a temporary file holding the three lines the script waits for. Its pid file holds the pid of a
 * {@code sleep} started by the same {@code bash} that runs the script ({@code $!}), so that {@code kill -0} works under
 * Git Bash on Windows as on Linux; the {@code sleep} is stopped when the script ends. The password is a fake, test-only
 * value; the stub answers every sign-in without reading it. The test fails, and is not skipped, when {@code bash} or
 * {@code curl} is missing.
 */
class WaitForSeededBackendScriptTest {

    /** Relative to the Maven module ({@code backend/}), as {@code DockerfileTest} reads the module's Dockerfile. */
    static final Path SCRIPT = Path.of("..", ".github", "scripts", "wait-for-seeded-backend.sh");

    static final List<String> LOGINS = List.of(
            "admin",
            "director",
            "haemchem.head",
            "haemchem.entry",
            "serology.head",
            "serology.entry",
            "micro.head",
            "micro.entry");

    /** Fake, test-only: the stub never checks it. */
    static final String FAKE_PASSWORD = "fake-test-only-wait-script-password";

    private static final Pattern USERNAME = Pattern.compile("\"username\":\"([^\"]+)\"");

    /** Hosts the child's curl must reach directly, never through a proxy. */
    static final String NO_PROXY = "127.0.0.1,localhost";

    @TempDir
    Path work;

    private HttpServer stub;
    private volatile Answer overall;
    private volatile Answer readiness;
    private volatile int signIn;
    private final java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
    private final List<String> signedIn = new CopyOnWriteArrayList<>();

    /** One HTTP answer of the stub. */
    record Answer(int status, String body) {}

    @BeforeEach
    void startTheStub() throws IOException {
        stub = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        stub.createContext("/actuator/health", exchange -> answer(exchange, overall));
        stub.createContext("/actuator/health/readiness", exchange -> answer(exchange, readiness));
        stub.createContext("/api/v1/auth/login", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Matcher username = USERNAME.matcher(body);
            if (username.find()) {
                signedIn.add(username.group(1));
            }
            answer(exchange, new Answer(signIn, "{}"));
        });
        stub.start();
    }

    @AfterEach
    void stopTheStub() {
        stub.stop(0);
    }

    @Test
    void aFailedJobDoesNotStopTheWaitWhenReadinessIsUp() throws Exception {
        overall = new Answer(503, "{\"status\":\"DOWN\"}");
        readiness = new Answer(200, "{\"status\":\"UP\"}");
        signIn = 200;

        Run run = runTheScript(Map.of());

        assertThat(run.exitCode()).as("exit code; output: %s", run.output()).isZero();
        for (String login : LOGINS) {
            assertThat(run.output()).contains("Signed in: " + login);
        }
        assertThat(signedIn).containsExactlyElementsOf(LOGINS);
        assertNoPassword(run);
    }

    @Test
    void readinessNotUpStopsTheWaitAtItsDeadlineEvenWhenTheOverallStatusIsUp() throws Exception {
        overall = new Answer(200, "{\"status\":\"UP\"}");
        readiness = new Answer(503, "{\"status\":\"OUT_OF_SERVICE\"}");
        signIn = 200;

        Run run = runTheScript(Map.of("WAIT_DEADLINE_SECONDS", "6"));

        assertThat(run.exitCode()).as("exit code; output: %s", run.output()).isEqualTo(1);
        assertThat(run.output())
                .contains("The backend was not ready, seeded and its statistics ready within 6 s.")
                .doesNotContain("Signed in:");
        assertThat(signedIn).as("no sign-in was tried").isEmpty();
        assertNoPassword(run);
    }

    @Test
    void anUnreachableDatabaseFailsTheWaitAtTheFirstSignIn() throws Exception {
        overall = new Answer(503, "{\"status\":\"DOWN\"}");
        readiness = new Answer(200, "{\"status\":\"UP\"}");
        signIn = 500;

        Run run = runTheScript(Map.of());

        assertThat(run.exitCode()).as("exit code; output: %s", run.output()).isEqualTo(1);
        assertThat(run.output()).contains("Sign-in for admin failed: 500.").doesNotContain("Signed in:");
        assertThat(signedIn).containsExactly("admin");
        assertNoPassword(run);
    }

    /**
     * Amendment 16, correction 1: a {@code WAIT_DEADLINE_SECONDS} that is not a whole number of seconds is refused with
     * one {@code ::error::} line, before any arithmetic and before any request (empty still means 360).
     */
    @ParameterizedTest
    @ValueSource(strings = {"abc", "6s"})
    void aDeadlineThatIsNotAWholeNumberOfSecondsIsRefusedBeforeAnyRequest(String deadline) throws Exception {
        overall = new Answer(200, "{\"status\":\"UP\"}");
        readiness = new Answer(200, "{\"status\":\"UP\"}");
        signIn = 200;

        Run run = runTheScript(Map.of("WAIT_DEADLINE_SECONDS", deadline));

        assertThat(run.exitCode()).as("exit code; output: %s", run.output()).isEqualTo(2);
        assertThat(run.output().lines().filter(line -> line.contains("::error::")))
                .containsExactly(
                        "::error::WAIT_DEADLINE_SECONDS must be a whole number of seconds (at least 1), or empty for 360.");
        assertThat(run.output()).doesNotContain("Signed in:");
        assertThat(requests).as("no request reached the stub").hasValue(0);
        assertNoPassword(run);
    }

    // ---- helpers ----

    /**
     * The script's output never holds the sign-in password (privacy read of unit M2-U4, note N5), whatever the outcome.
     * A boolean, so that a failure message does not repeat the output.
     */
    private static void assertNoPassword(Run run) {
        assertThat(run.output().contains(FAKE_PASSWORD))
                .as("the sign-in password in the script's output")
                .isFalse();
    }

    /** What one run of the script did. */
    record Run(int exitCode, String output) {}

    /**
     * Runs the real script with {@code bash}: a {@code sleep} started first gives a live pid for the pid file
     * ({@code $!}), and is stopped when the script ends. A script still waiting after 60 s is stopped by
     * {@code timeout} (exit code 124). Fails when {@code bash} or {@code curl} is not there.
     */
    private Run runTheScript(Map<String, String> extraEnvironment) throws Exception {
        assertThat(SCRIPT).as("the script").isRegularFile();
        Run tools = bash("command -v curl", Map.of());
        assertThat(tools.exitCode())
                .as("bash and curl are needed (not skipped); output: %s", tools.output())
                .isZero();

        Path log = work.resolve("backend.log");
        Files.writeString(
                log,
                String.join(
                        "\n",
                        "Synthetic seed complete (test only)",
                        "Daily rollups ready: 42 keys built",
                        "QC backfill complete",
                        ""));
        Path pidFile = work.resolve("backend.pid");
        Map<String, String> environment = new java.util.HashMap<>(extraEnvironment);
        environment.put("BACKEND_URL", "http://127.0.0.1:" + stub.getAddress().getPort());
        environment.put("SEED_USER_PASSWORD", FAKE_PASSWORD);
        environment.put("WAIT_SCRIPT", slashes(SCRIPT.toAbsolutePath().normalize()));
        environment.put("WAIT_LOG", slashes(log.toAbsolutePath()));
        environment.put("WAIT_PID_FILE", slashes(pidFile.toAbsolutePath()));
        // The script runs under "timeout 60", so that the same bash stops it and then its sleep, and never leaves a
        // process behind for the 90 s guard below (on Windows that guard cannot reach Git Bash's own children).
        return bash(
                "sleep 120 & sleeper=$!; echo $sleeper > \"$WAIT_PID_FILE\"; "
                        + "timeout 60 bash \"$WAIT_SCRIPT\" \"$WAIT_LOG\" \"$WAIT_PID_FILE\"; status=$?; "
                        + "kill $sleeper 2>/dev/null; exit $status",
                environment);
    }

    private static Run bash(String command, Map<String, String> environment) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(bashExecutable(), "-c", command).redirectErrorStream(true);
        builder.environment().putAll(environment);
        // A developer's proxy must never take the requests to the stub. On Linux and macOS curl reads the lower-case
        // name first, so both are set (on Windows the two names are one variable).
        builder.environment().put("no_proxy", NO_PROXY);
        builder.environment().put("NO_PROXY", NO_PROXY);
        Process process = builder.start();
        String output;
        try (InputStream stream = process.getInputStream()) {
            if (!process.waitFor(90, TimeUnit.SECONDS)) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                throw new AssertionError("bash did not finish within 90 s");
            }
            output = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        return new Run(process.exitValue(), output);
    }

    /**
     * {@code bash} on Linux and macOS. On Windows, Git Bash: Windows looks in its own system folder before {@code PATH}
     * when a process is started, and finds the WSL launcher {@code C:\Windows\System32\bash.exe} there, which is not Git
     * Bash (and fails where no Linux is installed). So, in order: the first {@code bash.exe} in a {@code PATH} entry
     * (quotes around the entry removed) that is neither the Windows folder nor a folder under it nor a
     * {@code WindowsApps} folder; then {@code %ProgramFiles%\Git\bin\bash.exe}, for a Maven started from Command
     * Prompt, PowerShell or an IDE without Git on {@code PATH}. Fails, and does not skip, when neither is found.
     */
    static String bashExecutable() {
        if (!System.getProperty("os.name", "")
                .toLowerCase(java.util.Locale.ROOT)
                .startsWith("windows")) {
            return "bash";
        }
        String path = System.getenv().getOrDefault("PATH", System.getenv().getOrDefault("Path", ""));
        for (String entry : path.split(java.io.File.pathSeparator)) {
            String folder = entry.trim();
            if (folder.length() >= 2 && folder.startsWith("\"") && folder.endsWith("\"")) {
                folder = folder.substring(1, folder.length() - 1).trim();
            }
            if (folder.isEmpty() || isWindowsFolderOrWindowsApps(folder)) {
                continue;
            }
            Path candidate;
            try {
                candidate = Path.of(folder, "bash.exe");
            } catch (java.nio.file.InvalidPathException notAPath) {
                continue;
            }
            if (Files.isRegularFile(candidate)) {
                return candidate.toString();
            }
        }
        String programFiles = System.getenv("ProgramFiles");
        if (programFiles != null && !programFiles.isBlank()) {
            Path gitBash = Path.of(programFiles, "Git", "bin", "bash.exe");
            if (Files.isRegularFile(gitBash)) {
                return gitBash.toString();
            }
        }
        throw new AssertionError("No Git Bash (on PATH outside the Windows and WindowsApps folders, or under "
                + "%ProgramFiles%\\Git\\bin); the test needs it.");
    }

    /** The Windows folder, any folder under it, or a {@code WindowsApps} folder (its launchers are not Git Bash). */
    private static boolean isWindowsFolderOrWindowsApps(String folder) {
        String lower = folder.replace('/', '\\').toLowerCase(java.util.Locale.ROOT);
        while (lower.endsWith("\\")) {
            lower = lower.substring(0, lower.length() - 1);
        }
        String systemRoot = System.getenv()
                .getOrDefault("SystemRoot", "C:\\Windows")
                .replace('/', '\\')
                .toLowerCase(java.util.Locale.ROOT);
        return lower.equals(systemRoot)
                || lower.startsWith(systemRoot + "\\")
                || lower.contains("\\windows\\")
                || lower.endsWith("\\windows")
                || lower.contains("\\windowsapps");
    }

    /** A path as Git Bash and bash on Linux both read it. */
    private static String slashes(Path path) {
        return path.toString().replace('\\', '/');
    }

    private void answer(HttpExchange exchange, Answer answer) throws IOException {
        requests.incrementAndGet();
        byte[] body = answer.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(answer.status(), body.length);
        try (OutputStream stream = exchange.getResponseBody()) {
            stream.write(body);
        }
    }
}

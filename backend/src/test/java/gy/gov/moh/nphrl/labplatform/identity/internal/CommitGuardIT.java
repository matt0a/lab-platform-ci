package gy.gov.moh.nphrl.labplatform.identity.internal;

import static gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.as;
import static gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.signedIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.zaxxer.hikari.HikariDataSource;
import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.exports.ExportGenerated;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.SessionEndReason;
import gy.gov.moh.nphrl.labplatform.identity.SignInRefused;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.Browser;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import gy.gov.moh.nphrl.labplatform.shared.RequestTooSlowException;
import gy.gov.moh.nphrl.labplatform.shared.SessionEndedAtCommitException;
import jakarta.persistence.EntityManager;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The commit guard for admitted requests (main-application plan M3.11a, section 5a (c), "Requests already admitted",
 * with Amendment 23's M3.11a). Its own context: a fixed {@link SessionClock}, hooks inside the guard's synchronisation,
 * a test filter that holds a request after admission and before its body is handled, and a hold inside the real export
 * after its first read. The test-only scoped write is {@code ScopingTestConfiguration.CommitGuardProbe}: one row in the
 * request's transaction and one in a nested {@code REQUIRES_NEW} transaction, into {@code commit_guard_probe}, a table
 * this class creates in its own database. Every write here is made through a session (cookie, CSRF token, binding);
 * tokens of compatibility C1 are not checked by the guard.
 *
 * <p>Planted fault (Amendment 23, M3.11a): {@link SessionEndedAtCommitException} made a
 * {@code TransactionException} turns {@link #theTwoExceptionsAreRuntimeExceptionsAndNotTransactionExceptions} red
 * (and, at run time, the held cases, whose rows would no longer be rolled back reliably).
 */
@Import(CommitGuardIT.GuardBeans.class)
@ExtendWith(OutputCaptureExtension.class)
class CommitGuardIT extends SamplesAndResultsApiSupport {

    private static final String PROBE = "/api/v1/test-only/commit-guard/";
    private static final String HOLD_HEADER = "X-Test-Hold";
    private static final Duration WAIT = Duration.ofSeconds(10);

    @Autowired
    private GuardClock clock;

    @Autowired
    private GuardHooks hooks;

    @Autowired
    private HoldFilter hold;

    @Autowired
    private ExportHold exportHold;

    @Autowired
    private SessionService sessions;

    @Autowired
    private SessionCheckConnections checkConnections;

    @Autowired
    private SessionCheckPoolProperties checkPool;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private AccessContextBuilder accessContexts;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private SignInScopes signInScopes;

    /** A wrong password for the refused sign-ins (synthetic, test only). */
    private static final String WRONG_PASSWORD = "synthetic-wrong-password-test-only";

    private final ExecutorService threads = Executors.newCachedThreadPool();

    @BeforeEach
    void prepare() {
        jdbc.sql("""
                CREATE TABLE IF NOT EXISTS commit_guard_probe (
                    id uuid PRIMARY KEY, marker text NOT NULL, part text NOT NULL)
                """).update();
        clock.set(Instant.now().truncatedTo(ChronoUnit.MICROS));
        hooks.reset();
        hold.disarm();
        exportHold.disarm();
    }

    @AfterEach
    void stopThreads() {
        hooks.reset();
        hold.disarm();
        exportHold.disarm();
        threads.shutdownNow();
    }

    // ---- held before body handling ----

    @Test
    void heldBeforeBodyHandlingThenSignedOutCommitsNothingAndAnswersSessionEnded() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        String marker = marker();

        MvcResult result = heldBeforeBody(browser, post(PROBE + marker), () -> signOut(browser));

        assertSessionEnded(result);
        assertThat(rows(marker)).isZero();
    }

    @Test
    void heldBeforeBodyHandlingThenExpiredCommitsNothingAndAnswersSessionEnded() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        String marker = marker();

        MvcResult result = heldBeforeBody(browser, post(PROBE + marker), () -> clock.advance(Duration.ofMinutes(16)));

        assertSessionEnded(result);
        assertThat(rows(marker)).isZero();
    }

    @Test
    void heldBeforeBodyHandlingPastTheBudgetCommitsNothingAndAnswers503() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        String marker = marker();

        MvcResult result = heldBeforeBody(browser, post(PROBE + marker), () -> clock.advance(Duration.ofSeconds(61)));

        assertTooSlow(result);
        assertThat(rows(marker)).isZero();
    }

    // ---- held after the handler's work ----

    @Test
    void heldAfterTheHandlersWorkThenSignedOutCommitsNothing() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        String marker = marker();

        MvcResult result = heldBeforeCheck(browser, post(PROBE + marker), () -> signOut(browser));

        assertSessionEnded(result);
        assertThat(rows(marker)).as("neither the nested nor the outer row").isZero();
    }

    @Test
    void heldAfterTheHandlersWorkThenExpiredCommitsNothing() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        String marker = marker();

        MvcResult result = heldBeforeCheck(browser, post(PROBE + marker), () -> clock.advance(Duration.ofMinutes(16)));

        assertSessionEnded(result);
        assertThat(rows(marker)).isZero();
    }

    @Test
    void heldAfterTheHandlersWorkPastTheBudgetCommitsNothingAndAnswers503() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        String marker = marker();

        MvcResult result = heldBeforeCheck(browser, post(PROBE + marker), () -> clock.advance(Duration.ofSeconds(61)));

        assertTooSlow(result);
        assertThat(rows(marker)).isZero();
    }

    // ---- what passes ----

    @Test
    void aWriteInsideTheBudgetWithALiveSessionCommitsBothRows() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        String marker = marker();
        int checksBefore = hooks.checks.get();

        MvcResult result = mockMvc.perform(as(browser, post(PROBE + marker))).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(rows(marker)).isEqualTo(2);
        assertThat(hooks.checks.get() - checksBefore)
                .as("the outer and the nested transaction")
                .isEqualTo(2);
    }

    @Test
    void aReadOnlyRequestHeldPastTheBudgetAndPastSignOutAnswersAsBefore() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);

        MvcResult result = heldBeforeBody(browser, get(PROBE + marker()), () -> {
            clock.advance(Duration.ofSeconds(61));
            signOut(browser);
        });

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(result).get("rows").asInt()).isZero();
    }

    @Test
    void aSignOutInsideTheRemainingBoundaryDoesNotStopTheWrite() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        String marker = marker();
        UUID sessionId = sessionIdOf(browser);
        AtomicInteger passed = new AtomicInteger();
        // After the outer transaction's check (the second check: the nested one commits first), before its commit.
        hooks.afterCheck.set(id -> {
            if (passed.incrementAndGet() == 2) {
                runElsewhere(() -> sessions.end(sessionId, SessionEndReason.SIGNED_OUT, clock.now()));
            }
        });

        MvcResult result = mockMvc.perform(as(browser, post(PROBE + marker))).andReturn();

        assertThat(result.getResponse().getStatus()).as("the stated boundary").isEqualTo(200);
        assertThat(rows(marker)).isEqualTo(2);
        assertThat(endReason(sessionId)).isEqualTo("SIGNED_OUT");
    }

    // ---- the real export under REPEATABLE_READ ----

    @Test
    void anExportHeldAfterItsFirstReadAndSignedOutRollsBackItsAuditRow() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_HEAD, SEED_PASSWORD);
        int audited = exportsAudited(HAEM_CHEM_HEAD);

        MvcResult result = heldInsideTheExport(browser, () -> signOut(browser));

        assertSessionEnded(result);
        assertThat(exportsAudited(HAEM_CHEM_HEAD))
                .as("EXPORT_CREATED rolled back")
                .isEqualTo(audited);
    }

    @Test
    void anExportHeldAfterItsFirstReadWhileItsUserIsDeactivatedRollsBackItsAuditRow() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_HEAD, SEED_PASSWORD);
        int audited = exportsAudited(HAEM_CHEM_HEAD);
        UUID user = userId(HAEM_CHEM_HEAD);

        MvcResult result;
        try {
            result = heldInsideTheExport(browser, () -> setEnabled(user, false));
        } finally {
            setEnabled(user, true);
        }

        assertSessionEnded(result);
        assertThat(exportsAudited(HAEM_CHEM_HEAD)).isEqualTo(audited);
    }

    @Test
    void theSameExportWithoutTheHoldCommitsItsAuditRow() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_HEAD, SEED_PASSWORD);
        int audited = exportsAudited(HAEM_CHEM_HEAD);

        MvcResult result = mockMvc.perform(as(browser, get(EXPORT))).andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(exportsAudited(HAEM_CHEM_HEAD)).isEqualTo(audited + 1);
    }

    // ---- the check pool ----

    /**
     * The check pool exhausted: the write is refused with 503 and commits nothing, and the refusal is visible in one
     * fixed line naming only the failure's class (unit M3-U4's privacy review, "make refused checks visible").
     */
    @Test
    void withBothCheckConnectionsHeldAWriteIsRefusedWith503AndCommitsNothing(CapturedOutput output) throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        String marker = marker();
        SessionCheckRefusals.resetForTest();
        int linesBefore = refusalLines(output);

        MvcResult result;
        try (Connection first = checkConnections.borrowForTest();
                Connection second = checkConnections.borrowForTest()) {
            result = mockMvc.perform(as(browser, post(PROBE + marker))).andReturn();
        }

        assertTooSlow(result);
        assertThat(rows(marker)).isZero();
        assertThat(refusalLines(output) - linesBefore).as("one refusal line").isOne();
        String log = output.getAll();
        assertThat(log.contains("cause type org.springframework.jdbc.CannotGetJdbcConnectionException"))
                .as("the line names the failure's class")
                .isTrue();
        assertThat(log.contains(sessionIdOf(browser).toString()))
                .as("the session id is in the log")
                .isFalse();
        assertThat(log.contains(browser.binding()))
                .as("the binding is in the log")
                .isFalse();
    }

    private static int refusalLines(CapturedOutput output) {
        return output.getAll().split("A session check could not be completed", -1).length - 1;
    }

    /**
     * Erratum 7 to section 5a, X141 (X124's burst case, on M3.11a's held check connections): with both check connections
     * held, a burst of guarded writes, each refused 503 and committing nothing, writes the refused-check line at most at
     * its rate on captured output: one line for the whole burst, which takes less than the line's interval.
     */
    @Test
    void withBothCheckConnectionsHeldABurstOfRefusalsWritesTheLineAtMostAtItsRate(CapturedOutput output)
            throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        List<String> markers = List.of(marker(), marker(), marker(), marker(), marker());
        SessionCheckRefusals.resetForTest();
        int linesBefore = refusalLines(output);

        List<MvcResult> results = new ArrayList<>();
        long started = System.nanoTime();
        try (Connection first = checkConnections.borrowForTest();
                Connection second = checkConnections.borrowForTest()) {
            for (String marker : markers) {
                results.add(mockMvc.perform(as(browser, post(PROBE + marker))).andReturn());
            }
        }
        long took = System.nanoTime() - started;

        for (MvcResult result : results) {
            assertTooSlow(result);
        }
        for (String marker : markers) {
            assertThat(rows(marker)).isZero();
        }
        assertThat(took)
                .as("the burst lies within one interval of the line")
                .isLessThan(SessionCheckRefusals.INTERVAL_NANOS);
        assertThat(refusalLines(output) - linesBefore)
                .as("one line for a burst of five refusals")
                .isOne();
    }

    @Test
    void theChecksOwnReadAndTheSessionServicesTransactionsDoNotTriggerTheGuard() throws Exception {
        int before = hooks.checks.get();

        Browser browser = signedIn(mockMvc, jsonMapper, SEROLOGY_ENTRY, SEED_PASSWORD);
        assertThat(sessions.stillValid(sessionIdOf(browser), browser.binding(), clock.now()))
                .isEqualTo(SessionService.Validity.VALID);
        assertThat(mockMvc.perform(as(browser, post(SecurityConfiguration.LOGOUT_PATH)))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);

        assertThat(hooks.checks.get())
                .as("no guarded commit: sign-in, check read, sign-out")
                .isEqualTo(before);
    }

    /**
     * Codex's re-check of unit M3-U4 (28 Dec 2026): a guarded write whose check waits for a connection while the session's
     * idle deadline passes is rolled back. Admitted five seconds before the deadline; both check connections held, so the
     * check waits; the session clock moved past the deadline, still within the request budget; one connection let go. The
     * check reads a row nobody has ended yet, and answers by the time after that read. The control, first: the same write
     * whose check waits too, the deadline not reached, commits both rows.
     */
    @Test
    void aWriteWhoseCheckWaitsPastTheIdleDeadlineIsRolledBack() throws Exception {
        for (boolean pastTheDeadline : new boolean[] {false, true}) {
            clock.set(Instant.now().truncatedTo(ChronoUnit.MICROS));
            Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
            UUID session = sessionIdOf(browser);
            Instant deadline = jdbc.sql("SELECT idle_deadline FROM user_session WHERE id = :id")
                    .param("id", session)
                    .query((rs, n) ->
                            rs.getObject(1, java.time.OffsetDateTime.class).toInstant())
                    .single();
            clock.set(deadline.minusSeconds(5));
            String marker = marker();

            MvcResult result;
            Connection second = checkConnections.borrowForTest();
            try (Connection first = checkConnections.borrowForTest()) {
                Future<MvcResult> pending = threads.submit(
                        () -> mockMvc.perform(as(browser, post(PROBE + marker))).andReturn());
                SessionCheckWaits.awaitOneWaiting(checkConnections);
                clock.set(pastTheDeadline ? deadline.plusSeconds(1) : deadline.minusSeconds(1));
                second.close();
                result = pending.get(WAIT.toSeconds(), TimeUnit.SECONDS);
            } finally {
                second.close();
            }

            if (pastTheDeadline) {
                assertSessionEnded(result);
                assertThat(rows(marker)).as("nothing committed").isZero();
                assertThat(isLive(session)).as("the row was read not yet ended").isTrue();
            } else {
                assertThat(result.getResponse().getStatus()).as("control").isEqualTo(200);
                assertThat(rows(marker)).as("control").isEqualTo(2);
            }
        }
    }

    // ---- M1's flows ----

    @Test
    void aSampleRegistrationHeldPastSignOutLeavesNoSampleAndItsOperationIssued() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        String key = issue(browser);
        int samples = sampleRows();

        MvcResult result = heldBeforeBody(browser, register(key), () -> signOut(browser));

        assertSessionEnded(result);
        assertThat(sampleRows()).isEqualTo(samples);
        assertThat(operationStatus(key)).isEqualTo("ISSUED");

        // After a new sign-in, with the lease lapsed (judged on clock_timestamp(), not on the session clock), M1's
        // abandon-if-inactive abandons it.
        Browser again = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        jdbc.sql("UPDATE operation_lease SET active_until = clock_timestamp() - interval '1 millisecond'"
                        + " WHERE operation_id = :key")
                .param("key", UUID.fromString(key))
                .update();
        MvcResult abandoned = mockMvc.perform(as(again, post(OPERATIONS + "/" + key + "/abandon?ifInactive=true")))
                .andReturn();
        assertThat(abandoned.getResponse().getStatus()).isEqualTo(200);
        assertThat(operationStatus(key)).isEqualTo("ABANDONED");
    }

    @Test
    void aSampleRegistrationRefusedForTheBudgetAloneLeavesItsOperationIssuedAndActive() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        String key = issue(browser);
        int samples = sampleRows();

        MvcResult result = heldBeforeBody(browser, register(key), () -> clock.advance(Duration.ofSeconds(61)));

        assertTooSlow(result);
        assertThat(sampleRows()).isEqualTo(samples);
        assertThat(operationStatus(key)).isEqualTo("ISSUED");
        assertThat(jdbc.sql("SELECT active_until > clock_timestamp() FROM operation_lease WHERE operation_id = :key")
                        .param("key", UUID.fromString(key))
                        .query(Boolean.class)
                        .single())
                .as("the lease is still active")
                .isTrue();
    }

    // ---- the import's upload (unit S5-U4a, met at the merge of the design branch into unit M3-U4a) ----

    /**
     * The upload through the session is an admitted, covered write: its one transaction (the staged or refused load and
     * its {@code IMPORT_BATCH_STAGED} row, {@code ImportService.upload}) registers the check. Held after admission and
     * before its body is read while the session is signed out, it answers 401 {@code session-ended} and records no load
     * and no audit row; the same upload unheld, after a new sign-in, records one load (the positive control). A bearer
     * token's upload (compatibility C1, until M3.28) has no admitted session and is not checked.
     */
    @Test
    void anUploadHeldPastSignOutRecordsNoLoadAndTheSameUploadUnheldRecordsOne() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        long loads = loads();
        int staged = uploadsAudited(HAEM_CHEM_ENTRY);

        MvcResult held = heldBeforeBody(browser, upload(), () -> signOut(browser));

        assertSessionEnded(held);
        assertThat(loads()).as("no load").isEqualTo(loads);
        assertThat(uploadsAudited(HAEM_CHEM_ENTRY))
                .as("no IMPORT_BATCH_STAGED row")
                .isEqualTo(staged);

        Browser again = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        MvcResult unheld = mockMvc.perform(as(again, upload())).andReturn();

        assertThat(unheld.getResponse().getStatus()).isEqualTo(201);
        assertThat(loads()).as("the positive control's load").isEqualTo(loads + 1);
        assertThat(uploadsAudited(HAEM_CHEM_ENTRY)).isEqualTo(staged + 1);
    }

    private static MockHttpServletRequestBuilder upload() {
        return post("/api/v1/imports")
                .param("department", "haem-chem")
                .param("test", "glucose")
                .contentType("text/csv")
                .content(SyntheticFiles.template("glucose").bytes());
    }

    private long loads() {
        return jdbc.sql("SELECT count(*) FROM import_batch").query(Long.class).single();
    }

    private int uploadsAudited(String username) {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'IMPORT_BATCH_STAGED' AND actor_id = :user")
                .param("user", userId(username))
                .query(Integer.class)
                .single();
    }

    // ---- public requests are never admitted on a cookie (code review of unit M3-U4a, round 1, finding 5; privacy 1)
    // ----

    /**
     * A browser that still holds user A's live cookie posts B's sign-in: the request is public, so the cookie is not
     * admitted, no scope is opened and B's refusal row is not a guarded commit of A's session. With both check
     * connections held (every guarded commit would answer 503), the refusal still commits its {@code SIGN_IN_REFUSED}
     * row and the answer is the login's own 401; no commit check runs; the refusal's listeners see no user scope and no
     * admitted request; A's session is untouched.
     */
    @Test
    void aRefusedSignInWithAnotherUsersLiveCookieCommitsItsRowWhileTheCheckPoolIsExhausted() throws Exception {
        Browser a = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        UUID aSession = sessionIdOf(a);
        int refusals = refusals(SEROLOGY_ENTRY, "WRONG_PASSWORD");
        int checks = hooks.checks.get();
        signInScopes.seen.clear();

        MvcResult refused;
        try (Connection first = checkConnections.borrowForTest();
                Connection second = checkConnections.borrowForTest()) {
            refused = SessionTestSupport.signIn(
                    mockMvc, SEROLOGY_ENTRY, WRONG_PASSWORD, SessionTestSupport.TEST_CSRF_TOKEN, a.cookie());
        }

        assertLoginRefused(refused);
        assertThat(refusals(SEROLOGY_ENTRY, "WRONG_PASSWORD"))
                .as("the refusal row")
                .isEqualTo(refusals + 1);
        assertThat(hooks.checks.get()).as("no guarded commit").isEqualTo(checks);
        assertThat(signInScopes.seen).as("no user scope, no admitted request").containsExactly("none");
        assertThat(isLive(aSession)).as("A's session untouched").isTrue();
    }

    /** The same browser's successful sign-in as B still ends A's session as {@code REPLACED} (the raw cookie decides). */
    @Test
    void aSuccessfulSignInWithAnotherUsersLiveCookieStillReplacesIt() throws Exception {
        Browser a = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        UUID aSession = sessionIdOf(a);

        MvcResult signIn = SessionTestSupport.signIn(
                mockMvc, SEROLOGY_ENTRY, SEED_PASSWORD, SessionTestSupport.TEST_CSRF_TOKEN, a.cookie());

        assertThat(signIn.getResponse().getStatus()).isEqualTo(200);
        assertThat(endReason(aSession)).isEqualTo("REPLACED");
    }

    /**
     * The privacy reviewer's case: a wrong password with a live cookie whose session is signed out at the moment a commit
     * check would run. No check runs (the hook stays armed), so the answer is the generic login 401 and exactly one
     * {@code SIGN_IN_REFUSED} row is written.
     */
    @Test
    void aWrongPasswordWithALiveCookieWhoseSessionWouldEndAtTheCheckGetsTheLoginRefusalAndOneRow() throws Exception {
        Browser a = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        UUID aSession = sessionIdOf(a);
        int refusals = refusals(SEROLOGY_ENTRY, "WRONG_PASSWORD");
        hooks.beforeCheckOnce.set(
                id -> runElsewhere(() -> sessions.end(aSession, SessionEndReason.SIGNED_OUT, clock.now())));

        MvcResult refused = SessionTestSupport.signIn(
                mockMvc, SEROLOGY_ENTRY, WRONG_PASSWORD, SessionTestSupport.TEST_CSRF_TOKEN, a.cookie());

        assertLoginRefused(refused);
        assertThat(refusals(SEROLOGY_ENTRY, "WRONG_PASSWORD"))
                .as("exactly one row")
                .isEqualTo(refusals + 1);
        assertThat(hooks.beforeCheckOnce.get()).as("no commit check ran").isNotNull();
        assertThat(isLive(aSession)).isTrue();
    }

    // ---- code review finding 10: a disable between the password check and the start ----

    /**
     * An account disabled after its password was checked and before its session starts ({@code SessionService.start}
     * refuses it): the {@code DISABLED} refusal row, the login's 401, no cookie.
     */
    @Test
    void anAccountDisabledBetweenThePasswordCheckAndTheStartIsRefusedAsDisabled() throws Exception {
        UUID user = userId(SEROLOGY_ENTRY);
        int disabled = refusals(SEROLOGY_ENTRY, "DISABLED");
        hooks.afterVerifiedOnce.set(id -> setEnabled(user, false));

        MvcResult refused;
        try {
            refused = SessionTestSupport.signIn(
                    mockMvc, SEROLOGY_ENTRY, SEED_PASSWORD, SessionTestSupport.TEST_CSRF_TOKEN, null);
        } finally {
            setEnabled(user, true);
        }

        assertThat(hooks.afterVerifiedOnce.get()).as("the hook ran").isNull();
        assertLoginRefused(refused);
        assertThat(NoServletSessionChecks.setCookieNames(refused.getResponse())).isEmpty();
        assertThat(refusals(SEROLOGY_ENTRY, "DISABLED")).isEqualTo(disabled + 1);
    }

    // ---- X72 (5): the main pool against an exhausted check pool (code review finding 4) ----

    /**
     * Both check connections held and three guarded writes at once: each answers 503 {@code request-too-slow} within the
     * check pool's connection time-out plus its query time-out plus a margin of three seconds, commits nothing, and the
     * main pool's active-connection count returns to its value before (each waiting write held its own main connection
     * only while it waited; Errata 4, X72 (5); {@code ENVIRONMENT.md}, "When the check refuses").
     */
    @Test
    void withBothCheckConnectionsHeldThreeWritesAtOnceEachAnswer503InTimeAndThePoolRecovers() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        Duration bound =
                checkPool.connectionTimeout().plus(checkPool.queryTimeout()).plus(Duration.ofSeconds(3));
        List<String> markers = List.of(marker(), marker(), marker());
        int activeBefore = activeConnections();

        List<long[]> answers = new ArrayList<>();
        try (Connection first = checkConnections.borrowForTest();
                Connection second = checkConnections.borrowForTest()) {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<long[]>> pending = new ArrayList<>();
            for (String marker : markers) {
                pending.add(threads.submit(() -> {
                    go.await();
                    long started = System.nanoTime();
                    int status = mockMvc.perform(as(browser, post(PROBE + marker)))
                            .andReturn()
                            .getResponse()
                            .getStatus();
                    return new long[] {status, System.nanoTime() - started};
                }));
            }
            go.countDown();
            for (Future<long[]> answer : pending) {
                answers.add(answer.get(30, TimeUnit.SECONDS));
            }
        }

        for (long[] answer : answers) {
            assertThat(answer[0]).as("503 request-too-slow").isEqualTo(503);
            assertThat(Duration.ofNanos(answer[1])).as("within the bound").isLessThan(bound);
        }
        for (String marker : markers) {
            assertThat(rows(marker)).isZero();
        }
        assertThat(activeConnections()).as("the main pool's active connections").isEqualTo(activeBefore);
    }

    // ---- code review finding 6: the pending JPA writes are flushed before the check ----

    /**
     * A covered transaction whose only write is deferred (an entity changed by dirty checking, no explicit flush): the
     * guard flushes the transaction's entity manager before the check, so at the check the change is already in the
     * database within the transaction (the check's hook reads it on the transaction's own connection); without the flush
     * it would reach the database only in the commit, after the check.
     */
    @Test
    void aDeferredEntityWriteIsFlushedBeforeTheCheck() throws Exception {
        Browser browser = signedIn(mockMvc, jsonMapper, HAEM_CHEM_ENTRY, SEED_PASSWORD);
        UUID user = userId(HAEM_CHEM_ENTRY);
        UUID record = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO idempotency_record
                            (id, department_id, user_id, idem_key, request_fingerprint, state, created_at, version)
                        VALUES (:id, :department, :user, :key, :fingerprint, 'IN_PROGRESS', :created, 0)
                        """)
                .param("id", record)
                .param("department", HAEM_CHEM)
                .param("user", user)
                .param("key", UUID.randomUUID())
                .param("fingerprint", "a".repeat(64))
                .param("created", clock.now().minusSeconds(60).atOffset(ZoneOffset.UTC))
                .update();
        AtomicReference<String> atTheCheck = new AtomicReference<>();
        hooks.beforeCheckOnce.set(id -> atTheCheck.set(state(record)));
        SessionResults.AdmittedSession admitted =
                sessions.admit(browser.cookie(), clock.now()).session();
        AccessContext access = accessContexts.forUser(user).orElseThrow().access();
        int checks = hooks.checks.get();

        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(access);
                AdmittedRequests.Open open = AdmittedRequests.open(admitted)) {
            new TransactionTemplate(transactionManager)
                    .executeWithoutResult(status -> entityManager
                            .find(IdempotencyRecord.class, record)
                            .complete(201, jsonMapper.createObjectNode(), clock.now()));
        }

        assertThat(hooks.checks.get() - checks)
                .as("the transaction was checked")
                .isEqualTo(1);
        assertThat(atTheCheck.get()).as("flushed before the check").isEqualTo("COMPLETED");
        assertThat(state(record)).isEqualTo("COMPLETED");
    }

    // ---- the exception hierarchy (Amendment 23 (h), F8) ----

    @Test
    void theTwoExceptionsAreRuntimeExceptionsAndNotTransactionExceptions() {
        for (Class<?> type : new Class<?>[] {SessionEndedAtCommitException.class, RequestTooSlowException.class}) {
            assertThat(RuntimeException.class.isAssignableFrom(type))
                    .as(type.getSimpleName())
                    .isTrue();
            assertThat(TransactionException.class.isAssignableFrom(type))
                    .as(type.getSimpleName())
                    .isFalse();
        }
        assertThat(new SessionEndedAtCommitException().getStatusCode().value()).isEqualTo(401);
        assertThat(new RequestTooSlowException().getStatusCode().value()).isEqualTo(503);
    }

    // ---- helpers ----

    private static final String EXPORT = "/api/v1/exports/csv?department=haem-chem&range=7d";

    /** Holds {@code request} in the test filter (after admission, before the body), runs {@code meanwhile}. */
    private MvcResult heldBeforeBody(Browser browser, MockHttpServletRequestBuilder request, ThrowingRunnable meanwhile)
            throws Exception {
        Hold armed = hold.arm();
        Future<MvcResult> pending = threads.submit(() ->
                mockMvc.perform(as(browser, request.header(HOLD_HEADER, "1"))).andReturn());
        assertThat(armed.reached.await(WAIT.toSeconds(), TimeUnit.SECONDS))
                .as("held")
                .isTrue();
        meanwhile.run();
        armed.release.countDown();
        return pending.get(WAIT.toSeconds(), TimeUnit.SECONDS);
    }

    /** Holds {@code request} in the guard's synchronisation, before the first check (the nested transaction's). */
    private MvcResult heldBeforeCheck(
            Browser browser, MockHttpServletRequestBuilder request, ThrowingRunnable meanwhile) throws Exception {
        Hold armed = new Hold();
        hooks.beforeCheckOnce.set(id -> armed.holdHere());
        Future<MvcResult> pending =
                threads.submit(() -> mockMvc.perform(as(browser, request)).andReturn());
        assertThat(armed.reached.await(WAIT.toSeconds(), TimeUnit.SECONDS))
                .as("held")
                .isTrue();
        meanwhile.run();
        armed.release.countDown();
        return pending.get(WAIT.toSeconds(), TimeUnit.SECONDS);
    }

    /** Holds the export after its reads (its snapshot established), runs {@code meanwhile}. */
    private MvcResult heldInsideTheExport(Browser browser, ThrowingRunnable meanwhile) throws Exception {
        Hold armed = exportHold.arm();
        Future<MvcResult> pending =
                threads.submit(() -> mockMvc.perform(as(browser, get(EXPORT))).andReturn());
        assertThat(armed.reached.await(WAIT.toSeconds(), TimeUnit.SECONDS))
                .as("held")
                .isTrue();
        meanwhile.run();
        armed.release.countDown();
        return pending.get(WAIT.toSeconds(), TimeUnit.SECONDS);
    }

    private void runElsewhere(Runnable work) {
        try {
            threads.submit(work).get(WAIT.toSeconds(), TimeUnit.SECONDS);
        } catch (Exception failure) {
            throw new IllegalStateException("the sign-out inside the boundary failed", failure);
        }
    }

    private String issue(Browser browser) throws Exception {
        MvcResult issued = mockMvc.perform(as(browser, post(OPERATIONS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("kind", "sample", "department", "haem-chem"))))
                .andReturn();
        assertThat(issued.getResponse().getStatus()).isEqualTo(201);
        return json(issued).get("key").asString();
    }

    private MockHttpServletRequestBuilder register(String key) throws Exception {
        return post(SAMPLES)
                .header(IDEMPOTENCY_KEY, key)
                .contentType(MediaType.APPLICATION_JSON)
                .content(jsonMapper.writeValueAsString(sampleBody("haem-chem")));
    }

    private void signOut(Browser browser) throws Exception {
        sessions.end(sessionIdOf(browser), SessionEndReason.SIGNED_OUT, clock.now());
    }

    private UUID sessionIdOf(Browser browser) {
        return jdbc.sql("SELECT id FROM user_session WHERE binding = :binding")
                .param("binding", browser.binding())
                .query(UUID.class)
                .single();
    }

    private String endReason(UUID sessionId) {
        return jdbc.sql("SELECT end_reason FROM user_session WHERE id = :id")
                .param("id", sessionId)
                .query(String.class)
                .single();
    }

    private int rows(String marker) {
        return jdbc.sql("SELECT count(*) FROM commit_guard_probe WHERE marker = :marker")
                .param("marker", marker)
                .query(Integer.class)
                .single();
    }

    private int sampleRows() {
        return jdbc.sql("SELECT count(*) FROM sample").query(Integer.class).single();
    }

    private int exportsAudited(String username) {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'EXPORT_CREATED' AND actor_id = :user")
                .param("user", userId(username))
                .query(Integer.class)
                .single();
    }

    private void setEnabled(UUID user, boolean enabled) {
        jdbc.sql("UPDATE app_user SET enabled = :enabled WHERE id = :id")
                .param("enabled", enabled)
                .param("id", user)
                .update();
        identityLookup.evict(user);
    }

    private static String marker() {
        return "m-" + UUID.randomUUID();
    }

    /**
     * The 401 at commit: the same body as the session filter's (compared as JSON, field by field), no {@code Set-Cookie}
     * (also checked by the base's {@code alwaysExpect}) and no bearer challenge.
     */
    private void assertSessionEnded(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(result)).isEqualTo(jsonMapper.readTree(SessionProblems.SESSION_ENDED_BODY));
        assertThat(NoServletSessionChecks.setCookieNames(result.getResponse())).isEmpty();
        assertThat(result.getResponse().getHeader(HttpHeaders.WWW_AUTHENTICATE)).isNull();
    }

    /** The 503 at commit: the fixed problem, and no {@code Retry-After} (Errata G4 item 3). */
    private void assertTooSlow(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(503);
        assertThat(json(result).get("type").asString()).isEqualTo(RequestTooSlowException.TYPE.toString());
        assertThat(json(result).get("detail").asString()).isEqualTo(RequestTooSlowException.DETAIL);
        assertThat(result.getResponse().getHeader(HttpHeaders.RETRY_AFTER)).isNull();
    }

    private int refusals(String username, String reason) {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'SIGN_IN_REFUSED' AND actor_id = :user"
                        + " AND diff ->> 'reason' = :reason")
                .param("user", userId(username))
                .param("reason", reason)
                .query(Integer.class)
                .single();
    }

    private boolean isLive(UUID sessionId) {
        return jdbc.sql("SELECT ended_at IS NULL FROM user_session WHERE id = :id")
                .param("id", sessionId)
                .query(Boolean.class)
                .single();
    }

    private String state(UUID record) {
        return jdbc.sql("SELECT state FROM idempotency_record WHERE id = :id")
                .param("id", record)
                .query(String.class)
                .single();
    }

    private int activeConnections() throws java.sql.SQLException {
        return dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections();
    }

    /** The login's own refusal: 401 with its fixed title and detail, never {@code session-ended} or 503. */
    private void assertLoginRefused(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(json(result).get("title").asString()).isEqualTo(LoginProblems.FAILED_TITLE);
        assertThat(json(result).get("detail").asString()).isEqualTo(LoginProblems.FAILED_DETAIL);
    }

    @FunctionalInterface
    interface ThrowingRunnable {
        void run() throws Exception;
    }

    /** One hold: the held thread counts {@code reached} down and waits for {@code release}. */
    static final class Hold {

        final CountDownLatch reached = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        void holdHere() {
            reached.countDown();
            try {
                if (!release.await(WAIT.toSeconds(), TimeUnit.SECONDS)) {
                    throw new IllegalStateException("the hold was never released");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while held", interrupted);
            }
        }
    }

    /** The session clock this context uses: fixed, set and moved by the tests. */
    static final class GuardClock extends SessionClock {

        private final AtomicReference<Instant> now = new AtomicReference<>(Instant.now());

        GuardClock() {
            super(Clock.systemUTC());
        }

        void set(Instant instant) {
            now.set(instant);
        }

        void advance(Duration by) {
            now.updateAndGet(current -> current.plus(by));
        }

        @Override
        public Instant now() {
            return now.get().truncatedTo(ChronoUnit.MICROS);
        }
    }

    /** Hooks inside the guard's synchronisation: a count of checks, a one-time action before, and one after. */
    static final class GuardHooks extends SessionHooks {

        final AtomicInteger checks = new AtomicInteger();
        final AtomicReference<Consumer<UUID>> beforeCheckOnce = new AtomicReference<>();
        final AtomicReference<Consumer<UUID>> afterCheck = new AtomicReference<>();

        final AtomicReference<Consumer<UUID>> afterVerifiedOnce = new AtomicReference<>();

        void reset() {
            beforeCheckOnce.set(null);
            afterCheck.set(null);
            afterVerifiedOnce.set(null);
        }

        @Override
        public void afterSignInVerified(UUID userId) {
            Consumer<UUID> action = afterVerifiedOnce.getAndSet(null);
            if (action != null) {
                action.accept(userId);
            }
        }

        @Override
        public void beforeCommitCheck(UUID sessionId) {
            checks.incrementAndGet();
            Consumer<UUID> action = beforeCheckOnce.getAndSet(null);
            if (action != null) {
                action.accept(sessionId);
            }
        }

        @Override
        public void afterCommitCheck(UUID sessionId) {
            Consumer<UUID> action = afterCheck.get();
            if (action != null) {
                action.accept(sessionId);
            }
        }
    }

    /** Holds a request carrying {@code X-Test-Hold} after the security chain (so after admission), before its body. */
    static final class HoldFilter extends OncePerRequestFilter {

        private final AtomicReference<Hold> armed = new AtomicReference<>();

        Hold arm() {
            Hold hold = new Hold();
            armed.set(hold);
            return hold;
        }

        void disarm() {
            armed.set(null);
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            if (request.getHeader(HOLD_HEADER) != null) {
                Hold hold = armed.getAndSet(null);
                if (hold != null) {
                    hold.holdHere();
                }
            }
            chain.doFilter(request, response);
        }
    }

    /** Holds the export inside its transaction, after its reads and its audit row (the audit log listens first). */
    static final class ExportHold {

        private final AtomicReference<Hold> armed = new AtomicReference<>();

        Hold arm() {
            Hold hold = new Hold();
            armed.set(hold);
            return hold;
        }

        void disarm() {
            armed.set(null);
        }

        @EventListener
        @Order(Ordered.LOWEST_PRECEDENCE)
        public void on(ExportGenerated event) {
            Hold hold = armed.getAndSet(null);
            if (hold != null) {
                hold.holdHere();
            }
        }
    }

    /**
     * What a refused sign-in's listeners see on their thread: "scope" when a user scope or an admitted request is open,
     * else "none" (code review of unit M3-U4a, round 1, finding 5).
     */
    static final class SignInScopes {

        final List<String> seen = new CopyOnWriteArrayList<>();

        @EventListener
        public void on(SignInRefused event) {
            seen.add(
                    AccessContextHolder.current().isPresent() || AdmittedRequests.current() != null ? "scope" : "none");
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class GuardBeans {

        @Bean
        SignInScopes signInScopes() {
            return new SignInScopes();
        }

        @Bean
        @Primary
        GuardClock guardClock() {
            return new GuardClock();
        }

        @Bean
        @Primary
        GuardHooks guardHooks() {
            return new GuardHooks();
        }

        @Bean
        HoldFilter holdFilter() {
            return new HoldFilter();
        }

        @Bean
        FilterRegistrationBean<HoldFilter> holdFilterRegistration(HoldFilter filter) {
            FilterRegistrationBean<HoldFilter> registration = new FilterRegistrationBean<>(filter);
            registration.setOrder(Ordered.LOWEST_PRECEDENCE);
            return registration;
        }

        @Bean
        ExportHold exportHold() {
            return new ExportHold();
        }
    }
}

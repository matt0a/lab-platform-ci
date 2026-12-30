package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusSamples;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * The request deadline {@code D}, the parse deadline and the check before the commit (main-application plan 5c (c),
 * step S5.10c as split by Erratum 4's E104, with E91, E60, E83 and Erratum 5's E147), through the real endpoint, in a
 * context of its own with short deadlines: {@code request-deadline} 10 s, {@code write-allowance} 3 s,
 * {@code receive-deadline} 2 s (the start rule's largest: 10 - 3 - 5). So the parse deadline is {@code T0 + 7 s}.
 *
 * <ul>
 *   <li>Parsing held past {@code D - write-allowance} by a test hook (each deadline question takes 2.5 s): 503
 *       {@code import-too-slow} with the code {@code FILE_TOO_SLOW_TO_READ}, answered before {@code D}, and no load, no
 *       staged row, no audit row (E91).
 *   <li>The same 503 for a marker file (E181 (c)): it holds no marker of the file being read.
 *   <li>The connection's acquisition delayed to within 2 s of {@code D}: rolled back before any statement, 503
 *       {@code import-too-slow}, nothing written. The pool's own wait failing: 503 {@code import-database-busy}.
 *   <li>The staging lock held by another upload's write (a latch) until {@code D} has passed: the second upload gets
 *       the lock only then, and the check before the commit ends it, 503 {@code import-too-slow}, nothing written, no
 *       audit row (the first passed its own {@code D} while held, so it wrote nothing either).
 *   <li>E147: a refused file whose department's staging lock a test connection holds until after {@code D}: the check
 *       before the commit ends its own transaction, 503, no load and no audit row.
 * </ul>
 *
 * Until unit S5-U4f (S5.10k), phase 3 sets no database timer: every case here is ended by the application's own checks
 * of {@code D}, as E104 says. Synthetic data only.
 */
@SpringBootTest(
        properties = {
            ImportGateCase.DAILY_PURGE,
            ImportGateCase.DAILY_RETENTION,
            "labplatform.imports.request-deadline=PT10S",
            "labplatform.imports.write-allowance=PT3S",
            "labplatform.imports.receive-deadline=PT2S"
        })
@ActiveProfiles({"test", "ci"})
@Import({DeadlineHooks.class, DelayedConnections.class})
class ImportDeadlinesIT extends ImportGateCase {

    static final Duration REQUEST_DEADLINE = Duration.ofSeconds(10);

    @Autowired
    DeadlineHooks.Armed hooks;

    @Autowired
    DelayedConnections.Arm connections;

    @Autowired
    PlatformTransactionManager transactionManager;

    @BeforeEach
    void disarmed() {
        hooks.disarm();
        connections.disarm();
    }

    @AfterEach
    void disarmAfter() {
        hooks.disarm();
        connections.disarm();
    }

    // ==== phase 2: the parse deadline ====

    @Test
    void parsingHeldPastTheParseDeadlineIsTooSlowToReadBeforeTheDeadlineAndWritesNothing() throws Exception {
        assertThat(environment.getActiveProfiles()).containsExactlyInAnyOrder("test", "ci");
        Stored before = stored();
        java.util.Set<String> temporary = UploadTraces.files(UploadTraces.temporaryFolder());
        String token = token();
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        hooks.armEveryDeadlineAsk(() -> {
            asked.incrementAndGet();
            sleep(Duration.ofMillis(2_500));
        });

        long sent = System.nanoTime();
        byte[] body = SyntheticFiles.template("glucose").bytes();
        MvcResult result = upload(token, body);
        Duration took = Duration.ofNanos(System.nanoTime() - sent);

        assertThat(result.getResponse().getStatus()).isEqualTo(503);
        JsonNode problem = json(result);
        assertThat(problem.get("type").asString()).isEqualTo("/problems/import-too-slow");
        assertThat(problem.get("code").asString()).isEqualTo("FILE_TOO_SLOW_TO_READ");
        assertThat(problem.get("detail").asString()).isEqualTo(ReadCode.FILE_TOO_SLOW_TO_READ.sentence());
        // Code review round 1, finding 4: the structural fact. The questions come at about 0 s, 2.5 s and 5 s and each
        // takes 2.5 s, so the third answers "passed" (T0 + 7.5 s is after T0 + 7 s): exactly three, of the five rows.
        assertThat(asked.get())
                .as("the reader's deadline questions before it refused")
                .isEqualTo(3);
        assertThat(took).as("a hang guard: answered before D").isLessThan(REQUEST_DEADLINE);
        assertThat(stored())
                .as("nothing written: no load, no staged row, no audit row (E91)")
                .isEqualTo(before);
        assertNothingSent(result, body);
        UploadTraces.assertNoNewTemporaryFileHoldsTheBody(temporary);
    }

    /**
     * Erratum 6's E181 (c): the 503 repeats no value cell of the file being read. A marker file with two data rows, each
     * deadline question taking 4 s, so the second answers "passed" ({@code T0 + 8 s} is after {@code T0 + 7 s}): the first
     * row, which holds markers, has been read by then. A case of its own, because the case above pins three questions, and
     * no marker file has three rows.
     */
    @Test
    void theTooSlowToReadAnswerHoldsNoMarkerOfTheFileRead() throws Exception {
        String token = token();
        byte[] body = UploadFixtures.file("marker/number-and-released-at.csv").bytes();
        hooks.armEveryDeadlineAsk(() -> sleep(Duration.ofMillis(4_000)));

        MvcResult result = upload(token, body);

        assertThat(result.getResponse().getStatus()).isEqualTo(503);
        assertThat(json(result).get("code").asString())
                .as("ended while the file was read")
                .isEqualTo("FILE_TOO_SLOW_TO_READ");
        // The query and accession scan first, so a red marker scan is the marker's alone.
        assertNothingSent(result, body);
        UploadTraces.assertHoldsNoMarker(result.getResponse().getContentAsString(), body);
    }

    // ==== phase 3: the connection's acquisition ====

    @Test
    void aConnectionAcquiredWithinTwoSecondsOfTheDeadlineIsRolledBackBeforeAnyStatement() throws Exception {
        Stored before = stored();
        String token = token();
        // Armed after the request filter's own reads (before parsing), so the next connection is phase 3's: T0 + 9 s
        // leaves less than 2 s before D.
        hooks.armBeforeParse(() -> connections.delayNext(Duration.ofSeconds(9)));

        MvcResult result = upload(token, SyntheticFiles.template("glucose").bytes());

        assertThat(result.getResponse().getStatus()).isEqualTo(503);
        assertThat(json(result).get("type").asString()).isEqualTo("/problems/import-too-slow");
        assertThat(connections.delayedHandedOut())
                .as("the delayed connection was phase 3's")
                .isTrue();
        assertThat(connections.statementsOnDelayed())
                .as("rolled back before any statement")
                .isZero();
        assertThat(stored()).isEqualTo(before);
        assertNothingSent(result, SyntheticFiles.template("glucose").bytes());
    }

    /** (c) phase 3: when the pool's own wait for a connection fails, 503 {@code import-database-busy}, nothing written. */
    @Test
    void thePoolsOwnWaitFailingIsDatabaseBusyAndWritesNothing() throws Exception {
        Stored before = stored();
        String token = token();
        hooks.armBeforeParse(connections::failNext);

        MvcResult result = upload(token, SyntheticFiles.template("glucose").bytes());

        assertThat(result.getResponse().getStatus()).isEqualTo(503);
        assertThat(json(result).get("type").asString()).isEqualTo("/problems/import-database-busy");
        assertThat(stored()).isEqualTo(before);
        assertNothingSent(result, SyntheticFiles.template("glucose").bytes());
    }

    // ==== phase 3: the check before the commit ====

    @Test
    void theStagingLockHeldByAnotherUploadsWritePastTheDeadlineEndsTheSecondWithNothingWritten() throws Exception {
        Stored before = stored();
        // Two people (S5.10q): one person's second upload would be refused before it reached the lock.
        String token = token();
        String another = token(SECOND_USERNAME);
        CountDownLatch holding = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        hooks.armAfterStagingLock(() -> {
            holding.countDown();
            await(release, Duration.ofSeconds(40));
        });
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> first = pool.submit(
                    () -> upload(token, SyntheticFiles.template("glucose").bytes()));
            await(holding, Duration.ofSeconds(20));
            Future<MvcResult> second = pool.submit(() -> upload(another, anotherGlucoseFile()));
            awaitAnotherSessionWaitingOnAnAdvisoryLock(second);
            // The second's D passes while it waits for the lock.
            sleep(REQUEST_DEADLINE.plusMillis(500));
            release.countDown();

            MvcResult secondResult = second.get(30, TimeUnit.SECONDS);
            MvcResult firstResult = first.get(30, TimeUnit.SECONDS);

            assertThat(secondResult.getResponse().getStatus())
                    .as("the second got the lock after its D: its commit is refused before it starts")
                    .isEqualTo(503);
            assertThat(json(secondResult).get("type").asString()).isEqualTo("/problems/import-too-slow");
            assertNothingSent(secondResult, anotherGlucoseFile());
            assertThat(firstResult.getResponse().getStatus())
                    .as("the first passed its own D while held")
                    .isEqualTo(503);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        assertThat(stored()).as("nothing written, not even an audit row").isEqualTo(before);
    }

    /** E147: the transaction that records a refused file is phase 3's, and its commit is checked against D too. */
    @Test
    void aRefusedFileWhoseStagingLockIsHeldPastTheDeadlineIsEndedBeforeItsCommit() throws Exception {
        Stored before = stored();
        String token = token();
        byte[] refused = UploadFixtures.file("excel/semicolon.csv").bytes();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<MvcResult> upload = new TransactionTemplate(transactionManager).execute(status -> {
                jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                        .param("key", ImportLocks.stagingKey(SeededDepartments.HAEM_CHEM_ID))
                        .query((row, number) -> 1)
                        .single();
                Future<MvcResult> started = pool.submit(() -> upload(token, refused));
                awaitAnotherSessionWaitingOnAnAdvisoryLock(started);
                sleep(REQUEST_DEADLINE.plusMillis(500));
                return started;
            });
            MvcResult result = upload.get(30, TimeUnit.SECONDS);

            assertThat(result.getResponse().getStatus()).isEqualTo(503);
            assertThat(json(result).get("type").asString()).isEqualTo("/problems/import-too-slow");
        } finally {
            pool.shutdownNow();
        }
        assertThat(stored()).as("no REFUSED load and no audit row").isEqualTo(before);
    }

    // ==== helpers ====

    record Stored(long loads, long rows, long auditRows) {}

    Stored stored() {
        return new Stored(
                jdbc.sql("SELECT count(*) FROM import_batch").query(Long.class).single(),
                jdbc.sql("SELECT count(*) FROM import_row").query(Long.class).single(),
                jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'IMPORT_BATCH_STAGED'")
                        .query(Long.class)
                        .single());
    }

    MvcResult upload(String token, byte[] body) throws Exception {
        return mockMvc.perform(post("/api/v1/imports")
                        .param("department", "haem-chem")
                        .param("test", "glucose")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType("text/csv")
                        .content(body))
                .andReturn();
    }

    /**
     * Privacy review round 1, note 4: the application's own 503 repeats nothing sent (both query values and the file's
     * accession numbers), as the socket cases scan Boot's answers ({@link UploadTraces#assertRepeatsNothingSent}).
     */
    static void assertNothingSent(MvcResult result, byte[] body) throws Exception {
        String request = "department=haem-chem&test=glucose\n" + new String(body, StandardCharsets.US_ASCII);
        UploadTraces.assertRepeatsNothingSent(result.getResponse().getContentAsString(), request);
    }

    JsonNode json(MvcResult result) throws Exception {
        return jsonMapper.readTree(result.getResponse().getContentAsString());
    }

    /** The glucose template's header with one row of its own: another file, so the second upload is not SAME_FILE. */
    static byte[] anotherGlucoseFile() {
        String csv = String.join(",", SyntheticFiles.header("glucose")) + "\r\n"
                + CorpusSamples.HAEM_CHEM.getFirst().accessionNo() + ",6.1,2026-11-23 11:30\r\n";
        return csv.getBytes(StandardCharsets.US_ASCII);
    }

    void awaitAnotherSessionWaitingOnAnAdvisoryLock(Future<MvcResult> upload) {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (true) {
            long waiting = jdbc.sql("""
                            SELECT count(*) FROM pg_locks
                             WHERE locktype = 'advisory' AND NOT granted AND pid <> pg_backend_pid()
                            """).query(Long.class).single();
            if (waiting > 0) {
                return;
            }
            assertThat(upload.isDone())
                    .as("the upload ended without waiting on the staging lock")
                    .isFalse();
            assertThat(System.nanoTime() - until)
                    .as("never seen waiting on the staging lock")
                    .isNegative();
            sleep(Duration.ofMillis(20));
        }
    }

    static void sleep(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    static void await(CountDownLatch latch, Duration bound) {
        try {
            if (!latch.await(bound.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new AssertionError("a latch was not reached in time");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }
}

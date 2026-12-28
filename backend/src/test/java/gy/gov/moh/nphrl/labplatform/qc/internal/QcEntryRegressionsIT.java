package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.LockWaits;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Regressions from the S2.6a code review, round 1 (Codex and the privacy review), written before their fixes, on
 * PostgreSQL 17 with the whole application. Lock-wait bounds are in {@code QcEntryLockTimeoutIT} (a short limit
 * needs its own context).
 *
 * <ul>
 *   <li>Each QC read is one consistent snapshot: a reading committed between a response's run query and its readings
 *       query never shows next to the run's older verdict.
 *   <li>A lot retired while an entry waits for the per-test lock is judged as it is after the lock (refused).
 *   <li>A completed qc_run operation links its run only for a caller with QC_READ there (not RESULT_READ).
 *   <li>Strict Westgard limits are decided exactly (D11), also beyond 34 significant digits, through both write
 *       endpoints, and a re-evaluation keeps the verdict.
 *   <li>QC key misuse: another user's key, a key of another department, a key whose permission was revoked.
 * </ul>
 */
class QcEntryRegressionsIT extends QcApiSupport {

    private static final Duration WAIT = Duration.ofSeconds(30);

    /** The per-test QC lock expression (QcTestLock, SeedJdbc), byte for byte. */
    private static final String QC_LOCK_SQL =
            "SELECT pg_advisory_xact_lock(hashtextextended('qc:' || CAST(? AS text) || ':' || CAST(? AS text), 0))";

    @Autowired
    private QcEntryService entry;

    @Autowired
    private QcEvaluationService evaluation;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private QcReadinessSwitch.Switch readinessSwitch;

    @Autowired
    private QcBackfill backfill;

    private ExecutorService threads;

    @BeforeEach
    void startThreads() {
        threads = Executors.newFixedThreadPool(2);
    }

    @AfterEach
    void stopThreads() {
        entry.afterRunsLoadedForTests(null);
        entry.beforeReadinessCheckForTests(null);
        readinessSwitch.release();
        threads.shutdownNow();
    }

    // ---- consistent reads (Codex 1) ----

    @Nested
    class ConsistentReads {

        @Test
        void getQcRunNeverShowsANewerReadingNextToAnOlderVerdict() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level2 = numericLot(test, 2);
            UUID run = id(enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(numericLot(test, 1), 100))));

            JsonNode read = readWhileALevelIsAdded(QC_RUNS + "/" + run, test, run, level2);

            assertThat(state(read)).isEqualTo("ACCEPTED/1 readings");
        }

        @Test
        void listQcRunsNeverShowsANewerReadingNextToAnOlderVerdict() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level2 = numericLot(test, 2);
            UUID run = id(enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(numericLot(test, 1), 100))));

            JsonNode page =
                    readWhileALevelIsAdded(QC_RUNS + "?department=haem-chem&test=" + test.code(), test, run, level2);

            assertThat(page.get("items")).hasSize(1);
            assertThat(state(page.get("items").get(0))).isEqualTo("ACCEPTED/1 readings");
        }

        /**
         * GETs {@code path} on another thread and pauses it after the runs were loaded; meanwhile adds a rejecting
         * level-2 reading (z = +4) to {@code run} and commits; then lets the GET finish.
         */
        private JsonNode readWhileALevelIsAdded(String path, QcTest test, UUID run, UUID level2) throws Exception {
            CountDownLatch loaded = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicBoolean once = new AtomicBoolean();
            entry.afterRunsLoadedForTests(() -> {
                if (once.compareAndSet(false, true)) {
                    loaded.countDown();
                    try {
                        release.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
            });
            String token = tokenFor(HAEM_CHEM_ENTRY);
            Future<MvcResult> read = threads.submit(() -> getWithToken(token, path));
            assertThat(loaded.await(30, TimeUnit.SECONDS)).isTrue();

            JsonNode added = addReading(HAEM_CHEM_ENTRY, test, run, reading(level2, 204));
            assertThat(state(added)).as("the addition committed").isEqualTo("REJECTED/2 readings");
            release.countDown();

            MvcResult result = read.get(30, TimeUnit.SECONDS);
            assertThat(result.getResponse().getStatus()).isEqualTo(200);
            return json(result);
        }

        private static String state(JsonNode run) {
            return run.get("status").asString() + "/" + run.get("readings").size() + " readings";
        }
    }

    // ---- readiness and the snapshot (Codex round 2) ----

    /**
     * A QC read takes its REPEATABLE READ snapshot at its first query (the department in the list, the run in the
     * single read). If the backfill evaluates the stored readings and QC becomes READY after that, but before the
     * read checks readiness, the check passes while the snapshot still holds the unevaluated rows: the read must
     * answer 503, never the stored ACCEPTED of an unevaluated run.
     */
    @Nested
    class ReadinessAndTheSnapshot {

        @Test
        void getQcRunRefusesASnapshotTakenBeforeTheBackfillEvaluatedIt() throws Exception {
            RawRun raw = rawRejectedRun();

            MvcResult read = readWhileTheBackfillFinishes(QC_RUNS + "/" + raw.runId(), raw.test());

            assertPreparing(read);
            JsonNode after = json(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + raw.runId()));
            assertThat(after.get("status").asString())
                    .as("a fresh read sees the evaluation")
                    .isEqualTo("REJECTED");
        }

        @Test
        void listQcRunsRefusesASnapshotTakenBeforeTheBackfillEvaluatedIt() throws Exception {
            RawRun raw = rawRejectedRun();
            String path = QC_RUNS + "?department=haem-chem&test=" + raw.test().code();

            MvcResult read = readWhileTheBackfillFinishes(path, raw.test());

            assertPreparing(read);
            JsonNode after = json(getAs(HAEM_CHEM_ENTRY, path));
            assertThat(after.at("/items/0/status").asString()).isEqualTo("REJECTED");
        }

        /** Without a test filter too: an unevaluated run of any test of the department refuses the page. */
        @Test
        void anUnfilteredListRefusesASnapshotWithUnevaluatedReadingsOfAnyTest() throws Exception {
            RawRun raw = rawRejectedRun();

            MvcResult read =
                    readWhileTheBackfillFinishes(QC_RUNS + "?department=haem-chem&status=ACCEPTED", raw.test());

            assertPreparing(read);
        }

        @Test
        void theDepartmentIsStillCheckedFirst() throws Exception {
            RawRun raw = rawRejectedRun();

            MvcResult foreign = getAs(SEROLOGY_ENTRY, QC_RUNS + "/" + raw.runId());
            MvcResult foreignList = getAs(SEROLOGY_ENTRY, QC_RUNS + "?department=haem-chem");

            assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
            assertThat(foreignList.getResponse().getStatus()).isEqualTo(404);
            evaluate(raw.test());
        }

        private record RawRun(QcTest test, UUID runId) {}

        /** A run whose only reading breaks 1-3s (z = +3.5), written raw: unevaluated, stored ACCEPTED/NONE. */
        private RawRun rawRejectedRun() {
            await().atMost(Duration.ofSeconds(120)).until(() -> backfill.state() == QcPreparationState.READY);
            evaluateStoredReadings(HAEM_CHEM);
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            gy.gov.moh.nphrl.labplatform.SqlFixtures fixtures = new gy.gov.moh.nphrl.labplatform.SqlFixtures(jdbc);
            UUID run = fixtures.qcRun(HAEM_CHEM, test.id(), T);
            fixtures.numericQcMeasurement(HAEM_CHEM, test.id(), run, level1, 103.5, T, userId(ADMIN));
            return new RawRun(test, run);
        }

        /**
         * While QC reads as PREPARING, GETs {@code path} on another thread and pauses it just before its readiness
         * check (its snapshot is taken by then); meanwhile the stored readings are evaluated and committed and QC
         * becomes READY; then lets the GET finish.
         */
        private MvcResult readWhileTheBackfillFinishes(String path, QcTest test) throws Exception {
            readinessSwitch.force(QcPreparationState.PREPARING);
            CountDownLatch atCheck = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicBoolean once = new AtomicBoolean();
            entry.beforeReadinessCheckForTests(() -> {
                if (once.compareAndSet(false, true)) {
                    atCheck.countDown();
                    try {
                        release.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
            });
            String token = tokenFor(HAEM_CHEM_ENTRY);
            Future<MvcResult> read = threads.submit(() -> getWithToken(token, path));
            assertThat(atCheck.await(30, TimeUnit.SECONDS)).isTrue();

            evaluate(test);
            readinessSwitch.release();
            assertThat(backfill.state()).isEqualTo(QcPreparationState.READY);
            release.countDown();

            return read.get(30, TimeUnit.SECONDS);
        }

        /** What the backfill does for the test: evaluate its stored readings and commit. */
        private void evaluate(QcTest test) {
            AccessContextHolder.callInDepartmentTask(
                    HAEM_CHEM,
                    "qc-snapshot-test",
                    Set.of(Permission.QC_ENTER),
                    () -> evaluation.reevaluate(HAEM_CHEM, test.id()));
        }

        private void assertPreparing(MvcResult read) throws Exception {
            assertThat(read.getResponse().getStatus())
                    .as(read.getResponse().getContentAsString())
                    .isEqualTo(503);
            assertThat(read.getResponse().getHeader(org.springframework.http.HttpHeaders.RETRY_AFTER))
                    .isEqualTo(Long.toString(gy.gov.moh.nphrl.labplatform.qc.QcReadiness.RETRY_AFTER.toSeconds()));
            assertThat(json(read).get("title").asString())
                    .isEqualTo(gy.gov.moh.nphrl.labplatform.qc.QcPreparingException.TITLE);
            assertThat(read.getResponse().getContentAsString()).doesNotContain("ACCEPTED");
        }
    }

    // ---- lots judged under the lock (Codex 2) ----

    @Nested
    class LotsUnderTheLock {

        @Test
        void aLotRetiredWhileARunWaitsForTheLockIsRefused() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            QcCounts before = qcCounts(test);

            MvcResult result = whileRetiredUnderTheLock(
                    test,
                    level1,
                    () -> postQcAs(
                            HAEM_CHEM_ENTRY,
                            QC_RUNS,
                            test.department(),
                            runBody(test, T, List.of(reading(level1, 100)))));

            assertThat(fieldErrors(result)).containsExactly("readings[0].lotId");
            assertThat(qcCounts(test)).isEqualTo(before);
        }

        @Test
        void aLotRetiredWhileALevelWaitsForTheLockIsRefused() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level2 = numericLot(test, 2);
            UUID run = id(enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(numericLot(test, 1), 100))));
            QcCounts before = qcCounts(test);

            MvcResult result = whileRetiredUnderTheLock(
                    test,
                    level2,
                    () -> postQcAs(HAEM_CHEM_ENTRY, readingsPath(run), test.department(), reading(level2, 200)));

            assertThat(fieldErrors(result)).containsExactly("lotId");
            assertThat(qcCounts(test)).isEqualTo(before);
        }

        /**
         * Holds the test's QC lock from a connection of its own, starts {@code request}, waits until it queues on the
         * lock, then retires {@code lot} as of {@link #T} in the same transaction and commits (releasing the lock).
         */
        private MvcResult whileRetiredUnderTheLock(
                QcTest test, UUID lot, java.util.concurrent.Callable<MvcResult> request) throws Exception {
            Future<MvcResult> pending;
            try (Connection holder = dataSource.getConnection()) {
                holder.setAutoCommit(false);
                try (PreparedStatement lock = holder.prepareStatement(QC_LOCK_SQL)) {
                    lock.setString(1, test.departmentId().toString());
                    lock.setString(2, test.id().toString());
                    lock.execute();
                }
                pending = threads.submit(request);
                LockWaits.awaitBlockedBy(jdbc, holder, WAIT); // the request queues on this test's QC lock
                try (PreparedStatement retire =
                        holder.prepareStatement("UPDATE qc_lot SET valid_to = ? WHERE id = ?")) {
                    retire.setObject(1, java.time.OffsetDateTime.ofInstant(T, java.time.ZoneOffset.UTC));
                    retire.setObject(2, lot);
                    assertThat(retire.executeUpdate()).isOne();
                }
                holder.commit();
            }
            return pending.get(WAIT.toSeconds(), TimeUnit.SECONDS);
        }
    }

    // ---- resource links by kind (Codex 3) ----

    @Nested
    class ResourceLinks {

        @Test
        void aCompletedQcRunIsLinkedForQcReadersOnlyNotForResultReaders() throws Exception {
            String qcReader = testUser(
                    "qc.links.qcread",
                    Map.of(HAEM_CHEM, List.of(testRole("TEST_QC_ENTRY_QC_READ", "QC_ENTER", "QC_READ"))));
            String resultReader = testUser(
                    "qc.links.resultread",
                    Map.of(HAEM_CHEM, List.of(testRole("TEST_QC_ENTRY_RESULT_READ", "QC_ENTER", "RESULT_READ"))));

            for (String user : List.of(qcReader, resultReader)) {
                boolean linked = user.equals(qcReader);
                QcTest test = numericTest(HAEM_CHEM);
                String token = login(user, SEED_PASSWORD);
                String key = issueKeyWithToken(token, QC_KIND, test.department());
                MvcResult created = postWithTokenAndKey(
                        token, QC_RUNS, runBody(test, T, List.of(reading(numericLot(test, 1), 100))), key);
                assertThat(created.getResponse().getStatus()).isEqualTo(201);
                String href = QC_RUNS + "/" + id(json(created));

                JsonNode got = json(getWithToken(token, OPERATIONS + "/" + key));
                JsonNode listed = null;
                for (JsonNode operation : json(getWithToken(token, OPERATIONS + "?department=haem-chem"))) {
                    if (operation.get("key").asString().equals(key)) {
                        listed = operation;
                    }
                }
                JsonNode abandoned = json(operationAction(token, key, "abandon"));
                JsonNode acknowledged = json(operationAction(token, key, "ack"));

                assertThat(listed).isNotNull();
                for (JsonNode view : List.of(got, listed, abandoned, acknowledged)) {
                    assertThat(view.get("status").asString()).isEqualTo("COMPLETED");
                    if (linked) {
                        assertThat(view.at("/resource/href").asString())
                                .as(user)
                                .isEqualTo(href);
                    } else {
                        assertThat(view.get("resource").isNull()).as(user).isTrue();
                    }
                }
                assertThat(getWithToken(token, href).getResponse().getStatus())
                        .as("the link is given exactly when the run can be opened")
                        .isEqualTo(linked ? 200 : 403);
            }
        }
    }

    // ---- exact limits (Codex 5, D11) ----

    @Nested
    class ExactLimits {

        /** z = 3 + 10^-35: rounded to 34 digits it is 3, which is not beyond 3 SD. */
        private static final BigDecimal JUST_ABOVE_3_SD = new BigDecimal("103.00000000000000000000000000000000001");

        private static final BigDecimal JUST_BELOW_MINUS_3_SD =
                new BigDecimal("196.99999999999999999999999999999999999");

        @Test
        void aValueJustBeyond3SdIsRejectedOnEntryAndStaysRejectedOnReevaluation() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            JsonNode run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(numericLot(test, 1), JUST_ABOVE_3_SD)));

            assertThat(run.get("status").asString()).isEqualTo("REJECTED");
            assertThat(strings(run.at("/readings/0/violations"))).containsExactly("1-2s", "1-3s");
            assertUnchangedOnReevaluation(test, id(run));
        }

        @Test
        void aLevelJustBeyond3SdAddedLaterRejectsTheRunAndStaysRejectedOnReevaluation() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level2 = numericLot(test, 2);
            UUID run = id(enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(numericLot(test, 1), 100))));

            JsonNode added = addReading(HAEM_CHEM_ENTRY, test, run, reading(level2, JUST_BELOW_MINUS_3_SD));

            assertThat(added.get("status").asString()).isEqualTo("REJECTED");
            assertThat(strings(added.at("/readings/1/violations"))).containsExactly("1-2s", "1-3s");
            // (The test's JSON reader parses numbers as doubles, so the exact value is checked in the database.)
            assertThat(jdbc.sql("SELECT value_numeric FROM qc_measurement WHERE id = :id")
                            .param(
                                    "id",
                                    UUID.fromString(added.at("/readings/1/id").asString()))
                            .query(BigDecimal.class)
                            .single())
                    .as("the value is stored exactly")
                    .isEqualByComparingTo(JUST_BELOW_MINUS_3_SD);
            assertUnchangedOnReevaluation(test, run);
        }

        private void assertUnchangedOnReevaluation(QcTest test, UUID run) throws Exception {
            QcEvaluationOutcome outcome = AccessContextHolder.callInDepartmentTask(
                    HAEM_CHEM,
                    "qc-exact-test",
                    Set.of(Permission.QC_ENTER),
                    () -> evaluation.reevaluate(HAEM_CHEM, test.id()));

            assertThat(outcome.changedReadingIds()).isEmpty();
            assertThat(outcome.runChanges()).isEmpty();
            assertThat(json(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + run))
                            .get("status")
                            .asString())
                    .isEqualTo("REJECTED");
        }
    }

    // ---- QC key misuse (privacy review) ----

    @Nested
    class KeyMisuse {

        @Test
        void anotherUsersQcRunKeyIsNotFoundAndWritesNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            String key = issueKey(HAEM_CHEM_ENTRY, QC_KIND, test.department());
            QcCounts before = qcCounts(test);

            MvcResult refused = postWithKey(
                    HAEM_CHEM_HEAD, QC_RUNS, runBody(test, T, List.of(reading(numericLot(test, 1), 100))), key);

            assertThat(refused.getResponse().getStatus()).isEqualTo(404);
            assertThat(qcCounts(test)).isEqualTo(before);
        }

        @Test
        void aKeyOfAnotherDepartmentCannotAddAReadingToARunAndWritesNothing() throws Exception {
            String user = testUser(
                    "qc.twodept.keys", Map.of(HAEM_CHEM, List.of("DATA_ENTRY"), SEROLOGY, List.of("DATA_ENTRY")));
            String token = login(user, SEED_PASSWORD);
            QcTest serology = kitTest(SEROLOGY);
            UUID negative = kitLot(serology, "Negative control", "NEG");
            UUID run = id(json(postWithTokenAndKey(
                    token,
                    QC_RUNS,
                    runBody(serology, T, List.of(reading(kitLot(serology, "Positive control", "POS"), "POS"))),
                    issueKeyWithToken(token, QC_KIND, "serology"))));
            String haemChemKey = issueKeyWithToken(token, QC_KIND, "haem-chem");
            QcCounts before = qcCounts(serology);

            MvcResult refused = postWithTokenAndKey(token, readingsPath(run), reading(negative, "NEG"), haemChemKey);

            assertThat(fieldErrors(refused)).containsExactly(IDEMPOTENCY_KEY);
            assertThat(json(refused).at("/errors/0/message").asString()).isEqualTo("was issued for another department");
            assertThat(qcCounts(serology)).isEqualTo(before);
        }

        @Test
        void anIssuedKeyWhoseQcEnterWasRevokedBeforeUseIsNotFoundAndWritesNothing() throws Exception {
            String user = testUser(
                    "qc.revoked.key", Map.of(HAEM_CHEM, List.of("DATA_ENTRY"), SEROLOGY, List.of("DATA_ENTRY")));
            String token = login(user, SEED_PASSWORD);
            QcTest test = numericTest(HAEM_CHEM);
            Map<String, Object> body = runBody(test, T, List.of(reading(numericLot(test, 1), 100)));
            String key = issueKeyWithToken(token, QC_KIND, "haem-chem");
            QcCounts before = qcCounts(test);

            revoke(user, HAEM_CHEM, "DATA_ENTRY");
            MvcResult refused = postWithTokenAndKey(token, QC_RUNS, body, key);

            assertThat(refused.getResponse().getStatus()).isEqualTo(404);
            assertThat(qcCounts(test)).isEqualTo(before);
        }
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asString()));
        return values;
    }
}

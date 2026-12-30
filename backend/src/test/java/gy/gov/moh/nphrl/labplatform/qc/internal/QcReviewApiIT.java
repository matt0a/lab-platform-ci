package gy.gov.moh.nphrl.labplatform.qc.internal;

import static gy.gov.moh.nphrl.labplatform.LockWaits.awaitBlockedBy;
import static gy.gov.moh.nphrl.labplatform.qc.internal.QcRunRowLocks.bumpRunVersionAndHoldIt;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.CreateHooks;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcCorrectiveActionRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparingException;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Levey-Jennings data and corrective actions through the API (plan S2.6b), written against the S2.6b acceptance list,
 * on PostgreSQL 17 with the whole application:
 *
 * <ul>
 *   <li>a corrective action closes the run (review OPEN to CLOSED), is audited with its id and emits
 *       {@code QcCorrectiveActionRecorded}; only an OPEN review can be closed (409, nothing written);
 *   <li>a later reject rule reopens the run, and the chart data shows both the reopened review and the earlier action;
 *   <li>Data Entry, the Director and Admin (D36) get 403 and write nothing;
 *   <li>a replay returns the same response (also concurrently), a failure injected mid-transaction leaves nothing, the
 *       single stale-version retry, key misuse;
 *   <li>isolation: another department's run, lot or action is 404, the same answer as an unknown one;
 *   <li>Levey-Jennings data per lot (never pooled): target mean and ±1/2/3 SD lines, each reading's z-score and
 *       violations, run status, lot boundaries, the range;
 *   <li>the QC readiness contract on both reads (503 with {@code Retry-After} while PREPARING, FAILED or DISABLED, the
 *       values after recovery), and the snapshot guard, including the cross-run regression carried from the S2.6a
 *       review (round 3).
 * </ul>
 */
@ExtendWith(OutputCaptureExtension.class)
class QcReviewApiIT extends QcApiSupport {

    static final String ACTION_KIND = "qc_corrective_action";
    static final String LEVEY_JENNINGS = "/api/v1/qc/levey-jennings";
    static final String CORRECTIVE_ACTIONS = "/api/v1/qc/corrective-actions";
    static final String ACTION_TEXT = "Recalibrated the analyser and re-ran the controls; within limits.";

    private static final Duration WAIT = Duration.ofSeconds(30);

    @Autowired
    private CreateHooks.Hook hook;

    @Autowired
    private QcReadinessSwitch.Switch readiness;

    @Autowired
    private QcBackfill backfill;

    @Autowired
    private QcEntryService entry;

    @Autowired
    private QcReviewService review;

    @Autowired
    private QcEvaluationService evaluation;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private QcBackfillHookProbe.Probe probe;

    @AfterEach
    void restore() {
        hook.disarm();
        probe.disarm();
        readiness.release();
        entry.beforeReadinessCheckForTests(null);
        review.beforeReadinessCheckForTests(null);
    }

    // ---- corrective actions ----

    @Nested
    class CorrectiveActions {

        @Test
        void aCorrectiveActionClosesTheRunAndIsAuditedWithItsId() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID run = rejectedRun(test);
            assertThat(review(run)).isEqualTo("REJECTED/OPEN");
            String token = tokenFor(HAEM_CHEM_HEAD);
            String key = issueKeyWithToken(token, ACTION_KIND, test.department());

            MvcResult recorded = postWithTokenAndKey(token, actionsPath(run), action(ACTION_TEXT), key);

            assertThat(recorded.getResponse().getStatus())
                    .as(recorded.getResponse().getContentAsString())
                    .isEqualTo(201);
            JsonNode body = json(recorded);
            UUID actionId = id(body);
            assertThat(actionId.version()).isEqualTo(7);
            assertThat(body.get("runId").asString()).isEqualTo(run.toString());
            assertThat(body.get("department").asString()).isEqualTo("haem-chem");
            assertThat(body.get("test").asString()).isEqualTo(test.code());
            assertThat(body.get("action").asString()).isEqualTo(ACTION_TEXT);
            assertThat(Instant.parse(body.get("recordedAt").asString()))
                    .isBefore(Instant.now().plusSeconds(1));
            assertThat(review(run)).as("the corrective action closed the run").isEqualTo("REJECTED/CLOSED");
            assertThat(json(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + run))
                            .get("reviewState")
                            .asString())
                    .isEqualTo("CLOSED");
            assertThat(jdbc.sql("SELECT review_changed_at = recorded_at FROM qc_run r JOIN qc_corrective_action a"
                                    + " ON a.qc_run_id = r.id WHERE a.id = :id")
                            .param("id", actionId)
                            .query(Boolean.class)
                            .single())
                    .as("the review closed when the action was recorded")
                    .isTrue();

            Map<String, Object> audit = jdbc.sql("""
                            SELECT actor_id, entity_type, entity_id, department_id,
                                   diff ->> 'correctiveActionId' AS action_id, diff::text AS diff
                              FROM audit_event WHERE action = 'QC_CORRECTIVE_ACTION_RECORDED' AND entity_id = :run
                            """).param("run", run).query().singleRow();
            assertThat(audit.get("actor_id")).isEqualTo(userId(HAEM_CHEM_HEAD));
            assertThat(audit.get("entity_type")).isEqualTo("QC_RUN");
            assertThat(audit.get("department_id")).isEqualTo(HAEM_CHEM);
            assertThat(audit.get("action_id")).isEqualTo(actionId.toString());
            assertThat((String) audit.get("diff")).doesNotContain("Recalibrated");

            JsonNode operation = json(getWithToken(token, OPERATIONS + "/" + key));
            assertThat(operation.get("status").asString()).isEqualTo("COMPLETED");
            assertThat(operation.at("/resource/kind").asString()).isEqualTo(ACTION_KIND);
            assertThat(operation.at("/resource/href").asString()).isEqualTo(CORRECTIVE_ACTIONS + "/" + actionId);
            MvcResult linked = getWithToken(token, CORRECTIVE_ACTIONS + "/" + actionId);
            assertThat(linked.getResponse().getStatus()).isEqualTo(200);
            assertThat(json(linked)).isEqualTo(body);
            assertThat(json(getAs(HAEM_CHEM_ENTRY, CORRECTIVE_ACTIONS + "/" + actionId)))
                    .as("QC_READ is enough to read it")
                    .isEqualTo(body);
        }

        /** The tests' installation is a synthetic one; a real one's is {@code InstallationProvenanceIT}'s (M4.33c). */
        @Test
        void theActionTheAlertAndItsNotificationsCarryTheInstallationsSyntheticFlag() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID run = rejectedRun(test);
            UUID actionId = id(json(record(HAEM_CHEM_HEAD, test, run, ACTION_TEXT)));

            assertThat(jdbc.sql("SELECT is_synthetic FROM qc_corrective_action WHERE id = :id")
                            .param("id", actionId)
                            .query(Boolean.class)
                            .single())
                    .isTrue();
            org.awaitility.Awaitility.await()
                    .atMost(WAIT)
                    .until(() -> !notificationFlags(run).isEmpty());
            assertThat(notificationFlags(run)).as("alert|notification").containsOnly("true|true");
        }

        private List<String> notificationFlags(UUID run) {
            return jdbc.sql("""
                            SELECT a.is_synthetic || '|' || n.is_synthetic
                              FROM alert_event a JOIN notification n ON n.alert_event_id = a.id
                             WHERE a.qc_run_id = :run
                            """).param("run", run).query(String.class).list();
        }

        @Test
        void onlyAnOpenReviewCanBeClosedAndARefusalWritesNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID accepted = id(enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 100))));
            UUID rejected =
                    id(enterRun(HAEM_CHEM_ENTRY, test, T.plus(1, ChronoUnit.DAYS), List.of(reading(level1, 104))));
            assertThat(record(HAEM_CHEM_HEAD, test, rejected, ACTION_TEXT)
                            .getResponse()
                            .getStatus())
                    .isEqualTo(201);
            ActionCounts before = actionCounts(test);

            MvcResult notRejected = record(HAEM_CHEM_HEAD, test, accepted, ACTION_TEXT);
            MvcResult alreadyClosed = record(HAEM_CHEM_HEAD, test, rejected, "A second action (test).");

            for (MvcResult refused : List.of(notRejected, alreadyClosed)) {
                assertThat(refused.getResponse().getStatus())
                        .as(refused.getResponse().getContentAsString())
                        .isEqualTo(409);
                assertThat(json(refused).get("title").asString()).isEqualTo(QcEvaluationService.NOT_OPEN_TITLE);
            }
            assertThat(actionCounts(test)).isEqualTo(before);
            assertThat(review(accepted)).isEqualTo("ACCEPTED/NONE");
            assertThat(review(rejected)).isEqualTo("REJECTED/CLOSED");
        }

        @Test
        void aLaterRejectRuleReopensTheRunAndTheChartDataShowsBoth() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID level2 = numericLot(test, 2);
            UUID run = id(enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 104))));
            UUID actionId = id(json(record(HAEM_CHEM_HEAD, test, run, ACTION_TEXT)));
            assertThat(review(run)).isEqualTo("REJECTED/CLOSED");

            // Level 2 at z = -2.5 with level 1 at z = +4 in the same run: R-4s, a reject rule the run did not have.
            JsonNode reopened = addReading(HAEM_CHEM_ENTRY, test, run, reading(level2, 197.5));

            assertThat(reopened.get("reviewState").asString()).isEqualTo("OPEN");
            assertThat(auditActionsOfRun(run)).contains("QC_CORRECTIVE_ACTION_RECORDED", "QC_RUN_REOPENED");
            for (UUID lot : List.of(level1, level2)) {
                JsonNode point = json(getAs(HAEM_CHEM_HEAD, LEVEY_JENNINGS + "?lot=" + lot))
                        .at("/points/0");
                assertThat(point.get("runId").asString()).isEqualTo(run.toString());
                assertThat(point.get("runStatus").asString()).isEqualTo("REJECTED");
                assertThat(point.get("reviewState").asString()).isEqualTo("OPEN");
                assertThat(point.get("reopened").asBoolean())
                        .as("reopened after a corrective action")
                        .isTrue();
                assertThat(point.get("correctiveActions")).hasSize(1);
                assertThat(point.at("/correctiveActions/0/id").asString()).isEqualTo(actionId.toString());
                assertThat(point.at("/correctiveActions/0/action").asString()).isEqualTo(ACTION_TEXT);
            }
            JsonNode level2Point = json(getAs(HAEM_CHEM_HEAD, LEVEY_JENNINGS + "?lot=" + level2))
                    .at("/points/0");
            assertThat(strings(level2Point.get("violations"))).contains("1-2s", "R-4s");

            // A second action closes it again; both stay in the history, oldest first.
            UUID second = id(json(record(HAEM_CHEM_HEAD, test, run, "Replaced the reagent (test).")));
            JsonNode closed = json(getAs(HAEM_CHEM_HEAD, LEVEY_JENNINGS + "?lot=" + level1))
                    .at("/points/0");
            assertThat(closed.get("reviewState").asString()).isEqualTo("CLOSED");
            assertThat(closed.get("reopened").asBoolean()).isFalse();
            assertThat(ids(closed.get("correctiveActions"))).containsExactly(actionId, second);
        }

        @Test
        void dataEntryTheDirectorAndAdminGet403AndNothingIsWritten() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID run = rejectedRun(test);
            ActionCounts before = actionCounts(test);

            for (String user : List.of(HAEM_CHEM_ENTRY, DIRECTOR, ADMIN)) {
                String token = tokenFor(user);
                MvcResult key = issueWithToken(token, ACTION_KIND, test.department());
                MvcResult post = postWithTokenAndKey(
                        token,
                        actionsPath(run),
                        action(ACTION_TEXT),
                        UUID.randomUUID().toString());

                assertThat(key.getResponse().getStatus()).as(user + " key").isEqualTo(403);
                assertThat(post.getResponse().getStatus()).as(user).isEqualTo(403);
            }
            assertThat(actionCounts(test)).isEqualTo(before);
            assertThat(review(run)).isEqualTo("REJECTED/OPEN");
            assertThat(getAs(ADMIN, LEVEY_JENNINGS + "?lot=" + lotOf(run))
                            .getResponse()
                            .getStatus())
                    .as("D36: Admin reads QC, never writes it")
                    .isEqualTo(200);
        }

        @Test
        void invalidTextsAreFieldErrorsAndWriteNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID run = rejectedRun(test);
            ActionCounts before = actionCounts(test);
            Map<String, Object> extra = new LinkedHashMap<>(action(ACTION_TEXT));
            extra.put("department", "haem-chem");

            Map<String, List<String>> cases = new LinkedHashMap<>();
            cases.put("empty", fieldErrors(record(HAEM_CHEM_HEAD, test, run, action(""))));
            cases.put("blank", fieldErrors(record(HAEM_CHEM_HEAD, test, run, action("   "))));
            cases.put("1001 characters", fieldErrors(record(HAEM_CHEM_HEAD, test, run, action("x".repeat(1001)))));
            cases.put("NUL", fieldErrors(record(HAEM_CHEM_HEAD, test, run, action("Re-ran\u0000 the controls"))));
            cases.put("bell", fieldErrors(record(HAEM_CHEM_HEAD, test, run, action("Re-ran\u0007 the controls"))));
            cases.put("bidi", fieldErrors(record(HAEM_CHEM_HEAD, test, run, action("Re-ran‮ the controls"))));
            cases.put("zero width", fieldErrors(record(HAEM_CHEM_HEAD, test, run, action("Re-ran​ the controls"))));
            cases.put("line separator", fieldErrors(record(HAEM_CHEM_HEAD, test, run, action("Re-ran  the controls"))));
            // S2.6b review, round 2: judged by code point, so supplementary characters do not slip through as pairs.
            cases.put(
                    "U+E0001 language tag",
                    fieldErrors(record(HAEM_CHEM_HEAD, test, run, action("Re-ran󠀁 the controls"))));
            cases.put(
                    "U+E0061 tag latin small a",
                    fieldErrors(record(HAEM_CHEM_HEAD, test, run, action("Re-ran󠁡 the controls"))));
            cases.put("private use", fieldErrors(record(HAEM_CHEM_HEAD, test, run, action("Re-ran the controls"))));
            cases.put(
                    "unpaired surrogate",
                    fieldErrors(record(
                            HAEM_CHEM_HEAD, test, run, new RawJson("{\"action\":\"Re-ran \\uD800 the controls\"}"))));
            cases.put("missing", fieldErrors(record(HAEM_CHEM_HEAD, test, run, Map.of())));
            cases.put("unknown member", fieldErrors(record(HAEM_CHEM_HEAD, test, run, extra)));

            cases.forEach((name, fields) -> {
                if (name.equals("unknown member")) {
                    assertThat(fields).as(name).containsExactly("department");
                } else {
                    assertThat(fields).as(name).containsExactly("action");
                }
            });
            assertThat(actionCounts(test)).isEqualTo(before);
            assertThat(review(run)).isEqualTo("REJECTED/OPEN");

            String longest = ("Tab\tand\r\nline breaks. " + "y".repeat(1000)).substring(0, 1000);
            MvcResult accepted = record(HAEM_CHEM_HEAD, test, run, longest);
            assertThat(accepted.getResponse().getStatus())
                    .as("1000 characters with tabs and line breaks are fine")
                    .isEqualTo(201);
            assertThat(json(accepted).get("action").asString()).isEqualTo(longest);
        }

        /** Privacy review of S2.6b: the column says what must never be typed into it. */
        @Test
        void theActionColumnWarnsAgainstPatientDetails() {
            assertThat(jdbc.sql("""
                            SELECT col_description('qc_corrective_action'::regclass, a.attnum)
                              FROM pg_attribute a
                             WHERE a.attrelid = 'qc_corrective_action'::regclass AND a.attname = 'action'
                            """).query(String.class).single())
                    .contains("QC information only. Do not enter patient names, contact details, patient codes or"
                            + " accession numbers.");
        }

        @Test
        void anotherDepartmentsRunOrActionIsNotFoundAndNothingIsWritten() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID run = rejectedRun(test);
            UUID actionId = id(json(record(HAEM_CHEM_HEAD, test, rejectedRun(test, 2), ACTION_TEXT)));
            ActionCounts before = actionCounts(test);
            String token = tokenFor(SEROLOGY_HEAD);
            String serologyKey = issueKeyWithToken(token, ACTION_KIND, "serology");

            MvcResult foreign = postWithTokenAndKey(token, actionsPath(run), action(ACTION_TEXT), serologyKey);
            MvcResult unknown =
                    postWithTokenAndKey(token, actionsPath(UUID.randomUUID()), action(ACTION_TEXT), serologyKey);

            assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
            assertThat(withoutInstance(foreign)).isEqualTo(withoutInstance(unknown));
            assertThat(actionCounts(test)).isEqualTo(before);
            assertThat(review(run)).isEqualTo("REJECTED/OPEN");

            MvcResult foreignAction = getAs(SEROLOGY_ENTRY, CORRECTIVE_ACTIONS + "/" + actionId);
            assertThat(foreignAction.getResponse().getStatus()).isEqualTo(404);
            assertThat(withoutInstance(foreignAction))
                    .isEqualTo(withoutInstance(getAs(SEROLOGY_ENTRY, CORRECTIVE_ACTIONS + "/" + UUID.randomUUID())));
            assertThat(foreignAction.getResponse().getContentAsString()).doesNotContain("Recalibrated");
            assertThat(getAs(SEROLOGY_ENTRY, CORRECTIVE_ACTIONS + "/not-a-uuid")
                            .getResponse()
                            .getStatus())
                    .isEqualTo(404);
            assertThat(getAs(DIRECTOR, CORRECTIVE_ACTIONS + "/" + actionId)
                            .getResponse()
                            .getStatus())
                    .isEqualTo(200);
        }
    }

    // ---- the synthetic seed's corrective actions (S2.6b review, Codex 1) ----

    @Nested
    class SyntheticActions {

        private static final String SYNTHETIC = "Re-ran the controls with a fresh vial (synthetic, test only).";

        @Test
        void onlyASystemScopeMayRecordThemAndOnlyOnAnOpenRunOfThatDayWithoutAnAction() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID level2 = numericLot(test, 2);
            UUID first = id(enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 100))));
            UUID open = id(enterRun(HAEM_CHEM_ENTRY, test, T.plus(1, ChronoUnit.DAYS), List.of(reading(level1, 104))));
            UUID reopened =
                    id(enterRun(HAEM_CHEM_ENTRY, test, T.plus(2, ChronoUnit.DAYS), List.of(reading(level1, 95.5))));
            record(HAEM_CHEM_HEAD, test, reopened, ACTION_TEXT);
            addReading(HAEM_CHEM_ENTRY, test, reopened, reading(level2, 202.5));
            assertThat(review(reopened)).isEqualTo("REJECTED/OPEN");
            UUID head = userId(HAEM_CHEM_HEAD);
            ActionCounts before = actionCounts(test);

            assertThat(org.assertj.core.api.Assertions.catchThrowable(() -> AccessContextHolder.callInDepartmentTask(
                            HAEM_CHEM,
                            "qc-synthetic-test",
                            Set.of(Permission.QC_CORRECTIVE_ACTION),
                            () -> evaluation.recordOnOpenSyntheticRuns(HAEM_CHEM, test.id(), 1, head, SYNTHETIC))))
                    .as("a department task is not the seed")
                    .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            try (AccessContextHolder.OpenScope user =
                    AccessContextHolder.openUserScope(accessContextOf(HAEM_CHEM_HEAD))) {
                assertThat(org.assertj.core.api.Assertions.catchThrowable(
                                () -> evaluation.recordOnOpenSyntheticRuns(HAEM_CHEM, test.id(), 1, head, SYNTHETIC)))
                        .as("nor is a user, even a lab head")
                        .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            }
            assertThat(actionCounts(test)).isEqualTo(before);

            assertThat(system(() -> evaluation.recordOnOpenSyntheticRuns(HAEM_CHEM, test.id(), 0, head, SYNTHETIC)))
                    .as("day 0's run is not rejected")
                    .isZero();
            assertThat(system(() -> evaluation.recordOnOpenSyntheticRuns(HAEM_CHEM, test.id(), 2, head, SYNTHETIC)))
                    .as("a run reopened after an action is left to a person")
                    .isZero();
            assertThat(system(() -> evaluation.recordOnOpenSyntheticRuns(HAEM_CHEM, test.id(), 1, head, SYNTHETIC)))
                    .isOne();
            assertThat(system(() -> evaluation.recordOnOpenSyntheticRuns(HAEM_CHEM, test.id(), 1, head, SYNTHETIC)))
                    .as("repeating it adds nothing")
                    .isZero();

            assertThat(review(first)).isEqualTo("ACCEPTED/NONE");
            assertThat(review(open)).isEqualTo("REJECTED/CLOSED");
            assertThat(review(reopened)).isEqualTo("REJECTED/OPEN");
            assertThat(actionCounts(test))
                    .isEqualTo(new ActionCounts(
                            before.actions() + 1, before.auditRows() + 1, before.idempotencyRecords()));
            assertThat(jdbc.sql("""
                            SELECT a.action || '|' || a.is_synthetic || '|' || CAST(a.recorded_by AS text)
                                   || '|' || (e.actor_id IS NULL) || '|' || (e.diff ->> 'source')
                              FROM qc_corrective_action a
                              JOIN audit_event e ON e.diff ->> 'correctiveActionId' = CAST(a.id AS text)
                             WHERE a.qc_run_id = :run
                            """).param("run", open).query(String.class).single())
                    .isEqualTo(SYNTHETIC + "|true|" + head + "|true|qc-synthetic-system-test");
        }

        @Test
        void nothingIsRecordedWhileTheTestHoldsAnUnevaluatedReading() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID run = rejectedRun(test);
            SqlFixtures fixtures = new SqlFixtures(jdbc);
            UUID raw = fixtures.qcRun(HAEM_CHEM, test.id(), T.plus(1, ChronoUnit.DAYS));
            fixtures.numericQcMeasurement(
                    HAEM_CHEM, test.id(), raw, lotOf(run), 100, T.plus(1, ChronoUnit.DAYS), userId(ADMIN));
            try {
                assertThat(system(() -> evaluation.recordOnOpenSyntheticRuns(
                                HAEM_CHEM, test.id(), 0, userId(HAEM_CHEM_HEAD), SYNTHETIC)))
                        .isZero();
                assertThat(review(run)).isEqualTo("REJECTED/OPEN");
            } finally {
                AccessContextHolder.callInDepartmentTask(
                        HAEM_CHEM,
                        "qc-synthetic-test",
                        Set.of(Permission.QC_ENTER),
                        () -> evaluation.reevaluate(HAEM_CHEM, test.id()));
            }
        }

        // S3.13 U4a4a: a test that does not run every day (the HIV ELISA runs on working days only).

        /** Runs on days 0 (accepted) and 3 (rejected, 1-3s, review OPEN) only; returns {day 0, day 3}. */
        private List<UUID> sparseRuns(QcTest test) throws Exception {
            UUID level1 = numericLot(test, 1);
            UUID day0 = id(enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 100))));
            UUID day3 = id(enterRun(HAEM_CHEM_ENTRY, test, T.plus(3, ChronoUnit.DAYS), List.of(reading(level1, 104))));
            assertThat(review(day0)).isEqualTo("ACCEPTED/NONE");
            assertThat(review(day3)).isEqualTo("REJECTED/OPEN");
            return List.of(day0, day3);
        }

        @ParameterizedTest
        @ValueSource(ints = {1, 3})
        void aRunDayWithoutARunRollsForwardToTheTestsNextRunDay(int runDay) throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            List<UUID> runs = sparseRuns(test);
            UUID head = userId(HAEM_CHEM_HEAD);
            ActionCounts before = actionCounts(test);

            assertThat(system(
                            () -> evaluation.recordOnOpenSyntheticRuns(HAEM_CHEM, test.id(), runDay, head, SYNTHETIC)))
                    .as("runDay %d closes the day-3 run, the first run on or after day %d", runDay, runDay)
                    .isOne();
            assertThat(system(
                            () -> evaluation.recordOnOpenSyntheticRuns(HAEM_CHEM, test.id(), runDay, head, SYNTHETIC)))
                    .as("repeating it adds nothing")
                    .isZero();

            assertThat(review(runs.get(0))).isEqualTo("ACCEPTED/NONE");
            assertThat(review(runs.get(1))).isEqualTo("REJECTED/CLOSED");
            assertThat(actionCounts(test))
                    .isEqualTo(new ActionCounts(
                            before.actions() + 1, before.auditRows() + 1, before.idempotencyRecords()));
        }

        @ParameterizedTest
        @ValueSource(ints = {4, 30})
        void aRunDayAfterTheLastRunRecordsNothing(int runDay) throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            List<UUID> runs = sparseRuns(test);
            UUID head = userId(HAEM_CHEM_HEAD);
            ActionCounts before = actionCounts(test);

            assertThat(system(
                            () -> evaluation.recordOnOpenSyntheticRuns(HAEM_CHEM, test.id(), runDay, head, SYNTHETIC)))
                    .as("no run on or after day %d", runDay)
                    .isZero();

            assertThat(review(runs.get(0))).isEqualTo("ACCEPTED/NONE");
            assertThat(review(runs.get(1))).isEqualTo("REJECTED/OPEN");
            assertThat(actionCounts(test)).isEqualTo(before);
        }

        /**
         * S3.13 U4a review (Codex 1): the run days are Guyana days (UTC-4), also at Guyana midnight (04:00 UTC). The
         * sparse-run cases above use noon UTC, where the UTC day and the Guyana day agree. Here the first run (30 Sep,
         * 23:59 in Guyana) and the day-1 run (1 Oct, 23:59:59) are just before 04:00 UTC, so their UTC days are one
         * later; the day-2 run is at 04:00 UTC exactly (2 Oct, 00:00 in Guyana). By UTC day the first run would be on
         * 1 Oct and both rejected runs on 2 Oct, so runDay 1 would close both and runDay 2 none.
         */
        @Test
        void runDaysAreGuyanaDaysAtGuyanaMidnightNotUtcDays() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID first = id(enterRun(
                    HAEM_CHEM_ENTRY, test, Instant.parse("2026-10-01T03:59:00Z"), List.of(reading(level1, 100))));
            UUID beforeMidnight = id(enterRun(
                    HAEM_CHEM_ENTRY, test, Instant.parse("2026-10-02T03:59:59Z"), List.of(reading(level1, 104))));
            UUID atMidnight = id(enterRun(
                    HAEM_CHEM_ENTRY, test, Instant.parse("2026-10-02T04:00:00Z"), List.of(reading(level1, 96))));
            assertThat(review(first)).isEqualTo("ACCEPTED/NONE");
            assertThat(review(beforeMidnight)).isEqualTo("REJECTED/OPEN");
            assertThat(review(atMidnight)).isEqualTo("REJECTED/OPEN");
            UUID head = userId(HAEM_CHEM_HEAD);
            ActionCounts before = actionCounts(test);

            assertThat(system(() -> evaluation.recordOnOpenSyntheticRuns(HAEM_CHEM, test.id(), 1, head, SYNTHETIC)))
                    .as("day 1 counts from 30 Sep (Guyana): 1 Oct holds only the run at 23:59:59 Guyana time")
                    .isOne();
            assertThat(review(first)).isEqualTo("ACCEPTED/NONE");
            assertThat(review(beforeMidnight)).isEqualTo("REJECTED/CLOSED");
            assertThat(review(atMidnight))
                    .as("the run at Guyana midnight is on the next Guyana day")
                    .isEqualTo("REJECTED/OPEN");

            assertThat(system(() -> evaluation.recordOnOpenSyntheticRuns(HAEM_CHEM, test.id(), 2, head, SYNTHETIC)))
                    .as("day 2 is 2 Oct (Guyana): the run at 04:00 UTC")
                    .isOne();
            assertThat(review(atMidnight)).isEqualTo("REJECTED/CLOSED");
            assertThat(actionCounts(test))
                    .isEqualTo(new ActionCounts(
                            before.actions() + 2, before.auditRows() + 2, before.idempotencyRecords()));
            assertThat(jdbc.sql("""
                            SELECT CAST(r.id AS text) FROM qc_corrective_action a
                              JOIN qc_run r ON r.id = a.qc_run_id
                             WHERE r.test_definition_id = :test
                             ORDER BY r.run_at
                            """)
                            .param("test", test.id())
                            .query(String.class)
                            .list())
                    .as("one action on each rejected run, none on the accepted one")
                    .containsExactly(beforeMidnight.toString(), atMidnight.toString());
        }

        /**
         * S3.13 U4a review (Codex, U4c round 1): the same, with the first run at noon UTC (1 Oct in both), so only the
         * run days after it differ. The day-1 run is at 03:59:59 UTC on 3 Oct (2 Oct, 23:59:59 in Guyana), the next at
         * 04:00 UTC (3 Oct, 00:00 in Guyana). Run day 1 is 2 Oct: by Guyana day the run at 03:59:59 UTC. Had the next
         * run day been looked up by UTC day, it would be 3 Oct and the run at 04:00 UTC would be closed instead.
         */
        @Test
        void theNextRunDayIsAGuyanaDayAtGuyanaMidnightNotAUtcDay() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID first = id(enterRun(
                    HAEM_CHEM_ENTRY, test, Instant.parse("2026-10-01T12:00:00Z"), List.of(reading(level1, 100))));
            UUID beforeMidnight = id(enterRun(
                    HAEM_CHEM_ENTRY, test, Instant.parse("2026-10-03T03:59:59Z"), List.of(reading(level1, 104))));
            UUID atMidnight = id(enterRun(
                    HAEM_CHEM_ENTRY, test, Instant.parse("2026-10-03T04:00:00Z"), List.of(reading(level1, 96))));
            assertThat(review(first)).isEqualTo("ACCEPTED/NONE");
            assertThat(review(beforeMidnight)).isEqualTo("REJECTED/OPEN");
            assertThat(review(atMidnight)).isEqualTo("REJECTED/OPEN");
            UUID head = userId(HAEM_CHEM_HEAD);
            ActionCounts before = actionCounts(test);

            assertThat(system(() -> evaluation.recordOnOpenSyntheticRuns(HAEM_CHEM, test.id(), 1, head, SYNTHETIC)))
                    .as("day 1 is 2 Oct (Guyana): only the run at 23:59:59 Guyana time")
                    .isOne();
            assertThat(review(first)).isEqualTo("ACCEPTED/NONE");
            assertThat(review(beforeMidnight)).isEqualTo("REJECTED/CLOSED");
            assertThat(review(atMidnight))
                    .as("the run at Guyana midnight is on 3 Oct (Guyana), after run day 1")
                    .isEqualTo("REJECTED/OPEN");
            assertThat(actionCounts(test))
                    .isEqualTo(new ActionCounts(
                            before.actions() + 1, before.auditRows() + 1, before.idempotencyRecords()));
            assertThat(jdbc.sql("""
                            SELECT CAST(r.id AS text) FROM qc_corrective_action a
                              JOIN qc_run r ON r.id = a.qc_run_id
                             WHERE r.test_definition_id = :test
                            """)
                            .param("test", test.id())
                            .query(String.class)
                            .list())
                    .as("the one action is on the run at 03:59:59 UTC")
                    .containsExactly(beforeMidnight.toString());
        }

        private int system(java.util.function.Supplier<Integer> work) {
            return AccessContextHolder.callInSystemScope("qc-synthetic-system-test", work);
        }
    }

    // ---- S1.8b on the corrective action ----

    @Nested
    class Idempotency {

        @Test
        void aReplayReturnsTheSameResponseAndWritesNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID run = rejectedRun(test);
            String token = tokenFor(HAEM_CHEM_HEAD);
            String key = issueKeyWithToken(token, ACTION_KIND, test.department());
            MvcResult first = postWithTokenAndKey(token, actionsPath(run), action(ACTION_TEXT), key);
            assertThat(first.getResponse().getStatus()).isEqualTo(201);
            ActionCounts before = actionCounts(test);

            MvcResult replay = postWithTokenAndKey(token, actionsPath(run), action(ACTION_TEXT), key);
            MvcResult otherBody = postWithTokenAndKey(token, actionsPath(run), action("Something else."), key);

            assertThat(replay.getResponse().getStatus()).isEqualTo(201);
            assertThat(replay.getResponse().getContentAsString())
                    .as("the stored response, exactly")
                    .isEqualTo(first.getResponse().getContentAsString());
            assertThat(otherBody.getResponse().getStatus()).isEqualTo(409);
            assertThat(actionCounts(test)).isEqualTo(before);
        }

        @Test
        void twoConcurrentRequestsWithTheSameKeyRecordOneAction() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID run = rejectedRun(test);
            String token = tokenFor(HAEM_CHEM_HEAD);
            String key = issueKeyWithToken(token, ACTION_KIND, test.department());
            ActionCounts before = actionCounts(test);
            CountDownLatch firstInside = new CountDownLatch(1);
            CountDownLatch releaseFirst = new CountDownLatch(1);
            hook.armOnce(event -> {
                firstInside.countDown();
                awaitLatch(releaseFirst);
            });
            ExecutorService threads = Executors.newFixedThreadPool(2);
            List<MvcResult> results;
            try {
                Future<MvcResult> first =
                        threads.submit(() -> postWithTokenAndKey(token, actionsPath(run), action(ACTION_TEXT), key));
                assertThat(firstInside.await(30, TimeUnit.SECONDS)).isTrue();
                Future<MvcResult> second =
                        threads.submit(() -> postWithTokenAndKey(token, actionsPath(run), action(ACTION_TEXT), key));
                awaitBlockedOn(OPERATION_ROW_LOCK);
                releaseFirst.countDown();
                results = List.of(first.get(60, TimeUnit.SECONDS), second.get(60, TimeUnit.SECONDS));
            } finally {
                releaseFirst.countDown();
                threads.shutdownNow();
            }

            assertThat(results)
                    .allSatisfy(result -> assertThat(result.getResponse().getStatus())
                            .as(result.getResponse().getContentAsString())
                            .isEqualTo(201));
            assertThat(results.get(1).getResponse().getContentAsString())
                    .isEqualTo(results.get(0).getResponse().getContentAsString());
            assertThat(actionCounts(test))
                    .isEqualTo(new ActionCounts(
                            before.actions() + 1, before.auditRows() + 1, before.idempotencyRecords() + 1));
        }

        @Test
        void aFailureInjectedMidTransactionLeavesNoActionAuditOrIdempotencyRowAndTheReviewOpen() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID run = rejectedRun(test);
            String token = tokenFor(HAEM_CHEM_HEAD);
            String key = issueKeyWithToken(token, ACTION_KIND, test.department());
            List<Object> seenInside = new ArrayList<>();
            hook.armOnce(event -> {
                UUID actionId = ((QcCorrectiveActionRecorded) event).correctiveActionId();
                seenInside.add(count("SELECT count(*) FROM qc_corrective_action WHERE id = :id", actionId));
                seenInside.add(jdbc.sql("SELECT review_state FROM qc_run WHERE id = :id")
                        .param("id", run)
                        .query(String.class)
                        .single());
                seenInside.add(count(
                        "SELECT count(*) FROM audit_event WHERE diff ->> 'correctiveActionId' = CAST(:id AS text)",
                        actionId));
                throw new IllegalStateException("injected failure in the middle of a corrective action (test only)");
            });
            ActionCounts before = actionCounts(test);

            Throwable failure = org.assertj.core.api.Assertions.catchThrowable(
                    () -> postWithTokenAndKey(token, actionsPath(run), action(ACTION_TEXT), key));

            assertThat(failure).isNotNull();
            assertThat(seenInside)
                    .as("the action, the closed review and the audit row existed inside the transaction")
                    .containsExactly(1L, "CLOSED", 1L);
            assertThat(actionCounts(test)).isEqualTo(before);
            assertThat(review(run)).isEqualTo("REJECTED/OPEN");
            assertThat(jdbc.sql("SELECT status FROM operation WHERE id = :key")
                            .param("key", UUID.fromString(key))
                            .query(String.class)
                            .single())
                    .isEqualTo("ISSUED");

            MvcResult retry = postWithTokenAndKey(token, actionsPath(run), action(ACTION_TEXT), key);
            assertThat(retry.getResponse().getStatus()).isEqualTo(201);
            assertThat(review(run)).isEqualTo("REJECTED/CLOSED");
        }

        /** S2.3a: the single optimistic-lock retry is around the corrective action's own transaction. */
        @Test
        void aStaleVersionRetriesTheWholeTransactionOnce(CapturedOutput output) throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID run = rejectedRun(test);
            String token = tokenFor(HAEM_CHEM_HEAD);
            String key = issueKeyWithToken(token, ACTION_KIND, test.department());
            ActionCounts before = actionCounts(test);
            ExecutorService threads = Executors.newSingleThreadExecutor();
            try (Connection interferer = bumpRunVersionAndHoldIt(dataSource, run)) {
                Future<MvcResult> post =
                        threads.submit(() -> postWithTokenAndKey(token, actionsPath(run), action(ACTION_TEXT), key));
                awaitBlockedBy(jdbc, interferer, WAIT);
                interferer.commit();

                MvcResult recorded = post.get(WAIT.toSeconds(), TimeUnit.SECONDS);
                assertThat(recorded.getResponse().getStatus())
                        .as(recorded.getResponse().getContentAsString())
                        .isEqualTo(201);
            } finally {
                threads.shutdownNow();
            }

            assertThat(output.getOut()).containsOnlyOnce("QC entry met a stale version; retrying its transaction once");
            assertThat(actionCounts(test))
                    .as("the first attempt left nothing; the retry wrote one action, its audit row, one response")
                    .isEqualTo(new ActionCounts(
                            before.actions() + 1, before.auditRows() + 1, before.idempotencyRecords() + 1));
            assertThat(review(run)).isEqualTo("REJECTED/CLOSED");
        }

        @Test
        void aKeyOfAnotherKindOrAnotherUserIsRefusedAndWritesNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID run = rejectedRun(test);
            String token = tokenFor(HAEM_CHEM_HEAD);
            String runKey = issueKeyWithToken(token, QC_KIND, test.department());
            String othersKey = issueKey(HAEM_CHEM_ENTRY, QC_KIND, test.department());
            ActionCounts before = actionCounts(test);

            List<String> wrongKind =
                    fieldErrors(postWithTokenAndKey(token, actionsPath(run), action(ACTION_TEXT), runKey));
            List<String> missing = fieldErrors(postWithTokenAndKey(token, actionsPath(run), action(ACTION_TEXT), null));
            MvcResult others = postWithTokenAndKey(token, actionsPath(run), action(ACTION_TEXT), othersKey);

            assertThat(wrongKind).containsExactly(IDEMPOTENCY_KEY);
            assertThat(missing).containsExactly(IDEMPOTENCY_KEY);
            assertThat(others.getResponse().getStatus()).isEqualTo(404);
            assertThat(actionCounts(test)).isEqualTo(before);
        }

        @Test
        void aReplayAfterTheCorrectiveActionPermissionWasRevokedIsNotFound() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID run = rejectedRun(test);
            // Lab head in two departments, so the coarse gate still passes once Haem/Chem's grant is gone.
            String username =
                    testUser("qc.action.head", Map.of(HAEM_CHEM, List.of("LAB_HEAD"), SEROLOGY, List.of("LAB_HEAD")));
            String token = login(username, SEED_PASSWORD);
            String key = issueKeyWithToken(token, ACTION_KIND, "haem-chem");
            MvcResult original = postWithTokenAndKey(token, actionsPath(run), action(ACTION_TEXT), key);
            assertThat(original.getResponse().getStatus()).isEqualTo(201);
            ActionCounts before = actionCounts(test);

            revoke(username, HAEM_CHEM, "LAB_HEAD");
            grant(username, HAEM_CHEM, "DATA_ENTRY");
            MvcResult replay = postWithTokenAndKey(token, actionsPath(run), action(ACTION_TEXT), key);

            assertThat(replay.getResponse().getStatus()).isEqualTo(404);
            assertThat(replay.getResponse().getContentAsString()).doesNotContain(ACTION_TEXT);
            assertThat(actionCounts(test)).isEqualTo(before);
        }
    }

    // ---- Levey-Jennings data ----

    @Nested
    class LeveyJennings {

        @Test
        void theDataIsPerLotWithTargetLinesZScoresViolationsAndRunStatus() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID level2 = numericLot(test, 2);
            UUID accepted =
                    id(enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 100.5), reading(level2, 200))));
            UUID warning = id(enterRun(
                    HAEM_CHEM_ENTRY,
                    test,
                    T.plus(1, ChronoUnit.DAYS),
                    List.of(reading(level1, 102.5), reading(level2, 199))));
            UUID rejected = id(enterRun(
                    HAEM_CHEM_ENTRY,
                    test,
                    T.plus(2, ChronoUnit.DAYS),
                    List.of(reading(level1, 103.5), reading(level2, 200.5))));

            JsonNode chart = json(getAs(HAEM_CHEM_ENTRY, LEVEY_JENNINGS + "?lot=" + level1));

            assertThat(chart.get("department").asString()).isEqualTo("haem-chem");
            assertThat(chart.get("test").asString()).isEqualTo(test.code());
            assertThat(chart.at("/lot/id").asString()).isEqualTo(level1.toString());
            assertThat(chart.at("/lot/level").asInt()).isEqualTo(1);
            assertThat(chart.get("from").isNull()).isTrue();
            assertThat(chart.get("to").isNull()).isTrue();
            JsonNode limits = chart.get("limits");
            assertThat(limits.get("mean").decimalValue()).isEqualByComparingTo("100");
            assertThat(limits.get("sd").decimalValue()).isEqualByComparingTo("1");
            assertThat(limits.get("plus1Sd").decimalValue()).isEqualByComparingTo("101");
            assertThat(limits.get("minus1Sd").decimalValue()).isEqualByComparingTo("99");
            assertThat(limits.get("plus2Sd").decimalValue()).isEqualByComparingTo("102");
            assertThat(limits.get("minus2Sd").decimalValue()).isEqualByComparingTo("98");
            assertThat(limits.get("plus3Sd").decimalValue()).isEqualByComparingTo("103");
            assertThat(limits.get("minus3Sd").decimalValue()).isEqualByComparingTo("97");

            JsonNode points = chart.get("points");
            assertThat(points).hasSize(3);
            assertThat(strings(points, "runId"))
                    .containsExactly(accepted.toString(), warning.toString(), rejected.toString());
            assertThat(points.at("/0/value").decimalValue()).isEqualByComparingTo("100.5");
            assertThat(points.at("/0/zScore").decimalValue()).isEqualByComparingTo("0.5");
            assertThat(points.at("/1/zScore").decimalValue()).isEqualByComparingTo("2.5");
            assertThat(points.at("/2/zScore").decimalValue()).isEqualByComparingTo("3.5");
            assertThat(strings(points.at("/0/violations"))).isEmpty();
            assertThat(strings(points.at("/1/violations"))).containsExactly("1-2s");
            assertThat(strings(points.at("/2/violations"))).contains("1-2s", "1-3s");
            assertThat(strings(points, "runStatus")).containsExactly("ACCEPTED", "WARNING", "REJECTED");
            assertThat(strings(points, "reviewState")).containsExactly("NONE", "NONE", "OPEN");
            assertThat(points.at("/2/reopened").asBoolean()).isFalse();
            assertThat(points.at("/2/correctiveActions")).isEmpty();
            for (JsonNode point : points) {
                assertThat(point.get("readingId").asString()).isNotBlank();
                assertThat(Instant.parse(point.get("measuredAt").asString())).isNotNull();
            }

            JsonNode level2Chart = json(getAs(HAEM_CHEM_ENTRY, LEVEY_JENNINGS + "?lot=" + level2));
            assertThat(level2Chart.at("/limits/mean").decimalValue())
                    .as("never pooled: level 2 has its own targets")
                    .isEqualByComparingTo("200");
            assertThat(level2Chart.get("points")).hasSize(3);
            assertThat(strings(level2Chart.get("points"), "value"))
                    .as("only level 2's readings")
                    .allSatisfy(value -> assertThat(Double.parseDouble(value)).isBetween(190.0, 210.0));
            assertThat(strings(level2Chart.get("points"), "runStatus"))
                    .as("each reading shows its run's verdict, set by either level")
                    .containsExactly("ACCEPTED", "WARNING", "REJECTED");
        }

        @Test
        void aLotChangeStartsANewChartJoinedByTheLotBoundaries() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            Instant change = T.plus(1, ChronoUnit.DAYS);
            UUID oldLot = numericLot(test, 1, T.minus(30, ChronoUnit.DAYS), change);
            UUID newLot = numericLot(test, 1, change, null);
            numericLot(test, 2);
            UUID before = id(enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(oldLot, 100.4))));
            UUID after = id(enterRun(HAEM_CHEM_ENTRY, test, change.plusSeconds(3600), List.of(reading(newLot, 100.6))));

            JsonNode oldChart = json(getAs(HAEM_CHEM_HEAD, LEVEY_JENNINGS + "?lot=" + oldLot));
            JsonNode newChart = json(getAs(HAEM_CHEM_HEAD, LEVEY_JENNINGS + "?lot=" + newLot));

            assertThat(strings(oldChart.get("points"), "runId")).containsExactly(before.toString());
            assertThat(strings(newChart.get("points"), "runId")).containsExactly(after.toString());
            assertThat(oldChart.get("boundaries")).hasSize(2);
            assertThat(oldChart.at("/boundaries/0/kind").asString()).isEqualTo("STARTED");
            assertThat(oldChart.at("/boundaries/0/otherLotId").isNull()).isTrue();
            assertThat(oldChart.at("/boundaries/1/kind").asString()).isEqualTo("ENDED");
            assertThat(Instant.parse(oldChart.at("/boundaries/1/at").asString()))
                    .isEqualTo(change);
            assertThat(oldChart.at("/boundaries/1/otherLotId").asString()).isEqualTo(newLot.toString());
            assertThat(oldChart.at("/boundaries/1/otherLotNo").asString()).startsWith("QC-L1-");
            assertThat(newChart.get("boundaries")).hasSize(1);
            assertThat(newChart.at("/boundaries/0/kind").asString()).isEqualTo("STARTED");
            assertThat(Instant.parse(newChart.at("/boundaries/0/at").asString()))
                    .isEqualTo(change);
            assertThat(newChart.at("/boundaries/0/otherLotId").asString()).isEqualTo(oldLot.toString());
        }

        @Test
        void theRangeIncludesFromAndExcludesTo() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            List<UUID> runs = new ArrayList<>();
            for (int day = 0; day < 4; day++) {
                runs.add(id(enterRun(
                        HAEM_CHEM_ENTRY,
                        test,
                        T.plus(day, ChronoUnit.DAYS),
                        List.of(reading(level1, 100 + day / 10.0)))));
            }
            String from = T.plus(1, ChronoUnit.DAYS).toString();
            String to = T.plus(3, ChronoUnit.DAYS).toString();

            JsonNode chart =
                    json(getAs(HAEM_CHEM_ENTRY, LEVEY_JENNINGS + "?lot=" + level1 + "&from=" + from + "&to=" + to));

            assertThat(strings(chart.get("points"), "runId"))
                    .containsExactly(runs.get(1).toString(), runs.get(2).toString());
            assertThat(Instant.parse(chart.get("from").asString())).isEqualTo(T.plus(1, ChronoUnit.DAYS));
            assertThat(Instant.parse(chart.get("to").asString())).isEqualTo(T.plus(3, ChronoUnit.DAYS));
            assertThat(json(getAs(
                                    HAEM_CHEM_ENTRY,
                                    LEVEY_JENNINGS + "?lot=" + level1 + "&from=2026-10-02T08:00:00-04:00"))
                            .get("points"))
                    .as("an offset other than Z")
                    .hasSize(3);
        }

        @Test
        void invalidParametersAreFieldErrorsAndAKitLotHasNoChart() throws Exception {
            QcTest kit = kitTest(SEROLOGY);
            UUID positive = kitLot(kit, "Positive control", "POS");
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);

            assertThat(fieldErrors(getAs(HAEM_CHEM_ENTRY, LEVEY_JENNINGS))).containsExactly("lot");
            assertThat(fieldErrors(getAs(HAEM_CHEM_ENTRY, LEVEY_JENNINGS + "?lot=not-a-uuid")))
                    .containsExactly("lot");
            assertThat(fieldErrors(getAs(HAEM_CHEM_ENTRY, LEVEY_JENNINGS + "?lot=" + level1 + "&from=yesterday")))
                    .containsExactly("from");
            assertThat(fieldErrors(
                            getAs(HAEM_CHEM_ENTRY, LEVEY_JENNINGS + "?lot=" + level1 + "&from=" + T + "&to=" + T)))
                    .containsExactly("to");
            assertThat(fieldErrors(
                            getAs(HAEM_CHEM_ENTRY, LEVEY_JENNINGS + "?lot=" + level1 + "&to=0001-01-01T00:00:00Z")))
                    .containsExactly("to");
            MvcResult kitChart = getAs(SEROLOGY_ENTRY, LEVEY_JENNINGS + "?lot=" + positive);
            assertThat(fieldErrors(kitChart)).containsExactly("lot");
            assertThat(json(kitChart).at("/errors/0/message").asString()).isEqualTo(QcReviewService.NOT_NUMERIC);
        }

        /**
         * S3.13 U4a5, row 17 (D107): a limit lot's chart has no target lines ({@code limits} null), its kit limit
         * ({@code kitLimit}), no z-scores, and the KIT_LIMIT reading marked; its boundary names the limit lot of the
         * same level; a Haem/Chem user gets 404 like an unknown lot; a kit control lot is still refused (above).
         */
        @Test
        void aLimitLotsChartHasItsKitLimitAndNoTargetLinesOrZScores() throws Exception {
            QcTest test = kitTest(SEROLOGY);
            List<UUID> lots = elisaLots(test);
            UUID agPc = lots.get(3);
            UUID nextAgPc =
                    limitLot(test, 4, "Antigen positive control", "ABOVE", "0.900", T.plus(10, ChronoUnit.DAYS), null);
            jdbc.sql("UPDATE qc_lot SET valid_to = :to WHERE id = :id")
                    .param("to", gy.gov.moh.nphrl.labplatform.SqlFixtures.utc(T.plus(10, ChronoUnit.DAYS)))
                    .param("id", agPc)
                    .update();
            enterRun(SEROLOGY_ENTRY, test, T, List.of(reading(agPc, new java.math.BigDecimal("1.700"))));
            JsonNode rejected = enterRun(
                    SEROLOGY_ENTRY,
                    test,
                    T.plus(1, ChronoUnit.DAYS),
                    List.of(reading(agPc, new java.math.BigDecimal("0.840"))));
            assertThat(rejected.get("status").asString()).isEqualTo("REJECTED");

            MvcResult answered = getAs(SEROLOGY_HEAD, LEVEY_JENNINGS + "?lot=" + agPc);
            assertThat(answered.getResponse().getStatus())
                    .as(answered.getResponse().getContentAsString())
                    .isEqualTo(200);
            JsonNode chart = json(answered);

            assertThat(chart.get("test").asString()).isEqualTo(test.code());
            assertThat(chart.at("/lot/controlType").asString()).isEqualTo("limit");
            assertThat(chart.at("/lot/level").asInt()).isEqualTo(4);
            assertThat(chart.at("/lot/controlName").asString()).isEqualTo("Antigen positive control");
            assertThat(chart.at("/lot/limitSide").asString()).isEqualTo("above");
            assertThat(chart.has("limits")).isTrue();
            assertThat(chart.get("limits").isNull()).as("no target lines").isTrue();
            assertThat(chart.at("/kitLimit/side").asString()).isEqualTo("above");
            assertThat(chart.at("/kitLimit/value").decimalValue()).isEqualByComparingTo("0.900");
            JsonNode points = chart.get("points");
            assertThat(points).hasSize(2);
            assertThat(points).allSatisfy(point -> {
                assertThat(point.has("zScore")).isTrue();
                assertThat(point.get("zScore").isNull()).as("no z-score").isTrue();
            });
            assertThat(points.at("/0/value").decimalValue()).isEqualByComparingTo("1.700");
            assertThat(points.at("/0/violations")).isEmpty();
            assertThat(points.at("/0/runStatus").asString()).isEqualTo("ACCEPTED");
            assertThat(points.at("/1/value").decimalValue()).isEqualByComparingTo("0.840");
            assertThat(points.at("/1/violations").get(0).asString()).isEqualTo("KIT_LIMIT");
            assertThat(points.at("/1/runStatus").asString()).isEqualTo("REJECTED");
            assertThat(points.at("/1/reviewState").asString()).isEqualTo("OPEN");
            assertThat(chart.at("/boundaries/1/kind").asString()).isEqualTo("ENDED");
            assertThat(chart.at("/boundaries/1/otherLotId").asString())
                    .as("the limit lot of the same level that follows it")
                    .isEqualTo(nextAgPc.toString());

            // A numeric chart is unchanged in shape: target lines and no kit limit.
            QcTest numeric = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(numeric, 1);
            enterRun(HAEM_CHEM_ENTRY, numeric, T, List.of(reading(level1, 101)));
            JsonNode numericChart = json(getAs(HAEM_CHEM_ENTRY, LEVEY_JENNINGS + "?lot=" + level1));
            assertThat(numericChart.at("/limits/mean").decimalValue()).isEqualByComparingTo("100");
            assertThat(numericChart.has("kitLimit")).isTrue();
            assertThat(numericChart.get("kitLimit").isNull()).isTrue();
            assertThat(numericChart.at("/points/0/zScore").decimalValue()).isEqualByComparingTo("1");

            // Isolation: another department's user gets the answer for an unknown lot.
            MvcResult foreign = getAs(HAEM_CHEM_ENTRY, LEVEY_JENNINGS + "?lot=" + agPc);
            assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
            assertThat(withoutInstance(foreign))
                    .isEqualTo(withoutInstance(getAs(HAEM_CHEM_ENTRY, LEVEY_JENNINGS + "?lot=" + UUID.randomUUID())));
            assertThat(foreign.getResponse().getContentAsString()).doesNotContain(test.code(), "0.840");
            assertThat(json(getAs(DIRECTOR, LEVEY_JENNINGS + "?lot=" + agPc)).get("points"))
                    .hasSize(2);
        }

        /**
         * S3.13 U4a review: a Microbiology user (QC_READ in Microbiology only) asking for a Serology ELISA limit lot's
         * chart gets the answer for an unknown lot, with no test code, value, lot number or control name in it.
         */
        @Test
        void aMicrobiologyUserGetsTheUnknownLotAnswerForALimitLotsChart() throws Exception {
            QcTest test = kitTest(SEROLOGY);
            UUID agPc = elisaLots(test).get(3);
            enterRun(SEROLOGY_ENTRY, test, T, List.of(reading(agPc, new java.math.BigDecimal("0.840"))));

            for (String micro : List.of(MICRO_HEAD, MICRO_ENTRY)) {
                MvcResult foreign = getAs(micro, LEVEY_JENNINGS + "?lot=" + agPc);
                assertThat(foreign.getResponse().getStatus()).as(micro).isEqualTo(404);
                assertThat(withoutInstance(foreign))
                        .as(micro)
                        .isEqualTo(withoutInstance(getAs(micro, LEVEY_JENNINGS + "?lot=" + UUID.randomUUID())));
                assertThat(foreign.getResponse().getContentAsString())
                        .as(micro)
                        .doesNotContain(test.code(), "0.840", "0.900", "HIVE", "Antigen positive control");
            }
            assertThat(json(getAs(SEROLOGY_HEAD, LEVEY_JENNINGS + "?lot=" + agPc))
                            .get("points"))
                    .as("the lot's own department still sees it")
                    .hasSize(1);
        }

        @Test
        void anotherDepartmentsLotIsNotFoundLikeAnUnknownOneAndTheDirectorSeesBoth() throws Exception {
            QcTest haemChem = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(haemChem, 1);
            enterRun(HAEM_CHEM_ENTRY, haemChem, T, List.of(reading(level1, 101)));

            MvcResult foreign = getAs(SEROLOGY_ENTRY, LEVEY_JENNINGS + "?lot=" + level1);
            MvcResult unknown = getAs(SEROLOGY_ENTRY, LEVEY_JENNINGS + "?lot=" + UUID.randomUUID());

            assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
            assertThat(withoutInstance(foreign)).isEqualTo(withoutInstance(unknown));
            assertThat(foreign.getResponse().getContentAsString()).doesNotContain(haemChem.code());
            assertThat(json(getAs(DIRECTOR, LEVEY_JENNINGS + "?lot=" + level1)).get("points"))
                    .hasSize(1);
            String noQcRead = testUser(
                    "qc.lj.noqcread", Map.of(HAEM_CHEM, List.of(testRole("TEST_RESULT_READ_ONLY", "RESULT_READ"))));
            assertThat(getWithToken(login(noQcRead, SEED_PASSWORD), LEVEY_JENNINGS + "?lot=" + level1)
                            .getResponse()
                            .getStatus())
                    .isEqualTo(403);
        }
    }

    // ---- QC readiness ----

    @Nested
    class Readiness {

        /** While not READY, both reads answer 503 with Retry-After and no QC values; after recovery, the values. */
        @ParameterizedTest
        @EnumSource(
                value = QcPreparationState.class,
                names = {"PREPARING", "FAILED", "DISABLED"})
        void bothReadsAnswer503UntilReadyAndTheValuesAfterRecovery(QcPreparationState state) throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID run = id(enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 104))));
            UUID actionId = id(json(record(HAEM_CHEM_HEAD, test, run, ACTION_TEXT)));
            List<String> reads = List.of(LEVEY_JENNINGS + "?lot=" + level1, CORRECTIVE_ACTIONS + "/" + actionId);

            readiness.force(state);
            try {
                for (String read : reads) {
                    MvcResult unavailable = getAs(HAEM_CHEM_ENTRY, read);

                    assertThat(unavailable.getResponse().getStatus()).as(read).isEqualTo(503);
                    assertThat(unavailable.getResponse().getContentType())
                            .isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                    assertThat(unavailable.getResponse().getHeader(HttpHeaders.RETRY_AFTER))
                            .isEqualTo(Long.toString(QcReadiness.RETRY_AFTER.toSeconds()));
                    assertThat(json(unavailable).get("title").asString()).isEqualTo(QcPreparingException.TITLE);
                    assertThat(unavailable.getResponse().getContentAsString())
                            .doesNotContain(run.toString())
                            .doesNotContain("REJECTED")
                            .doesNotContain("ACCEPTED")
                            .doesNotContain("Recalibrated");
                }
                assertThat(getAs(SEROLOGY_ENTRY, reads.getFirst()).getResponse().getStatus())
                        .as("isolation comes first: another department's lot is still 404")
                        .isEqualTo(404);
            } finally {
                readiness.release();
            }

            for (String read : reads) {
                assertThat(getAs(HAEM_CHEM_ENTRY, read).getResponse().getStatus())
                        .as(read)
                        .isEqualTo(200);
            }
            JsonNode recovered = json(getAs(HAEM_CHEM_ENTRY, reads.getFirst())).at("/points/0");
            assertThat(recovered.get("runStatus").asString()).isEqualTo("REJECTED");
            assertThat(recovered.get("reviewState").asString()).isEqualTo("CLOSED");
        }

        /**
         * Carried from the S2.6a review (round 3): the snapshot guard covers the whole test. Run B is evaluated
         * (WARNING: level 2 at +2.5 SD) when an earlier run A, holding only a level-2 reading at +2.3 SD, is written
         * raw (unevaluated). Evaluating A makes B's level 2 complete a 2-2s pair, so B becomes REJECTED. A read whose
         * snapshot was taken before that evaluation answers 503, even though B's own readings (and the charted level-1
         * lot's) are all evaluated; a fresh read shows the updated verdict.
         */
        @Test
        void getQcRunRefusesAnOldSnapshotWhenAnEarlierSiblingRunIsBackfilled() throws Exception {
            SiblingRuns runs = siblingRuns();

            MvcResult read = readWhileTheSiblingIsBackfilled(QC_RUNS + "/" + runs.later(), runs.test(), false);

            assertPreparing(read);
            JsonNode fresh = json(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + runs.later()));
            assertThat(fresh.get("status").asString()).as("the updated verdict").isEqualTo("REJECTED");
            assertThat(strings(fresh.at("/readings/1/violations"))).contains("2-2s");
        }

        @Test
        void leveyJenningsRefusesAnOldSnapshotWhenAnEarlierSiblingRunIsBackfilled() throws Exception {
            SiblingRuns runs = siblingRuns();
            String path = LEVEY_JENNINGS + "?lot=" + runs.level1();

            MvcResult read = readWhileTheSiblingIsBackfilled(path, runs.test(), true);

            assertPreparing(read);
            JsonNode fresh = json(getAs(HAEM_CHEM_ENTRY, path));
            assertThat(strings(fresh.get("points"), "runStatus"))
                    .as("the level-1 chart shows the run's updated verdict")
                    .containsExactly("REJECTED");
        }

        /**
         * Privacy review of S2.6b: under the per-test lock, a corrective action first asks whether every stored
         * reading of the test is evaluated, so a review is never closed on a verdict a pending evaluation could still
         * change. While one is unevaluated the action is refused with the readiness 503 and nothing is written; once
         * evaluated it is recorded.
         */
        @Test
        void aCorrectiveActionIsRefusedWhileTheTestHoldsAnUnevaluatedReading() throws Exception {
            await().atMost(Duration.ofSeconds(120)).until(() -> backfill.state() == QcPreparationState.READY);
            QcTest test = numericTest(HAEM_CHEM);
            UUID run = rejectedRun(test);
            SqlFixtures fixtures = new SqlFixtures(jdbc);
            UUID raw = fixtures.qcRun(HAEM_CHEM, test.id(), T.plus(1, ChronoUnit.DAYS));
            fixtures.numericQcMeasurement(
                    HAEM_CHEM, test.id(), raw, lotOf(run), 100, T.plus(1, ChronoUnit.DAYS), userId(ADMIN));
            ActionCounts before = actionCounts(test);

            MvcResult refused;
            try {
                refused = record(HAEM_CHEM_HEAD, test, run, ACTION_TEXT);
            } finally {
                AccessContextHolder.callInDepartmentTask(
                        HAEM_CHEM,
                        "qc-action-guard-test",
                        Set.of(Permission.QC_ENTER),
                        () -> evaluation.reevaluate(HAEM_CHEM, test.id()));
            }

            assertPreparing(refused);
            assertThat(actionCounts(test)).isEqualTo(before);
            assertThat(review(run)).isEqualTo("REJECTED/OPEN");
            assertThat(record(HAEM_CHEM_HEAD, test, run, ACTION_TEXT)
                            .getResponse()
                            .getStatus())
                    .as("recorded once the reading is evaluated")
                    .isEqualTo(201);
            assertThat(review(run)).isEqualTo("REJECTED/CLOSED");
        }

        // ---- S2.6b review, round 2: actions written in the backfill unit commit with the evaluation ----

        /**
         * The seed's corrective actions are written inside the backfill unit of the test (a
         * {@code QcPostEvaluationHook}), so a read whose snapshot predates that unit still holds the test's unevaluated
         * readings and is refused; there is no snapshot that shows the test evaluated but its planted run OPEN. A fresh
         * read shows the run CLOSED with its action.
         */
        @Test
        void getQcRunNeverShowsAPlantedRunOpenFromASnapshotTakenBeforeItsBackfillUnit() throws Exception {
            PlantedRun planted = plantedRawRun();

            MvcResult read = readWhileCommitting(QC_RUNS + "/" + planted.run(), false, planted.backfillUnit());

            assertPreparing(read);
            assertThat(read.getResponse().getContentAsString()).doesNotContain("OPEN");
            JsonNode fresh = json(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + planted.run()));
            assertThat(fresh.get("status").asString() + "/"
                            + fresh.get("reviewState").asString())
                    .isEqualTo("REJECTED/CLOSED");
        }

        @Test
        void listQcRunsNeverShowsAPlantedRunOpenFromASnapshotTakenBeforeItsBackfillUnit() throws Exception {
            PlantedRun planted = plantedRawRun();
            String path =
                    QC_RUNS + "?department=haem-chem&test=" + planted.test().code();

            MvcResult read = readWhileCommitting(path, false, planted.backfillUnit());

            assertPreparing(read);
            assertThat(read.getResponse().getContentAsString()).doesNotContain("OPEN");
            assertThat(json(getAs(HAEM_CHEM_ENTRY, path))
                            .at("/items/0/reviewState")
                            .asString())
                    .isEqualTo("CLOSED");
        }

        @Test
        void leveyJenningsNeverShowsAPlantedRunOpenFromASnapshotTakenBeforeItsBackfillUnit() throws Exception {
            PlantedRun planted = plantedRawRun();
            String path = LEVEY_JENNINGS + "?lot=" + planted.lot();

            MvcResult read = readWhileCommitting(path, true, planted.backfillUnit());

            assertPreparing(read);
            assertThat(read.getResponse().getContentAsString()).doesNotContain("OPEN");
            JsonNode point = json(getAs(HAEM_CHEM_ENTRY, path)).at("/points/0");
            assertThat(point.get("reviewState").asString()).isEqualTo("CLOSED");
            assertThat(point.get("correctiveActions")).hasSize(1);
            assertThat(point.at("/correctiveActions/0/action").asString()).isEqualTo(PLANTED_TEXT);
        }

        private static final String PLANTED_TEXT = "Re-ran the controls with a fresh vial (synthetic, test only).";

        private record PlantedRun(QcTest test, UUID lot, UUID run, Runnable backfillUnit) {}

        /**
         * A raw (unevaluated) run whose reading breaks 1-3s, and the backfill unit of its test with the hook probe armed
         * to close it, the way the synthetic seed closes its planted runs.
         */
        private PlantedRun plantedRawRun() throws Exception {
            await().atMost(Duration.ofSeconds(120)).until(() -> backfill.state() == QcPreparationState.READY);
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            SqlFixtures fixtures = new SqlFixtures(jdbc);
            UUID run = fixtures.qcRun(HAEM_CHEM, test.id(), T);
            fixtures.numericQcMeasurement(HAEM_CHEM, test.id(), run, level1, 104, T, userId(ADMIN));
            probe.armAction(test.id(), 0, userId(HAEM_CHEM_HEAD), PLANTED_TEXT);
            Runnable unit = () -> AccessContextHolder.callInSystemScope(
                    "qc-backfill-unit-test", () -> evaluation.backfill(new QcTestKey(HAEM_CHEM, test.id())));
            return new PlantedRun(test, level1, run, unit);
        }

        private record SiblingRuns(QcTest test, UUID level1, UUID later) {}

        private SiblingRuns siblingRuns() throws Exception {
            await().atMost(Duration.ofSeconds(120)).until(() -> backfill.state() == QcPreparationState.READY);
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID level2 = numericLot(test, 2);
            Instant later = T.plus(1, ChronoUnit.DAYS);
            JsonNode b = enterRun(HAEM_CHEM_ENTRY, test, later, List.of(reading(level1, 100), reading(level2, 202.5)));
            assertThat(b.get("status").asString()).isEqualTo("WARNING");
            SqlFixtures fixtures = new SqlFixtures(jdbc);
            UUID earlier = fixtures.qcRun(HAEM_CHEM, test.id(), T);
            fixtures.numericQcMeasurement(HAEM_CHEM, test.id(), earlier, level2, 202.3, T, userId(ADMIN));
            return new SiblingRuns(test, level1, id(b));
        }

        /**
         * While QC reads as PREPARING, GETs {@code path} on another thread and pauses it just before its readiness
         * check (its snapshot is taken by then); meanwhile the test's stored readings are evaluated and committed and
         * QC becomes READY; then lets the GET finish.
         */
        private MvcResult readWhileTheSiblingIsBackfilled(String path, QcTest test, boolean chart) throws Exception {
            return readWhileCommitting(
                    path,
                    chart,
                    () -> AccessContextHolder.callInDepartmentTask(
                            HAEM_CHEM,
                            "qc-sibling-test",
                            Set.of(Permission.QC_ENTER),
                            () -> evaluation.reevaluate(HAEM_CHEM, test.id())));
        }

        /**
         * While QC reads as PREPARING, GETs {@code path} on another thread and pauses it just before its readiness
         * check (its snapshot is taken by then); meanwhile runs {@code commit} (which commits) and QC becomes READY;
         * then lets the GET finish.
         */
        private MvcResult readWhileCommitting(String path, boolean chart, Runnable commit) throws Exception {
            readiness.force(QcPreparationState.PREPARING);
            CountDownLatch atCheck = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            AtomicBoolean once = new AtomicBoolean();
            Runnable pause = () -> {
                if (once.compareAndSet(false, true)) {
                    atCheck.countDown();
                    awaitLatch(release);
                }
            };
            if (chart) {
                review.beforeReadinessCheckForTests(pause);
            } else {
                entry.beforeReadinessCheckForTests(pause);
            }
            String token = tokenFor(HAEM_CHEM_ENTRY);
            ExecutorService threads = Executors.newSingleThreadExecutor();
            try {
                Future<MvcResult> read = threads.submit(() -> getWithToken(token, path));
                assertThat(atCheck.await(30, TimeUnit.SECONDS)).isTrue();

                commit.run();
                readiness.release();
                assertThat(backfill.state()).isEqualTo(QcPreparationState.READY);
                release.countDown();

                return read.get(30, TimeUnit.SECONDS);
            } finally {
                release.countDown();
                threads.shutdownNow();
            }
        }

        private void assertPreparing(MvcResult read) throws Exception {
            assertThat(read.getResponse().getStatus())
                    .as(read.getResponse().getContentAsString())
                    .isEqualTo(503);
            assertThat(read.getResponse().getHeader(HttpHeaders.RETRY_AFTER))
                    .isEqualTo(Long.toString(QcReadiness.RETRY_AFTER.toSeconds()));
            assertThat(json(read).get("title").asString()).isEqualTo(QcPreparingException.TITLE);
            assertThat(read.getResponse().getContentAsString())
                    .doesNotContain("WARNING")
                    .doesNotContain("REJECTED");
        }
    }

    // ---- helpers ----

    /** A run of {@code test} whose level-1 reading breaks 1-3s (z = +4): REJECTED with review OPEN. */
    private UUID rejectedRun(QcTest test) throws Exception {
        return rejectedRun(test, 0);
    }

    private UUID rejectedRun(QcTest test, int dayOffset) throws Exception {
        List<UUID> lots =
                jdbc.sql("""
                        SELECT id FROM qc_lot WHERE test_definition_id = :test AND level = 1
                        """).param("test", test.id()).query(UUID.class).list();
        UUID level1 = lots.isEmpty() ? numericLot(test, 1) : lots.getFirst();
        JsonNode run =
                enterRun(HAEM_CHEM_ENTRY, test, T.plus(dayOffset, ChronoUnit.DAYS), List.of(reading(level1, 104)));
        assertThat(run.get("status").asString()).isEqualTo("REJECTED");
        assertThat(run.get("reviewState").asString()).isEqualTo("OPEN");
        return id(run);
    }

    private UUID lotOf(UUID run) {
        return jdbc.sql("SELECT qc_lot_id FROM qc_measurement WHERE qc_run_id = :run LIMIT 1")
                .param("run", run)
                .query(UUID.class)
                .single();
    }

    static String actionsPath(UUID runId) {
        return QC_RUNS + "/" + runId + "/corrective-actions";
    }

    static Map<String, Object> action(String text) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action", text);
        return body;
    }

    /**
     * {@code POST} a corrective action on {@code run} as {@code username} like the frontend: a key of kind
     * {@code qc_corrective_action} issued for the test's department, the request, then the key settled. When no key can
     * be issued, a random key is sent.
     */
    /** A request body sent exactly as written (e.g. a JSON escape for an unpaired surrogate). */
    record RawJson(String json) {}

    private MvcResult record(String username, QcTest test, UUID run, Object bodyOrText) throws Exception {
        Object body = switch (bodyOrText) {
            case String text -> action(text);
            case RawJson raw -> raw.json();
            default -> bodyOrText;
        };
        String token = tokenFor(username);
        MvcResult issued = issueWithToken(token, ACTION_KIND, test.department());
        if (issued.getResponse().getStatus() != 201) {
            return postWithTokenAndKey(
                    token, actionsPath(run), body, UUID.randomUUID().toString());
        }
        String key = json(issued).get("key").asString();
        try {
            return postWithTokenAndKey(token, actionsPath(run), body, key);
        } finally {
            settle(token, key);
        }
    }

    /** {@code status/review} of a run, as stored. */
    private String review(UUID run) {
        return jdbc.sql("SELECT status || '/' || review_state FROM qc_run WHERE id = :id")
                .param("id", run)
                .query(String.class)
                .single();
    }

    /** Corrective actions and their audit rows of one test, and the stored responses overall. */
    record ActionCounts(long actions, long auditRows, long idempotencyRecords) {}

    private ActionCounts actionCounts(QcTest test) {
        return new ActionCounts(
                count("SELECT count(*) FROM qc_corrective_action WHERE test_definition_id = :id", test.id()),
                count("""
                        SELECT count(*) FROM audit_event
                         WHERE action = 'QC_CORRECTIVE_ACTION_RECORDED'
                           AND entity_id IN (SELECT id FROM qc_run WHERE test_definition_id = :id)
                        """, test.id()),
                jdbc.sql("SELECT count(*) FROM idempotency_record")
                        .query(Long.class)
                        .single());
    }

    private long count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Long.class).single();
    }

    private static void awaitLatch(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asString()));
        return values;
    }

    private static List<String> strings(JsonNode array, String field) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.get(field).asString()));
        return values;
    }

    private static List<UUID> ids(JsonNode array) {
        List<UUID> values = new ArrayList<>();
        array.forEach(value -> values.add(UUID.fromString(value.get("id").asString())));
        return values;
    }
}

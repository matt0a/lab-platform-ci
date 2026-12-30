package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.LockWaits;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.analytics.internal.EventRegistryTestAccess;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.AlertRecipients;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.qc.QcEventOrigin;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcEvaluationService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * QC alerts end to end (plan S3.3, D52): through the real QC entry API, the production listener, the event publication
 * registry and its resubmission. Recipients are computed from the database at the time of each test, because other
 * tests of the shared database add users; the cases that matter are asserted by name.
 */
class QcAlertsIT extends AlertsSupport {

    @Autowired
    private QcAlertHandler handler;

    @Autowired
    private AlertRecipients recipients;

    @Autowired
    private QcEvaluationService evaluation;

    @Autowired
    private IncompleteEventPublications incomplete;

    @Autowired
    private ApplicationContext application;

    @AfterEach
    void disarm() {
        emails.reset();
    }

    // ---- which runs alert, and to whom ----

    @Test
    void anEnteredRejectionGivesOneAlertPerRuleAndOneNotificationPerRecipient() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID level1 = lot(test, 1);
        UUID level2 = lot(test, 2);

        // Level 1 at +3.5 SD and level 2 at -3.5 SD: 1-3s (twice) and R-4s, both new to the run; 1-2s is a warning.
        UUID run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 103.5), reading(level2, 196.5)));

        assertThat(awaitDeliveries(run)).isOne();
        List<UUID> to = expectedRecipients(HAEM_CHEM);
        assertThat(alertRules(run)).containsExactly("1-3s", "R-4s");
        assertThat(notificationsOf(run)).containsExactlyElementsOf(expected(List.of("1-3s", "R-4s"), to));
        assertThat(to).contains(userId(HAEM_CHEM_HEAD), userId(DIRECTOR));
        Map<String, Object> alert = jdbc.sql("""
                        SELECT department_id, subject_type, result_id, is_synthetic FROM alert_event
                         WHERE qc_run_id = :run AND rule_code = '1-3s'
                        """).param("run", run).query().singleRow();
        assertThat(alert.get("department_id")).isEqualTo(HAEM_CHEM);
        assertThat(alert.get("subject_type")).isEqualTo("QC_RUN");
        assertThat(alert.get("result_id")).isNull();
        assertThat(alert.get("is_synthetic")).as("the run's flag").isEqualTo(true);
        drainEmailJobs(); // M2.10: the emails are jobs; one complete drain after the delivery completed
        assertThat(emailsOf(run, emails.sent()))
                .as("one email per new notification, after the commit")
                .hasSize(notificationsOf(run).size())
                .allSatisfy(email -> assertThat(email.subject()).startsWith("QC run rejected: " + test.name()));
    }

    /**
     * S3.13 U4a5, row 19 (D107, D52): an entered HIV ELISA run with both negative controls outside their kit limits
     * raises exactly one alert (one KIT_LIMIT per run) to Serology's lab heads and the Director; a replay of the same
     * save adds none, and a later reading adding another KIT_LIMIT to the run adds none either.
     */
    @Test
    void anEnteredLimitRejectionGivesOneKitLimitAlertToSerologysLabHeadsAndTheDirector() throws Exception {
        String code = "alertelisa" + Long.toString(System.nanoTime(), 36);
        UUID testId = new SqlFixtures(jdbc).qualitativeTest(SEROLOGY, code);
        QcTest test = new QcTest(SEROLOGY, "serology", testId, code, "Synthetic " + code);
        UUID ncMean = limitLot(test, 1, "Negative control mean", "BELOW", "0.150");
        UUID highestNc = limitLot(test, 2, "Highest negative control", "BELOW", "0.170");
        UUID abPc = limitLot(test, 3, "Antibody positive control", "ABOVE", "0.900");
        UUID agPc = limitLot(test, 4, "Antigen positive control", "ABOVE", "0.900");
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("department", "serology");
        body.put("testCode", code);
        body.put("runAt", T.toString());
        body.put(
                "readings",
                List.of(
                        reading(ncMean, new java.math.BigDecimal("0.163")),
                        reading(highestNc, new java.math.BigDecimal("0.188")),
                        reading(abPc, new java.math.BigDecimal("2.100"))));
        String token = tokenFor(SEROLOGY_ENTRY);
        String key = issueKeyWithToken(token, "qc_run", "serology");
        UUID run;
        try {
            org.springframework.test.web.servlet.MvcResult first =
                    postWithTokenAndKey(token, "/api/v1/qc/runs", body, key);
            assertThat(first.getResponse().getStatus())
                    .as(first.getResponse().getContentAsString())
                    .isEqualTo(201);
            run = UUID.fromString(json(first).get("id").asString());
            assertThat(awaitDeliveries(run)).isOne();

            org.springframework.test.web.servlet.MvcResult replay =
                    postWithTokenAndKey(token, "/api/v1/qc/runs", body, key);
            assertThat(replay.getResponse().getStatus()).isEqualTo(201);
            assertThat(replay.getResponse().getContentAsString())
                    .isEqualTo(first.getResponse().getContentAsString());
        } finally {
            settle(token, key);
        }

        List<UUID> to = expectedRecipients(SEROLOGY);
        assertThat(to).contains(userId(SEROLOGY_HEAD), userId(DIRECTOR)).doesNotContain(userId(HAEM_CHEM_HEAD));
        assertThat(alertRules(run)).as("one alert per (rule, run)").containsExactly("KIT_LIMIT");
        assertThat(notificationsOf(run)).containsExactlyElementsOf(expected(List.of("KIT_LIMIT"), to));
        drainEmailJobs(); // M2.10: after the delivery and the replay completed
        assertThat(emailsOf(run, emails.sent()))
                .hasSize(to.size())
                .allSatisfy(email ->
                        assertThat(email.subject()).isEqualTo("QC run rejected: " + test.name() + " (KIT_LIMIT)"));
        assertThat(awaitDeliveries(run)).as("the replay published nothing").isOne();

        // The antigen positive control below its limit adds a third KIT_LIMIT reading, but no new rule to the run.
        String addToken = tokenFor(SEROLOGY_ENTRY);
        String addKey = issueKeyWithToken(addToken, "qc_run", "serology");
        try {
            assertThat(postWithTokenAndKey(
                                    addToken,
                                    "/api/v1/qc/runs/" + run + "/readings",
                                    reading(agPc, new java.math.BigDecimal("0.840")),
                                    addKey)
                            .getResponse()
                            .getStatus())
                    .isEqualTo(201);
        } finally {
            settle(addToken, addKey);
        }
        assertThat(awaitDeliveries(run)).as("no new rule, so no new event").isOne();
        assertThat(alertRules(run)).containsExactly("KIT_LIMIT");
        assertThat(notificationsOf(run)).containsExactlyElementsOf(expected(List.of("KIT_LIMIT"), to));
    }

    /** A limit control lot (S3.13 U4a, D107), in use from 30 days before {@link #T}. */
    private UUID limitLot(QcTest test, int level, String name, String side, String limit) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, control_name,
                                            lot_no, limit_side, limit_value, valid_from)
                        VALUES (:id, :department, :test, 'LIMIT', :level, :name, :lotNo, :side, :limit, :validFrom)
                        """)
                .param("id", id)
                .param("department", test.departmentId())
                .param("test", test.id())
                .param("level", level)
                .param("name", name)
                .param("lotNo", "AL-HIVE-" + id.toString().substring(0, 8))
                .param("side", side)
                .param("limit", new java.math.BigDecimal(limit))
                .param("validFrom", SqlFixtures.utc(T.minusSeconds(30L * 86_400)))
                .update();
        return id;
    }

    @Test
    void recipientsAreEveryEnabledLabHeadOfTheDepartmentAndEveryEnabledDirector() throws Exception {
        String secondHead = testUser("haemchem.head", Map.of(HAEM_CHEM, List.of("LAB_HEAD")));
        String disabledHead = testUser("haemchem.head", Map.of(HAEM_CHEM, List.of("LAB_HEAD")));
        String otherHead = testUser("serology.head", Map.of(SEROLOGY, List.of("LAB_HEAD")));
        jdbc.sql("UPDATE app_user SET enabled = false WHERE username = :username")
                .param("username", disabledHead)
                .update();
        try {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = lot(test, 1);

            UUID run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 104)));
            awaitDeliveries(run);

            List<String> notified =
                    jdbc.sql("""
                            SELECT u.username FROM notification n
                              JOIN alert_event a ON a.id = n.alert_event_id
                              JOIN app_user u ON u.id = n.recipient_user_id
                             WHERE a.qc_run_id = :run
                            """).param("run", run).query(String.class).list();
            assertThat(notified)
                    .as("two lab heads of the department and the Director")
                    .contains(HAEM_CHEM_HEAD, secondHead, DIRECTOR)
                    .doesNotContain(disabledHead, otherHead, SEROLOGY_HEAD, ADMIN, HAEM_CHEM_ENTRY, SEROLOGY_ENTRY)
                    .doesNotHaveDuplicates();
            assertThat(notificationsOf(run))
                    .containsExactlyElementsOf(expected(List.of("1-3s"), expectedRecipients(HAEM_CHEM)));
        } finally {
            // Later tests of the shared database compute their recipients again; keep them to the seeded accounts.
            jdbc.sql("UPDATE app_user SET enabled = false WHERE username IN (:names)")
                    .param("names", List.of(secondHead, otherHead))
                    .update();
        }
    }

    @Test
    void theRecipientLookupRefusesEveryScopeButTheAlertTaskOfItsDepartment() {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);

        assertThatThrownBy(() -> transaction.execute(status -> recipients.qcAlertRecipients(HAEM_CHEM)))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                        SEROLOGY,
                        QcAlertListener.SCOPE_REASON,
                        QcAlertHandler.TASK_PERMISSIONS,
                        () -> transaction.execute(status -> recipients.qcAlertRecipients(HAEM_CHEM))))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                        HAEM_CHEM,
                        QcAlertListener.SCOPE_REASON,
                        Set.of(Permission.QC_READ),
                        () -> transaction.execute(status -> recipients.qcAlertRecipients(HAEM_CHEM))))
                .as("without ALERT_READ")
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> AccessContextHolder.runInSystemScope(
                        "integration-test",
                        () -> transaction.execute(status -> recipients.qcAlertRecipients(HAEM_CHEM))))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                        HAEM_CHEM,
                        QcAlertListener.SCOPE_REASON,
                        QcAlertHandler.TASK_PERMISSIONS,
                        () -> recipients.qcAlertRecipients(HAEM_CHEM)))
                .as("outside a transaction")
                .isInstanceOf(IllegalStateException.class);

        List<AlertRecipients.Recipient> found = AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM,
                QcAlertListener.SCOPE_REASON,
                QcAlertHandler.TASK_PERMISSIONS,
                () -> transaction.execute(status -> recipients.qcAlertRecipients(HAEM_CHEM)));
        assertThat(found)
                .extracting(AlertRecipients.Recipient::userId)
                .containsExactlyElementsOf(expectedRecipients(HAEM_CHEM));
        assertThat(found)
                .filteredOn(recipient -> recipient.userId().equals(userId(DIRECTOR)))
                .singleElement()
                .extracting(AlertRecipients.Recipient::roleCode)
                .isEqualTo(AlertRecipients.DIRECTOR);
        assertThat(found)
                .filteredOn(recipient -> recipient.userId().equals(userId(HAEM_CHEM_HEAD)))
                .singleElement()
                .extracting(AlertRecipients.Recipient::roleCode)
                .isEqualTo(AlertRecipients.LAB_HEAD);
    }

    @Test
    void backfillFindingsStayQuietAndAnEntryOnTheBackfilledTestStillRaises() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID level1 = lot(test, 1);
        // Stored history: a raw 1-3s reading, evaluated by a re-evaluation (origin BACKFILL), as the startup backfill
        // does.
        UUID stored = sqlRun(test, T);
        new SqlFixtures(jdbc)
                .numericQcMeasurement(HAEM_CHEM, test.id(), stored, level1, 104, T, userId(HAEM_CHEM_ENTRY));
        AccessContextHolder.runInDepartmentTask(
                HAEM_CHEM,
                "alerts-test",
                Set.of(Permission.QC_ENTER),
                () -> evaluation.reevaluate(HAEM_CHEM, test.id()));

        assertThat(awaitDeliveries(stored))
                .as("the backfill finding was delivered")
                .isOne();
        assertThat(alertRules(stored)).isEmpty();
        assertThat(notificationCount(stored)).isZero();

        UUID entered = enterRun(HAEM_CHEM_ENTRY, test, T.plusSeconds(86_400), List.of(reading(level1, 96)));
        awaitDeliveries(entered);
        assertThat(alertRules(entered)).containsExactly("1-3s");
        assertThat(notificationsOf(entered))
                .containsExactlyElementsOf(expected(List.of("1-3s"), expectedRecipients(HAEM_CHEM)));
        assertThat(alertRules(stored))
                .as("the stored finding still raised nothing")
                .isEmpty();
    }

    @Test
    void aBackfillEventPublishedDirectlyRaisesNothing() {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = sqlRun(test, T);

        publish(rejection(HAEM_CHEM, run, QcEventOrigin.BACKFILL, "1-3s"));

        awaitDeliveries(run);
        assertThat(alertRules(run)).isEmpty();
    }

    /**
     * A cleared rejection raises and resolves nothing: run B is rejected by 2-2s across runs (A and B at +2.5 SD); a run
     * entered between them at the mean breaks the pair, so B is no longer rejected (QcRunRejectionCleared). B keeps its
     * one alert and its notifications, open; nothing new is raised.
     */
    @Test
    void aClearedRejectionAddsNothingAndResolvesNothing() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID level1 = lot(test, 1);
        enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 102.5)));
        UUID rejected = enterRun(HAEM_CHEM_ENTRY, test, T.plusSeconds(2 * 86_400), List.of(reading(level1, 102.5)));
        awaitDeliveries(rejected);
        List<String> before = notificationsOf(rejected);
        assertThat(alertRules(rejected)).containsExactly("2-2s");
        long auditBefore = jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'QC_RUN_REJECTION_CLEARED'"
                        + " AND entity_id = :run")
                .param("run", rejected)
                .query(Long.class)
                .single();

        UUID between = enterRun(HAEM_CHEM_ENTRY, test, T.plusSeconds(86_400), List.of(reading(level1, 100)));

        assertThat(jdbc.sql("SELECT status FROM qc_run WHERE id = :run")
                        .param("run", rejected)
                        .query(String.class)
                        .single())
                .isEqualTo("WARNING");
        assertThat(jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'QC_RUN_REJECTION_CLEARED'"
                                + " AND entity_id = :run")
                        .param("run", rejected)
                        .query(Long.class)
                        .single())
                .as("the clearing was published")
                .isEqualTo(auditBefore + 1);
        assertThat(deliveries(between, "true"))
                .as("no finding on the new run, so no alert delivery")
                .isZero();
        assertThat(alertRules(rejected)).containsExactly("2-2s");
        assertThat(notificationsOf(rejected)).isEqualTo(before);
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM notification n JOIN alert_event a ON a.id = n.alert_event_id
                         WHERE a.qc_run_id = :run AND n.acknowledged_at IS NOT NULL
                        """).param("run", rejected).query(Long.class).single())
                .as("nothing resolved")
                .isZero();
        assertThat(alertRules(between)).isEmpty();
    }

    // ---- concurrency, failure and recovery ----

    /**
     * The same event delivered twice at the same time: both handlers are held at their first alert insert (the run's
     * row is locked, so the foreign key check waits), then released together. One alert, one notification each, and
     * every notification created by exactly one of the two.
     */
    @Test
    void theSameEventDeliveredTwiceConcurrentlyGivesOneAlertAndOneNotificationEach() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = sqlRun(test, T);
        QcRunRejectRulesAdded event = rejection(HAEM_CHEM, run, QcEventOrigin.ENTRY, "1-3s", "2-2s");
        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        List<Future<List<AlertEmail>>> deliveries = new ArrayList<>();
        try (java.sql.Connection held = holdLock("SELECT id FROM qc_run WHERE id = ? FOR UPDATE", run)) {
            for (int i = 0; i < 2; i++) {
                deliveries.add(threads.submit(() -> {
                    start.await(30, TimeUnit.SECONDS);
                    return AccessContextHolder.callInDepartmentTask(
                            HAEM_CHEM,
                            QcAlertListener.SCOPE_REASON,
                            QcAlertHandler.TASK_PERMISSIONS,
                            () -> handler.raise(event));
                }));
            }
            awaitWaiting(held, "%INSERT INTO alert_event%", 2);
            held.rollback();
        } finally {
            threads.shutdown();
        }
        List<AlertEmail> created = new ArrayList<>();
        for (Future<List<AlertEmail>> delivery : deliveries) {
            created.addAll(delivery.get(60, TimeUnit.SECONDS));
        }
        threads.awaitTermination(30, TimeUnit.SECONDS);

        List<UUID> to = expectedRecipients(HAEM_CHEM);
        assertThat(alertRules(run)).containsExactly("1-3s", "2-2s");
        assertThat(notificationsOf(run)).containsExactlyElementsOf(expected(List.of("1-3s", "2-2s"), to));
        assertThat(created)
                .as("each notification was created by exactly one delivery")
                .extracting(AlertEmail::notificationId)
                .doesNotHaveDuplicates()
                .hasSize(2 * to.size());
    }

    /**
     * The same, through the production listener: two publications for the run and rule, delivered concurrently. Each
     * is its own event object, as every event the QC module publishes is (a new object with its own id). Spring
     * Modulith 2.1 tracks a delivery in progress by the event's object identity ({@code ==}) and the listener, so one
     * object published twice would give both deliveries one tracking entry: when they finish together, both mark the
     * same publication complete and the other stays incomplete (CI run 44943527930). No production publication can meet
     * that: a resubmission deserializes a new object, so it has its own entry (see the test below).
     */
    @Test
    void twoConcurrentDeliveriesThroughTheListenerSendEachEmailOnce() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = sqlRun(test, T);
        QcRunRejectRulesAdded event = rejection(HAEM_CHEM, run, QcEventOrigin.ENTRY, "1-3s");
        QcRunRejectRulesAdded again = rejection(HAEM_CHEM, run, QcEventOrigin.ENTRY, "1-3s");
        assertThat(again).as("what matters: another object").isNotSameAs(event);
        assertThat(again).as("and, like every published event, its own id").isNotEqualTo(event);
        try (java.sql.Connection held = holdLock("SELECT id FROM qc_run WHERE id = ? FOR UPDATE", run)) {
            publish(event);
            publish(again);
            awaitWaiting(held, "%INSERT INTO alert_event%", 2);
            held.rollback();
        }

        assertThat(awaitDeliveries(run)).isEqualTo(2);
        List<UUID> to = expectedRecipients(HAEM_CHEM);
        assertThat(alertRules(run)).containsExactly("1-3s");
        assertThat(notificationsOf(run)).containsExactlyElementsOf(expected(List.of("1-3s"), to));
        // M2.10: both deliveries completed; one complete drain, nothing left, then the unchanged count.
        drainEmailJobs();
        assertNothingPending();
        assertThat(emailsOf(run, emails.attempted())).hasSize(to.size());
        assertThat(drainEmailJobs()).as("a second drain adds nothing").isZero();
        assertThat(emailsOf(run, emails.attempted())).hasSize(to.size());
    }

    /**
     * One publication delivered twice at once, the production-shaped duplicate (the alert twin of
     * {@code RollupListenerIT.aResubmissionOverlappingTheOriginalDeliveryCountsTheResultOnce}): the original delivery
     * waits on the run's row while the real recovery job resubmits the same publication, and the second delivery waits
     * behind it too. Released together, the publication completes once, with one alert, one notification per recipient
     * and one email per recipient.
     */
    @Test
    void aResubmissionOverlappingTheOriginalDeliveryRaisesEachAlertAndEmailOnce() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = sqlRun(test, T);
        QcRunRejectRulesAdded event = rejection(HAEM_CHEM, run, QcEventOrigin.ENTRY, "1-3s");
        try (java.sql.Connection held = holdLock("SELECT id FROM qc_run WHERE id = ? FOR UPDATE", run)) {
            publish(event);
            awaitWaiting(held, "%INSERT INTO alert_event%", 1);
            await().atMost(WAIT).until(() -> "PROCESSING".equals(status(event)));
            age(event, Duration.ofMinutes(3));

            EventRegistryTestAccess.recover(application);

            assertThat(attempts(event)).as("resubmitted while still running").isEqualTo(2);
            awaitWaiting(held, "%INSERT INTO alert_event%", 2);
            assertThat(completed(event)).isFalse();
            assertThat(alertRules(run)).isEmpty();
            held.rollback();
        }

        await().atMost(WAIT).until(() -> completed(event));
        assertThat(awaitDeliveries(run)).as("one publication").isOne();
        List<UUID> to = expectedRecipients(HAEM_CHEM);
        assertThat(alertRules(run)).containsExactly("1-3s");
        assertThat(notificationsOf(run)).containsExactlyElementsOf(expected(List.of("1-3s"), to));
        drainEmailJobs(); // M2.10: after the resubmission completed
        assertNothingPending();
        assertThat(emailsOf(run, emails.attempted())).hasSize(to.size());
    }

    /**
     * A failure injected after some notifications were written (a test-only trigger refuses the last recipient's
     * notification of this run) rolls the whole handler back: no alert, no notification, no email, and the publication
     * stays incomplete. Once the cause is gone, the registry's resubmission through the production listener completes
     * it exactly once; a replay and a further resubmission add nothing.
     */
    @Test
    void aFailureMidFanOutRollsBackAndTheRegistryResubmissionCompletesItOnce() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = sqlRun(test, T);
        List<UUID> to = expectedRecipients(HAEM_CHEM);
        assertThat(to)
                .as("the failure comes after at least one written notification")
                .hasSizeGreaterThanOrEqualTo(2);
        UUID last = to.getLast();
        String suffix = Long.toString(System.nanoTime(), 36);
        jdbc.sql("""
                CREATE FUNCTION alerts_test_fail_%1$s() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                  IF NEW.recipient_user_id = '%2$s'
                     AND NEW.alert_event_id IN (SELECT id FROM alert_event WHERE qc_run_id = '%3$s') THEN
                    RAISE EXCEPTION 'injected notification failure (test only)';
                  END IF;
                  RETURN NEW;
                END $$
                """.formatted(suffix, last, run)).update();
        jdbc.sql("CREATE TRIGGER alerts_test_fail_%1$s BEFORE INSERT ON notification FOR EACH ROW EXECUTE FUNCTION"
                                .formatted(suffix)
                        + " alerts_test_fail_" + suffix + "()")
                .update();
        QcRunRejectRulesAdded event = rejection(HAEM_CHEM, run, QcEventOrigin.ENTRY, "1-3s");
        try {
            publish(event);
            await().atMost(WAIT).until(() -> "FAILED".equals(status(event)));
        } finally {
            jdbc.sql("DROP TRIGGER alerts_test_fail_" + suffix + " ON notification")
                    .update();
            jdbc.sql("DROP FUNCTION alerts_test_fail_" + suffix + "()").update();
        }
        assertThat(alertRules(run))
                .as("the alert rolled back with its notifications")
                .isEmpty();
        assertThat(notificationCount(run)).isZero();
        // M2.10: after the failed fan-out; the rolled-back transaction enqueued nothing, so nothing is attempted.
        drainEmailJobs();
        assertNothingPending();
        assertThat(emailsOf(run, emails.attempted())).isEmpty();

        age(event, Duration.ofMinutes(3));
        resubmit();

        await().atMost(WAIT).until(() -> completed(event));
        assertThat(attempts(event)).as("delivered once more").isEqualTo(2);
        assertThat(alertRules(run)).containsExactly("1-3s");
        assertThat(notificationsOf(run)).containsExactlyElementsOf(expected(List.of("1-3s"), to));
        drainEmailJobs(); // M2.10: after the resubmission completed
        assertNothingPending();
        assertThat(emailsOf(run, emails.attempted())).hasSize(to.size());

        // Restart and replay: a further resubmission finds nothing; the same event published again adds nothing.
        resubmit();
        publish(event);
        assertThat(awaitDeliveries(run)).isEqualTo(2);
        assertThat(attempts(event)).isEqualTo(2);
        assertThat(alertRules(run)).containsExactly("1-3s");
        assertThat(notificationsOf(run)).containsExactlyElementsOf(expected(List.of("1-3s"), to));
        drainEmailJobs(); // M2.10: after the further resubmission and the republish completed
        assertNothingPending();
        assertThat(emailsOf(run, emails.attempted())).hasSize(to.size());
        List<AlertEmail> replayed = AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM, QcAlertListener.SCOPE_REASON, QcAlertHandler.TASK_PERMISSIONS, () -> handler.raise(event));
        assertThat(replayed).as("a direct replay creates nothing").isEmpty();
        // M2.10: the direct replay enqueued nothing either (it comes after the count above in this test).
        assertThat(drainEmailJobs()).as("nothing enqueued by the direct replay").isZero();
        assertNothingPending();
        assertThat(emailsOf(run, emails.attempted())).hasSize(to.size());
    }

    // ---- sender failure ----

    @Test
    void aFailingSenderLeavesTheNotificationsAndIsNotRepeated() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID level1 = lot(test, 1);
        assertNothingPending(); // M2.10: before arming the failure
        emails.failWhen(email -> email.subject().contains(test.name()));

        UUID run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 104)));

        assertThat(awaitDeliveries(run)).isOne();
        List<UUID> to = expectedRecipients(HAEM_CHEM);
        assertThat(notificationsOf(run))
                .as("persisted notifications")
                .containsExactlyElementsOf(expected(List.of("1-3s"), to));
        // M2.10: one complete drain at the fixed queue time makes one attempt per job; each failed job is a retry.
        drainEmailJobs();
        assertDeferredRetriesOnly(notificationIdsOf(run));
        assertThat(emailsOf(run, emails.attempted())).as("emails attempted").hasSize(to.size());
        assertThat(emailsOf(run, emails.sent())).as("emails logged").isEmpty();
        assertThat(deliveries(run, "completion_date IS NOT NULL"))
                .as("the delivery completed: a failing sender does not make it repeat")
                .isOne();
        assertThat(jdbc.sql("""
                        SELECT completion_attempts FROM event_publication
                         WHERE strpos(serialized_event, :run) > 0 AND listener_id LIKE :listener
                        """)
                        .param("run", run.toString())
                        .param("listener", ALERT_LISTENER)
                        .query(Integer.class)
                        .single())
                .isOne();
    }

    // ---- scope ----

    @Test
    void theHandlerRunsOnlyInTheEventDepartmentsAlertTask() {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = sqlRun(test, T);
        QcRunRejectRulesAdded event = rejection(HAEM_CHEM, run, QcEventOrigin.ENTRY, "1-3s");

        assertThatThrownBy(() -> handler.raise(event)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                        SEROLOGY,
                        QcAlertListener.SCOPE_REASON,
                        QcAlertHandler.TASK_PERMISSIONS,
                        () -> handler.raise(event)))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> AccessContextHolder.runInSystemScope("integration-test", () -> handler.raise(event)))
                .isInstanceOf(AccessDeniedException.class);
        try (AccessContextHolder.OpenScope user = AccessContextHolder.openUserScope(accessContextOf(HAEM_CHEM_HEAD))) {
            assertThatThrownBy(() -> handler.raise(event)).isInstanceOf(AccessDeniedException.class);
        }
        assertThat(AccessContextHolder.current()).isEmpty();
        assertThat(alertRules(run)).isEmpty();
    }

    // ---- helpers ----

    /**
     * Waits until at least {@code sessions} sessions running {@code pattern} wait on a lock {@code held} holds (keyed
     * to the holder's backend, never a global count of waiting sessions: see LockWaits).
     */
    private void awaitWaiting(java.sql.Connection held, String pattern, int sessions) throws java.sql.SQLException {
        LockWaits.awaitBlockedBy(jdbc, held, pattern, sessions, Duration.ofSeconds(30));
    }

    private void resubmit() {
        AccessContextHolder.runInSystemScope(
                "integration-test", () -> incomplete.resubmitIncompletePublicationsOlderThan(Duration.ofMinutes(2)));
    }

    private String status(QcRunRejectRulesAdded event) {
        return jdbc.sql("""
                        SELECT status FROM event_publication
                         WHERE strpos(serialized_event, :id) > 0 AND listener_id LIKE :listener
                        """)
                .param("id", event.eventId().toString())
                .param("listener", ALERT_LISTENER)
                .query(String.class)
                .single();
    }

    private boolean completed(QcRunRejectRulesAdded event) {
        return jdbc.sql("""
                        SELECT bool_and(completion_date IS NOT NULL) FROM event_publication
                         WHERE strpos(serialized_event, :id) > 0 AND listener_id LIKE :listener
                        """)
                .param("id", event.eventId().toString())
                .param("listener", ALERT_LISTENER)
                .query(Boolean.class)
                .single();
    }

    private int attempts(QcRunRejectRulesAdded event) {
        return jdbc.sql("""
                        SELECT max(completion_attempts) FROM event_publication
                         WHERE strpos(serialized_event, :id) > 0 AND listener_id LIKE :listener
                        """)
                .param("id", event.eventId().toString())
                .param("listener", ALERT_LISTENER)
                .query(Integer.class)
                .single();
    }

    private void age(QcRunRejectRulesAdded event, Duration by) {
        jdbc.sql("""
                        UPDATE event_publication SET publication_date = publication_date - make_interval(secs => :seconds)
                         WHERE strpos(serialized_event, :id) > 0
                        """)
                .param("seconds", (double) by.toSeconds())
                .param("id", event.eventId().toString())
                .update();
    }
}

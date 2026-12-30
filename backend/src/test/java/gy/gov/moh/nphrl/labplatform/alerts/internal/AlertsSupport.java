package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static gy.gov.moh.nphrl.labplatform.SqlFixtures.utc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.email.EmailMessage;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.jobs.internal.JobDrains;
import gy.gov.moh.nphrl.labplatform.jobs.internal.JobsTestClock;
import gy.gov.moh.nphrl.labplatform.qc.QcEventOrigin;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import gy.gov.moh.nphrl.labplatform.results.ResistancePhenotypesRecorded;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Helpers for the alert tests of plan S3.3, in the shared isolation context and database: a fresh QC test per test (so
 * histories never meet), lots with mean 100 times the level and SD 1 (a value reads as its z-score plus the mean), QC
 * entry through the real API, the alerts and notifications of one run, the recipients the database defines, and the
 * listener's publications. Rows accumulate across tests: every assertion is about the rows of the test's own runs.
 *
 * <p>From S3b.11 also the CRE helpers: cultures through the real result API, the alerts and notifications of one
 * result, the recipients of a restricted department, and the CRE listener's publications, always filtered by
 * {@link #CRE_ALERT_LISTENER}.
 *
 * <p>From M2.8 the queue helpers: {@link #drainEmailJobs()} and three assertions on the {@code job} table, each with one
 * meaning. From M2.10 the alert handlers enqueue every alert email as a job and the listeners send nothing: a test that
 * asserts on {@link #emails} makes one complete drain after the producer it is about has completed, and before a count
 * baseline and its final comparison checks {@link #assertNothingPending()}. Every test starts with an empty queue and
 * the queue clock at {@link JobsTestClock#FIXED}
 * ({@code DepartmentIsolationIT}); no test deletes a job row, so completed rows stay through every baseline and replay.
 * A failure of these assertions names each offending job by its id, kind and status only: never its payload, its
 * dedupe key, a notification id, a patient code or an accession number.
 */
abstract class AlertsSupport extends SamplesAndResultsApiSupport {

    static final String NOTIFICATIONS = "/api/v1/notifications";

    /** A day well inside every lot's period of use (lots start 30 days earlier). */
    static final Instant T = Instant.parse("2026-10-01T12:00:00Z");

    static final Duration WAIT = Duration.ofSeconds(60);

    static final String ALERT_LISTENER = "%QcAlertListener%";

    @Autowired
    AlertEmailProbe.RecordingEmailSender emails;

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    PlatformTransactionManager transactionManager;

    /** A QC test of a department. */
    record QcTest(UUID departmentId, String department, UUID id, String code, String name) {}

    QcTest numericTest(UUID departmentId) {
        String code = "alert" + Long.toString(System.nanoTime(), 36);
        UUID id = new SqlFixtures(jdbc).numericTest(departmentId, code, "mmol/L");
        String department = jdbc.sql("SELECT code FROM department WHERE id = :id")
                .param("id", departmentId)
                .query(String.class)
                .single();
        return new QcTest(departmentId, department, id, code, "Synthetic " + code);
    }

    /** A numeric lot of {@code level} (mean 100 x level, SD 1), in use from 30 days before {@link #T}. */
    UUID lot(QcTest test, int level) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, lot_no,
                                            target_mean, target_sd, valid_from)
                        VALUES (:id, :department, :test, 'NUMERIC', :level, :lotNo, :mean, 1, :validFrom)
                        """)
                .param("id", id)
                .param("department", test.departmentId())
                .param("test", test.id())
                .param("level", level)
                .param("lotNo", "AL-L" + level + "-" + id.toString().substring(0, 8))
                .param("mean", new BigDecimal(100 * level))
                .param("validFrom", utc(T.minusSeconds(30L * 86_400)))
                .update();
        return id;
    }

    static Map<String, Object> reading(UUID lotId, Object value) {
        Map<String, Object> reading = new LinkedHashMap<>();
        reading.put("lotId", lotId.toString());
        reading.put("value", value);
        return reading;
    }

    /** Enters a run through {@code POST /api/v1/qc/runs} as {@code username} (asserting 201); returns the run id. */
    UUID enterRun(String username, QcTest test, Instant runAt, List<Map<String, Object>> readings) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("department", test.department());
        body.put("testCode", test.code());
        body.put("runAt", runAt.toString());
        body.put("readings", readings);
        String token = tokenFor(username);
        String key = issueKeyWithToken(token, "qc_run", test.department());
        try {
            MvcResult result = postWithTokenAndKey(token, "/api/v1/qc/runs", body, key);
            assertThat(result.getResponse().getStatus())
                    .as("QC run entry: %s", result.getResponse().getContentAsString())
                    .isEqualTo(201);
            return UUID.fromString(json(result).get("id").asString());
        } finally {
            settle(token, key);
        }
    }

    // ---- what the alerts wrote ----

    /** {@code rule_code} of every alert of the run, sorted. */
    List<String> alertRules(UUID runId) {
        return jdbc.sql("SELECT rule_code FROM alert_event WHERE qc_run_id = :run ORDER BY rule_code")
                .param("run", runId)
                .query(String.class)
                .list();
    }

    /** {@code rule_code|recipient} of every notification of the run's alerts, sorted. */
    List<String> notificationsOf(UUID runId) {
        return jdbc.sql("""
                        SELECT a.rule_code || '|' || n.recipient_user_id
                          FROM notification n JOIN alert_event a ON a.id = n.alert_event_id
                         WHERE a.qc_run_id = :run
                         ORDER BY 1
                        """).param("run", runId).query(String.class).list();
    }

    long notificationCount(UUID runId) {
        return notificationsOf(runId).size();
    }

    /** The ids of every notification of the run's alerts (for {@link #assertDeferredRetriesOnly}, plan M2.10). */
    List<UUID> notificationIdsOf(UUID runId) {
        return jdbc.sql("""
                        SELECT n.id FROM notification n JOIN alert_event a ON a.id = n.alert_event_id
                         WHERE a.qc_run_id = :run
                        """).param("run", runId).query(UUID.class).list();
    }

    /** The ids of every notification of the result's alerts (for {@link #assertDeferredRetriesOnly}, plan M2.10). */
    List<UUID> resultNotificationIds(UUID resultId) {
        return jdbc.sql("""
                        SELECT n.id FROM notification n JOIN alert_event a ON a.id = n.alert_event_id
                         WHERE a.result_id = :result
                        """).param("result", resultId).query(UUID.class).list();
    }

    /**
     * The emails handed to the sender for the run's notifications: those whose idempotency key is
     * {@code alert-email/<notification id>} of one of them (plan M2.3; the key is the message's only link to its
     * notification).
     */
    List<EmailMessage> emailsOf(UUID runId, List<EmailMessage> emails) {
        List<UUID> ids = jdbc.sql("""
                        SELECT n.id FROM notification n JOIN alert_event a ON a.id = n.alert_event_id
                         WHERE a.qc_run_id = :run
                        """).param("run", runId).query(UUID.class).list();
        List<String> keys = alertEmailKeys(ids);
        return emails.stream()
                .filter(email -> keys.contains(email.idempotencyKey()))
                .toList();
    }

    /** The recipients the database defines now for the department: enabled lab heads there and enabled Directors. */
    List<UUID> expectedRecipients(UUID departmentId) {
        return jdbc.sql("""
                        SELECT DISTINCT u.id FROM app_user u
                          JOIN user_department_role g ON g.user_id = u.id
                          JOIN role r ON r.id = g.role_id
                         WHERE u.enabled
                           AND ((r.code = 'LAB_HEAD' AND g.department_id = :department) OR r.code = 'DIRECTOR')
                         ORDER BY u.id
                        """).param("department", departmentId).query(UUID.class).list();
    }

    /** {@code rule|recipient} for every rule and recipient, sorted like {@link #notificationsOf}. */
    static List<String> expected(List<String> rules, List<UUID> recipients) {
        return rules.stream()
                .flatMap(rule -> recipients.stream().map(recipient -> rule + "|" + recipient))
                .sorted()
                .toList();
    }

    // ---- the listener's publications ----

    /** Waits until every alerts-listener publication of the run's events has completed, and returns their count. */
    long awaitDeliveries(UUID runId) {
        await().atMost(WAIT)
                .until(() -> deliveries(runId, "completion_date IS NULL") == 0 && deliveries(runId, "true") > 0);
        return deliveries(runId, "true");
    }

    long deliveries(UUID runId, String condition) {
        return jdbc.sql("SELECT count(*) FROM event_publication WHERE strpos(serialized_event, :run) > 0"
                        + " AND listener_id LIKE :listener AND " + condition)
                .param("run", runId.toString())
                .param("listener", ALERT_LISTENER)
                .query(Long.class)
                .single();
    }

    /** A {@code QcRunRejectRulesAdded} for the run with a new event id. */
    static QcRunRejectRulesAdded rejection(UUID departmentId, UUID runId, QcEventOrigin origin, String... rules) {
        return new QcRunRejectRulesAdded(UuidV7.next(), departmentId, runId, List.of(rules), origin);
    }

    /** Publishes {@code event} in a committed transaction (system scope for the synchronous audit listener). */
    void publish(Object event) {
        AccessContextHolder.runInSystemScope(
                "integration-test",
                () -> new TransactionTemplate(transactionManager)
                        .executeWithoutResult(status -> events.publishEvent(event)));
    }

    /** A run of the test at {@code runAt}, written with plain SQL (no evaluation, no event). */
    UUID sqlRun(QcTest test, Instant runAt) {
        return new SqlFixtures(jdbc).qcRun(test.departmentId(), test.id(), runAt);
    }

    // ---- CRE alerts (plan S3b.11) ----

    static final UUID MICRO = SeededDepartments.MICRO_ID;
    static final String MICRO_HEAD = "micro.head";
    static final String MICRO_ENTRY = "micro.entry";

    /**
     * The CRE listener's {@code event_publication.listener_id} (Spring's default listener id: class, method and
     * parameter type). One CRE save writes two publications (this event's and {@code ResultRecorded}'s), so every CRE
     * registry helper filters by this exact id, never by event type or result id alone (acceptance row 23).
     */
    static final String CRE_ALERT_LISTENER =
            CreAlertListener.class.getName() + ".on(" + ResistancePhenotypesRecorded.class.getName() + ")";

    /** Saves a culture with {@code isolates} as {@code username} (asserting 201) and returns the result id. */
    @SafeVarargs
    final UUID enterCulture(String username, Map<String, Object>... isolates) throws Exception {
        JsonNode saved = enterResult(username, cultureBody(microAccession(username), culture("BLOOD", isolates)));
        return UUID.fromString(saved.get("id").asString());
    }

    /** {@code rule_code} of every alert of the result, sorted. */
    List<String> resultAlertRules(UUID resultId) {
        return jdbc.sql("SELECT rule_code FROM alert_event WHERE result_id = :result ORDER BY rule_code")
                .param("result", resultId)
                .query(String.class)
                .list();
    }

    /** The recipients of every notification of the result's alerts, sorted. */
    List<UUID> resultNotificationRecipients(UUID resultId) {
        return jdbc.sql("""
                        SELECT n.recipient_user_id
                          FROM notification n JOIN alert_event a ON a.id = n.alert_event_id
                         WHERE a.result_id = :result
                         ORDER BY 1
                        """).param("result", resultId).query(UUID.class).list();
    }

    /** The login names of every notification's recipient of the result's alerts. */
    List<String> resultNotifiedLogins(UUID resultId) {
        return jdbc.sql("""
                        SELECT u.username FROM notification n
                          JOIN alert_event a ON a.id = n.alert_event_id
                          JOIN app_user u ON u.id = n.recipient_user_id
                         WHERE a.result_id = :result
                        """).param("result", resultId).query(String.class).list();
    }

    /** The emails handed to the sender for the result's notifications, matched by idempotency key as in {@link #emailsOf}. */
    List<EmailMessage> resultEmails(UUID resultId, List<EmailMessage> emails) {
        List<UUID> ids =
                jdbc.sql("""
                        SELECT n.id FROM notification n JOIN alert_event a ON a.id = n.alert_event_id
                         WHERE a.result_id = :result
                        """).param("result", resultId).query(UUID.class).list();
        List<String> keys = alertEmailKeys(ids);
        return emails.stream()
                .filter(email -> keys.contains(email.idempotencyKey()))
                .toList();
    }

    /** The idempotency keys of the alert emails of these notifications, written out here, not taken from main code. */
    private static List<String> alertEmailKeys(List<UUID> notificationIds) {
        return notificationIds.stream().map(id -> "alert-email/" + id).toList();
    }

    /**
     * The recipients the database defines now for a restricted department such as Microbiology: its enabled lab heads
     * and the enabled Director accounts whose role holds {@code RESTRICTED_DEPARTMENT_ACCESS}; sorted, each once.
     */
    List<UUID> expectedRestrictedRecipients(UUID departmentId) {
        return jdbc.sql("""
                        SELECT DISTINCT u.id FROM app_user u
                          JOIN user_department_role g ON g.user_id = u.id
                          JOIN role r ON r.id = g.role_id
                         WHERE u.enabled
                           AND ((r.code = 'LAB_HEAD' AND g.department_id = :department)
                                OR (r.code = 'DIRECTOR' AND EXISTS (
                                      SELECT 1 FROM role_permission rp JOIN permission p ON p.id = rp.permission_id
                                       WHERE rp.role_id = r.id AND p.code = 'RESTRICTED_DEPARTMENT_ACCESS')))
                         ORDER BY u.id
                        """).param("department", departmentId).query(UUID.class).list();
    }

    /** Waits until every CRE-listener publication naming {@code needle} completed, and returns their count. */
    long awaitCreDeliveries(Object needle) {
        await().atMost(WAIT)
                .until(() ->
                        crePublications(needle, "completion_date IS NULL") == 0 && crePublications(needle, "true") > 0);
        return crePublications(needle, "true");
    }

    /** CRE-listener publications whose event names {@code needle} (a result or event id) and match {@code condition}. */
    long crePublications(Object needle, String condition) {
        return jdbc.sql("SELECT count(*) FROM event_publication WHERE strpos(serialized_event, :needle) > 0"
                        + " AND listener_id = :listener AND " + condition)
                .param("needle", needle.toString())
                .param("listener", CRE_ALERT_LISTENER)
                .query(Long.class)
                .single();
    }

    /** Every CRE-listener publication in the registry (all results). */
    long allCrePublications() {
        return jdbc.sql("SELECT count(*) FROM event_publication WHERE listener_id = :listener")
                .param("listener", CRE_ALERT_LISTENER)
                .query(Long.class)
                .single();
    }

    /** The status of the one CRE-listener publication naming {@code needle}. */
    String creStatus(Object needle) {
        return jdbc.sql("""
                        SELECT status FROM event_publication
                         WHERE strpos(serialized_event, :needle) > 0 AND listener_id = :listener
                        """)
                .param("needle", needle.toString())
                .param("listener", CRE_ALERT_LISTENER)
                .query(String.class)
                .single();
    }

    boolean creCompleted(Object needle) {
        return Boolean.TRUE.equals(jdbc.sql("""
                        SELECT bool_and(completion_date IS NOT NULL) FROM event_publication
                         WHERE strpos(serialized_event, :needle) > 0 AND listener_id = :listener
                        """)
                .param("needle", needle.toString())
                .param("listener", CRE_ALERT_LISTENER)
                .query(Boolean.class)
                .single());
    }

    int creAttempts(Object needle) {
        return jdbc.sql("""
                        SELECT max(completion_attempts) FROM event_publication
                         WHERE strpos(serialized_event, :needle) > 0 AND listener_id = :listener
                        """)
                .param("needle", needle.toString())
                .param("listener", CRE_ALERT_LISTENER)
                .query(Integer.class)
                .single();
    }

    /** Moves the CRE-listener publications naming {@code needle} back in time by {@code by}. */
    void ageCre(Object needle, Duration by) {
        jdbc.sql("""
                        UPDATE event_publication SET publication_date = publication_date - make_interval(secs => :seconds)
                         WHERE strpos(serialized_event, :needle) > 0 AND listener_id = :listener
                        """)
                .param("seconds", (double) by.toSeconds())
                .param("needle", needle.toString())
                .param("listener", CRE_ALERT_LISTENER)
                .update();
    }

    /** The stored CRE event naming {@code needle}, read back from its publication. */
    ResistancePhenotypesRecorded storedCreEvent(Object needle) {
        String serialized = jdbc.sql("""
                        SELECT serialized_event FROM event_publication
                         WHERE strpos(serialized_event, :needle) > 0 AND listener_id = :listener
                         ORDER BY publication_date LIMIT 1
                        """)
                .param("needle", needle.toString())
                .param("listener", CRE_ALERT_LISTENER)
                .query(String.class)
                .single();
        return jsonMapper.readValue(serialized, ResistancePhenotypesRecorded.class);
    }

    /**
     * A test-only trigger that refuses the notification of {@code recipient} for any alert on a result of
     * {@code sampleId} (a failure mid fan-out, after earlier recipients' notifications were written). Returns its
     * suffix for {@link #dropNotificationFailure}; drop it in {@code finally}.
     */
    String installNotificationFailure(UUID recipient, UUID sampleId) {
        String suffix = Long.toString(System.nanoTime(), 36);
        jdbc.sql("""
                CREATE FUNCTION cre_test_fail_%1$s() RETURNS trigger LANGUAGE plpgsql AS $$
                BEGIN
                  IF NEW.recipient_user_id = '%2$s'
                     AND NEW.alert_event_id IN (SELECT a.id FROM alert_event a JOIN result r ON r.id = a.result_id
                                                 WHERE r.sample_id = '%3$s') THEN
                    RAISE EXCEPTION 'injected notification failure (test only)';
                  END IF;
                  RETURN NEW;
                END $$
                """.formatted(suffix, recipient, sampleId)).update();
        jdbc.sql("CREATE TRIGGER cre_test_fail_%1$s BEFORE INSERT ON notification FOR EACH ROW EXECUTE FUNCTION"
                                .formatted(suffix)
                        + " cre_test_fail_" + suffix + "()")
                .update();
        return suffix;
    }

    /** Removes the trigger of {@link #installNotificationFailure}. */
    void dropNotificationFailure(String suffix) {
        jdbc.sql("DROP TRIGGER cre_test_fail_" + suffix + " ON notification").update();
        jdbc.sql("DROP FUNCTION cre_test_fail_" + suffix + "()").update();
    }

    @Autowired
    private IncompleteEventPublications incompletePublications;

    /**
     * The registry's resubmission of incomplete publications older than two minutes, as the recovery job runs it, but
     * limited to this test's CRE delivery: the publications of {@link ResistancePhenotypesRecorded} for
     * {@code resultId}. That event has one listener, {@link CreAlertListener} ({@link #CRE_ALERT_LISTENER}), so the
     * event type selects the CRE listener; other test classes' unfinished deliveries in the shared database are left
     * alone and cannot land in the caller's log or count window (S3b.11 code review, round 2). Uses
     * {@link IncompleteEventPublications#resubmitIncompletePublications(java.util.function.Predicate)} (Spring Modulith
     * 2.1), whose predicate sees each incomplete publication's event and publication date.
     */
    void resubmitCreOlderThanTwoMinutes(UUID resultId) {
        Instant cutoff = Instant.now().minus(Duration.ofMinutes(2));
        AccessContextHolder.runInSystemScope(
                "integration-test",
                () -> incompletePublications.resubmitIncompletePublications(
                        publication -> publication.getEvent() instanceof ResistancePhenotypesRecorded event
                                && event.resultId().equals(resultId)
                                && publication.getPublicationDate().isBefore(cutoff)));
    }

    /** The notifications page of {@code username} as JSON. */
    JsonNode notificationsOfUser(String username, String query) throws Exception {
        MvcResult result = getAs(username, NOTIFICATIONS + query);
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        return json(result);
    }

    // ---- the job queue (plan M2.8) ----

    /** How long after the fixed time a first failed attempt's retry is due ({@code JobRunner}'s first back-off). */
    static final Duration FIRST_RETRY_DELAY = Duration.ofSeconds(30);

    /** Every alert email job drains in batches of two, so a test with two or more recipients runs more than one batch. */
    static final int EMAIL_DRAIN_BATCH = 2;

    @Autowired
    private ApplicationContext queueContext;

    /**
     * Runs the queue until a batch claims nothing ({@code JobDrains.drainAllDue(runner, 2)}), at the queue clock's
     * current time.
     *
     * @return how many jobs were claimed in total
     */
    int drainEmailJobs() {
        return JobDrains.drainAllDue(queueContext, EMAIL_DRAIN_BATCH);
    }

    /**
     * No row at all in {@code job}. Only where nothing of the current test can have been enqueued yet: at the start of a
     * test (the state the reset leaves), and at the start of a captured-output window that opens before the test's
     * first producer.
     */
    void assertQueueEmpty() {
        List<String> rows = jobRows().stream().map(JobRow::describe).toList();
        if (!rows.isEmpty()) {
            throw new AssertionError("The job queue is not empty: " + rows);
        }
    }

    /**
     * Nothing still to do: rows in {@code DONE} are allowed (a successful job stays until the seven-day purge, so it is
     * expected after a drain); any row in {@code QUEUED} (a deferred retry included), {@code RUNNING} or {@code FAILED}
     * fails, named by its id, kind and status. After a complete drain, before a count baseline, before the final
     * comparison of a baseline, and before arming a sender failure.
     */
    void assertNothingPending() {
        List<String> pending = jobRows().stream()
                .filter(row -> !row.status().equals("DONE"))
                .map(JobRow::describe)
                .toList();
        if (!pending.isEmpty()) {
            throw new AssertionError("Jobs still pending: " + pending);
        }
    }

    /**
     * After the drain of a test whose sender was armed to fail: exactly the jobs of {@code notificationIds} are deferred
     * retries ({@code QUEUED}, {@code attempts = 1}, {@code run_after} {@link #FIRST_RETRY_DELAY} after
     * {@link JobsTestClock#FIXED}), one each; every other row is {@code DONE}; none is {@code RUNNING} or
     * {@code FAILED}. A failure names the offending jobs by id, kind and status, and the missing retries by their count
     * only.
     */
    void assertDeferredRetriesOnly(Collection<UUID> notificationIds) {
        Set<String> expected = new HashSet<>();
        notificationIds.forEach(id -> expected.add(id.toString()));
        Instant due = JobsTestClock.FIXED.plus(FIRST_RETRY_DELAY);
        Set<String> found = new HashSet<>();
        List<String> problems = new ArrayList<>();
        for (JobRow row : jobRows()) {
            switch (row.status()) {
                case "DONE" -> {}
                case "QUEUED" -> {
                    if (row.notificationId() == null || !expected.contains(row.notificationId())) {
                        problems.add(row.describe() + ": not an expected retry");
                    } else if (!found.add(row.notificationId())) {
                        problems.add(row.describe() + ": a second retry for the same notification");
                    } else if (row.attempts() != 1) {
                        problems.add(row.describe() + ": attempts is not 1");
                    } else if (!due.equals(row.runAfter())) {
                        problems.add(row.describe() + ": not due 30 seconds after the fixed time");
                    }
                }
                default -> problems.add(row.describe());
            }
        }
        long missing = expected.stream().filter(id -> !found.contains(id)).count();
        if (missing > 0) {
            problems.add(missing + " expected deferred retr" + (missing == 1 ? "y" : "ies") + " missing");
        }
        if (!problems.isEmpty()) {
            throw new AssertionError("Not only the expected deferred retries: " + problems);
        }
    }

    /**
     * One row of {@code job}, read for the assertions. {@link #toString()} is {@link #describe()}, so that no tool that
     * prints a row (a debugger, an assertion library) shows more than the id, the kind and the status.
     */
    private record JobRow(UUID id, String kind, String status, int attempts, Instant runAfter, String notificationId) {

        String describe() {
            return "job " + id + " (" + kind + ") " + status;
        }

        @Override
        public String toString() {
            return describe();
        }
    }

    private List<JobRow> jobRows() {
        return jdbc.sql("""
                        SELECT id, kind, status, attempts, run_after, payload ->> 'notificationId' AS notification_id
                          FROM job ORDER BY id
                        """)
                .query((rows, n) -> new JobRow(
                        rows.getObject("id", UUID.class),
                        rows.getString("kind"),
                        rows.getString("status"),
                        rows.getInt("attempts"),
                        rows.getObject("run_after", OffsetDateTime.class).toInstant(),
                        rows.getString("notification_id")))
                .list();
    }
}

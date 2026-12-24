package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.email.EmailMessage;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.jobs.internal.JobDrains;
import gy.gov.moh.nphrl.labplatform.jobs.internal.JobPurges;
import gy.gov.moh.nphrl.labplatform.qc.QcEventOrigin;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import gy.gov.moh.nphrl.labplatform.results.ResistancePhenotypesRecorded;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import tools.jackson.databind.JsonNode;

/**
 * The cutover (main-application plan M2.10): the alert handlers enqueue one {@code alert-email} job per notification
 * they create, in the notifications' own transaction, and nothing is sent until the queue runs. In the shared isolation
 * context (M2.8: every test starts with an empty queue and the queue clock at its fixed instant), through the real QC
 * and result entry APIs, the production listeners and the real job runner.
 *
 * <ul>
 *   <li>one job per notification, with the event's department, the notification's recipient and the producer's
 *       texts, and nothing sent before the queue runs;
 *   <li>a rolled-back handler leaves no job; a replayed event adds no second job, also after the earlier jobs were
 *       purged: what prevents a second email is the notification's unique key, which is never purged, not the job's
 *       dedupe key, which protects only while the earlier job is still in the table (review of unit M2-U3);
 *   <li>no payload or dedupe key holds a patient code, an accession number (nor anything of their shape), a facility,
 *       an organism or a login;
 *   <li>stored history raises nothing and enqueues nothing (S3.3, S3b.8; the synthetic seed itself is
 *       {@code EarlyCaseSeedIT}'s, which finds the {@code job} table empty after a full seed);
 *   <li>more jobs than one batch, one send failing: every email is attempted once, the others are sent, only the failed
 *       one waits as a retry (each email is its own job, so one failing send does not stop the others);
 *   <li>completed rows stay through a baseline and a replay, which adds and deletes no job.
 * </ul>
 *
 * <p>No assertion message here names a payload, a dedupe key, a login or a patient value: rows are shown by id, kind and
 * status only, and the scans assert booleans.
 */
class AlertEmailEnqueueIT extends AlertsSupport {

    static final String KIND = "alert-email";

    /**
     * The patient-code shape for the payload scan: {@code P}, a hyphen or {@code %2D}, six letters or digits, in either
     * case (the log scrubber's shape, Amendment 13, without the colour sequences it also allows inside, which a stored
     * payload does not hold).
     */
    static final Pattern PATIENT_CODE_SHAPE = Pattern.compile("(?i)p(-|%2d)[a-z0-9]{6}");

    /** The accession-number shape for the payload scan: {@code NPHRL}, six digits, four digits, as the scrubber's. */
    static final Pattern ACCESSION_SHAPE = Pattern.compile("(?i)nphrl(-|%2d)[0-9]{6}(-|%2d)[0-9]{4}");

    @Autowired
    private QcAlertHandler qcAlerts;

    @Autowired
    private CreAlertHandler creAlerts;

    @Autowired
    private ApplicationContext context;

    @AfterEach
    void disarm() {
        emails.reset();
    }

    // ---- one job per notification ----

    @Test
    void anEnteredRejectionEnqueuesOneJobPerNotificationAndSendsNothingUntilTheQueueRuns() throws Exception {
        QcTest test = numericTest(HAEM_CHEM);
        UUID level1 = lot(test, 1);
        UUID level2 = lot(test, 2);

        UUID run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 103.5), reading(level2, 196.5)));
        assertThat(awaitDeliveries(run)).isOne();

        assertThat(emailsOf(run, emails.attempted()))
                .as("nothing is sent by the listener or inside the handler's scope")
                .isEmpty();
        List<UUID> notifications = notificationIdsOf(run);
        assertThat(notifications)
                .as("1-3s and R-4s, to every recipient")
                .hasSize(2 * expectedRecipients(HAEM_CHEM).size());
        String departmentName = jdbc.sql("SELECT name FROM department WHERE id = :id")
                .param("id", HAEM_CHEM)
                .query(String.class)
                .single();
        List<JobRow> jobs = jobRows();
        assertThat(jobs).as("one job per notification, and no other").hasSameSizeAs(notifications);
        for (UUID notification : notifications) {
            JobRow job = jobOf(jobs, notification);
            assertThat(job.kind()).isEqualTo(KIND);
            assertThat(job.departmentId()).as("the event's department").isEqualTo(HAEM_CHEM);
            assertThat(job.dedupeKey()).isEqualTo("alert-email/" + notification);
            assertThat(job.status()).isEqualTo("QUEUED");
            assertThat(job.attempts()).isZero();
            UUID recipient = recipientOf(notification);
            assertThat(job.recipientUserId())
                    .as("the notification's own recipient")
                    .isEqualTo(recipient.toString());
            assertThat(job.recipientRole()).isEqualTo(recipient.equals(userId(DIRECTOR)) ? "Director" : "Lab head");
            assertThat(job.subject()).startsWith("QC run rejected: " + test.name() + " (");
            assertThat(job.body())
                    .startsWith(departmentName + ": the " + test.name() + " QC run of ")
                    .contains("(Guyana time) broke the reject rule");
        }

        drainEmailJobs();
        assertNothingPending();
        assertThat(emailsOf(run, emails.sent()))
                .as("one email per notification, with the payload's texts")
                .hasSameSizeAs(notifications);
        for (EmailMessage sent : emailsOf(run, emails.sent())) {
            JobRow job = jobOf(jobs, UUID.fromString(sent.idempotencyKey().substring("alert-email/".length())));
            assertThat(sent.subject()).isEqualTo(job.subject());
            assertThat(sent.body()).isEqualTo(job.body());
            assertThat(sent.recipientRole()).isEqualTo(job.recipientRole());
        }
    }

    // ---- rolled back, replayed ----

    @Test
    void aRolledBackHandlerLeavesNoJob() throws Exception {
        List<UUID> to = expectedRestrictedRecipients(MICRO);
        assertThat(to)
                .as("the failure comes after at least one written notification")
                .hasSizeGreaterThanOrEqualTo(2);
        Map<String, Object> sample = sampleBody("micro");
        sample.put("facilityCode", "NARH");
        JsonNode registered = registerSample(MICRO_ENTRY, sample);
        UUID sampleId = UUID.fromString(registered.get("id").asString());
        String suffix = installNotificationFailure(to.getLast(), sampleId);
        UUID result;
        try {
            JsonNode saved = enterResult(
                    MICRO_ENTRY,
                    cultureBody(
                            registered.get("accessionNo").asString(),
                            culture("BLOOD", isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")))));
            result = UUID.fromString(saved.get("id").asString());
            await().atMost(WAIT).until(() -> "FAILED".equals(creStatus(result)));
        } finally {
            dropNotificationFailure(suffix);
        }

        assertThat(resultNotificationRecipients(result))
                .as("the fan-out rolled back")
                .isEmpty();
        assertQueueEmpty();
        assertThat(drainEmailJobs()).isZero();
        assertThat(resultEmails(result, emails.attempted())).isEmpty();
    }

    @Test
    void aReplayedEventAddsNoSecondJob() {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = sqlRun(test, T);
        QcRunRejectRulesAdded event = rejection(HAEM_CHEM, run, QcEventOrigin.ENTRY, "1-3s");
        publish(event);
        assertThat(awaitDeliveries(run)).isOne();
        Set<UUID> before = jobIds();
        assertThat(before).hasSameSizeAs(notificationIdsOf(run));

        publish(event);
        assertThat(awaitDeliveries(run))
                .as("the republished event was delivered")
                .isEqualTo(2);
        List<AlertEmail> direct = AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM, QcAlertListener.SCOPE_REASON, QcAlertHandler.TASK_PERMISSIONS, () -> qcAlerts.raise(event));

        assertThat(direct).as("a direct replay creates nothing").isEmpty();
        assertThat(jobIds()).as("the same jobs, none added").isEqualTo(before);
    }

    /**
     * The dedupe key deduplicates only against jobs still in the table (unit M2-U3: the daily purge removes a done job
     * after 7 days). An alert email is still never enqueued twice, at any age, because the producer enqueues only for a
     * notification it has just created, and the notification's unique key is never purged. Here the event's jobs are
     * sent and purged by the real purge, with the queue clock moved past the keeping time; then the event is delivered
     * again and replayed directly: no job is added and nothing more is sent.
     */
    @Test
    void aReplayAfterTheEarlierJobsWerePurgedAddsNoJob() {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = sqlRun(test, T);
        QcRunRejectRulesAdded event = rejection(HAEM_CHEM, run, QcEventOrigin.ENTRY, "1-3s");
        publish(event);
        assertThat(awaitDeliveries(run)).isOne();
        List<UUID> notifications = notificationIdsOf(run);
        assertThat(jobIds()).hasSameSizeAs(notifications);
        drainEmailJobs();
        assertNothingPending();
        int sent = emailsOf(run, emails.sent()).size();
        assertThat(sent).as("one email per notification").isEqualTo(notifications.size());

        jobsClock.advance(Duration.ofDays(8));
        assertThat(JobPurges.purgeNow(context))
                .as("the purge removed the done jobs")
                .isEqualTo(notifications.size());
        assertThat(jobIds()).as("no earlier job is left to deduplicate against").isEmpty();

        publish(event);
        assertThat(awaitDeliveries(run))
                .as("the republished event was delivered")
                .isEqualTo(2);
        List<AlertEmail> direct = AccessContextHolder.callInDepartmentTask(
                HAEM_CHEM, QcAlertListener.SCOPE_REASON, QcAlertHandler.TASK_PERMISSIONS, () -> qcAlerts.raise(event));

        assertThat(direct).as("a direct replay creates nothing").isEmpty();
        assertThat(jobIds()).as("no job added after the purge").isEmpty();
        assertThat(drainEmailJobs()).isZero();
        assertThat(emailsOf(run, emails.sent())).as("nothing more sent").hasSize(sent);
    }

    // ---- what a payload may hold (D194) ----

    @Test
    void noPayloadOrDedupeKeyHoldsAPatientCodeAnAccessionNumberAFacilityAnOrganismOrALogin() throws Exception {
        Map<String, Object> sample = sampleBody("micro");
        sample.put("facilityCode", "NARH");
        String patientCode = (String) sample.get("patientCode");
        JsonNode registered = registerSample(MICRO_ENTRY, sample);
        String accession = registered.get("accessionNo").asString();
        String facilityName = jdbc.sql("SELECT name FROM facility WHERE code = 'NARH'")
                .query(String.class)
                .single();
        Map<String, Object> culture = culture("BLOOD", isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")));
        UUID result = UUID.fromString(enterResult(MICRO_ENTRY, cultureBody(accession, culture))
                .get("id")
                .asString());
        awaitCreDeliveries(result);
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(lot(test, 1), 104)));
        awaitDeliveries(run);

        // The role is checked on its own: "Director" is both a role name and the Director's login.
        assertThat(jdbc.sql("SELECT DISTINCT payload ->> 'recipientRole' FROM job")
                        .query(String.class)
                        .list())
                .isSubsetOf("Lab head", "Director");
        List<String> stored = jdbc.sql(
                        "SELECT (payload - 'recipientRole')::text || ' ' || coalesce(dedupe_key, '') FROM job")
                .query(String.class)
                .list();
        assertThat(stored)
                .as("the CRE and the QC jobs")
                .hasSize(resultNotificationIds(result).size()
                        + notificationIdsOf(run).size());
        List<String> logins = new ArrayList<>(SEEDED_USERS);
        logins.add(MICRO_HEAD);
        logins.add(MICRO_ENTRY);
        for (String text : stored) {
            // Booleans, so that a failure message never repeats a stored value.
            assertThat(PATIENT_CODE_SHAPE.matcher(text).find())
                    .as("a patient-code shape")
                    .isFalse();
            assertThat(ACCESSION_SHAPE.matcher(text).find())
                    .as("an accession-number shape")
                    .isFalse();
            assertThat(text.contains(patientCode)).as("the patient code").isFalse();
            assertThat(text.contains(accession)).as("the accession number").isFalse();
            assertThat(text.contains("NARH")).as("the facility code").isFalse();
            assertThat(text.toLowerCase().contains(facilityName.toLowerCase()))
                    .as("the facility name")
                    .isFalse();
            assertThat(text.toLowerCase().contains("klebsiella"))
                    .as("the organism")
                    .isFalse();
            assertThat(text.contains("BLOOD")).as("the specimen").isFalse();
            for (String login : logins) {
                assertThat(text.toLowerCase().contains(login.toLowerCase()))
                        .as("a login")
                        .isFalse();
            }
        }
    }

    // ---- stored history ----

    /**
     * S3.3 and S3b.8 stand: findings in stored history (origin {@code BACKFILL}, as the QC backfill publishes them for
     * seeded runs) are delivered and raise no alert and no job. Seeded cultures never publish
     * {@code ResistancePhenotypesRecorded} at all (architecture test), and a full synthetic seed leaves the {@code job}
     * table empty ({@code EarlyCaseSeedIT}, in a seeded database of its own; this shared context is not seeded).
     */
    @Test
    void storedHistoryRaisesNoAlertAndEnqueuesNoJob() {
        QcTest test = numericTest(HAEM_CHEM);
        UUID run = sqlRun(test, T);

        publish(rejection(HAEM_CHEM, run, QcEventOrigin.BACKFILL, "1-3s"));

        assertThat(awaitDeliveries(run)).as("delivered").isOne();
        assertThat(alertRules(run)).isEmpty();
        assertQueueEmpty();
    }

    // ---- more jobs than one batch, with a failed send ----

    @Test
    void moreJobsThanOneBatchWithOneFailedSendAttemptEachOnceAndDeferOnlyTheFailedOne() throws Exception {
        String thirdRecipient = testUser("haemchem.head", Map.of(HAEM_CHEM, List.of("LAB_HEAD")));
        try {
            assertNothingPending();
            AtomicReference<String> failingKey = new AtomicReference<>("none yet");
            emails.failWhen(email -> email.idempotencyKey().equals(failingKey.get()));
            QcTest test = numericTest(HAEM_CHEM);
            UUID run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(lot(test, 1), 104)));
            assertThat(awaitDeliveries(run)).isOne();
            List<UUID> notifications = notificationIdsOf(run);
            assertThat(notifications)
                    .as("lab heads and the Director: more jobs than a batch of one")
                    .hasSizeGreaterThanOrEqualTo(3);
            UUID failing = notificationOf(run, userId(thirdRecipient));
            failingKey.set("alert-email/" + failing);

            assertThat(JobDrains.drainAllDue(context, 1))
                    .as("every job claimed once")
                    .isEqualTo(notifications.size());

            assertAttemptedOnceEach(run, notifications);
            assertThat(emailsOf(run, emails.sent()))
                    .extracting(EmailMessage::idempotencyKey)
                    .as("every email but the failed one was sent")
                    .containsExactlyInAnyOrderElementsOf(notifications.stream()
                            .filter(id -> !id.equals(failing))
                            .map(id -> "alert-email/" + id)
                            .toList());
            assertDeferredRetriesOnly(List.of(failing));

            assertThat(JobDrains.drainAllDue(context, 1))
                    .as("a second complete drain")
                    .isZero();
            assertAttemptedOnceEach(run, notifications);
            assertDeferredRetriesOnly(List.of(failing));
        } finally {
            jdbc.sql("UPDATE app_user SET enabled = false WHERE username = :username")
                    .param("username", thirdRecipient)
                    .update();
            identityLookup.evictAll();
        }
    }

    // ---- completed rows through a baseline and a replay (regression) ----

    @Test
    void completedRowsStayThroughABaselineAndAReplayWhichAddsAndDeletesNoJob() throws Exception {
        UUID result = enterCulture(MICRO_ENTRY, isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")));
        assertThat(awaitCreDeliveries(result)).isOne();
        drainEmailJobs();
        assertNothingPending();
        Set<UUID> done = doneJobIds();
        assertThat(done).as("exactly one DONE row per recipient").hasSameSizeAs(resultNotificationIds(result));
        assertThat(done).hasSameSizeAs(expectedRestrictedRecipients(MICRO));
        int attempted = emails.attempted().size();

        // The same event replayed, as CreAlertsIT does. The registry's resubmission finds nothing to do here: the
        // publication is already completed, so it resubmits nothing (as at CreAlertsIT's "a further resubmission finds
        // nothing"). The real replays are the republish (a second delivery through the listener) and the direct call.
        ResistancePhenotypesRecorded event = storedCreEvent(result);
        ageCre(result, Duration.ofMinutes(3));
        resubmitCreOlderThanTwoMinutes(result);
        publish(event);
        assertThat(awaitCreDeliveries(result)).isEqualTo(2);
        List<AlertEmail> direct = AccessContextHolder.callInDepartmentTask(
                MICRO, CreAlertListener.SCOPE_REASON, CreAlertHandler.TASK_PERMISSIONS, () -> creAlerts.raise(event));
        assertThat(direct).as("a direct replay creates nothing").isEmpty();

        drainEmailJobs();
        assertNothingPending();
        assertThat(emails.attempted()).as("nothing more attempted").hasSize(attempted);
        assertThat(doneJobIds()).as("the same DONE rows, none added or deleted").isEqualTo(done);
        assertThat(jobIds()).isEqualTo(done);
    }

    // ---- helpers ----

    /**
     * One row of {@code job} with its payload's fields. {@link #toString()} shows the id, the kind and the status only,
     * so no assertion message shows a payload or a dedupe key.
     */
    record JobRow(
            UUID id,
            UUID departmentId,
            String kind,
            String dedupeKey,
            String status,
            int attempts,
            String notificationId,
            String recipientUserId,
            String recipientRole,
            String subject,
            String body) {

        @Override
        public String toString() {
            return "job " + id + " (" + kind + ") " + status;
        }
    }

    private List<JobRow> jobRows() {
        return jdbc.sql("""
                        SELECT id, department_id, kind, dedupe_key, status, attempts,
                               payload ->> 'notificationId' AS notification_id,
                               payload ->> 'recipientUserId' AS recipient_user_id,
                               payload ->> 'recipientRole' AS recipient_role,
                               payload ->> 'subject' AS subject,
                               payload ->> 'body' AS body
                          FROM job ORDER BY id
                        """)
                .query((rows, n) -> new JobRow(
                        rows.getObject("id", UUID.class),
                        rows.getObject("department_id", UUID.class),
                        rows.getString("kind"),
                        rows.getString("dedupe_key"),
                        rows.getString("status"),
                        rows.getInt("attempts"),
                        rows.getString("notification_id"),
                        rows.getString("recipient_user_id"),
                        rows.getString("recipient_role"),
                        rows.getString("subject"),
                        rows.getString("body")))
                .list();
    }

    /** The one job of {@code notification}; fails (naming no id) if there is none or more than one. */
    private static JobRow jobOf(List<JobRow> jobs, UUID notification) {
        List<JobRow> found = jobs.stream()
                .filter(job -> notification.toString().equals(job.notificationId()))
                .toList();
        assertThat(found).as("exactly one job for a notification").hasSize(1);
        return found.getFirst();
    }

    private Set<UUID> jobIds() {
        return new HashSet<>(jdbc.sql("SELECT id FROM job").query(UUID.class).list());
    }

    private Set<UUID> doneJobIds() {
        return new HashSet<>(jdbc.sql("SELECT id FROM job WHERE status = 'DONE'")
                .query(UUID.class)
                .list());
    }

    private UUID recipientOf(UUID notification) {
        return jdbc.sql("SELECT recipient_user_id FROM notification WHERE id = :id")
                .param("id", notification)
                .query(UUID.class)
                .single();
    }

    /** The notification of the run's alert for {@code recipient}. */
    private UUID notificationOf(UUID run, UUID recipient) {
        return jdbc.sql("""
                        SELECT n.id FROM notification n JOIN alert_event a ON a.id = n.alert_event_id
                         WHERE a.qc_run_id = :run AND n.recipient_user_id = :recipient
                        """)
                .param("run", run)
                .param("recipient", recipient)
                .query(UUID.class)
                .single();
    }

    /** Each notification's email was handed to the sender exactly once (by its key). */
    private void assertAttemptedOnceEach(UUID run, List<UUID> notifications) {
        List<String> keys = emailsOf(run, emails.attempted()).stream()
                .map(EmailMessage::idempotencyKey)
                .toList();
        for (UUID notification : notifications) {
            assertThat(keys.stream().filter(key -> key.equals("alert-email/" + notification)))
                    .as("attempted exactly once")
                    .hasSize(1);
        }
        assertThat(keys).hasSameSizeAs(notifications);
    }
}

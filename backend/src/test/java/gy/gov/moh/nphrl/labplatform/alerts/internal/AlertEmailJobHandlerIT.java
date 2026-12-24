package gy.gov.moh.nphrl.labplatform.alerts.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import gy.gov.moh.nphrl.labplatform.LoggingPins;
import gy.gov.moh.nphrl.labplatform.email.EmailMessage;
import gy.gov.moh.nphrl.labplatform.email.EmailSender;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.AlertRecipients;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobHandler;
import gy.gov.moh.nphrl.labplatform.jobs.JobQueue;
import gy.gov.moh.nphrl.labplatform.jobs.internal.JobRunnerWithHandlers;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import gy.gov.moh.nphrl.labplatform.shared.logging.IdentifierScrubber;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.logging.LogLevel;
import org.springframework.boot.logging.LoggingSystem;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.NoTransactionException;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.interceptor.MatchAlwaysTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The alert email dispatcher (main-application plan M2.9, with Amendments 9, 11 and 15): {@link AlertEmailJobHandler}
 * run by the real job runner, in the shared isolation context and database, so the isolation of M2.8 applies (every
 * test starts with an empty queue and the queue clock at its fixed instant).
 *
 * <p><b>How the jobs are made.</b> Each test writes its alert and one notification per current recipient (the real
 * {@code AlertRecipients} lookup) by plain SQL, with the subject, body and role {@link AlertMessages} builds, as the
 * producers write them, but without their jobs (from M2.10 {@link QcAlertHandler#raise} and
 * {@link CreAlertHandler#raise} enqueue one per notification, and a job of the test with the same dedupe key would
 * then not be added). It enqueues only the {@code alert-email} jobs its case is about, inside a department task scope of
 * the job's department and a transaction, as a producer does; then it drains with {@link #drainEmailJobs()}.
 *
 * <p><b>The sender.</b> The context's {@code EmailSender} is {@code AlertEmailProbe}'s recording sender (passing every
 * email on to the logging adapter). Two tests arm its {@code failWhen} predicate, which it evaluates inside the
 * handler's call: one only to look at the access scope the handler runs in (it never fails), one to throw an exception
 * whose message must never reach the log. Every test disarms it afterwards.
 *
 * <p>Fixture users are synthetic role logins; lab heads made for a test are disabled when it ends, so later tests of
 * the shared database see the seeded recipients only. No assertion message here names a login, a payload or a value of
 * the captured log.
 */
@ExtendWith(OutputCaptureExtension.class)
class AlertEmailJobHandlerIT extends AlertsSupport {

    static final String KIND = "alert-email";

    /** Synthetic, shaped like a patient code: must never reach the log. */
    static final String LEAKED_PATIENT_CODE = "P-4H8T2W";

    /** Synthetic, shaped like an accession number: must never reach the log. */
    static final String LEAKED_ACCESSION = "NPHRL-261211-0913";

    /**
     * A free-text marker: must never reach the log. It has no identifier shape, so a log scrubber leaves it as it is
     * and its absence keeps its meaning on a branch with the log-safety units.
     */
    static final String LEAKED_MARKER = "typed-at-the-bench marker of the alert email job test";

    /** A CRE event's entry time (any time; only the body's text depends on it). */
    static final Instant CRE_ENTERED_AT = Instant.parse("2026-11-22T14:15:00Z");

    /** The reason of the department task scope in which the tests enqueue, as a producer would. */
    static final String PRODUCER_SCOPE = "alert-email-producer-test";

    @Autowired
    private JobQueue queue;

    @Autowired
    private AlertEmailJobHandler handler;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private AlertRecipients alertRecipients;

    @Autowired
    private ApplicationContext context;

    @AfterEach
    void disarmTheSender() {
        emails.reset();
    }

    // ---- a valid job ----

    @Test
    void aValidJobSendsOneEmailWithTheNotificationsTextAndKey() {
        List<AlertEmail> raised = qcAlertWithoutJobs(HAEM_CHEM);
        AlertEmail raisedForHead = raisedFor(raised, HAEM_CHEM_HEAD);
        AlertEmailPayload payload = payloadOf(raisedForHead, HAEM_CHEM_HEAD);
        UUID job = enqueue(HAEM_CHEM, payload);
        assertThat(attempted(payload)).as("nothing is sent before the job runs").isEmpty();

        assertThat(drainEmailJobs()).isOne();

        EmailMessage expected = new EmailMessage(
                "alert-email/" + raisedForHead.notificationId(),
                raisedForHead.subject(),
                raisedForHead.body(),
                "Lab head");
        assertThat(attempted(payload)).containsExactly(expected);
        assertThat(sent(payload)).containsExactly(expected);
        assertThat(expected.subject()).startsWith("QC run rejected: ").endsWith(" (1-3s)");
        assertThat(state(job)).as("done, with no outcome code").isEqualTo(JobState.done());
        assertNothingPending();
    }

    // ---- the notification's department ----

    @Test
    void aJobWhoseDepartmentDiffersFromItsNotificationsSendsNothing() {
        AlertEmailPayload haemChemHead =
                payloadOf(raisedFor(qcAlertWithoutJobs(HAEM_CHEM), HAEM_CHEM_HEAD), HAEM_CHEM_HEAD);
        UUID foreign = enqueue(SEROLOGY, haemChemHead);
        AlertEmailPayload unknown = new AlertEmailPayload(
                UuidV7.next(),
                haemChemHead.recipientUserId(),
                haemChemHead.recipientRole(),
                haemChemHead.subject(),
                haemChemHead.body());
        UUID missing = enqueue(HAEM_CHEM, unknown);

        assertThat(drainEmailJobs()).isEqualTo(2);

        assertThat(attempted(haemChemHead)).isEmpty();
        assertThat(attempted(unknown)).isEmpty();
        assertSkippedAndNeverRetried(Map.of(
                foreign, AlertEmailJobHandler.NOTIFICATION_NOT_IN_DEPARTMENT,
                missing, AlertEmailJobHandler.NOTIFICATION_NOT_IN_DEPARTMENT));
        // The stored names as the plan gives them, literally (a renamed constant fails here, not only in the code).
        assertThat(storedKindAndOutcome(foreign)).isEqualTo("alert-email NOTIFICATION_NOT_IN_DEPARTMENT");
    }

    /**
     * Department isolation (plan §2.6 item 6): a job of one department cannot cause a send for a notification of
     * another, in each of the six directions between Haem/Chem, Serology and Microbiology. Every notification is the
     * Director's, who is a recipient in all three departments, so the recipient recheck would pass: only the
     * notification's department stops the send.
     */
    @Test
    void aJobOfOneDepartmentCannotCauseASendForANotificationOfAnother() {
        Map<UUID, AlertEmailPayload> directorsNotifications = new LinkedHashMap<>();
        directorsNotifications.put(HAEM_CHEM, payloadOf(raisedFor(qcAlertWithoutJobs(HAEM_CHEM), DIRECTOR), DIRECTOR));
        directorsNotifications.put(SEROLOGY, payloadOf(raisedFor(qcAlertWithoutJobs(SEROLOGY), DIRECTOR), DIRECTOR));
        directorsNotifications.put(MICRO, payloadOf(raisedFor(creAlertWithoutJobs(), DIRECTOR), DIRECTOR));
        Map<UUID, String> jobs = new LinkedHashMap<>();
        directorsNotifications.forEach((notificationDepartment, payload) -> {
            for (UUID jobDepartment : directorsNotifications.keySet()) {
                if (!jobDepartment.equals(notificationDepartment)) {
                    jobs.put(enqueue(jobDepartment, payload), AlertEmailJobHandler.NOTIFICATION_NOT_IN_DEPARTMENT);
                }
            }
        });
        assertThat(jobs).hasSize(6);

        assertThat(drainEmailJobs()).isEqualTo(6);

        directorsNotifications
                .values()
                .forEach(payload -> assertThat(attempted(payload))
                        .as("no email for a notification of another department")
                        .isEmpty());
        assertSkippedAndNeverRetried(jobs);
    }

    // ---- the recipient, rechecked ----

    /**
     * Microbiology is restricted (S3b.1): the Director, whose role holds {@code RESTRICTED_DEPARTMENT_ACCESS}, is a
     * recipient there; the Admin is not. A Microbiology notification addressed to the Admin is written directly (the
     * alert handlers never write one), so that the payload names the notification's own recipient and only the
     * recheck of the recipient can stop the send.
     */
    @Test
    void aMicrobiologyJobForTheDirectorSendsAndOneNamingTheAdminSendsNothing() {
        List<AlertEmail> raised = creAlertWithoutJobs();
        AlertEmailPayload director = payloadOf(raisedFor(raised, DIRECTOR), DIRECTOR);
        AlertEmail forHead = raisedFor(raised, MICRO_HEAD);
        UUID adminNotification = notificationBeside(forHead.notificationId(), userId(ADMIN));
        AlertEmailPayload admin = new AlertEmailPayload(
                adminNotification, userId(ADMIN), AlertMessages.roleName("ADMIN"), forHead.subject(), forHead.body());
        UUID directorJob = enqueue(MICRO, director);
        UUID adminJob = enqueue(MICRO, admin);

        assertThat(drainEmailJobs()).isEqualTo(2);

        assertThat(sent(director)).extracting(EmailMessage::recipientRole).containsExactly("Director");
        assertThat(sent(director))
                .extracting(EmailMessage::subject)
                .containsExactly("CRE detected in a culture: Microbiology");
        assertThat(state(directorJob)).isEqualTo(JobState.done());
        assertThat(attempted(admin))
                .as("the Admin is no recipient of a restricted department")
                .isEmpty();
        assertSkippedAndNeverRetried(Map.of(adminJob, AlertEmailJobHandler.RECIPIENT_NO_LONGER_ELIGIBLE));
        assertThat(storedKindAndOutcome(adminJob)).isEqualTo("alert-email RECIPIENT_NO_LONGER_ELIGIBLE");
    }

    /**
     * The effective-permission rule, not the role name: {@code RESTRICTED_DEPARTMENT_ACCESS} is taken from the Director
     * role after the Microbiology job was enqueued and before it runs, so that job sends nothing, while the Director's
     * Haem/Chem job in the same drain is still sent. The permission is given back in {@code finally}.
     */
    @Test
    void theDirectorsMicrobiologyJobSendsNothingOnceRestrictedAccessIsRemovedBeforeDispatch() {
        AlertEmailPayload micro = payloadOf(raisedFor(creAlertWithoutJobs(), DIRECTOR), DIRECTOR);
        AlertEmailPayload haemChem = payloadOf(raisedFor(qcAlertWithoutJobs(HAEM_CHEM), DIRECTOR), DIRECTOR);
        UUID microJob = enqueue(MICRO, micro);
        UUID haemChemJob = enqueue(HAEM_CHEM, haemChem);
        String revoke = """
                DELETE FROM role_permission
                 WHERE role_id = (SELECT id FROM role WHERE code = 'DIRECTOR')
                   AND permission_id = (SELECT id FROM permission WHERE code = 'RESTRICTED_DEPARTMENT_ACCESS')
                """;
        String restore = """
                INSERT INTO role_permission (role_id, permission_id)
                SELECT r.id, p.id FROM role r, permission p
                 WHERE r.code = 'DIRECTOR' AND p.code = 'RESTRICTED_DEPARTMENT_ACCESS'
                ON CONFLICT DO NOTHING
                """;
        try {
            assertThat(jdbc.sql(revoke).update()).isOne();
            identityLookup.evictAll();

            assertThat(drainEmailJobs()).isEqualTo(2);
        } finally {
            jdbc.sql(restore).update();
            identityLookup.evictAll();
        }

        assertThat(attempted(micro)).isEmpty();
        assertThat(sent(haemChem)).extracting(EmailMessage::recipientRole).containsExactly("Director");
        assertThat(state(haemChemJob)).isEqualTo(JobState.done());
        assertSkippedAndNeverRetried(Map.of(microJob, AlertEmailJobHandler.RECIPIENT_NO_LONGER_ELIGIBLE));
    }

    /**
     * Early privacy review of M2.9: the email goes to the notification's own recipient only. A payload pairing the lab
     * head's notification with the Director's user id (the Director is an eligible recipient of Haem/Chem, so the
     * recheck alone would let it through) sends nothing; the Director's job for his own notification of the same alert
     * is sent in the same drain.
     */
    @Test
    void aPayloadNamingSomeoneElseThanTheNotificationsRecipientSendsNothing() {
        List<AlertEmail> raised = qcAlertWithoutJobs(HAEM_CHEM);
        AlertEmail forHead = raisedFor(raised, HAEM_CHEM_HEAD);
        AlertEmailPayload redirected = new AlertEmailPayload(
                forHead.notificationId(),
                userId(DIRECTOR),
                AlertMessages.roleName(AlertRecipients.DIRECTOR),
                forHead.subject(),
                forHead.body());
        AlertEmailPayload directorsOwn = payloadOf(raisedFor(raised, DIRECTOR), DIRECTOR);
        UUID redirectedJob = enqueue(HAEM_CHEM, redirected);
        UUID directorsJob = enqueue(HAEM_CHEM, directorsOwn);

        List<ILoggingEvent> logged =
                handlerEvents(() -> assertThat(drainEmailJobs()).isEqualTo(2));

        assertThat(logged)
                .as("a payload naming someone else is a fault: WARN, with the usual code")
                .singleElement()
                .satisfies(event -> {
                    assertThat(event.getLevel()).isEqualTo(Level.WARN);
                    assertThat(event.getFormattedMessage())
                            .isEqualTo("Alert email job ended without sending (RECIPIENT_NO_LONGER_ELIGIBLE)");
                });
        assertThat(attempted(redirected))
                .as("nothing under the head's notification's key")
                .isEmpty();
        assertThat(sent(directorsOwn))
                .as("the Director is an eligible recipient")
                .hasSize(1);
        assertThat(state(directorsJob)).isEqualTo(JobState.done());
        assertSkippedAndNeverRetried(Map.of(redirectedJob, AlertEmailJobHandler.RECIPIENT_NO_LONGER_ELIGIBLE));
    }

    @Test
    void aLabHeadDisabledBeforeDispatchGetsNothing() {
        String disabledHead = testUser("haemchem.head", Map.of(HAEM_CHEM, List.of("LAB_HEAD")));
        try {
            List<AlertEmail> raised = qcAlertWithoutJobs(HAEM_CHEM);
            AlertEmailPayload toDisabled = payloadOf(raisedFor(raised, disabledHead), disabledHead);
            AlertEmailPayload toSeededHead = payloadOf(raisedFor(raised, HAEM_CHEM_HEAD), HAEM_CHEM_HEAD);
            UUID disabledJob = enqueue(HAEM_CHEM, toDisabled);
            UUID seededJob = enqueue(HAEM_CHEM, toSeededHead);
            disable(disabledHead);

            List<ILoggingEvent> logged =
                    handlerEvents(() -> assertThat(drainEmailJobs()).isEqualTo(2));

            assertThat(logged)
                    .as("an ordinary loss of eligibility: INFO")
                    .singleElement()
                    .satisfies(event -> {
                        assertThat(event.getLevel()).isEqualTo(Level.INFO);
                        assertThat(event.getFormattedMessage())
                                .isEqualTo("Alert email job ended without sending (RECIPIENT_NO_LONGER_ELIGIBLE)");
                    });
            assertThat(attempted(toDisabled)).isEmpty();
            assertThat(sent(toSeededHead))
                    .as("the department's enabled head still gets it")
                    .hasSize(1);
            assertThat(state(seededJob)).isEqualTo(JobState.done());
            assertSkippedAndNeverRetried(Map.of(disabledJob, AlertEmailJobHandler.RECIPIENT_NO_LONGER_ELIGIBLE));
        } finally {
            disable(disabledHead);
        }
    }

    @Test
    void aLabHeadWhoseGrantIsRemovedBeforeDispatchGetsNothing() {
        String revokedHead = testUser("haemchem.head", Map.of(HAEM_CHEM, List.of("LAB_HEAD")));
        try {
            AlertEmailPayload payload = payloadOf(raisedFor(qcAlertWithoutJobs(HAEM_CHEM), revokedHead), revokedHead);
            UUID job = enqueue(HAEM_CHEM, payload);
            revoke(revokedHead, HAEM_CHEM, "LAB_HEAD");

            List<ILoggingEvent> logged =
                    handlerEvents(() -> assertThat(drainEmailJobs()).isOne());

            assertThat(logged)
                    .as("an ordinary loss of eligibility: INFO")
                    .singleElement()
                    .satisfies(event -> assertThat(event.getLevel()).isEqualTo(Level.INFO));
            assertThat(attempted(payload)).isEmpty();
            assertSkippedAndNeverRetried(Map.of(job, AlertEmailJobHandler.RECIPIENT_NO_LONGER_ELIGIBLE));
        } finally {
            disable(revokedHead);
        }
    }

    // ---- the permissions inside the handler ----

    /**
     * Read inside the handler, at the moment it hands the email to the sender: a department task scope of the job's
     * department with the reason {@code job-alert-email}, holding {@code ALERT_READ} there and nothing else, and
     * nothing in any other department.
     */
    @Test
    void insideTheHandlerAlertReadIsHeldInTheJobsDepartmentOnly() {
        AlertEmailPayload payload = payloadOf(raisedFor(qcAlertWithoutJobs(HAEM_CHEM), HAEM_CHEM_HEAD), HAEM_CHEM_HEAD);
        enqueue(HAEM_CHEM, payload);
        AtomicReference<AccessContext> seen = new AtomicReference<>();
        emails.failWhen(email -> {
            if (email.idempotencyKey().equals(keyOf(payload))) {
                seen.set(AccessContextHolder.current().orElse(null));
            }
            return false; // never fails: the predicate only looks at the scope the handler runs in
        });

        assertThat(drainEmailJobs()).isOne();

        AccessContext access = seen.get();
        assertThat(access)
                .as("the sender was called inside the handler's scope")
                .isNotNull();
        assertThat(access.scope()).isEqualTo(new ExecutionScope.DepartmentTaskScope(HAEM_CHEM, "job-alert-email"));
        assertThat(access.permissions()).containsExactly(Permission.ALERT_READ);
        assertThat(access.permissionsIn(HAEM_CHEM)).containsExactly(Permission.ALERT_READ);
        assertThat(access.departmentIds()).containsExactly(HAEM_CHEM);
        assertThat(access.allDepartments()).isFalse();
        for (Permission notHeld : List.of(Permission.RESULT_READ, Permission.QC_READ, Permission.EXPORT)) {
            assertThat(access.hasPermission(HAEM_CHEM, notHeld))
                    .as("%s", notHeld)
                    .isFalse();
            assertThat(access.hasPermission(notHeld)).as("%s anywhere", notHeld).isFalse();
        }
        for (UUID other : List.of(SEROLOGY, MICRO)) {
            assertThat(access.hasPermission(other, Permission.ALERT_READ)).isFalse();
            assertThat(access.canSeeDepartment(other)).isFalse();
        }
        assertThat(sent(payload)).hasSize(1);
        assertThat(AccessContextHolder.current())
                .as("no scope left after the drain")
                .isEmpty();
    }

    /** Called outside the runner's scope for its kind, the handler refuses before it reads or sends anything. */
    @Test
    void theHandlerRunsOnlyInItsOwnJobScopeWithAlertRead() {
        AlertEmailPayload payload = payloadOf(raisedFor(qcAlertWithoutJobs(HAEM_CHEM), HAEM_CHEM_HEAD), HAEM_CHEM_HEAD);

        assertThatThrownBy(() -> handler.handle(payload)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                        HAEM_CHEM,
                        QcAlertListener.SCOPE_REASON,
                        QcAlertHandler.TASK_PERMISSIONS,
                        () -> handler.handle(payload)))
                .as("another task's scope")
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> AccessContextHolder.runInDepartmentTask(
                        HAEM_CHEM,
                        AlertEmailJobHandler.SCOPE_REASON,
                        Set.of(Permission.QC_READ),
                        () -> handler.handle(payload)))
                .as("this kind's scope without ALERT_READ")
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(
                        () -> AccessContextHolder.runInSystemScope("integration-test", () -> handler.handle(payload)))
                .as("a system scope")
                .isInstanceOf(AccessDeniedException.class);
        try (AccessContextHolder.OpenScope user = AccessContextHolder.openUserScope(accessContextOf(HAEM_CHEM_HEAD))) {
            assertThatThrownBy(() -> handler.handle(payload)).isInstanceOf(AccessDeniedException.class);
        }
        assertThat(AccessContextHolder.current()).isEmpty();
        assertThat(attempted(payload)).isEmpty();
    }

    // ---- a failing collaborator and the log (Amendment 15, Change 3) ----

    /** The sender's failure in the log test: a class name found nowhere else, so its full name can be searched for. */
    static final class AlertEmailLeakTestException extends RuntimeException {
        AlertEmailLeakTestException(String message) {
            super(message);
        }
    }

    /**
     * The free-text marker holds no patient-code shape and no accession-number shape as the application's own log
     * scrubber reads them ({@link IdentifierScrubber#scrub} leaves it as it is), so its absence from the log keeps its
     * meaning; the two identifier-shaped values do have those shapes (the scrubber replaces them), which is why their
     * absences alone would prove nothing.
     */
    @Test
    void theFreeTextMarkerHasNoIdentifierShapeSoNoScrubberCanChangeIt() {
        assertThat(IdentifierScrubber.scrub(LEAKED_MARKER).equals(LEAKED_MARKER))
                .as("the scrubber leaves the free-text marker as it is")
                .isTrue();
        // The two identifier-shaped values do have their shapes: they stand for what a message must never carry.
        assertThat(IdentifierScrubber.scrub(LEAKED_PATIENT_CODE)).isEqualTo(IdentifierScrubber.PATIENT_CODE);
        assertThat(IdentifierScrubber.scrub(LEAKED_ACCESSION)).isEqualTo(IdentifierScrubber.ACCESSION_NUMBER);
    }

    /**
     * Amendment 15, Change 3, through a transactional boundary (early privacy review of M2.9, item 2). The recording
     * sender throws, inside the handler's call, an exception whose message holds a patient-code-shaped value, an
     * accession-shaped value and a free-text marker. Between the handler and that sender stands a test-only
     * transactional proxy: a {@link TransactionInterceptor} on the context's transaction manager (propagation
     * {@code REQUIRED}, so it joins the runner's transaction), which is the code that logs a rolled-back exception with
     * its message at TRACE. The handler is the production class, built here with the real notification repository and
     * recipient lookup and the proxied sender, and the job runs through the real {@code JobRunner} code over the
     * context's queue, mapper, transaction manager and settings ({@code JobRunnerWithHandlers}), with the root logger
     * and every parent of Spring's transaction and data loggers at TRACE.
     *
     * <p>The control proves the interceptor was on the path of the injected exception: it had opened its transaction
     * around the throwing call, the injected exception (and nothing else) left it, and it had completed its transaction
     * after that exception (rollback-only now, not before). Then: the complete captured output holds none of the three
     * values, nor the exception's full class name, nor a stack frame of this test; the job is retried as the queue's
     * rules say, with the exception's simple class name as its only code.
     *
     * <p>What keeps the values out on this base (the log-safety units, Amendment 13): the library level floor refuses the
     * interceptor's TRACE line (and every other library line below INFO) before its text is built, whatever level the
     * test raises; a line that does carry a throwable (a failed rollback's ERROR, for one; the runner's own lines carry
     * a class name as a code, never a throwable) prints its class names with {@code [message withheld]}. Without those
     * units the interceptor's TRACE line prints the exception with its message, and this test fails: seen on 14 Dec
     * 2026, in a stray run on the scratch base of unit M2-U5, which held neither unit, at the first absence it checks
     * ("the patient-code-shaped value"). The control of the floor itself, a library line that does carry a marker when
     * nothing protects it, is the logging units' ({@code UnprotectedControlIT} and the floor's own tests), not this
     * test's.
     *
     * <p>Which absence carries the proof (the marker registry's lesson, Amendment 14, correction 2): with those units,
     * their scrubber replaces a patient-code or accession shape in every line, so the absences of
     * {@link #LEAKED_PATIENT_CODE} and {@link #LEAKED_ACCESSION} would hold even if the message reached the log. The
     * free-text {@link #LEAKED_MARKER}, in the same message, has neither shape
     * ({@link #theFreeTextMarkerHasNoIdentifierShapeSoNoScrubberCanChangeIt}), so its absence is the one that shows the
     * message stayed out; the window is anchored on the runner's own line for this attempt.
     */
    @Test
    void aFailingSendBehindATransactionalProxyLeavesNothingOfItsMessageInTheLogAndIsRetriedWithACodeOnly(
            CapturedOutput output) {
        AlertEmailPayload payload = payloadOf(raisedFor(qcAlertWithoutJobs(HAEM_CHEM), HAEM_CHEM_HEAD), HAEM_CHEM_HEAD);
        UUID job = enqueue(HAEM_CHEM, payload);
        emails.failWhen(email -> {
            if (email.idempotencyKey().equals(keyOf(payload))) {
                throw new AlertEmailLeakTestException("delivery refused for " + LEAKED_PATIENT_CODE + " / "
                        + LEAKED_ACCESSION + " / " + LEAKED_MARKER + " (test only)");
            }
            return false;
        });
        InterceptorControl control = new InterceptorControl();
        AlertEmailJobHandler behindAProxy =
                new AlertEmailJobHandler(notificationRepository, alertRecipients, transactional(emails, control));
        int start = output.getAll().length();

        atTrace(() -> assertThat(JobRunnerWithHandlers.drainAllDue(
                        context, List.<JobHandler<?>>of(behindAProxy), EMAIL_DRAIN_BATCH))
                .isOne());

        // The control: the transaction interceptor really handled the injected exception.
        TransactionStatus interceptors = control.statusInside.get();
        assertThat(interceptors)
                .as("the transaction interceptor had opened its transaction around the throwing call")
                .isNotNull();
        assertThat(control.rollbackOnlyBefore.get())
                .as("not rollback-only before the throw")
                .isFalse();
        assertThat(control.passedThrough.get())
                .as("the injected exception left the interceptor")
                .isInstanceOf(AlertEmailLeakTestException.class);
        assertThat(control.rollbackOnlyAfter.get())
                .as("the interceptor completed its transaction after that exception")
                .isTrue();

        String logged = output.getAll().substring(start);
        // The window is anchored on the runner's own WARN line for this attempt (once the log protections are merged
        // no library line below INFO appears, so "something was logged" would prove nothing).
        assertThat(logged.contains("Job " + job + " (" + AlertEmailJobHandler.KIND + ") attempt 1 failed ("
                        + AlertEmailLeakTestException.class.getSimpleName() + "); retry in PT30S"))
                .as("the runner's line for this attempt is in the window")
                .isTrue();
        // Booleans, so that a failure message never repeats the captured output.
        assertThat(logged.contains(LEAKED_PATIENT_CODE))
                .as("the patient-code-shaped value")
                .isFalse();
        assertThat(logged.contains(LEAKED_ACCESSION))
                .as("the accession-shaped value")
                .isFalse();
        assertThat(logged.contains(LEAKED_MARKER)).as("the free-text marker").isFalse();
        assertThat(logged.contains(AlertEmailLeakTestException.class.getName()))
                .as("the exception's full class name")
                .isFalse();
        assertThat(logged.contains("at " + AlertEmailJobHandlerIT.class.getName()))
                .as("a stack frame of this test")
                .isFalse();

        assertThat(attempted(payload)).as("attempted once").hasSize(1);
        assertThat(sent(payload)).isEmpty();
        assertThat(state(job))
                .isEqualTo(new JobState("QUEUED", 1, AlertEmailLeakTestException.class.getSimpleName(), null));
        assertDeferredRetriesOnly(List.of(payload.notificationId()));
    }

    /**
     * {@code target} behind a test-only transactional proxy: the control's outer advice, a
     * {@link TransactionInterceptor} on the context's transaction manager with propagation {@code REQUIRED} for every
     * method, the control's inner advice, then the target.
     */
    private EmailSender transactional(EmailSender target, InterceptorControl control) {
        TransactionInterceptor transactions = new TransactionInterceptor();
        transactions.setTransactionManager(transactionManager);
        transactions.setTransactionAttributeSource(new MatchAlwaysTransactionAttributeSource());
        ProxyFactory proxy = new ProxyFactory(target);
        proxy.addAdvice(control.outside());
        proxy.addAdvice(transactions);
        proxy.addAdvice(control.inside());
        return (EmailSender) proxy.getProxy();
    }

    /** What the two control advices saw of the call through the transactional proxy. */
    static final class InterceptorControl {

        final AtomicReference<TransactionStatus> statusInside = new AtomicReference<>();
        final AtomicBoolean rollbackOnlyBefore = new AtomicBoolean();
        final AtomicReference<Throwable> passedThrough = new AtomicReference<>();
        final AtomicBoolean rollbackOnlyAfter = new AtomicBoolean();

        /**
         * Inside the interceptor: its current transaction status, which exists only while a
         * {@link TransactionInterceptor} is running the call (null otherwise).
         */
        MethodInterceptor inside() {
            return invocation -> {
                try {
                    TransactionStatus status = TransactionAspectSupport.currentTransactionStatus();
                    statusInside.set(status);
                    rollbackOnlyBefore.set(status.isRollbackOnly());
                } catch (NoTransactionException none) {
                    statusInside.set(null);
                }
                return invocation.proceed();
            };
        }

        /** Outside the interceptor: what left it, and whether it had completed its transaction after that. */
        MethodInterceptor outside() {
            return invocation -> {
                try {
                    return invocation.proceed();
                } catch (Throwable thrown) {
                    passedThrough.set(thrown);
                    TransactionStatus status = statusInside.get();
                    rollbackOnlyAfter.set(status != null && status.isRollbackOnly());
                    throw thrown;
                }
            };
        }
    }

    // ---- helpers ----

    /** Status, attempts, {@code last_error} and {@code outcome_code} of one job. */
    record JobState(String status, int attempts, String lastError, String outcomeCode) {

        static JobState done() {
            return new JobState("DONE", 1, null, null);
        }

        static JobState skipped(String code) {
            return new JobState("DONE", 1, null, code);
        }
    }

    private JobState state(UUID job) {
        return jdbc.sql("SELECT status, attempts, last_error, outcome_code FROM job WHERE id = :id")
                .param("id", job)
                .query((rows, n) -> new JobState(
                        rows.getString("status"),
                        rows.getInt("attempts"),
                        rows.getString("last_error"),
                        rows.getString("outcome_code")))
                .single();
    }

    /**
     * Skipped deliveries end; they do not retry (Amendment 9): each job is {@code DONE} with {@code attempts = 1}, no
     * {@code last_error} and its outcome code; after the queue clock has moved an hour, a second complete drain claims
     * none of them (so the handler is called for none), nothing more is handed to the sender and the rows are as they
     * were.
     */
    private void assertSkippedAndNeverRetried(Map<UUID, String> jobsAndCodes) {
        jobsAndCodes.forEach((job, code) -> assertThat(state(job)).isEqualTo(JobState.skipped(code)));
        int attemptedBefore = emails.attempted().size();

        jobsClock.advance(Duration.ofHours(1));
        assertThat(drainEmailJobs()).as("a second complete drain an hour later").isZero();

        jobsAndCodes.forEach((job, code) -> assertThat(state(job)).isEqualTo(JobState.skipped(code)));
        assertThat(emails.attempted()).hasSize(attemptedBefore);
        assertNothingPending();
    }

    /**
     * A QC alert ("1-3s") on a new run of {@code department}, written as the producer writes it but without its jobs:
     * one notification per current recipient, with the texts {@link AlertMessages} builds; its emails.
     */
    private List<AlertEmail> qcAlertWithoutJobs(UUID department) {
        QcTest test = numericTest(department);
        UUID run = sqlRun(test, T);
        UUID alert = UuidV7.next();
        jdbc.sql("""
                        INSERT INTO alert_event (id, department_id, subject_type, qc_run_id, rule_code, raised_at)
                        VALUES (:id, :department, 'QC_RUN', :run, '1-3s', now())
                        """)
                .param("id", alert)
                .param("department", department)
                .param("run", run)
                .update();
        String departmentName = departmentName(department);
        return notificationsForTheRecipients(
                department,
                alert,
                AlertMessages.qcRunEmailSubject(test.name(), "1-3s"),
                AlertMessages.qcRunEmailBody(departmentName, test.name(), "1-3s", T));
    }

    /** A CRE alert on a new Microbiology result, written as {@link #qcAlertWithoutJobs} writes one; its emails. */
    private List<AlertEmail> creAlertWithoutJobs() {
        UUID result = departmentRows(MICRO).resultId();
        UUID alert = UuidV7.next();
        jdbc.sql("""
                        INSERT INTO alert_event (id, department_id, subject_type, result_id, rule_code, raised_at)
                        VALUES (:id, :department, 'RESULT', :result, 'CRE', now())
                        """)
                .param("id", alert)
                .param("department", MICRO)
                .param("result", result)
                .update();
        String departmentName = departmentName(MICRO);
        return notificationsForTheRecipients(
                MICRO,
                alert,
                AlertMessages.creEmailSubject(departmentName),
                AlertMessages.creEmailBody(departmentName, CRE_ENTERED_AT));
    }

    /**
     * One notification of {@code alert} for each recipient the real {@code AlertRecipients} lookup gives now, by plain
     * SQL, and the email the producer would build for each. No job is enqueued: from M2.10 the producers enqueue their
     * own, so these tests write the rows themselves and enqueue only the jobs each case is about.
     */
    private List<AlertEmail> notificationsForTheRecipients(UUID department, UUID alert, String subject, String body) {
        List<AlertRecipients.Recipient> to = AccessContextHolder.callInDepartmentTask(
                department,
                PRODUCER_SCOPE,
                Set.of(Permission.ALERT_READ),
                () -> new TransactionTemplate(transactionManager)
                        .execute(status -> alertRecipients.qcAlertRecipients(department)));
        List<AlertEmail> written = new ArrayList<>();
        for (AlertRecipients.Recipient recipient : to) {
            UUID id = UuidV7.next();
            jdbc.sql("""
                            INSERT INTO notification (id, alert_event_id, recipient_user_id, department_id, created_at)
                            VALUES (:id, :alert, :recipient, :department, now())
                            """)
                    .param("id", id)
                    .param("alert", alert)
                    .param("recipient", recipient.userId())
                    .param("department", department)
                    .update();
            written.add(new AlertEmail(id, AlertMessages.roleName(recipient.roleCode()), subject, body));
        }
        return written;
    }

    private String departmentName(UUID department) {
        return jdbc.sql("SELECT name FROM department WHERE id = :id")
                .param("id", department)
                .query(String.class)
                .single();
    }

    /** The email the producer built for {@code username}'s notification. */
    private AlertEmail raisedFor(List<AlertEmail> raised, String username) {
        UUID user = userId(username);
        return raised.stream()
                .filter(email -> recipientOf(email.notificationId()).equals(user))
                .findFirst()
                .orElseThrow(() -> new AssertionError("The alert has no notification for the expected recipient."));
    }

    /** The payload a producer writes for {@code email} (M2.10): ids, and the texts built when the alert was raised. */
    private AlertEmailPayload payloadOf(AlertEmail email, String username) {
        return new AlertEmailPayload(
                email.notificationId(), userId(username), email.recipientRole(), email.subject(), email.body());
    }

    /**
     * A notification for {@code recipient} on the alert of {@code existing}, in its department, written by plain SQL
     * (as {@code RestrictedDepartmentAlertsIT} does): for a recipient the alert handlers never write one for.
     */
    private UUID notificationBeside(UUID existing, UUID recipient) {
        UUID id = UuidV7.next();
        int written = jdbc.sql("""
                        INSERT INTO notification (id, alert_event_id, recipient_user_id, department_id, created_at)
                        SELECT :id, alert_event_id, :recipient, department_id, created_at
                          FROM notification WHERE id = :existing
                        """)
                .param("id", id)
                .param("recipient", recipient)
                .param("existing", existing)
                .update();
        assertThat(written).as("the notification was written").isOne();
        return id;
    }

    private UUID recipientOf(UUID notification) {
        return jdbc.sql("SELECT recipient_user_id FROM notification WHERE id = :id")
                .param("id", notification)
                .query(UUID.class)
                .single();
    }

    /**
     * Enqueues an {@code alert-email} job in {@code department}, as a producer will (M2.10): inside a department task
     * scope of that department and a transaction, with the dedupe key {@code alert-email/<notification id>}.
     */
    private UUID enqueue(UUID department, AlertEmailPayload payload) {
        return AccessContextHolder.callInDepartmentTask(
                department,
                PRODUCER_SCOPE,
                Set.of(Permission.ALERT_READ),
                () -> new TransactionTemplate(transactionManager)
                        .execute(status -> queue.enqueue(department, KIND, payload, keyOf(payload))
                                .orElseThrow(() -> new AssertionError("The job was not added."))));
    }

    /** {@code alert-email/<notification id>}, written out here (the dedupe key, and the email's idempotency key). */
    private static String keyOf(AlertEmailPayload payload) {
        return "alert-email/" + payload.notificationId();
    }

    /** Every email handed to the sender with the payload's key (sent or failed). */
    private List<EmailMessage> attempted(AlertEmailPayload payload) {
        return emails.attempted().stream()
                .filter(email -> email.idempotencyKey().equals(keyOf(payload)))
                .toList();
    }

    /** Every email the logging sender logged with the payload's key. */
    private List<EmailMessage> sent(AlertEmailPayload payload) {
        return emails.sent().stream()
                .filter(email -> email.idempotencyKey().equals(keyOf(payload)))
                .toList();
    }

    /** The job's kind and outcome code as stored, one space between. */
    private String storedKindAndOutcome(UUID job) {
        return jdbc.sql("SELECT kind || ' ' || coalesce(outcome_code, '') FROM job WHERE id = :id")
                .param("id", job)
                .query(String.class)
                .single();
    }

    private void disable(String username) {
        jdbc.sql("UPDATE app_user SET enabled = false WHERE username = :username")
                .param("username", username)
                .update();
        identityLookup.evictAll();
    }

    /** Runs {@code work} with the root logger and every parent of Spring's transaction and data loggers at TRACE. */
    private static List<ILoggingEvent> handlerEvents(Runnable work) {
        Logger logger = (Logger) org.slf4j.LoggerFactory.getLogger(AlertEmailJobHandler.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            work.run();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
        return List.copyOf(appender.list);
    }

    private static void atTrace(Runnable work) {
        LoggingSystem loggingSystem = LoggingSystem.get(AlertEmailJobHandlerIT.class.getClassLoader());
        try (LoggingPins.Raised raised = LoggingPins.raise(
                loggingSystem,
                Map.of(
                        "org.springframework", LogLevel.TRACE,
                        "org.springframework.transaction", LogLevel.TRACE,
                        "org.springframework.transaction.interceptor", LogLevel.TRACE,
                        "org.springframework.transaction.support", LogLevel.TRACE,
                        "org.springframework.orm", LogLevel.TRACE,
                        "org.springframework.orm.jpa", LogLevel.TRACE,
                        "org.springframework.jdbc", LogLevel.TRACE,
                        "org.hibernate", LogLevel.TRACE,
                        "com.zaxxer.hikari", LogLevel.TRACE,
                        "gy.gov.moh.nphrl.labplatform", LogLevel.TRACE))) {
            raised.also(LoggingSystem.ROOT_LOGGER_NAME, LogLevel.TRACE);
            work.run();
        }
    }
}

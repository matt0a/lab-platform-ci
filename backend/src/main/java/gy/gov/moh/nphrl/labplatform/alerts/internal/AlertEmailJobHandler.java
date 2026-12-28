package gy.gov.moh.nphrl.labplatform.alerts.internal;

import gy.gov.moh.nphrl.labplatform.email.EmailSender;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.AlertRecipients;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobHandler;
import gy.gov.moh.nphrl.labplatform.jobs.JobOutcome;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/**
 * Sends one alert email from a job (main-application plan M2.9): kind {@value #KIND}, permission set
 * {@code {ALERT_READ}} in the job's department only (the job-handler allow-list of {@code DataAccessArchitectureTest}).
 * From M2.10 {@link QcAlertHandler} and {@link CreAlertHandler} enqueue this kind, one job per notification they
 * create; the alert listeners no longer send.
 *
 * <p>The job runner calls it in a department task scope of the job's department with the reason
 * {@code "job-alert-email"}, inside a transaction of its own. The department comes from that scope, never from the
 * payload. In order:
 *
 * <ol>
 *   <li><b>The notification, through the department-scoped path.</b> {@code NotificationRepository.findById}: the
 *       department filter is bound to the job's department when the runner's transaction begins and applies to a load
 *       by id ({@code applyToLoadByKey}), so a notification of another department is not found; its department is also
 *       compared with the job's here. That comparison is a second line only: while the filter is on, it cannot be
 *       reached, so no test reaches it (the filter, the first line, has its own tests). Missing, or of another
 *       department: {@link JobOutcome#doneWith} with {@value #NOTIFICATION_NOT_IN_DEPARTMENT}, nothing sent, never
 *       retried.
 *   <li><b>The notification's own recipient.</b> The payload's recipient user id must be the recipient of the
 *       notification just loaded, so a payload can never redirect one person's notification to another; otherwise
 *       {@link JobOutcome#doneWith} with {@value #RECIPIENT_NO_LONGER_ELIGIBLE}, nothing sent, never retried. A payload
 *       that names someone else is a fault of a producer or of the data, not a change of grants, so this one case is
 *       logged at WARN (an ordinary loss of eligibility, below, at INFO); the code is the same.
 *       <p>What this check guarantees today: the recipient the payload names is the notification's own recipient and
 *       (next step) still eligible. Today's sender writes the email to the log and addresses no one, and the email port
 *       ({@code EmailMessage}: key, subject, body, role) does not carry the checked recipient. The stage that adds a
 *       real email provider must add it to the port, taken from the checked notification (docs/DEFERRED.md item 37).
 *   <li><b>The recipient, rechecked.</b> The payload's recipient user id must still be one of
 *       {@code AlertRecipients.qcAlertRecipients(department)} (an enabled lab head of the department, or an enabled
 *       Director account, with the restricted-department rule applied by that lookup, which requires
 *       {@code ALERT_READ} in this task scope). Otherwise {@link JobOutcome#doneWith} with
 *       {@value #RECIPIENT_NO_LONGER_ELIGIBLE}, nothing sent, never retried.
 *   <li><b>The email</b>, through {@link EmailSender}, with the subject, body and role of the payload (built when the
 *       alert was raised) and the idempotency key {@code alert-email/<notification id>}
 *       ({@link AlertEmail#toMessage()}), the same on every attempt of the job. A sender that throws fails the attempt:
 *       the runner retries it (and stores only the exception's simple class name).
 * </ol>
 *
 * <p>Deliberately not {@code @Transactional}: the runner already runs it in its own transaction, and a transactional
 * proxy around this bean would hand what it throws to Spring's transaction interceptor, which logs an exception with
 * its message at TRACE (Amendment 15, Change 3). Its own log line names an outcome code only: never a payload, an id, a
 * subject, a body or a role.
 */
@Component
class AlertEmailJobHandler implements JobHandler<AlertEmailPayload> {

    /** The kind, as producers enqueue it (M2.10). */
    static final String KIND = "alert-email";

    /** The reason of the task scope the runner opens for this kind ({@code "job-" + kind}, Amendment 9). */
    static final String SCOPE_REASON = "job-" + KIND;

    /** The notification is missing, or belongs to another department than the job's. */
    static final String NOTIFICATION_NOT_IN_DEPARTMENT = "NOTIFICATION_NOT_IN_DEPARTMENT";

    /**
     * The job's recipient is not the notification's own recipient, or is no longer a recipient of the department's
     * alerts.
     */
    static final String RECIPIENT_NO_LONGER_ELIGIBLE = "RECIPIENT_NO_LONGER_ELIGIBLE";

    /**
     * Exactly {@code ALERT_READ}: the department-scoped read of a notification and the recipient lookup need nothing
     * else (plan M2.9). Not {@code QC_READ} or {@code RESULT_READ}: the email's texts come from the payload, so this
     * handler never reads a QC run or a result.
     */
    static final Set<Permission> TASK_PERMISSIONS = Set.of(Permission.ALERT_READ);

    private static final Logger log = LoggerFactory.getLogger(AlertEmailJobHandler.class);

    /** The one line this handler writes, at INFO or (a payload naming someone else) WARN: an outcome code only. */
    static final String SKIPPED_LINE = "Alert email job ended without sending ({})";

    private final NotificationRepository notifications;
    private final AlertRecipients recipients;
    private final EmailSender sender;

    AlertEmailJobHandler(NotificationRepository notifications, AlertRecipients recipients, EmailSender sender) {
        this.notifications = notifications;
        this.recipients = recipients;
        this.sender = sender;
    }

    @Override
    public String kind() {
        return KIND;
    }

    @Override
    public Set<Permission> taskPermissions() {
        return TASK_PERMISSIONS;
    }

    @Override
    public Class<AlertEmailPayload> payloadType() {
        return AlertEmailPayload.class;
    }

    /**
     * @throws IllegalStateException without an access scope
     * @throws AccessDeniedException in any scope other than this kind's job scope with {@code ALERT_READ}
     */
    @Override
    public JobOutcome handle(AlertEmailPayload payload) {
        UUID department = jobDepartment();

        Optional<Notification> notification = notifications.findById(payload.notificationId());
        if (notification.isEmpty() || !notification.get().getDepartmentId().equals(department)) {
            return skipped(NOTIFICATION_NOT_IN_DEPARTMENT);
        }
        // Only the notification's own recipient gets its email (early privacy review of M2.9). A mismatch is a fault
        // of a producer or of the data, not a change of grants: WARN, with the same code (the plan names two).
        if (!notification.get().getRecipientUserId().equals(payload.recipientUserId())) {
            log.warn(SKIPPED_LINE, RECIPIENT_NO_LONGER_ELIGIBLE);
            return JobOutcome.doneWith(RECIPIENT_NO_LONGER_ELIGIBLE);
        }

        boolean eligible = recipients.qcAlertRecipients(department).stream()
                .anyMatch(recipient -> recipient.userId().equals(payload.recipientUserId()));
        if (!eligible) {
            return skipped(RECIPIENT_NO_LONGER_ELIGIBLE);
        }

        AlertEmail email =
                new AlertEmail(payload.notificationId(), payload.recipientRole(), payload.subject(), payload.body());
        sender.send(email.toMessage());
        return JobOutcome.done();
    }

    /**
     * The job's department, from the runner's task scope: a {@code DepartmentTaskScope} with this kind's reason,
     * holding {@code ALERT_READ} there. Fails closed in any other scope (a user, a system scope, another task).
     */
    private static UUID jobDepartment() {
        AccessContext access = AccessContextHolder.require();
        if (!(access.scope() instanceof ExecutionScope.DepartmentTaskScope task)
                || !task.reason().equals(SCOPE_REASON)) {
            throw new AccessDeniedException("Not permitted in this scope.");
        }
        access.requireDepartment(task.departmentId(), Permission.ALERT_READ);
        return task.departmentId();
    }

    /** Ends the job without sending, at INFO; the line holds the outcome code only. */
    private static JobOutcome skipped(String code) {
        log.info(SKIPPED_LINE, code);
        return JobOutcome.doneWith(code);
    }
}

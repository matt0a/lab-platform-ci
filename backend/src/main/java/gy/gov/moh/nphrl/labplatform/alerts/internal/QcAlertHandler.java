package gy.gov.moh.nphrl.labplatform.alerts.internal;

import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.AlertRecipients;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobQueue;
import gy.gov.moh.nphrl.labplatform.qc.QcEventOrigin;
import gy.gov.moh.nphrl.labplatform.qc.QcRunRejectRulesAdded;
import gy.gov.moh.nphrl.labplatform.qc.QcRunSubjects;
import gy.gov.moh.nphrl.labplatform.qc.QcRunSubjects.QcRunSubject;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Raises the alerts of a rejected QC run (plan S3.3, D52) in a transaction of its own, which starts inside the
 * {@link QcAlertListener}'s department task scope, so the department filter is bound to the event's department.
 *
 * <p>One alert per new reject rule of the run, and one notification per recipient of each (every enabled lab head of
 * the department and every enabled Director account), all written in this one transaction with
 * {@code ON CONFLICT DO NOTHING} on both unique keys ({@link AlertJdbc}): a failure anywhere rolls everything back, and
 * a replay, a retry after a failure or a concurrent duplicate delivery completes the fan-out without duplicates.
 *
 * <p><b>Emails (plan M2.10).</b> For each notification this call creates, one {@code alert-email} job is enqueued in
 * this same transaction ({@link JobQueue}, kind {@value AlertEmailJobHandler#KIND}, dedupe key
 * {@code alert-email/<notification id>}), for the recipient the notification row was written for: it commits or rolls
 * back with the notification, and a replay that creates no notification enqueues nothing. That is what keeps an email
 * from being enqueued twice, at any age: the notification's unique key, which is never purged. The dedupe key is a
 * second line only while the earlier job is still in the table (the purge removes it after its keeping time; unit
 * M2-U3). The worker sends it later
 * ({@link AlertEmailJobHandler}); nothing is sent here or by the listener. Returns the emails of the notifications this
 * call created (now enqueued), so callers that inspect the result keep working.
 *
 * <p>Only findings of an entered reading raise alerts ({@link QcEventOrigin#ENTRY}); findings in stored history
 * ({@code BACKFILL}) raise nothing. Nothing here is logged with an identifier.
 */
@Service
class QcAlertHandler {

    /**
     * What the alert task may do in the event's department: write its alerts and read the run.
     *
     * <p>{@code ALERT_READ} authorises the alert and notification inserts <em>only</em> inside this allow-listed alert
     * task: {@link AlertJdbc} and the recipient lookup also require a {@code DepartmentTaskScope} of exactly the event's
     * department, which only {@link QcAlertListener} opens (the department-task allow-list of
     * {@code DataAccessArchitectureTest}). A user holding {@code ALERT_READ} can never insert an alert or a notification
     * (privacy review of S3.3, round 1). A task-only permission could replace this later.
     */
    static final Set<Permission> TASK_PERMISSIONS = Set.of(Permission.ALERT_READ, Permission.QC_READ);

    private static final Logger log = LoggerFactory.getLogger(QcAlertHandler.class);

    private final QcRunSubjects runs;
    private final AlertRecipients recipients;
    private final DepartmentDirectory departments;
    private final ResultForms forms;
    private final AlertJdbc jdbc;
    private final JobQueue jobs;

    QcAlertHandler(
            QcRunSubjects runs,
            AlertRecipients recipients,
            DepartmentDirectory departments,
            ResultForms forms,
            AlertJdbc jdbc,
            JobQueue jobs) {
        this.runs = runs;
        this.recipients = recipients;
        this.departments = departments;
        this.forms = forms;
        this.jdbc = jdbc;
        this.jobs = jobs;
    }

    /**
     * @return the emails of the notifications created by this call (empty for a replay that found everything done)
     * @throws AccessDeniedException outside a department task scope of the event's department
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<AlertEmail> raise(QcRunRejectRulesAdded event) {
        AccessContext access = AccessContextHolder.require();
        if (!(access.scope() instanceof ExecutionScope.DepartmentTaskScope task)
                || !task.departmentId().equals(event.departmentId())) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
        access.requireDepartment(event.departmentId(), Permission.ALERT_READ);
        if (event.origin() != QcEventOrigin.ENTRY) {
            return List.of();
        }
        QcRunSubject run = runs.describe(List.of(event.runId())).get(event.runId());
        if (run == null || !run.departmentId().equals(event.departmentId())) {
            // The run is gone (a dev seed reset) or not of the event's department: nothing to alert on.
            log.warn("QC alert not raised: the run is not visible to the alert task");
            return List.of();
        }
        List<AlertRecipients.Recipient> to = recipients.qcAlertRecipients(event.departmentId());
        String departmentName = departments.findAll().stream()
                .filter(department -> department.id().equals(event.departmentId()))
                .map(DepartmentDirectory.Department::name)
                .findFirst()
                .orElse("Department");
        ResultForms.TestLabel test = forms.labels(event.departmentId()).tests().get(run.testDefinitionId());
        String testName = test == null ? "Test" : test.name();

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        List<AlertEmail> emails = new ArrayList<>();
        for (String rule : event.newRuleCodes()) {
            AlertJdbc.StoredAlert alert = jdbc.qcRunAlert(event.departmentId(), event.runId(), rule, now);
            for (AlertRecipients.Recipient recipient : to) {
                java.util.UUID created = jdbc.notification(event.departmentId(), alert.id(), recipient.userId(), now);
                if (created != null) {
                    AlertEmail email = new AlertEmail(
                            created,
                            AlertMessages.roleName(recipient.roleCode()),
                            AlertMessages.qcRunEmailSubject(testName, rule),
                            AlertMessages.qcRunEmailBody(departmentName, testName, rule, run.runAt()));
                    // The same recipient as the notification row just written (the job handler checks it).
                    jobs.enqueue(
                            event.departmentId(),
                            AlertEmailJobHandler.KIND,
                            email.payloadFor(recipient.userId()),
                            email.idempotencyKey());
                    emails.add(email);
                }
            }
        }
        return emails;
    }
}

package gy.gov.moh.nphrl.labplatform.alerts.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.AlertRecipients;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentDirectory;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.jobs.JobQueue;
import gy.gov.moh.nphrl.labplatform.results.ResistancePhenotypesRecorded;
import gy.gov.moh.nphrl.labplatform.results.ResultSubjects;
import gy.gov.moh.nphrl.labplatform.results.ResultSubjects.ResultSubject;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Raises the CRE alert of a culture (plan S3b.11, D73) in a transaction of its own, which starts inside the
 * {@link CreAlertListener}'s department task scope, so the department filter is bound to the event's department.
 *
 * <p>One alert (subject {@code RESULT}, rule {@code CRE}) per result, however many of its isolates carry CRE, and one
 * notification per recipient ({@link AlertRecipients}: every enabled lab head of the department and every enabled
 * Director account that may see it; never the Admin), all written in this one transaction with
 * {@code ON CONFLICT DO NOTHING} on both unique keys ({@link AlertJdbc}): a failure anywhere rolls everything back, and
 * a replay, a retry after a failure or a concurrent duplicate delivery completes the fan-out without duplicates.
 *
 * <p><b>Emails (plan M2.10).</b> For each notification this call creates, one {@code alert-email} job is enqueued in
 * this same transaction ({@link JobQueue}, as {@link QcAlertHandler} does), for the recipient the notification row was
 * written for; a replay that creates no notification enqueues nothing, at any age, because the notification's unique
 * key is never purged (the job's dedupe key protects only while the earlier job is still in the table). The worker
 * sends it later ({@link AlertEmailJobHandler}); nothing is sent here or by the listener.
 * Returns the emails of the notifications this call created (now enqueued).
 *
 * <p>The texts ({@link AlertMessages}) carry the department, "culture", CRE with the culture form's label and the entry
 * time only: never the facility, organism or any identifier. Nothing here is logged with an identifier.
 */
@Service
class CreAlertHandler {

    /**
     * What the alert task may do in the event's department: write its alert and read the result.
     *
     * <p>{@code ALERT_READ} authorises the alert and notification inserts <em>only</em> inside this allow-listed alert
     * task (see {@link QcAlertHandler#TASK_PERMISSIONS}); {@code RESULT_READ} lets {@link ResultSubjects} describe the
     * result.
     */
    static final Set<Permission> TASK_PERMISSIONS = Set.of(Permission.ALERT_READ, Permission.RESULT_READ);

    private static final Logger log = LoggerFactory.getLogger(CreAlertHandler.class);

    private final ResultSubjects results;
    private final AlertRecipients recipients;
    private final DepartmentDirectory departments;
    private final AlertJdbc jdbc;
    private final JobQueue jobs;

    CreAlertHandler(
            ResultSubjects results,
            AlertRecipients recipients,
            DepartmentDirectory departments,
            AlertJdbc jdbc,
            JobQueue jobs) {
        this.results = results;
        this.recipients = recipients;
        this.departments = departments;
        this.jdbc = jdbc;
        this.jobs = jobs;
    }

    /**
     * @return the emails of the notifications created by this call (empty for a replay that found everything done, an
     *     event without CRE, or a result the task cannot see)
     * @throws AccessDeniedException outside a department task scope of the event's department
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<AlertEmail> raise(ResistancePhenotypesRecorded event) {
        AccessContext access = AccessContextHolder.require();
        if (!(access.scope() instanceof ExecutionScope.DepartmentTaskScope task)
                || !task.departmentId().equals(event.departmentId())) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
        access.requireDepartment(event.departmentId(), Permission.ALERT_READ);
        if (!event.phenotypes().contains(AlertMessages.CRE)) {
            return List.of();
        }
        ResultSubject result = results.describe(List.of(event.resultId())).get(event.resultId());
        if (result == null || !result.departmentId().equals(event.departmentId())) {
            // The result is gone (a dev seed reset) or not of the event's department: nothing to alert on.
            log.warn("CRE alert not raised: the result is not visible to the alert task");
            return List.of();
        }
        List<AlertRecipients.Recipient> to = recipients.qcAlertRecipients(event.departmentId());
        String departmentName = departments.findAll().stream()
                .filter(department -> department.id().equals(event.departmentId()))
                .map(DepartmentDirectory.Department::name)
                .findFirst()
                .orElse("Department");

        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        AlertJdbc.StoredAlert alert = jdbc.resultAlert(event.departmentId(), event.resultId(), AlertMessages.CRE, now);
        List<AlertEmail> emails = new ArrayList<>();
        for (AlertRecipients.Recipient recipient : to) {
            UUID created = jdbc.notification(event.departmentId(), alert.id(), recipient.userId(), now);
            if (created != null) {
                AlertEmail email = new AlertEmail(
                        created,
                        AlertMessages.roleName(recipient.roleCode()),
                        AlertMessages.creEmailSubject(departmentName),
                        AlertMessages.creEmailBody(departmentName, event.occurredAt()));
                // The same recipient as the notification row just written (the job handler checks it).
                jobs.enqueue(
                        event.departmentId(),
                        AlertEmailJobHandler.KIND,
                        email.payloadFor(recipient.userId()),
                        email.idempotencyKey());
                emails.add(email);
            }
        }
        return emails;
    }
}

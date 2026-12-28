/**
 * Alerts module (plan §2.2, steps S3.3 and S3b.11): QC alerts, the CRE alert, in-app notifications and alert emails.
 *
 * <ul>
 *   <li><b>Which runs alert (D52).</b> Only rejected runs: {@code qc.QcRunRejectRulesAdded} with origin {@code ENTRY}
 *       raises one alert per new reject rule ({@code alert_event}, typed subject {@code QC_RUN}) and one notification
 *       per recipient: every enabled lab head of the run's department and every enabled Director account
 *       ({@code identity.AlertRecipients}). Findings in stored history ({@code BACKFILL}), 1-2s warnings and cleared
 *       rejections raise nothing.
 *   <li><b>Which cultures alert (S3b.11, D73).</b> A result entered with at least one isolate carrying {@code CRE}
 *       ({@code results.ResistancePhenotypesRecorded}, published only by result entry) raises one alert (typed subject
 *       {@code RESULT}, rule {@code CRE}), however many isolates carry it, with the same recipients: in Microbiology
 *       its lab heads and the Director, never the Admin. Other phenotypes alone raise nothing; seeded cultures raise
 *       nothing (the seed never publishes the event). The module depends on {@code results}' public API only
 *       ({@code ResistancePhenotypesRecorded}, {@code ResultSubjects}).
 *   <li><b>Delivery.</b> {@code internal.QcAlertListener} and {@code internal.CreAlertListener} follow the §2.2
 *       pattern (async after commit, department task scope, {@code REQUIRES_NEW} handler), tracked by the event
 *       publication registry. The handlers write the alerts and all their notifications in one transaction with
 *       {@code ON CONFLICT DO NOTHING}, so replays, retries and concurrent duplicates add nothing twice.
 *   <li><b>Email (D14, plan M2.3; through the job queue from M2.9 and M2.10).</b> One email per new notification,
 *       keyed {@code alert-email/<notification id>}: the handlers enqueue an {@code alert-email} job for it in the
 *       notification's own transaction ({@code jobs.JobQueue}), and {@code internal.AlertEmailJobHandler} sends it
 *       later through the {@code email} module's port, {@code email.EmailSender} (its default adapter only logs), after
 *       checking that the notification is in the job's department and its recipient is still a recipient. A failing
 *       send is retried by the queue; it never rolls back or repeats a notification.
 *   <li><b>API.</b> {@code GET /api/v1/notifications}, {@code GET /api/v1/notifications/summary} and
 *       {@code POST /api/v1/notifications/{id}/acknowledge}, with {@code ALERT_READ}: the caller's own notifications in
 *       the departments where they hold it. An acknowledgement publishes
 *       {@link gy.gov.moh.nphrl.labplatform.alerts.NotificationAcknowledged}, which the audit log records in the same
 *       transaction with metadata only.
 * </ul>
 *
 * <p>Messages are built from the test, department, rule code and a time. No message text is stored on an alert or a
 * notification: the in-app line is built when it is read. An email's subject and body are built once, when the alert
 * is raised, and stored only in the payload of its {@code alert-email} job (plan M2.10; Amendment 15, D194) until the
 * daily purge removes the job (7 days after it was done, 30 days after it was given up). No patient identifier,
 * facility, organism and no free text reaches an alert, a notification, a job's payload, an email or a log line; no
 * text names an antibiotic as a choice or gives treatment advice (D51).
 */
package gy.gov.moh.nphrl.labplatform.alerts;

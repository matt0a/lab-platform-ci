/**
 * Jobs module (plan M2.4 to M2.8, stage M2 "portability seams"): a job queue in PostgreSQL, so background work survives
 * restarts and can move to another worker or hosting target without any producer changing.
 *
 * <ul>
 *   <li><b>Public API.</b> Three types: {@link gy.gov.moh.nphrl.labplatform.jobs.JobQueue} (enqueue),
 *       {@link gy.gov.moh.nphrl.labplatform.jobs.JobHandler} (what a kind of job does) and
 *       {@link gy.gov.moh.nphrl.labplatform.jobs.JobOutcome} (how a job ended, returned by the handler; M2.5a). Nothing
 *       else in this module may be used from outside it in main code, and only {@code jobs.internal} touches the
 *       {@code job} table
 *       ({@code PortabilityArchitectureTest}). {@link gy.gov.moh.nphrl.labplatform.jobs.JobsClock}, the queue's own
 *       clock (M2.5), is public only so that a test context can replace it.
 *   <li><b>Enqueue (M2.4).</b> In the caller's transaction ({@code PROPAGATION_MANDATORY}): the job commits or rolls
 *       back with the business change that causes it. Refused unless the current scope is a department task scope of
 *       exactly the job's department, or a user scope that can see that department. A repeated dedupe key adds nothing
 *       while the earlier job is still in the table; once the purge has removed it, the same key adds a new job.
 *   <li><b>Claim, lease and fencing (M2.5).</b> A claim fails jobs whose lease lapsed at the attempt limit, then takes
 *       due jobs under a new lease token, in a transaction of its own; every outcome is written only under that token.
 *       Settings: {@code labplatform.jobs.lease} and {@code labplatform.jobs.max-attempts} ({@code ENVIRONMENT.md}).
 *   <li><b>A finished job's outcome (M2.5a).</b> The completion stores the handler's {@code JobOutcome} code in
 *       {@code outcome_code} (null for {@code done()}) and clears {@code last_error}. A kind has at most 60 characters,
 *       so that the scope reason {@code "job-" + kind} (M2.6) fits 64.
 *   <li><b>Running a job (M2.6).</b> {@code internal.JobRunner} claims each job of a batch alone, just before it runs
 *       (plan S5.J), and runs each job in a department task
 *       scope of the job's department, with the reason {@code "job-" + kind}, holding exactly the handler's declared
 *       permission set (department-level, copied at startup), in a transaction of its own. A handler that throws or
 *       returns null is retried after 30 s, 2 min, 10 min, then 1 h, and given up at the attempt limit; a job without a
 *       handler fails with {@code NO_HANDLER}. {@code labplatform.jobs.batch-size} sizes the batch.
 *   <li><b>Polling, maintenance and health (M2.7).</b> {@code internal.JobPoller} runs a batch every
 *       {@code labplatform.jobs.poll-interval} (a fixed delay), only while {@code labplatform.jobs.worker.enabled} is
 *       true, and survives a run that throws (an {@code Error} included), logging the class name only.
 *       {@code internal.JobMaintenance} purges, once a day ({@code labplatform.jobs.purge-cron}), {@code DONE} rows
 *       older than 7 days and {@code FAILED} rows older than 30 days, in every department, logging counts only; from
 *       main-application step M4.16a it records each of the two deletions in the audit log ({@code RETENTION_PURGED},
 *       targets {@code jobs-done} and {@code jobs-failed}) in the purge's transaction.
 *       Neither keeping time can be set above 90 days, and the purge may be switched off only in the {@code test} or
 *       the {@code ci} profile, each alone (Amendment 18); lazy initialisation does not switch that check off. A
 *       finished job is removed by the next purge that succeeds after its keeping time has passed, so a purge that
 *       runs seldom, or fails, keeps rows longer. The health contributor {@code jobs} is DOWN while a job failed within
 *       the last 24 hours; it is not in the readiness group.
 *   <li><b>Privacy.</b> A payload holds record ids, codes, and texts the server builds from its own templates out of
 *       fields that identify no patient (D194); never a patient code, an accession number, a person's name, a login
 *       name or anything a user typed. The comments V36 wrote on the table {@code job} and on its column
 *       {@code payload} are older and stricter than this rule and are corrected by the next migration that touches
 *       {@code job}. Failures are recorded as short codes. Nothing here logs a payload.
 * </ul>
 */
@ApplicationModule(
        displayName = "Jobs",
        allowedDependencies = {"identity", "shared"})
package gy.gov.moh.nphrl.labplatform.jobs;

import org.springframework.modulith.ApplicationModule;

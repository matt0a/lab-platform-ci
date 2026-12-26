/**
 * Retention module (main-application plan, section 5d, part (g); step M4.16a): one daily job that purges the rows of
 * every registered retention target older than its keeping time and records each purge in the audit log.
 *
 * <ul>
 *   <li><b>Public API.</b> {@link gy.gov.moh.nphrl.labplatform.retention.RetentionPeriods} (where the job reads a
 *       target's keeping time; implemented in main code by the module's settings record only, and by tests'
 *       configurations) and {@link gy.gov.moh.nphrl.labplatform.retention.RetentionClock} (the job's clock, public so a
 *       test can replace it). The contract a target implements, {@code shared.RetentionTarget}, and the event,
 *       {@code shared.RetentionPurged}, live in {@code shared}, so no module depends on this one: a target reads no
 *       setting and names nothing of {@code retention}.
 *   <li><b>The settings.</b> {@code labplatform.retention.*}, bound once in {@code internal.RetentionProperties}, each
 *       with a default and limits; a value out of its limits stops the start with a fixed message that never repeats
 *       it. {@code keep} means "never purged" where a setting allows it. The keeping times are not decided: the Director
 *       decides them (plan S4-Q1); each default is an assumption to confirm.
 *   <li><b>The job.</b> {@code internal.RetentionJob}, daily on {@code labplatform.retention.cron} (Guyana time). For
 *       each target, in a system scope {@code retention} and a transaction of its own: a transaction advisory lock for
 *       that target (another instance running the same target skips it), the cutoff (a calendar subtraction in Guyana
 *       time), the purge, and one {@code RetentionPurged} event, which the audit log writes in the same transaction. A
 *       target set to {@code keep} is skipped with no row. A failing target is logged by its code and the failure's class
 *       name only; the others still run. The start is refused when a target's name has no setting, and when the job is
 *       switched off ({@code -}) outside the {@code test} or the {@code ci} profile, each alone ({@code
 *       internal.RetentionSwitchGuard}, the pattern of Amendment 18).
 *   <li><b>Health.</b> The contributor {@code retention} is DOWN when no run has succeeded for 48 hours (from the start
 *       or the last successful run); it is in neither the readiness nor the liveness group.
 * </ul>
 */
@ApplicationModule(
        displayName = "Retention",
        allowedDependencies = {"identity", "shared"})
package gy.gov.moh.nphrl.labplatform.retention;

import org.springframework.modulith.ApplicationModule;

package gy.gov.moh.nphrl.labplatform.qc;

import java.util.UUID;

/**
 * Corrective actions written by the synthetic seed (dev tooling, dev/demo/ci only; plan S2.3b seed ordering and S2.6b,
 * synthetic-data skill): the planted 1-3s and 2-2s runs get one action each, so the demo shows a closed review next to
 * the open glucose shift. The seed writes raw readings and the QC backfill evaluates them later, so the actions are
 * written inside the backfill unit of each test: the backfill hands this to every {@link QcPostEvaluationHook}, and
 * the actions commit (or roll back) with that test's evaluation and checkpoint.
 *
 * <p>Only a system scope may call it (the backfill's); a user or department task scope is refused (403), so no user
 * can close a review without the {@code POST .../corrective-actions} endpoint and its checks.
 */
public interface QcSyntheticCorrectiveActions {

    /**
     * Under the test's per-test QC lock, in the caller's transaction (the backfill unit) or else its own: if every
     * stored reading of the test is evaluated, records {@code action}, by {@code recordedBy}, on each synthetic run of
     * the test performed on its run day, whose review is OPEN and which has no corrective action yet (a run reopened
     * after an earlier action is left to a person), closing its review and publishing
     * {@link QcCorrectiveActionRecorded}. Otherwise it changes nothing. Safe to repeat: a closed run is never touched
     * again.
     *
     * <p>The run day (plan S3.13 U4a4a) is the first America/Guyana calendar day on or after the day {@code runDay}
     * days after the test's first run on which the test has any run: a test that does not run every day (the HIV ELISA
     * runs on working days only) rolls forward to its next run day. For a test that runs every day (Haem/Chem QC, one
     * run per day, weekends too) that is exactly the day {@code runDay} days after its first run. When the test has no
     * run on or after that day, nothing is recorded.
     *
     * @param runDay 0 for the day of the test's first run; counted in calendar days from it
     * @param action the text, under the rules of the corrective-action endpoint (generic and marked synthetic)
     * @return the number of actions recorded (0 when nothing applied)
     * @throws org.springframework.security.access.AccessDeniedException outside a system scope
     */
    int recordOnOpenSyntheticRuns(UUID departmentId, UUID testDefinitionId, int runDay, UUID recordedBy, String action);
}

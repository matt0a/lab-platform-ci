package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory;
import gy.gov.moh.nphrl.labplatform.qc.QcPostEvaluationHook;
import gy.gov.moh.nphrl.labplatform.qc.QcSyntheticCorrectiveActions;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * The seed's corrective actions (plan S2.3b seed ordering, S2.6b; synthetic-data skill): one action on each planted
 * run the skill names ({@link PlantedQcProblems#CORRECTIVE_ACTIONS}: the creatinine 1-3s outlier and the day
 * completing the haemoglobin 2-2s pair, with {@link #TEXT}; and from S3.13 U4a4b the HIV Ag/Ab ELISA's antigen positive
 * control failure, with its own text), recorded by the department's lab-head login; the glucose shift, the kit failure
 * and the ELISA's negative control failure stay open for the demo. The day passed is counted from the test's first
 * run; the QC module rolls it forward to the test's next run day (the ELISA runs on working days only).
 *
 * <p>The seed writes raw readings, so the actions can only follow their evaluation. They are written inside the QC
 * backfill unit of the test, as a {@link QcPostEvaluationHook} (S2.6b review, round 2): the evaluation, the actions
 * and the test's checkpoint commit together, so no read sees the test evaluated with its planted run still open, and
 * a failure here rolls the unit back for the backfill to retry (QC stays PREPARING meanwhile). Idempotent: the QC
 * module records an action only on an evaluated, OPEN, synthetic run without one, so a repeated unit adds nothing and
 * a reset (whose new runs are evaluated again) gets one action per run again.
 *
 * <p>Runs in the backfill's system scope and transaction; it reads the lab-head logins' ids through {@link SeedJdbc}
 * (allowed in any system scope for that one read). Only exists with {@code labplatform.seed.enabled=true}. Its version
 * ({@link #version()}, 1) is above the 0 recorded on checkpoints written before it existed, so a database evaluated
 * earlier (also a demo database, which is never reset) has its tests walked again at the next start and gets the
 * actions without a reset (S2.6b review, round 3).
 *
 * <p>Known limitation (privacy review of S2.6b, round 2): every MVP run is synthetic and the seed's readings are
 * entered by the department's data-entry login, as demo entries are, so a run a person enters on a planted day of a
 * planted test (backdated to that day) and that is OPEN without an action when its test is next walked would be closed
 * too. Dev, demo and ci only, on synthetic data.
 */
@Component
@SeedEnabled
class PlantedCorrectiveActions implements QcPostEvaluationHook {

    /** The text of the seed's corrective actions: generic and marked synthetic. */
    static final String TEXT = "Re-ran the controls with a fresh vial; within limits (synthetic).";

    private final QcConfigDirectory qcConfig;
    private final SeedJdbc jdbc;

    PlantedCorrectiveActions(QcConfigDirectory qcConfig, SeedJdbc jdbc) {
        this.qcConfig = qcConfig;
        this.jdbc = jdbc;
    }

    /**
     * 1: tests checkpointed before the seed's actions existed (version 0) are walked again at startup and get their
     * actions without a data reset (S2.6b review, round 3).
     */
    @Override
    public int version() {
        return 1;
    }

    /**
     * @throws IllegalStateException if the department's lab-head login is missing; the unit is rolled back and retried
     */
    @Override
    public void afterEvaluated(
            UUID departmentId, UUID testDefinitionId, QcSyntheticCorrectiveActions correctiveActions) {
        String testCode = qcConfig.findAll().stream()
                .filter(test -> test.departmentId().equals(departmentId)
                        && test.testDefinitionId().equals(testDefinitionId))
                .map(QcConfigDirectory.QcTest::testCode)
                .findFirst()
                .orElse(null);
        if (testCode == null) {
            return;
        }
        for (PlantedQcProblems.PlantedAction planted : PlantedQcProblems.CORRECTIVE_ACTIONS) {
            if (planted.test().equals(testCode)) {
                correctiveActions.recordOnOpenSyntheticRuns(
                        departmentId, testDefinitionId, planted.day(), labHead(departmentId), planted.text());
            }
        }
    }

    private UUID labHead(UUID departmentId) {
        Map<UUID, UUID> heads = SeedUsers.labHeads(jdbc);
        UUID head = heads.get(departmentId);
        if (head == null) {
            throw new IllegalStateException("The seeded lab-head login is missing. It is created at startup in the dev,"
                    + " demo and ci profiles (SEED_USER_PASSWORD in .env).");
        }
        return head;
    }
}

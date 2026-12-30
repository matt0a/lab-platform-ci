package gy.gov.moh.nphrl.labplatform.seed.internal;

import java.math.BigDecimal;
import java.util.List;

/**
 * The QC problems planted in the seed for the demo (synthetic-data skill, plan S1.10), on seed day numbers (0 =
 * first day, 179 = anchor; {@link SeedContext}). The stage-2 QC engine must find exactly these (S2.3b golden file):
 *
 * <ol>
 *   <li><b>Glucose level 2 shift</b>, days 150-165: every reading drawn uniformly from z in [+1.1, +1.9], so 4-1s
 *       fires from the 4th day and 10x from the 10th, with no 1-2s. Left open for the demo.
 *   <li><b>Creatinine level 1 outlier</b>, day 120: z = +3.4 (1-2s and 1-3s).
 *   <li><b>Haemoglobin level 1 pair</b>, days 60 and 61: z = -2.3 and -2.4 (1-2s on both, 2-2s on day 61).
 *   <li><b>Dengue IgM kit failure</b>, day 140: the positive control reads {@code NEGATIVE} (expected
 *       {@code POSITIVE}). Moved from the retired Dengue NS1 kit in S2.15 (D60).
 *   <li><b>HIV Ag/Ab ELISA limit failures</b> (S3.13 U4a4b, D107): on day 103 the antigen positive control (level 4)
 *       reads 0.840 OD, below its kit limit of above 0.900; on day 137 the negative control mean (level 1) reads 0.163
 *       and the highest negative control (level 2) 0.188, above their limits of below 0.150 and 0.170. The day-103 run
 *       is closed with a corrective action, the day-137 run stays open. The ELISA runs on working days only, so these
 *       days count from the test's first run, not from seed day 0 ({@link #limitPlantDay}).
 * </ol>
 *
 * The haematology third control level of S2.15 (D61) gets normal readings only, so every rule still appears where it
 * did.
 *
 * Elsewhere the generator draws normal noise but never lets a reading complete a reject rule (see
 * {@link RejectRuleGuard}); 1-2s warnings occur naturally.
 */
final class PlantedQcProblems {

    /** Consecutive numeric readings of one test and level with fixed z-scores, from {@code firstDay}. */
    record FixedZ(String test, int level, int firstDay, List<BigDecimal> zScores) {

        FixedZ {
            zScores = List.copyOf(zScores);
        }

        int lastDay() {
            return firstDay + zScores.size() - 1;
        }
    }

    /** Numeric readings of one test and level drawn uniformly from z in {@code [low, high]}, inclusive days. */
    record UniformZ(String test, int level, int firstDay, int lastDay, BigDecimal low, BigDecimal high) {}

    /** A kit control of a qualitative test reading {@code reads} on one day. */
    record KitReading(String test, String control, int day, String reads) {}

    /**
     * A limit control of a test that runs on working days only, reading {@code value} on the run of day {@code day},
     * where {@code day} counts from the test's first run (see {@link #limitPlantDay}).
     */
    record LimitReading(String test, int level, int day, BigDecimal value) {}

    static final UniformZ GLUCOSE_SHIFT =
            new UniformZ("glucose", 2, 150, 165, new BigDecimal("1.1"), new BigDecimal("1.9"));

    static final FixedZ CREATININE_OUTLIER = new FixedZ("creatinine", 1, 120, List.of(new BigDecimal("3.4")));

    static final FixedZ HAEMOGLOBIN_PAIR =
            new FixedZ("haemoglobin", 1, 60, List.of(new BigDecimal("-2.3"), new BigDecimal("-2.4")));

    static final KitReading DENGUE_KIT_FAILURE = new KitReading("dengue_igm", "Positive control", 140, "NEGATIVE");

    static final List<FixedZ> FIXED = List.of(CREATININE_OUTLIER, HAEMOGLOBIN_PAIR);

    static final List<UniformZ> UNIFORM = List.of(GLUCOSE_SHIFT);

    static final List<KitReading> KIT = List.of(DENGUE_KIT_FAILURE);

    /** The HIV Ag/Ab ELISA's day of the antigen positive control failure, closed with an action. */
    static final int ELISA_CLOSED_DAY = 103;

    /** The HIV Ag/Ab ELISA's day of the negative control failure, left open. */
    static final int ELISA_OPEN_DAY = 137;

    /** S3.13 U4a4b: the HIV Ag/Ab ELISA's planted limit failures (two runs, three readings). */
    static final List<LimitReading> LIMIT = List.of(
            new LimitReading("hiv_elisa", 4, ELISA_CLOSED_DAY, new BigDecimal("0.840")),
            new LimitReading("hiv_elisa", 1, ELISA_OPEN_DAY, new BigDecimal("0.163")),
            new LimitReading("hiv_elisa", 2, ELISA_OPEN_DAY, new BigDecimal("0.188")));

    /**
     * The seed day of a limit plant of a test that runs on working days only (plan S3.13 U4a4b, "Which date a plant is
     * on"): {@code day} N counts from the test's first run, as the corrective-action lookup does
     * ({@code QcSyntheticCorrectiveActions.recordOnOpenSyntheticRuns}), so the plant is on the first working day on or
     * after the first run plus N days, the day that lookup rolls forward to. At the golden anchor (Monday 2026-11-16)
     * day 0 is a Thursday, so this is seed day N itself.
     */
    static int limitPlantDay(SeedContext context, int day) {
        int first = context.workingDayOnOrAfter(0);
        return context.workingDayOnOrAfter(first + day);
    }

    /**
     * A planted run that gets a corrective action once evaluated: the run of {@code test} on day {@code day} after the
     * test's first run (the seed day itself for a test that runs every day), recorded with {@code text}.
     */
    record PlantedAction(String test, int day, String text) {}

    /** S3.13 U4a4b: the HIV Ag/Ab ELISA's corrective action, generic and marked synthetic. */
    static final String ELISA_ACTION_TEXT =
            "Repeated the plate with a fresh antigen positive control; within the kit's limits (synthetic).";

    /**
     * The runs the synthetic-data skill closes with a corrective action (plan S2.6b): the 1-3s outlier and the run
     * completing the 2-2s pair, and (S3.13 U4a4b) the HIV Ag/Ab ELISA's antigen positive control failure. The glucose
     * shift, the kit failure and the ELISA's negative control failure stay open for the demo.
     */
    static final List<PlantedAction> CORRECTIVE_ACTIONS = List.of(
            new PlantedAction(CREATININE_OUTLIER.test(), CREATININE_OUTLIER.lastDay(), PlantedCorrectiveActions.TEXT),
            new PlantedAction(HAEMOGLOBIN_PAIR.test(), HAEMOGLOBIN_PAIR.lastDay(), PlantedCorrectiveActions.TEXT),
            new PlantedAction("hiv_elisa", ELISA_CLOSED_DAY, ELISA_ACTION_TEXT));

    private PlantedQcProblems() {}
}

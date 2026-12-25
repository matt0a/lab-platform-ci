package gy.gov.moh.nphrl.labplatform.qc.internal.evaluation;

import gy.gov.moh.nphrl.labplatform.qc.internal.ControlType;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcRunStatus;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcViolation;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The QC rules of the {@code lab-qc-statistics} skill as a pure, deterministic function of one test's complete
 * reading history (plan S2.2, D11, D29). No state, no I/O: the same readings, in any arrival order, always give the
 * same result, so chronological entry, out-of-order entry followed by re-evaluation and a full backfill agree.
 *
 * <p><b>Order.</b> Readings are processed in {@link #CANONICAL_ORDER}, {@code (measured_at, id)}, with ids compared
 * the way PostgreSQL orders {@code uuid} ({@link #ID_ORDER}), so {@code ORDER BY measured_at, id} in SQL gives the
 * same sequence. "Consecutive" readings are consecutive in this order.
 *
 * <p><b>Numeric controls.</b> Each reading is scored against its <em>own lot's</em> targets: {@code z = (value -
 * target mean) / target SD}, returned at {@link MathContext#DECIMAL128} precision. "Beyond k SD" is strict, {@code |z|
 * > k}, and decided <em>exactly</em> (D11; Codex review of S2.6a): the exact difference {@code value - mean} is
 * compared with the exact multiple {@code k x SD}, never the rounded z-score, so a value 10^-35 beyond a limit is
 * beyond it even where its z-score rounds onto the limit. The sign of the difference decides the side of the mean.
 *
 * <ul>
 *   <li>1-2s: {@code |z| > 2} (warning only); 1-3s: {@code |z| > 3}.
 *   <li>Across runs, over the consecutive readings of one level since its lot last changed (every lot change resets
 *       that level's sequences, including a return to an earlier lot and each switch during a crossover; other
 *       levels keep their sequences): 2-2s, the reading and the
 *       one before it beyond the same 2 SD limit; 4-1s, the reading and the three before it beyond the same 1 SD
 *       limit; 10x, the reading and the nine before it on the same side of the mean ({@code z = 0} breaks it).
 *   <li>Within a run, once all of the run's readings are known, every pair of readings of <em>different levels</em>
 *       (each scored against its own lot): 2-2s, both beyond the same 2 SD limit; R-4s, one above +2 SD and the
 *       other below -2 SD.
 * </ul>
 *
 * A rule is attached to the reading that completes the pattern: the last reading of an across-run sequence, the later
 * reading (in canonical order) of a within-run pair. A reading keeps every rule it broke, warning and reject alike.
 * Hence a reading's evaluation depends only on readings at or before it in canonical order.
 *
 * <p><b>Kit controls.</b> A reading that differs from its lot's expected value gets
 * {@link QcViolation#KIT_CONTROL_MISMATCH} and no z-score.
 *
 * <p><b>Limit controls</b> ({@link ControlType#LIMIT}, D107; HIV Ag/Ab ELISA). A {@code BELOW} limit is met only when
 * {@code value < limit}, an {@code ABOVE} limit only when {@code value > limit}, compared exactly as BigDecimal (so
 * {@code 0.9} and {@code 0.900} agree). A reading on its limit is outside it, because the kit's words are "below" and
 * "above"; this is deliberately the opposite side from D11's "beyond k SD". A reading outside its limit gets
 * {@link QcViolation#KIT_LIMIT} (a reject rule) and no z-score. Each reading is judged on its own value: limit
 * readings take part in no across-run sequence and no within-run pair, so no Westgard rule ever applies to them and
 * they never disturb the sequences of numeric levels.
 *
 * <p><b>Runs.</b> {@link QcRunStatus#REJECTED} if any reading of the run broke a reject rule, {@link
 * QcRunStatus#WARNING} if only 1-2s, otherwise {@link QcRunStatus#ACCEPTED}.
 *
 * <p><b>Validation.</b> The whole stream is checked before anything is evaluated; a target SD of 0 or less, a missing
 * field or an inconsistent lot throws {@link InvalidQcStreamException} and nothing is returned.
 */
public final class QcEvaluator {

    /** PostgreSQL's {@code uuid} order: unsigned, byte by byte (unlike {@link UUID#compareTo}, which is signed). */
    public static final Comparator<UUID> ID_ORDER = (a, b) -> {
        int high = Long.compareUnsigned(a.getMostSignificantBits(), b.getMostSignificantBits());
        return high != 0 ? high : Long.compareUnsigned(a.getLeastSignificantBits(), b.getLeastSignificantBits());
    };

    /** {@code (measured_at, id)}: the order of a QC stream, its sequences, checkpoints and paging. */
    public static final Comparator<QcReading> CANONICAL_ORDER =
            Comparator.comparing(QcReading::measuredAt).thenComparing(QcReading::id, ID_ORDER);

    private static final BigDecimal ONE = BigDecimal.ONE;
    private static final BigDecimal TWO = BigDecimal.valueOf(2);
    private static final BigDecimal THREE = BigDecimal.valueOf(3);

    private QcEvaluator() {}

    /**
     * Evaluates all readings of one test (all lots, all levels, all runs).
     *
     * @param readings the test's complete history, in any order
     * @return every reading's z-score and violations, and every run's derived status
     * @throws InvalidQcStreamException if a lot is misconfigured or a reading is incomplete
     */
    public static QcStreamEvaluation evaluateStream(Collection<QcReading> readings) {
        validate(readings);
        List<QcReading> ordered = new ArrayList<>(readings);
        ordered.sort(CANONICAL_ORDER);

        Map<UUID, BigDecimal> zScores = new HashMap<>();
        Map<UUID, Score> scores = new HashMap<>();
        Map<UUID, EnumSet<QcViolation>> violations = new HashMap<>();
        Map<Integer, Sequence> sequencesByLevel = new HashMap<>();
        Map<UUID, List<QcReading>> runs = new LinkedHashMap<>();

        for (QcReading reading : ordered) {
            EnumSet<QcViolation> found = EnumSet.noneOf(QcViolation.class);
            violations.put(reading.id(), found);
            runs.computeIfAbsent(reading.runId(), run -> new ArrayList<>()).add(reading);
            QcLotTargets lot = reading.lot();
            // Kit and limit controls are judged on their own value: no z-score, no sequence, no within-run pair.
            boolean scored = switch (lot.controlType()) {
                case CATEGORICAL -> {
                    if (!reading.valueText().equals(lot.expectedValue())) {
                        found.add(QcViolation.KIT_CONTROL_MISMATCH);
                    }
                    yield false;
                }
                case LIMIT -> {
                    if (!withinKitLimit(reading.valueNumeric(), lot)) {
                        found.add(QcViolation.KIT_LIMIT);
                    }
                    yield false;
                }
                case NUMERIC -> true;
            };
            if (!scored) {
                continue;
            }
            // Exact (no rounding): BigDecimal subtraction and, in Score, multiplication never lose digits.
            Score score = new Score(reading.valueNumeric().subtract(lot.targetMean()), lot.targetSd());
            scores.put(reading.id(), score);
            // Rounded, for the caller only; never compared.
            zScores.put(reading.id(), score.difference().divide(lot.targetSd(), MathContext.DECIMAL128));
            if (score.beyond(TWO)) {
                found.add(QcViolation.RULE_1_2S);
            }
            if (score.beyond(THREE)) {
                found.add(QcViolation.RULE_1_3S);
            }
            Sequence sequence = sequencesByLevel.get(lot.level());
            if (sequence == null || !sequence.lotId.equals(lot.lotId())) {
                // First reading of the level, or its lot changed (also back to an earlier lot): start afresh.
                sequence = new Sequence(lot.lotId());
                sequencesByLevel.put(lot.level(), sequence);
            }
            sequence.add(score, found);
        }

        List<RunEvaluation> runEvaluations = new ArrayList<>();
        for (Map.Entry<UUID, List<QcReading>> run : runs.entrySet()) {
            applyWithinRunRules(run.getValue(), scores, violations);
            runEvaluations.add(runEvaluation(run.getKey(), run.getValue(), violations));
        }

        List<ReadingEvaluation> readingEvaluations = new ArrayList<>(ordered.size());
        for (QcReading reading : ordered) {
            readingEvaluations.add(new ReadingEvaluation(
                    reading.id(), reading.runId(), zScores.get(reading.id()), violations.get(reading.id())));
        }
        return new QcStreamEvaluation(readingEvaluations, runEvaluations);
    }

    /** 2-2s and R-4s between the levels of one run; the run's readings are in canonical order. */
    private static void applyWithinRunRules(
            List<QcReading> run, Map<UUID, Score> scores, Map<UUID, EnumSet<QcViolation>> violations) {
        for (int later = 1; later < run.size(); later++) {
            QcReading completing = run.get(later);
            Score zLater = scores.get(completing.id());
            if (zLater == null) {
                continue;
            }
            for (int earlier = 0; earlier < later; earlier++) {
                QcReading other = run.get(earlier);
                Score zEarlier = scores.get(other.id());
                if (zEarlier == null
                        || other.lot().level().equals(completing.lot().level())) {
                    continue;
                }
                if (beyondSameLimit(zEarlier, zLater, TWO)) {
                    violations.get(completing.id()).add(QcViolation.RULE_2_2S);
                }
                if ((above(zEarlier, TWO) && below(zLater, TWO)) || (below(zEarlier, TWO) && above(zLater, TWO))) {
                    violations.get(completing.id()).add(QcViolation.RULE_R_4S);
                }
            }
        }
    }

    private static RunEvaluation runEvaluation(
            UUID runId, List<QcReading> run, Map<UUID, EnumSet<QcViolation>> violations) {
        EnumSet<QcViolation> all = EnumSet.noneOf(QcViolation.class);
        run.forEach(reading -> all.addAll(violations.get(reading.id())));
        QcRunStatus status;
        if (all.stream().anyMatch(violation -> violation != QcViolation.RULE_1_2S)) {
            status = QcRunStatus.REJECTED;
        } else if (all.contains(QcViolation.RULE_1_2S)) {
            status = QcRunStatus.WARNING;
        } else {
            status = QcRunStatus.ACCEPTED;
        }
        return new RunEvaluation(runId, status, all);
    }

    /**
     * Whether a limit control's value is strictly on its side of the kit limit (D107): below a {@code BELOW} limit,
     * above an {@code ABOVE} one. A value on the limit is outside it. Compared exactly, so {@code 0.9} and
     * {@code 0.900} are the same limit.
     */
    private static boolean withinKitLimit(BigDecimal value, QcLotTargets lot) {
        int comparison = value.compareTo(lot.limitValue());
        return switch (lot.limitSide()) {
            case BELOW -> comparison < 0;
            case ABOVE -> comparison > 0;
        };
    }

    private static boolean beyondSameLimit(Score a, Score b, BigDecimal limit) {
        return (above(a, limit) && above(b, limit)) || (below(a, limit) && below(b, limit));
    }

    private static boolean above(Score z, BigDecimal limit) {
        return z.above(limit);
    }

    private static boolean below(Score z, BigDecimal limit) {
        return z.below(limit);
    }

    /**
     * A numeric reading's exact distance from its lot's mean, for every limit comparison: {@code |z| > k} is
     * {@code |difference| > k x sd}, both sides exact (SD is positive, so the inequality keeps its direction).
     *
     * @param difference {@code value - target mean}, exact
     * @param sd the lot's target SD, positive
     */
    private record Score(BigDecimal difference, BigDecimal sd) {

        /** {@code z > k}. */
        boolean above(BigDecimal k) {
            return difference.compareTo(sd.multiply(k)) > 0;
        }

        /** {@code z < -k}. */
        boolean below(BigDecimal k) {
            return difference.compareTo(sd.multiply(k).negate()) < 0;
        }

        /** {@code |z| > k}. */
        boolean beyond(BigDecimal k) {
            return above(k) || below(k);
        }

        /** The sign of z (0 exactly on the mean). */
        int signum() {
            return difference.signum();
        }
    }

    /**
     * The across-run state of one level since its current lot started: how many readings in a row, ending with the
     * latest, lie beyond each limit on each side. A reading on or inside a limit ends the corresponding run of
     * readings; a reading on another lot replaces the whole state.
     */
    private static final class Sequence {

        private final UUID lotId;
        private int above2;
        private int below2;
        private int above1;
        private int below1;
        private int above0;
        private int below0;

        Sequence(UUID lotId) {
            this.lotId = lotId;
        }

        void add(Score z, Set<QcViolation> found) {
            above2 = above(z, TWO) ? above2 + 1 : 0;
            below2 = below(z, TWO) ? below2 + 1 : 0;
            above1 = above(z, ONE) ? above1 + 1 : 0;
            below1 = below(z, ONE) ? below1 + 1 : 0;
            above0 = z.signum() > 0 ? above0 + 1 : 0;
            below0 = z.signum() < 0 ? below0 + 1 : 0;
            if (above2 >= 2 || below2 >= 2) {
                found.add(QcViolation.RULE_2_2S);
            }
            if (above1 >= 4 || below1 >= 4) {
                found.add(QcViolation.RULE_4_1S);
            }
            if (above0 >= 10 || below0 >= 10) {
                found.add(QcViolation.RULE_10X);
            }
        }
    }

    // ---- validation: the whole stream, before anything is evaluated ----

    private static void validate(Collection<QcReading> readings) {
        if (readings == null) {
            throw new InvalidQcStreamException("No QC readings were given.");
        }
        Set<UUID> ids = new HashSet<>();
        Map<UUID, QcLotTargets> lots = new HashMap<>();
        for (QcReading reading : readings) {
            if (reading == null) {
                throw new InvalidQcStreamException("A QC reading is missing.");
            }
            if (reading.id() == null) {
                throw new InvalidQcStreamException("A QC reading has no id.");
            }
            if (!ids.add(reading.id())) {
                throw new InvalidQcStreamException("Reading " + reading.id() + " appears more than once.");
            }
            if (reading.runId() == null) {
                throw new InvalidQcStreamException("Reading " + reading.id() + " has no run.");
            }
            if (reading.measuredAt() == null) {
                throw new InvalidQcStreamException("Reading " + reading.id() + " has no measured at time.");
            }
            QcLotTargets lot = reading.lot();
            if (lot == null || lot.lotId() == null) {
                throw new InvalidQcStreamException("Reading " + reading.id() + " has no lot.");
            }
            QcLotTargets known = lots.putIfAbsent(lot.lotId(), lot);
            if (known == null) {
                validateLot(lot);
            } else if (!known.sameDefinitionAs(lot)) {
                throw new InvalidQcStreamException("Lot " + lot.lotId() + " is given with different targets.");
            }
            validateValue(reading);
        }
    }

    private static void validateLot(QcLotTargets lot) {
        if (lot.controlType() == null) {
            throw new InvalidQcStreamException("Lot " + lot.lotId() + " has no control type.");
        }
        String problem = switch (lot.controlType()) {
            case NUMERIC -> numericLotProblem(lot);
            case CATEGORICAL ->
                lot.expectedValue() == null || lot.expectedValue().isBlank() ? "has no expected value." : null;
            case LIMIT -> limitLotProblem(lot);
        };
        if (problem != null) {
            throw new InvalidQcStreamException("Lot " + lot.lotId() + " " + problem);
        }
    }

    private static String numericLotProblem(QcLotTargets lot) {
        if (lot.level() == null || lot.level() < 1) {
            return "has no valid control level.";
        }
        if (lot.targetMean() == null) {
            return "has no target mean.";
        }
        if (lot.targetSd() == null || lot.targetSd().signum() <= 0) {
            return "is misconfigured: its target SD must be greater than 0. No QC readings were evaluated.";
        }
        return null;
    }

    /** A limit control (D107): a level from 1 to 9, the side of its kit limit and the limit itself. */
    private static String limitLotProblem(QcLotTargets lot) {
        if (lot.level() == null || lot.level() < 1 || lot.level() > 9) {
            return "has no valid control level.";
        }
        if (lot.limitSide() == null) {
            return "is misconfigured: it has no kit limit side. No QC readings were evaluated.";
        }
        if (lot.limitValue() == null) {
            return "is misconfigured: it has no kit limit value. No QC readings were evaluated.";
        }
        return null;
    }

    private static void validateValue(QcReading reading) {
        boolean numeric = switch (reading.lot().controlType()) {
            case NUMERIC, LIMIT -> true;
            case CATEGORICAL -> false;
        };
        boolean valid = numeric
                ? reading.valueNumeric() != null && reading.valueText() == null
                : reading.valueText() != null && reading.valueNumeric() == null;
        if (!valid) {
            throw new InvalidQcStreamException("Reading " + reading.id() + " needs exactly one "
                    + (numeric ? "numeric" : "coded") + " value, as its lot is "
                    + reading.lot().controlType()
                    + ".");
        }
    }
}

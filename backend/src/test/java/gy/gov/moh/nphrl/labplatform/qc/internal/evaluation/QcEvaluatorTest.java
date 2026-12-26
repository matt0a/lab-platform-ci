package gy.gov.moh.nphrl.labplatform.qc.internal.evaluation;

import static gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamFixture.at;
import static gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamFixture.codes;
import static gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamFixture.day;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.qc.internal.ControlType;
import gy.gov.moh.nphrl.labplatform.qc.internal.LimitSide;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcRunStatus;
import gy.gov.moh.nphrl.labplatform.qc.internal.QcViolation;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/** The QC evaluator beyond the W vectors (plan S2.2 acceptance). */
class QcEvaluatorTest {

    private final QcStreamFixture f = new QcStreamFixture();

    @Nested
    class WithinRunRulesUseEachLevelsOwnTargets {

        // Level 1 and level 2 have very different targets, as real control levels do.
        private final QcLotTargets low = f.numericLot(1, "5.0", "0.15");
        private final QcLotTargets high = f.numericLot(2, "15.0", "0.40");

        @Test
        void within2_2s() {
            UUID run = f.id();
            QcReading l1 = f.numeric(run, low, at(0, 0), "5.33"); // z = +2.2
            QcReading l2 = f.numeric(run, high, at(0, 4), "15.84"); // z = +2.1

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(l1, l2));

            assertThat(result.reading(l1.id()).zScore()).isEqualByComparingTo("2.2");
            assertThat(result.reading(l2.id()).zScore()).isEqualByComparingTo("2.1");
            assertThat(codes(result, l1)).containsExactly("1-2s");
            assertThat(codes(result, l2)).containsExactly("1-2s", "2-2s");
            assertThat(result.run(run).status()).isEqualTo(QcRunStatus.REJECTED);
        }

        @Test
        void r4s() {
            UUID run = f.id();
            QcReading l1 = f.numeric(run, low, at(0, 0), "4.67"); // z = -2.2
            QcReading l2 = f.numeric(run, high, at(0, 4), "15.92"); // z = +2.3

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(l1, l2));

            assertThat(codes(result, l1)).containsExactly("1-2s");
            assertThat(codes(result, l2)).containsExactly("1-2s", "R-4s");
            assertThat(result.run(run).status()).isEqualTo(QcRunStatus.REJECTED);
        }

        @Test
        void noRuleWhenOnlyTheOtherLevelsTargetsWouldMakeOne() {
            // 15.84 is +2.1 SD for level 2, but would be absurd against level 1's targets; 5.20 is +1.33 SD.
            UUID run = f.id();
            QcReading l1 = f.numeric(run, low, at(0, 0), "5.20");
            QcReading l2 = f.numeric(run, high, at(0, 4), "15.84");

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(l1, l2));

            assertThat(codes(result, l1)).isEmpty();
            assertThat(codes(result, l2)).containsExactly("1-2s");
            assertThat(result.run(run).status()).isEqualTo(QcRunStatus.WARNING);
        }

        @Test
        void theLaterReadingCompletesThePatternWhateverItsLevel() {
            UUID run = f.id();
            QcReading l2First = f.numeric(run, high, at(0, 0), "15.84"); // +2.1
            QcReading l1Later = f.numeric(run, low, at(0, 4), "5.33"); // +2.2

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(l2First, l1Later));

            assertThat(codes(result, l2First)).containsExactly("1-2s");
            assertThat(codes(result, l1Later)).containsExactly("1-2s", "2-2s");
        }

        @Test
        void threeLevelsPairEveryLevelWithEveryOther() {
            QcLotTargets third = f.numericLot(3, "25.0", "0.50");
            UUID run = f.id();
            QcReading l1 = f.atZ(run, low, at(0, 0), "2.5");
            QcReading l2 = f.atZ(run, high, at(0, 3), "2.3");
            QcReading l3 = f.atZ(run, third, at(0, 6), "-2.2");

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(l3, l1, l2));

            assertThat(codes(result, l1)).containsExactly("1-2s");
            // A reading carrying a warning and reject rules.
            assertThat(codes(result, l2)).containsExactly("1-2s", "2-2s");
            assertThat(codes(result, l3)).containsExactly("1-2s", "R-4s");
            assertThat(result.run(run).violations())
                    .containsExactlyInAnyOrder(QcViolation.RULE_1_2S, QcViolation.RULE_2_2S, QcViolation.RULE_R_4S);
        }

        @Test
        void twoReadingsOfTheSameLevelInOneRunAreNotWithinRunPairs() {
            // A repeated level 1 in one run is the next reading of its series, not another level.
            UUID run = f.id();
            QcReading first = f.atZ(run, low, at(0, 0), "2.4");
            QcReading repeat = f.atZ(run, low, at(0, 10), "-2.3");

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(first, repeat));

            assertThat(codes(result, repeat)).containsExactly("1-2s");
            assertThat(result.run(run).status()).isEqualTo(QcRunStatus.WARNING);
        }
    }

    @Nested
    class Ordering {

        private final QcLotTargets l1Lot = f.numericLot(1, "100.0", "2.0");
        private final QcLotTargets l2Lot = f.numericLot(2, "200.0", "4.0");

        private List<QcReading> mixedStream() {
            List<QcReading> readings = new ArrayList<>();
            String[] l1 = {"0.4", "1.2", "1.5", "1.1", "2.3", "2.2", "-0.3", "-2.1", "0.6", "0.2", "0.4"};
            String[] l2 = {"-0.5", "1.3", "1.4", "1.6", "2.1", "-2.4", "0.3", "0.2", "0.5", "0.7", "0.1"};
            for (int d = 0; d < l1.length; d++) {
                UUID run = f.id();
                readings.add(f.atZ(run, l1Lot, at(d, 0), l1[d]));
                readings.add(f.atZ(run, l2Lot, at(d, 5), l2[d]));
            }
            return readings;
        }

        @Test
        void reversedArrivalGivesTheSameResult() {
            List<QcReading> inOrder = mixedStream();
            List<QcReading> reversed = new ArrayList<>(inOrder);
            Collections.reverse(reversed);

            QcStreamEvaluation expected = QcEvaluator.evaluateStream(inOrder);

            assertThat(QcEvaluator.evaluateStream(reversed)).isEqualTo(expected);
            // The stream really has findings, so the comparison is not vacuous.
            assertThat(expected.runs())
                    .extracting(RunEvaluation::status)
                    .contains(QcRunStatus.REJECTED, QcRunStatus.WARNING, QcRunStatus.ACCEPTED);
        }

        @Test
        void shuffledArrivalGivesTheSameResult() {
            List<QcReading> inOrder = mixedStream();
            QcStreamEvaluation expected = QcEvaluator.evaluateStream(inOrder);
            for (long seed = 1; seed <= 20; seed++) {
                List<QcReading> shuffled = new ArrayList<>(inOrder);
                Collections.shuffle(shuffled, new java.util.Random(seed));

                assertThat(QcEvaluator.evaluateStream(shuffled)).isEqualTo(expected);
            }
        }

        @Test
        void outputIsInCanonicalOrder() {
            List<QcReading> inOrder = mixedStream();
            List<QcReading> reversed = new ArrayList<>(inOrder);
            Collections.reverse(reversed);

            QcStreamEvaluation result = QcEvaluator.evaluateStream(reversed);

            assertThat(result.readings())
                    .extracting(ReadingEvaluation::readingId)
                    .containsExactlyElementsOf(
                            inOrder.stream().map(QcReading::id).toList());
            assertThat(result.runs())
                    .extracting(RunEvaluation::runId)
                    .containsExactlyElementsOf(
                            inOrder.stream().map(QcReading::runId).distinct().toList());
        }

        /**
         * Two level-1 readings with the same {@code measured_at}: {@code a} has the lower id, but its run was
         * performed later (run ids are UUIDv7, so a later run has a higher id; the engine takes no run time at all)
         * and it arrives first. The {@code (measured_at, id)} order puts {@code a} before {@code b}.
         */
        @Test
        void equalMeasuredAtIsBrokenByIdNotByRunTimeOrArrival() {
            UUID earlierRun = f.id();
            QcReading previous = f.atZ(earlierRun, l1Lot, day(0), "2.3");
            UUID runOfB = f.id(); // performed first
            UUID runOfA = f.id(); // performed later
            Instant tie = day(1);
            QcReading a = f.atZ(runOfA, l1Lot, tie, "-0.5");
            QcReading b = f.atZ(runOfB, l1Lot, tie, "2.4");
            assertThat(QcEvaluator.CANONICAL_ORDER.compare(a, b)).isNegative();

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(b, previous, a));

            // previous, a, b: b follows a (-0.5), so no 2-2s. Ordered by run time it would follow previous (+2.3).
            assertThat(codes(result, a)).isEmpty();
            assertThat(codes(result, b)).containsExactly("1-2s");
            assertThat(result.run(runOfB).status()).isEqualTo(QcRunStatus.WARNING);
            assertThat(result.run(runOfA).status()).isEqualTo(QcRunStatus.ACCEPTED);
        }

        @Test
        void equalMeasuredAtTheOtherWayRound() {
            UUID earlierRun = f.id();
            QcReading previous = f.atZ(earlierRun, l1Lot, day(0), "2.3");
            UUID runOfB = f.id();
            UUID runOfA = f.id();
            Instant tie = day(1);
            QcReading a = f.atZ(runOfA, l1Lot, tie, "2.4");
            QcReading b = f.atZ(runOfB, l1Lot, tie, "-0.5");

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(b, a, previous));

            assertThat(codes(result, a)).containsExactly("1-2s", "2-2s");
            assertThat(codes(result, b)).isEmpty();
            assertThat(result.run(runOfA).status()).isEqualTo(QcRunStatus.REJECTED);
        }

        /** PostgreSQL orders uuid bytewise (unsigned); java.util.UUID.compareTo is signed. The engine follows SQL. */
        @Test
        void idTieBreakIsUnsignedLikePostgresql() {
            UUID lowInSql = UUID.fromString("7fffffff-ffff-7fff-bfff-ffffffffffff");
            UUID highInSql = UUID.fromString("80000000-0000-7000-8000-000000000000");
            assertThat(lowInSql.compareTo(highInSql)).isPositive(); // Java's signed order disagrees with SQL
            assertThat(QcEvaluator.ID_ORDER.compare(lowInSql, highInSql)).isNegative();

            Instant tie = day(1);
            QcReading previous = f.atZ(f.id(), l1Lot, day(0), "2.3");
            QcReading first = QcReading.numeric(lowInSql, f.id(), l1Lot, tie, l1Lot.targetMean());
            QcReading second = QcReading.numeric(
                    highInSql, f.id(), l1Lot, tie, l1Lot.targetMean().add(new BigDecimal("4.8")));

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(second, previous, first));

            assertThat(result.readings())
                    .extracting(ReadingEvaluation::readingId)
                    .containsExactly(previous.id(), lowInSql, highInSql);
            assertThat(codes(result, second)).containsExactly("1-2s");
        }
    }

    @Nested
    class LotChanges {

        @Test
        void aLotChangeResets4_1sAnd10x() {
            QcLotTargets oldLot = f.numericLot(1, "100.0", "2.0");
            QcLotTargets newLot = f.numericLot(1, "101.6", "2.0");
            List<QcReading> readings = new ArrayList<>();
            // 9 readings above the mean (the last 3 beyond +1 SD) in the old lot, then the new lot.
            String[] old = {"0.3", "0.4", "0.5", "0.6", "0.7", "0.8", "1.2", "1.3", "1.4"};
            for (int d = 0; d < old.length; d++) {
                readings.add(f.atZ(f.id(), oldLot, day(d), old[d]));
            }
            String[] fresh = {"1.5", "1.1", "1.2", "1.3", "0.5", "0.4", "0.3", "0.2", "0.6", "0.7"};
            List<QcReading> newReadings = new ArrayList<>();
            for (int d = 0; d < fresh.length; d++) {
                newReadings.add(f.atZ(f.id(), newLot, day(old.length + d), fresh[d]));
            }
            readings.addAll(newReadings);

            QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

            // Without the reset, the first new-lot reading would complete both 4-1s and 10x.
            assertThat(codes(result, newReadings.get(0))).isEmpty();
            assertThat(codes(result, newReadings.get(1))).isEmpty();
            assertThat(codes(result, newReadings.get(2))).isEmpty();
            assertThat(codes(result, newReadings.get(3))).containsExactly("4-1s");
            for (int i = 4; i < 9; i++) {
                assertThat(codes(result, newReadings.get(i))).isEmpty();
            }
            assertThat(codes(result, newReadings.get(9))).containsExactly("10x");
        }

        @Test
        void eachReadingIsScoredAgainstItsOwnLot() {
            QcLotTargets oldLot = f.numericLot(1, "100.0", "2.0");
            QcLotTargets newLot = f.numericLot(1, "104.0", "2.5");
            QcReading old = f.numeric(f.id(), oldLot, day(0), "104.5");
            QcReading fresh = f.numeric(f.id(), newLot, day(1), "104.5");

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(fresh, old));

            assertThat(result.reading(old.id()).zScore()).isEqualByComparingTo("2.25");
            assertThat(result.reading(fresh.id()).zScore()).isEqualByComparingTo("0.2");
        }

        @Test
        void aCrossoverOfTwoLotsOfOneLevelResetsAtEverySwitch() {
            // Both lots of level 1 run side by side: the level's lot changes at every reading, so no sequence forms.
            QcLotTargets oldLot = f.numericLot(1, "100.0", "2.0");
            QcLotTargets newLot = f.numericLot(1, "102.0", "2.0");
            List<QcReading> all = new ArrayList<>();
            for (int d = 0; d < 12; d++) {
                UUID run = f.id();
                all.add(f.atZ(run, oldLot, at(d, 0), "1.5"));
                all.add(f.atZ(run, newLot, at(d, 5), "2.5"));
            }

            QcStreamEvaluation result = QcEvaluator.evaluateStream(all);

            assertThat(all)
                    .allSatisfy(reading -> assertThat(codes(result, reading)).doesNotContain("2-2s", "4-1s", "10x"));
            assertThat(result.runs()).extracting(RunEvaluation::status).containsOnly(QcRunStatus.WARNING);
        }

        @Test
        void returningToAnEarlierLotStartsAFresh2_2sSequence() {
            QcLotTargets lotA = f.numericLot(1, "100.0", "2.0");
            QcLotTargets lotB = f.numericLot(1, "103.0", "2.5");
            QcReading a1 = f.atZ(f.id(), lotA, day(0), "2.2");
            QcReading b = f.atZ(f.id(), lotB, day(1), "0");
            QcReading a2 = f.atZ(f.id(), lotA, day(2), "2.3");

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(a2, b, a1));

            assertThat(codes(result, a2)).containsExactly("1-2s");
            assertThat(result.run(a2.runId()).status()).isEqualTo(QcRunStatus.WARNING);
        }

        @Test
        void returningToAnEarlierLotDoesNotChainBeyondTheSameLimitAcrossLots() {
            QcLotTargets lotA = f.numericLot(1, "100.0", "2.0");
            QcLotTargets lotB = f.numericLot(1, "103.0", "2.5");
            QcReading a1 = f.atZ(f.id(), lotA, day(0), "2.2");
            QcReading b = f.atZ(f.id(), lotB, day(1), "2.4");
            QcReading a2 = f.atZ(f.id(), lotA, day(2), "2.3");
            QcReading a3 = f.atZ(f.id(), lotA, day(3), "2.1");

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(a1, b, a2, a3));

            assertThat(codes(result, b)).containsExactly("1-2s");
            assertThat(codes(result, a2)).containsExactly("1-2s");
            // The sequence restarted at a2, so a3 completes 2-2s with a2.
            assertThat(codes(result, a3)).containsExactly("1-2s", "2-2s");
        }

        @Test
        void returningToAnEarlierLotStartsAFresh4_1sSequence() {
            QcLotTargets lotA = f.numericLot(1, "100.0", "2.0");
            QcLotTargets lotB = f.numericLot(1, "103.0", "2.5");
            List<QcReading> readings = new ArrayList<>();
            int d = 0;
            for (String z : new String[] {"1.2", "1.3", "1.4"}) {
                readings.add(f.atZ(f.id(), lotA, day(d++), z));
            }
            readings.add(f.atZ(f.id(), lotB, day(d++), "1.6"));
            List<QcReading> afterReturn = new ArrayList<>();
            for (String z : new String[] {"1.5", "1.1", "1.2", "1.3"}) {
                afterReturn.add(f.atZ(f.id(), lotA, day(d++), z));
            }
            readings.addAll(afterReturn);

            QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

            assertThat(readings.subList(0, 4))
                    .allSatisfy(reading -> assertThat(codes(result, reading)).isEmpty());
            // Without the reset, the first reading back on lot A would complete 4-1s with the three before B.
            assertThat(codes(result, afterReturn.get(0))).isEmpty();
            assertThat(codes(result, afterReturn.get(1))).isEmpty();
            assertThat(codes(result, afterReturn.get(2))).isEmpty();
            assertThat(codes(result, afterReturn.get(3))).containsExactly("4-1s");
        }

        @Test
        void returningToAnEarlierLotStartsAFresh10xSequence() {
            QcLotTargets lotA = f.numericLot(1, "100.0", "2.0");
            QcLotTargets lotB = f.numericLot(1, "103.0", "2.5");
            List<QcReading> readings = new ArrayList<>();
            int d = 0;
            for (int i = 0; i < 9; i++) {
                readings.add(f.atZ(f.id(), lotA, day(d++), "0.4"));
            }
            readings.add(f.atZ(f.id(), lotB, day(d++), "0.3"));
            List<QcReading> afterReturn = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                afterReturn.add(f.atZ(f.id(), lotA, day(d++), "0.5"));
            }
            readings.addAll(afterReturn);

            QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

            for (int i = 0; i < 9; i++) {
                assertThat(codes(result, afterReturn.get(i))).isEmpty();
            }
            assertThat(codes(result, afterReturn.get(9))).containsExactly("10x");
        }

        @Test
        void aLotSwitchOnOneLevelKeepsTheOtherLevelsSequence() {
            QcLotTargets l1A = f.numericLot(1, "100.0", "2.0");
            QcLotTargets l1B = f.numericLot(1, "103.0", "2.5");
            QcLotTargets l2 = f.numericLot(2, "200.0", "4.0");
            QcLotTargets[] l1Lots = {l1A, l1B, l1A, l1B};
            List<QcReading> readings = new ArrayList<>();
            List<QcReading> level2 = new ArrayList<>();
            for (int d = 0; d < 4; d++) {
                UUID run = f.id();
                readings.add(f.atZ(run, l1Lots[d], at(d, 0), "1.5"));
                QcReading r2 = f.atZ(run, l2, at(d, 5), "-1.4");
                level2.add(r2);
                readings.add(r2);
            }

            QcStreamEvaluation result = QcEvaluator.evaluateStream(readings);

            assertThat(codes(result, level2.get(3))).containsExactly("4-1s");
            assertThat(codes(result, readings.get(6))).isEmpty(); // level 1, day 3: reset at every switch
        }

        /**
         * Level 1 changes lot on day 90, level 2 on day 100 (D29). Across-run rules follow each level's own lots;
         * within-run rules pair levels on different lots, each scored against its own targets.
         */
        @Test
        void staggeredLotChangesPerLevel() {
            QcLotTargets l1A = f.numericLot(1, "100.0", "2.0");
            QcLotTargets l1B = f.numericLot(1, "102.0", "2.5");
            QcLotTargets l2C = f.numericLot(2, "200.0", "4.0");
            QcLotTargets l2D = f.numericLot(2, "196.0", "5.0");
            Map<Integer, String> l1Planted = new TreeMap<>(Map.of(
                    87, "-1.5", 88, "-1.5", 89, "-1.5", // old lot A
                    90, "-1.5", 91, "-1.5", 92, "-1.5", 93, "-1.5", // lot B: 4-1s only on day 93
                    95, "2.2", // within-run 2-2s with L2 on lot C
                    100, "-2.2")); // R-4s with L2 on its new lot D
            Map<Integer, String> l2Planted = new TreeMap<>(Map.of(
                    88, "1.5", 89, "1.5", 90, "1.5", 91, "1.5", // spans L1's change: 4-1s on day 91
                    95, "2.1", 99, "2.3", // lot C
                    100, "2.4")); // lot D: no across-run 2-2s with day 99
            Map<String, QcReading> byKey = new TreeMap<>();
            List<QcReading> readings = new ArrayList<>();
            for (int d = 0; d < 120; d++) {
                UUID run = f.id();
                String z1 = l1Planted.getOrDefault(d, d % 2 == 0 ? "0.5" : "-0.5");
                String z2 = l2Planted.getOrDefault(d, d % 2 == 0 ? "-0.4" : "0.4");
                QcReading r1 = f.atZ(run, d < 90 ? l1A : l1B, at(d, 0), z1);
                QcReading r2 = f.atZ(run, d < 100 ? l2C : l2D, at(d, 5), z2);
                byKey.put(key(1, d), r1);
                byKey.put(key(2, d), r2);
                readings.add(r1);
                readings.add(r2);
            }

            QcStreamEvaluation full = QcEvaluator.evaluateStream(readings);

            Map<String, Set<String>> findings = new TreeMap<>();
            byKey.forEach((key, reading) -> {
                Set<String> codes = codes(full, reading);
                if (!codes.isEmpty()) {
                    findings.put(key, codes);
                }
            });
            assertThat(findings)
                    .containsExactlyInAnyOrderEntriesOf(Map.of(
                            key(2, 91), Set.of("4-1s"),
                            key(1, 93), Set.of("4-1s"),
                            key(1, 95), Set.of("1-2s"),
                            key(2, 95), Set.of("1-2s", "2-2s"),
                            key(2, 99), Set.of("1-2s"),
                            key(1, 100), Set.of("1-2s"),
                            key(2, 100), Set.of("1-2s", "R-4s")));

            // The L1 reading of day 95 (inside the gap between the two changes) entered late, after its L2.
            QcReading lateL1 = byKey.get(key(1, 95));
            List<QcReading> withoutIt = new ArrayList<>(readings);
            withoutIt.remove(lateL1);
            QcStreamEvaluation before = QcEvaluator.evaluateStream(withoutIt);
            assertThat(codes(before, byKey.get(key(2, 95)))).containsExactly("1-2s");
            List<QcReading> enteredLate = new ArrayList<>(withoutIt);
            enteredLate.add(lateL1);

            assertThat(QcEvaluator.evaluateStream(enteredLate)).isEqualTo(full);
        }

        private static String key(int level, int day) {
            return "L" + level + " day " + String.format("%03d", day);
        }
    }

    @Nested
    class KitControls {

        private final QcLotTargets positive = f.kitLot("POS");
        private final QcLotTargets negative = f.kitLot("NEG");

        @Test
        void matchingControlsAccept() {
            UUID run = f.id();
            QcReading pos = f.kit(run, positive, at(0, 0), "POS");
            QcReading neg = f.kit(run, negative, at(0, 3), "NEG");

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(pos, neg));

            assertThat(result.reading(pos.id()).zScore()).isNull();
            assertThat(result.reading(neg.id()).zScore()).isNull();
            assertThat(codes(result, pos)).isEmpty();
            assertThat(codes(result, neg)).isEmpty();
            assertThat(result.run(run).status()).isEqualTo(QcRunStatus.ACCEPTED);
        }

        @Test
        void aMismatchRejectsTheRunWithNoZScore() {
            UUID run = f.id();
            QcReading pos = f.kit(run, positive, at(0, 0), "NEG");
            QcReading neg = f.kit(run, negative, at(0, 3), "NEG");

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(pos, neg));

            assertThat(result.reading(pos.id()).zScore()).isNull();
            assertThat(codes(result, pos)).containsExactly("KIT_CONTROL_MISMATCH");
            assertThat(codes(result, neg)).isEmpty();
            assertThat(result.run(run).status()).isEqualTo(QcRunStatus.REJECTED);
        }

        @Test
        void anEquivocalNegativeControlIsAMismatchToo() {
            UUID run = f.id();
            QcReading neg = f.kit(run, negative, at(0, 0), "EQV");

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(neg));

            assertThat(codes(result, neg)).containsExactly("KIT_CONTROL_MISMATCH");
            assertThat(result.run(run).status()).isEqualTo(QcRunStatus.REJECTED);
        }

        @Test
        void aMismatchDoesNotCarryIntoTheNextRun() {
            QcReading failed = f.kit(f.id(), positive, day(0), "NEG");
            QcReading next = f.kit(f.id(), positive, day(1), "POS");

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(failed, next));

            assertThat(result.run(failed.runId()).status()).isEqualTo(QcRunStatus.REJECTED);
            assertThat(result.run(next.runId()).status()).isEqualTo(QcRunStatus.ACCEPTED);
        }
    }

    /** Limit controls (D107) beside numeric ones; the vectors K1-K18 are in QcEvaluatorKitLimitVectorsTest. */
    @Nested
    class LimitControls {

        private final QcLotTargets l1Lot = f.numericLot(1, "100.0", "2.0");
        private final QcLotTargets l2Lot = f.numericLot(2, "200.0", "4.0");
        private final QcLotTargets ncMean = f.limitLot(1, LimitSide.BELOW, "0.150");
        private final QcLotTargets highestNc = f.limitLot(2, LimitSide.BELOW, "0.170");
        private final QcLotTargets abPc = f.limitLot(3, LimitSide.ABOVE, "0.900");
        private final QcLotTargets agPc = f.limitLot(4, LimitSide.ABOVE, "0.900");

        /**
         * Twelve daily numeric runs (levels 1 and 2) that build 1-2s, 2-2s across runs, 4-1s and 10x on level 1 and
         * R-4s within a run, evaluated alone and then with limit readings of another test (levels 1 to 4, the same
         * level numbers) interleaved between them, some outside their limits: every numeric reading and run evaluates
         * identically, and the limit readings get only KIT_LIMIT and no z-score.
         */
        @Test
        void aNumericStreamEvaluatesIdenticallyWithLimitLotsOfAnotherTestPresent() {
            String[] level1 = {"1.2", "1.5", "1.1", "1.3", "1.4", "1.6", "2.2", "2.3", "1.2", "1.1", "2.4", "0.5"};
            String[] level2 = {"0.2", "-0.4", "0.1", "-1.0", "0.3", "0.0", "-0.2", "0.4", "-0.1", "0.2", "-2.3", "0.1"};
            List<QcReading> numeric = new ArrayList<>();
            for (int day = 0; day < level1.length; day++) {
                UUID run = f.id();
                numeric.add(f.atZ(run, l1Lot, at(day, 0), level1[day]));
                numeric.add(f.atZ(run, l2Lot, at(day, 5), level2[day]));
            }
            List<QcReading> limits = new ArrayList<>();
            for (int day = 0; day < level1.length; day++) {
                UUID run = f.id();
                // Between the numeric run's two levels, and on day 3 and day 7 outside the kit's limits.
                limits.add(f.limit(run, ncMean, at(day, 2), day == 3 ? "0.150" : "0.065"));
                limits.add(f.limit(run, highestNc, at(day, 2), "0.090"));
                limits.add(f.limit(run, abPc, at(day, 2), "2.100"));
                limits.add(f.limit(run, agPc, at(day, 2), day == 7 ? "0.840" : "1.700"));
            }
            List<QcReading> mixed = new ArrayList<>(numeric);
            mixed.addAll(limits);
            Collections.shuffle(mixed, new java.util.Random(20261116L));

            QcStreamEvaluation alone = QcEvaluator.evaluateStream(numeric);
            QcStreamEvaluation together = QcEvaluator.evaluateStream(mixed);

            // The numeric stream is not trivial: it breaks warning and reject rules of every kind.
            assertThat(alone.runs())
                    .flatExtracting(RunEvaluation::violations)
                    .contains(
                            QcViolation.RULE_1_2S,
                            QcViolation.RULE_2_2S,
                            QcViolation.RULE_R_4S,
                            QcViolation.RULE_4_1S,
                            QcViolation.RULE_10X);
            for (QcReading reading : numeric) {
                assertThat(together.reading(reading.id())).isEqualTo(alone.reading(reading.id()));
                assertThat(together.run(reading.runId())).isEqualTo(alone.run(reading.runId()));
            }
            for (QcReading reading : limits) {
                assertThat(together.reading(reading.id()).zScore()).isNull();
                assertThat(together.reading(reading.id()).violations()).isSubsetOf(Set.of(QcViolation.KIT_LIMIT));
            }
            assertThat(limits.stream()
                            .filter(reading ->
                                    !together.reading(reading.id()).violations().isEmpty())
                            .map(reading -> reading.lot().level() + "@" + reading.measuredAt()))
                    .containsExactlyInAnyOrder("1@" + at(3, 2), "4@" + at(7, 2));
        }

        @Test
        void aLimitLotNeedsALevelFromOneToNine() {
            for (Integer level : new Integer[] {null, 0, 10}) {
                QcLotTargets lot = new QcLotTargets(
                        f.id(), ControlType.LIMIT, level, null, null, null, LimitSide.BELOW, new BigDecimal("0.150"));
                assertThatThrownBy(() -> QcEvaluator.evaluateStream(List.of(f.limit(f.id(), lot, day(0), "0.1"))))
                        .as("level %s", level)
                        .isInstanceOf(InvalidQcStreamException.class)
                        .hasMessageContaining("control level");
            }
        }

        @Test
        void aLimitReadingNeedsANumericValueAndNoText() {
            QcReading text = new QcReading(f.id(), f.id(), ncMean, day(0), null, "NEG");
            QcReading both = new QcReading(f.id(), f.id(), ncMean, day(0), new BigDecimal("0.1"), "NEG");

            assertThatThrownBy(() -> QcEvaluator.evaluateStream(List.of(text)))
                    .isInstanceOf(InvalidQcStreamException.class)
                    .hasMessageContaining("numeric value")
                    .hasMessageContaining("LIMIT");
            assertThatThrownBy(() -> QcEvaluator.evaluateStream(List.of(both)))
                    .isInstanceOf(InvalidQcStreamException.class);
        }

        @Test
        void oneLimitLotIdWithAnotherSideOrLimitIsRefused() {
            QcLotTargets below = QcLotTargets.limit(ncMean.lotId(), 1, LimitSide.BELOW, new BigDecimal("0.150"));
            QcLotTargets above = QcLotTargets.limit(ncMean.lotId(), 1, LimitSide.ABOVE, new BigDecimal("0.150"));
            QcLotTargets otherLimit = QcLotTargets.limit(ncMean.lotId(), 1, LimitSide.BELOW, new BigDecimal("0.160"));
            QcLotTargets sameLimitOtherScale =
                    QcLotTargets.limit(ncMean.lotId(), 1, LimitSide.BELOW, new BigDecimal("0.15"));

            assertThatThrownBy(() -> QcEvaluator.evaluateStream(
                            List.of(f.limit(f.id(), below, day(0), "0.1"), f.limit(f.id(), above, day(1), "0.1"))))
                    .isInstanceOf(InvalidQcStreamException.class)
                    .hasMessageContaining("different targets");
            assertThatThrownBy(() -> QcEvaluator.evaluateStream(
                            List.of(f.limit(f.id(), below, day(0), "0.1"), f.limit(f.id(), otherLimit, day(1), "0.1"))))
                    .isInstanceOf(InvalidQcStreamException.class)
                    .hasMessageContaining("different targets");
            assertThat(QcEvaluator.evaluateStream(List.of(
                                    f.limit(f.id(), below, day(0), "0.1"),
                                    f.limit(f.id(), sameLimitOtherScale, day(1), "0.1")))
                            .readings())
                    .hasSize(2);
        }
    }

    @Nested
    class RunStatusMatrix {

        private final QcLotTargets l1Lot = f.numericLot(1, "100.0", "2.0");
        private final QcLotTargets l2Lot = f.numericLot(2, "200.0", "4.0");

        private QcRunStatus statusOfRun(String z1, String z2) {
            UUID run = f.id();
            List<QcReading> readings = List.of(f.atZ(run, l1Lot, at(0, 0), z1), f.atZ(run, l2Lot, at(0, 5), z2));
            return QcEvaluator.evaluateStream(readings).run(run).status();
        }

        @Test
        void noRuleIsAccepted() {
            assertThat(statusOfRun("1.9", "-1.9")).isEqualTo(QcRunStatus.ACCEPTED);
        }

        @Test
        void only1_2sIsWarning() {
            assertThat(statusOfRun("2.5", "0.1")).isEqualTo(QcRunStatus.WARNING);
        }

        @Test
        void a1_3sIsRejected() {
            assertThat(statusOfRun("0.1", "-3.2")).isEqualTo(QcRunStatus.REJECTED);
        }

        @Test
        void withinRunRulesAreRejected() {
            assertThat(statusOfRun("2.1", "2.1")).isEqualTo(QcRunStatus.REJECTED);
            assertThat(statusOfRun("2.1", "-2.1")).isEqualTo(QcRunStatus.REJECTED);
        }

        @Test
        void aRejectRuleWithoutAnyWarningIsRejected() {
            List<QcReading> readings = new ArrayList<>();
            UUID lastRun = null;
            for (int d = 0; d < 4; d++) {
                lastRun = f.id();
                readings.add(f.atZ(lastRun, l1Lot, at(d, 0), "-1.4"));
                readings.add(f.atZ(lastRun, l2Lot, at(d, 5), "0.3"));
            }

            RunEvaluation run = QcEvaluator.evaluateStream(readings).run(lastRun);

            assertThat(run.violations()).containsExactly(QcViolation.RULE_4_1S);
            assertThat(run.status()).isEqualTo(QcRunStatus.REJECTED);
        }

        @Test
        void aKitMismatchIsRejected() {
            QcLotTargets kit = f.kitLot("POS");
            UUID run = f.id();

            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(f.kit(run, kit, day(0), "NEG")));

            assertThat(result.run(run).status()).isEqualTo(QcRunStatus.REJECTED);
        }

        @Test
        void neverClosed() {
            // CLOSED is a review outcome (S2.3a, QcReviewState), never a derived status: since V12 the status has
            // only the three derived values, and the evaluator produces each of them.
            List<QcRunStatus> statuses = List.of(
                    statusOfRun("0", "0"), statusOfRun("2.5", "0"), statusOfRun("3.5", "0"), statusOfRun("2.1", "2.1"));
            assertThat(QcRunStatus.values())
                    .containsExactly(QcRunStatus.ACCEPTED, QcRunStatus.WARNING, QcRunStatus.REJECTED);
            assertThat(statuses)
                    .containsExactly(
                            QcRunStatus.ACCEPTED, QcRunStatus.WARNING, QcRunStatus.REJECTED, QcRunStatus.REJECTED);
        }
    }

    @Nested
    class Validation {

        private final QcLotTargets lot = f.numericLot(1, "100.0", "2.0");

        @Test
        void anEmptyStreamGivesAnEmptyEvaluation() {
            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of());

            assertThat(result.readings()).isEmpty();
            assertThat(result.runs()).isEmpty();
        }

        @Test
        void duplicateReadingIdsAreRefused() {
            QcReading reading = f.numeric(f.id(), lot, day(0), "100.0");

            assertThatThrownBy(() -> QcEvaluator.evaluateStream(List.of(reading, reading)))
                    .isInstanceOf(InvalidQcStreamException.class)
                    .hasMessageContaining("more than once");
        }

        @Test
        void oneLotIdWithTwoDifferentTargetsIsRefused() {
            QcLotTargets changed = QcLotTargets.numeric(lot.lotId(), 1, new BigDecimal("101.0"), lot.targetSd());
            List<QcReading> readings =
                    List.of(f.numeric(f.id(), lot, day(0), "100.0"), f.numeric(f.id(), changed, day(1), "100.0"));

            assertThatThrownBy(() -> QcEvaluator.evaluateStream(readings))
                    .isInstanceOf(InvalidQcStreamException.class)
                    .hasMessageContaining("different targets");
        }

        @Test
        void aNumericLotNeedsALevelAndTargets() {
            assertThatThrownBy(() -> QcEvaluator.evaluateStream(List.of(f.numeric(
                            f.id(),
                            QcLotTargets.numeric(f.id(), 0, new BigDecimal("1"), BigDecimal.ONE),
                            day(0),
                            "1.0"))))
                    .isInstanceOf(InvalidQcStreamException.class)
                    .hasMessageContaining("level");
            assertThatThrownBy(() -> QcEvaluator.evaluateStream(List.of(
                            f.numeric(f.id(), QcLotTargets.numeric(f.id(), 1, null, BigDecimal.ONE), day(0), "1.0"))))
                    .isInstanceOf(InvalidQcStreamException.class)
                    .hasMessageContaining("target mean");
        }

        @Test
        void aReadingMustMatchItsLotsControlType() {
            QcLotTargets kit = f.kitLot("POS");

            assertThatThrownBy(() -> QcEvaluator.evaluateStream(List.of(f.kit(f.id(), lot, day(0), "POS"))))
                    .isInstanceOf(InvalidQcStreamException.class);
            assertThatThrownBy(() -> QcEvaluator.evaluateStream(List.of(f.numeric(f.id(), kit, day(0), "1.0"))))
                    .isInstanceOf(InvalidQcStreamException.class);
        }

        @Test
        void aKitLotNeedsAnExpectedValue() {
            QcLotTargets noExpected = QcLotTargets.categorical(f.id(), " ");

            assertThatThrownBy(() -> QcEvaluator.evaluateStream(List.of(f.kit(f.id(), noExpected, day(0), "POS"))))
                    .isInstanceOf(InvalidQcStreamException.class)
                    .hasMessageContaining("expected value");
        }

        @Test
        void missingFieldsAreRefused() {
            assertThatThrownBy(() -> QcEvaluator.evaluateStream(
                            List.of(QcReading.numeric(f.id(), f.id(), lot, null, BigDecimal.ONE))))
                    .isInstanceOf(InvalidQcStreamException.class)
                    .hasMessageContaining("measured at");
            assertThatThrownBy(() -> QcEvaluator.evaluateStream(
                            List.of(QcReading.numeric(f.id(), null, lot, day(0), BigDecimal.ONE))))
                    .isInstanceOf(InvalidQcStreamException.class)
                    .hasMessageContaining("run");
            assertThatThrownBy(() -> QcEvaluator.evaluateStream(java.util.Arrays.asList((QcReading) null)))
                    .isInstanceOf(InvalidQcStreamException.class);
        }

        @Test
        void aRunIsEvaluatedOnlyFromReadingsThatShareIt() {
            // Unknown runs are not invented: lookups of a run without readings fail clearly.
            QcStreamEvaluation result = QcEvaluator.evaluateStream(List.of(f.numeric(f.id(), lot, day(0), "100.0")));

            assertThatThrownBy(() -> result.run(f.id())).isInstanceOf(java.util.NoSuchElementException.class);
            assertThatThrownBy(() -> result.reading(f.id())).isInstanceOf(java.util.NoSuchElementException.class);
        }
    }
}

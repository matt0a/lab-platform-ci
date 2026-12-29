package gy.gov.moh.nphrl.labplatform.qc.internal.evaluation;

import static gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamFixture.at;
import static gy.gov.moh.nphrl.labplatform.qc.internal.evaluation.QcStreamFixture.codes;
import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.qc.internal.QcRunStatus;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * A stream of 1,099 readings (one test, two levels, one lot each) with rule patterns placed across the positions
 * where 500-reading batches would end (plan S2.2, S2.3b). Run 0 has only level 1, so from run 1 on level 1 of run
 * {@code r} is reading {@code 2r - 1} and level 2 is reading {@code 2r} (0-based): runs 250 and 500 straddle the
 * edges after readings 499 and 999.
 *
 * <p>Background noise alternates sign from run to run, so the only findings are the planted ones:
 *
 * <ul>
 *   <li>level 1, runs 245-254: ten readings above the mean → 10x on run 254 (spans the edge at 500);
 *   <li>run 250: level 1 at +2.4, level 2 at -2.3 → R-4s on level 2 (the run straddles the edge at 500);
 *   <li>level 2, runs 499-500: +2.3 then +2.2 → 2-2s across runs (spans the edge at 1000);
 *   <li>run 500: level 1 at +2.1 with level 2 at +2.2 → 2-2s within the run too (straddles the edge at 1000);
 *   <li>level 1, runs 498-501: +1.2, +1.3, +2.1, +1.4 → 4-1s on run 501 (spans the edge at 1000).
 * </ul>
 *
 * Evaluating the whole stream, growing prefixes ending at the batch edges, chronological one-by-one entry and
 * shuffled entry with re-evaluation must all give the same result.
 */
class QcEvaluatorLargeStreamTest {

    private static final int RUNS = 550;

    private final QcStreamFixture f = new QcStreamFixture();
    private final QcLotTargets level1 = f.numericLot(1, "100.0", "2.0");
    private final QcLotTargets level2 = f.numericLot(2, "200.0", "4.0");
    private final Map<String, QcReading> byKey = new HashMap<>();
    private final List<QcReading> stream = build();

    private List<QcReading> build() {
        Map<Integer, String> l1 = new HashMap<>();
        for (int r = 245; r <= 254; r++) {
            l1.put(r, String.format(Locale.ROOT, "0.%d", 3 + (r % 6)));
        }
        l1.put(244, "-0.4");
        l1.put(250, "2.4");
        l1.put(498, "1.2");
        l1.put(499, "1.3");
        l1.put(500, "2.1");
        l1.put(501, "1.4");
        Map<Integer, String> l2 = Map.of(250, "-2.3", 499, "2.3", 500, "2.2");

        Random noise = new Random(20261116L);
        List<QcReading> readings = new ArrayList<>();
        for (int r = 0; r < RUNS; r++) {
            UUID run = f.id();
            String m1 = String.format(Locale.ROOT, "0.%d", 1 + noise.nextInt(9));
            String m2 = String.format(Locale.ROOT, "0.%d", 1 + noise.nextInt(9));
            String z1 = l1.getOrDefault(r, (r % 2 == 0 ? "" : "-") + m1);
            String z2 = l2.getOrDefault(r, (r % 2 == 0 ? "-" : "") + m2);
            QcReading r1 = f.atZ(run, level1, at(r, 0), z1);
            readings.add(r1);
            byKey.put(key(1, r), r1);
            if (r > 0) {
                QcReading r2 = f.atZ(run, level2, at(r, 5), z2);
                readings.add(r2);
                byKey.put(key(2, r), r2);
            }
        }
        return List.copyOf(readings);
    }

    private static String key(int level, int run) {
        return String.format(Locale.ROOT, "L%d run %03d", level, run);
    }

    private QcReading reading(int level, int run) {
        return byKey.get(key(level, run));
    }

    @Test
    void theFixtureStraddlesTheBatchEdges() {
        assertThat(stream).hasSize(1099);
        assertThat(stream.get(499)).isEqualTo(reading(1, 250));
        assertThat(stream.get(500)).isEqualTo(reading(2, 250));
        assertThat(stream.get(999)).isEqualTo(reading(1, 500));
        assertThat(stream.get(1000)).isEqualTo(reading(2, 500));
    }

    @Test
    void theWholeStreamGivesExactlyThePlantedFindings() {
        QcStreamEvaluation full = QcEvaluator.evaluateStream(stream);

        Map<String, Set<String>> findings = new TreeMap<>();
        byKey.forEach((key, reading) -> {
            Set<String> codes = codes(full, reading);
            if (!codes.isEmpty()) {
                findings.put(key, codes);
            }
        });
        assertThat(findings)
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        key(1, 254), Set.of("10x"),
                        key(1, 250), Set.of("1-2s"),
                        key(2, 250), Set.of("1-2s", "R-4s"),
                        key(2, 499), Set.of("1-2s"),
                        key(1, 500), Set.of("1-2s"),
                        key(2, 500), Set.of("1-2s", "2-2s"),
                        key(1, 501), Set.of("4-1s")));
        assertThat(full.runs()).hasSize(RUNS);
        assertThat(full.run(reading(1, 250).runId()).status()).isEqualTo(QcRunStatus.REJECTED);
        assertThat(full.run(reading(1, 499).runId()).status()).isEqualTo(QcRunStatus.WARNING);
    }

    @Test
    void growingPrefixesEndingAtTheBatchEdgesAgreeWithTheWholeStream() {
        QcStreamEvaluation full = QcEvaluator.evaluateStream(stream);

        for (int size : new int[] {500, 1000, stream.size()}) {
            QcStreamEvaluation prefix = QcEvaluator.evaluateStream(stream.subList(0, size));

            // A reading's evaluation depends only on the readings before it in (measured_at, id) order.
            assertThat(prefix.readings()).isEqualTo(full.readings().subList(0, size));
        }
        assertThat(QcEvaluator.evaluateStream(stream)).isEqualTo(full);
    }

    @Test
    void chronologicalEntryOneByOneAgreesWithTheWholeStream() {
        QcStreamEvaluation full = QcEvaluator.evaluateStream(stream);

        QcStreamEvaluation last = null;
        for (int i = 1; i <= stream.size(); i++) {
            last = QcEvaluator.evaluateStream(stream.subList(0, i));
            QcReading entered = stream.get(i - 1);

            assertThat(last.reading(entered.id())).isEqualTo(full.reading(entered.id()));
        }
        assertThat(last).isEqualTo(full);
    }

    @Test
    void outOfOrderEntryWithReEvaluationAgreesWithTheWholeStream() {
        QcStreamEvaluation full = QcEvaluator.evaluateStream(stream);
        List<QcReading> arrival = new ArrayList<>(stream);
        Collections.shuffle(arrival, new Random(7));

        List<QcReading> entered = new ArrayList<>();
        QcStreamEvaluation last = null;
        for (QcReading reading : arrival) {
            entered.add(reading);
            last = QcEvaluator.evaluateStream(entered);
        }

        assertThat(last).isEqualTo(full);
    }

    /** Proves the placement matters: evaluating a 500-reading batch on its own loses the patterns at its edges. */
    @Test
    void independentBatchesWouldMissThePatternsAtTheirEdges() {
        QcStreamEvaluation full = QcEvaluator.evaluateStream(stream);
        QcStreamEvaluation secondBatchAlone = QcEvaluator.evaluateStream(stream.subList(500, 1000));
        QcStreamEvaluation thirdBatchAlone = QcEvaluator.evaluateStream(stream.subList(1000, stream.size()));

        assertThat(codes(full, reading(1, 254))).contains("10x");
        assertThat(codes(secondBatchAlone, reading(1, 254))).doesNotContain("10x");
        assertThat(codes(full, reading(2, 250))).contains("R-4s");
        assertThat(codes(secondBatchAlone, reading(2, 250))).doesNotContain("R-4s");
        assertThat(codes(full, reading(2, 500))).contains("2-2s");
        assertThat(codes(thirdBatchAlone, reading(2, 500))).doesNotContain("2-2s");
        assertThat(codes(full, reading(1, 501))).contains("4-1s");
        assertThat(codes(thirdBatchAlone, reading(1, 501))).doesNotContain("4-1s");
    }
}

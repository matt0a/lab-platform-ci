package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Lot;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Measurement;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * A deliberately separate, straightforward evaluation of the lab-qc-statistics Westgard rules over generated QC
 * data (exact z-scores from the stored values and lot targets), used only to check the seed. Not the stage-2
 * engine. Findings are strings such as {@code "glucose L2 day 153 4-1s"} or {@code "creatinine day 40 R-4s"}.
 */
final class ReferenceRejectRules {

    private static final BigDecimal TWO = BigDecimal.valueOf(2);
    private static final BigDecimal THREE = BigDecimal.valueOf(3);

    private ReferenceRejectRules() {}

    /** Exact z-score of a numeric reading against its lot. */
    static BigDecimal z(Measurement measurement, Lot lot) {
        return measurement.valueNumeric().subtract(lot.targetMean()).divide(lot.targetSd(), MathContext.DECIMAL128);
    }

    /** Every 1-2s warning: {@code "<test> L<level> day <d> 1-2s"}. */
    static TreeSet<String> warnings(QcSeedData data) {
        Map<java.util.UUID, Lot> lots = lots(data);
        TreeSet<String> findings = new TreeSet<>();
        for (Measurement m : numeric(data)) {
            Lot lot = lots.get(m.lotId());
            if (z(m, lot).abs().compareTo(TWO) > 0) {
                findings.add(lot.testCode() + " L" + lot.level() + " day " + m.day() + " 1-2s");
            }
        }
        return findings;
    }

    /** Every reject finding: 1-3s, 2-2s (across runs and within a run), R-4s, 4-1s, 10x. */
    static TreeSet<String> rejects(QcSeedData data) {
        Map<java.util.UUID, Lot> lots = lots(data);
        TreeSet<String> findings = new TreeSet<>();
        // Across runs: per lot (= per test and level and lot), in time order.
        Map<java.util.UUID, List<Measurement>> byLot = numeric(data).stream()
                .sorted(Comparator.comparing(Measurement::measuredAt).thenComparing(Measurement::id))
                .collect(Collectors.groupingBy(Measurement::lotId));
        byLot.forEach((lotId, readings) -> {
            Lot lot = lots.get(lotId);
            List<BigDecimal> zs = readings.stream().map(m -> z(m, lot)).toList();
            for (int i = 0; i < zs.size(); i++) {
                String where = lot.testCode() + " L" + lot.level() + " day "
                        + readings.get(i).day() + " ";
                BigDecimal z = zs.get(i);
                if (z.abs().compareTo(THREE) > 0) {
                    findings.add(where + "1-3s");
                }
                if (i >= 1 && sameSideBeyond(zs.subList(i - 1, i + 1), TWO)) {
                    findings.add(where + "2-2s");
                }
                if (i >= 3 && sameSideBeyond(zs.subList(i - 3, i + 1), BigDecimal.ONE)) {
                    findings.add(where + "4-1s");
                }
                if (i >= 9 && sameSideBeyond(zs.subList(i - 9, i + 1), BigDecimal.ZERO)) {
                    findings.add(where + "10x");
                }
            }
        });
        // Within a run: every pair of levels.
        Map<java.util.UUID, List<Measurement>> byRun =
                numeric(data).stream().collect(Collectors.groupingBy(Measurement::runId));
        byRun.values().forEach(readings -> {
            for (int a = 0; a < readings.size(); a++) {
                for (int b = a + 1; b < readings.size(); b++) {
                    Measurement first = readings.get(a);
                    Lot lot = lots.get(first.lotId());
                    BigDecimal za = z(first, lot);
                    BigDecimal zb = z(readings.get(b), lots.get(readings.get(b).lotId()));
                    String where = lot.testCode() + " day " + first.day() + " ";
                    if (sameSideBeyond(List.of(za, zb), TWO)) {
                        findings.add(where + "2-2s within run");
                    }
                    if ((za.compareTo(TWO) > 0 && zb.compareTo(TWO.negate()) < 0)
                            || (za.compareTo(TWO.negate()) < 0 && zb.compareTo(TWO) > 0)) {
                        findings.add(where + "R-4s");
                    }
                }
            }
        });
        return findings;
    }

    private static boolean sameSideBeyond(List<BigDecimal> zs, BigDecimal limit) {
        return zs.stream().allMatch(z -> z.compareTo(limit) > 0)
                || zs.stream().allMatch(z -> z.compareTo(limit.negate()) < 0);
    }

    private static List<Measurement> numeric(QcSeedData data) {
        return data.measurements().stream()
                .filter(m -> m.controlType().equals(QcSeedData.NUMERIC))
                .toList();
    }

    private static Map<java.util.UUID, Lot> lots(QcSeedData data) {
        return data.lots().stream().collect(Collectors.toMap(Lot::id, Function.identity()));
    }

    /** The findings for days {@code from..to} inclusive, as a list (for readable assertions). */
    static List<String> range(String prefix, int from, int to, String rule) {
        List<String> findings = new ArrayList<>();
        for (int day = from; day <= to; day++) {
            findings.add(prefix + " day " + day + " " + rule);
        }
        return findings;
    }
}

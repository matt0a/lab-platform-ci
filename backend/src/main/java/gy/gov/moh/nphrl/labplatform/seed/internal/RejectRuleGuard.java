package gy.gov.moh.nphrl.labplatform.seed.internal;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Keeps the seed's normal noise free of accidental Westgard <em>reject</em> patterns (lab-qc-statistics skill), so
 * the planted problems are the only ones the demo shows. Not the QC engine (stage 2): a generator-side filter that
 * decides whether a candidate z-score may be used. Definitions as in the skill ("beyond k SD" is strictly
 * {@code |z| > k}; sequences are per lot and level, in time order):
 *
 * <ul>
 *   <li>1-3s: {@code |z| > 3};
 *   <li>2-2s across runs: this and the previous reading beyond the same 2 SD limit; within a run: this and another
 *       level of the same run;
 *   <li>R-4s: within a run, one level above +2 SD and another below -2 SD;
 *   <li>4-1s: this and the 3 previous readings beyond the same 1 SD limit;
 *   <li>10x: this and the 9 previous readings on the same side of the mean.
 * </ul>
 *
 * 1-2s ({@code |z| > 2}) is a warning, not a reject rule, and is allowed.
 */
final class RejectRuleGuard {

    static final String TWO_2S = "2-2s";
    static final String FOUR_1S = "4-1s";
    static final String TEN_X = "10x";

    private RejectRuleGuard() {}

    /**
     * True if {@code z} would complete a reject rule: alone (1-3s), with the previous readings of its lot and level
     * ({@code previous}, oldest first) or with the other levels' readings in its run ({@code otherLevels}).
     */
    static boolean rejects(List<Double> previous, double z, Collection<Double> otherLevels) {
        if (Math.abs(z) > 3) {
            return true;
        }
        if (!acrossRun(previous, z).isEmpty()) {
            return true;
        }
        for (double other : otherLevels) {
            boolean sameLimit = (other > 2 && z > 2) || (other < -2 && z < -2);
            boolean range = (other > 2 && z < -2) || (other < -2 && z > 2);
            if (sameLimit || range) {
                return true;
            }
        }
        return false;
    }

    /** The across-run sequence rules (2-2s, 4-1s, 10x) that {@code z} completes after {@code previous}. */
    static Set<String> acrossRun(List<Double> previous, double z) {
        Set<String> rules = new LinkedHashSet<>();
        int n = previous.size();
        if (n >= 1) {
            double last = previous.get(n - 1);
            if ((last > 2 && z > 2) || (last < -2 && z < -2)) {
                rules.add(TWO_2S);
            }
        }
        if (n >= 3 && allBeyond(previous.subList(n - 3, n), z, 1)) {
            rules.add(FOUR_1S);
        }
        if (n >= 9 && allBeyond(previous.subList(n - 9, n), z, 0)) {
            rules.add(TEN_X);
        }
        return rules;
    }

    /**
     * True if putting {@code candidate} after {@code previous} changes the across-run rules of a following block of
     * planted readings ({@code planted}, consecutive, oldest first) compared with the block on its own: the
     * candidate would turn the planted pattern into a different one (e.g. 10x one day early).
     */
    static boolean disturbsPlanted(List<Double> previous, double candidate, List<Double> planted) {
        List<Double> withCandidate = new ArrayList<>(previous);
        withCandidate.add(candidate);
        for (int i = 0; i < planted.size(); i++) {
            List<Double> blockBefore = planted.subList(0, i);
            List<Double> history = new ArrayList<>(withCandidate);
            history.addAll(blockBefore);
            if (!acrossRun(history, planted.get(i)).equals(acrossRun(blockBefore, planted.get(i)))) {
                return true;
            }
        }
        return false;
    }

    private static boolean allBeyond(List<Double> previous, double z, double limit) {
        boolean high = z > limit && previous.stream().allMatch(value -> value > limit);
        boolean low = z < -limit && previous.stream().allMatch(value -> value < -limit);
        return high || low;
    }
}

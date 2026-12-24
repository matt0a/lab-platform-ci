package gy.gov.moh.nphrl.labplatform.privacyplanted;

import gy.gov.moh.nphrl.labplatform.privacy.PlotValues;
import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import gy.gov.moh.nphrl.labplatform.privacy.ShownRate;
import gy.gov.moh.nphrl.labplatform.privacy.ShownText;
import java.util.List;

/**
 * Planted violations of {@code PrivacyArchitectureTest}'s accessor and narrow-reader rules (plan M4.8a), outside
 * {@code privacy}, each in its own class so the test can name which one is refused; and one control that uses only the
 * queries and the formatter, which no rule refuses. Never called.
 */
public final class PlantedReaders {

    private PlantedReaders() {}

    /** Reads a shown number by a call, to add two counts. */
    public static final class ReadsByCall {

        private ReadsByCall() {}

        static long sum(ShownCount first, ShownCount second) {
            return first.value() + second.value();
        }
    }

    /** Reads a shown number by a method reference passed to a stream ({@code .map(ShownCount::value)}). */
    public static final class ReadsByMethodReference {

        private ReadsByMethodReference() {}

        static long sum(List<ShownCount> counts) {
            return counts.stream()
                    .map(ShownCount::value)
                    .mapToLong(Long::longValue)
                    .sum();
        }
    }

    /** Reads a rate's bound by a call. */
    public static final class ReadsARateBound {

        private ReadsARateBound() {}

        static boolean wide(ShownRate rate) {
            return rate.upper() - rate.lower() > 0.1;
        }
    }

    /** Plots from a class that is not on {@code PLOT_VALUE_READERS}, by a call. */
    public static final class PlotsByCall {

        private PlotsByCall() {}

        static Long point(ShownCount count) {
            return PlotValues.count(count);
        }
    }

    /** Plots from a class that is not on {@code PLOT_VALUE_READERS}, by a method reference ({@code PlotValues::count}). */
    public static final class PlotsByMethodReference {

        private PlotsByMethodReference() {}

        static List<Long> points(List<ShownCount> counts) {
            return counts.stream().map(PlotValues::count).toList();
        }
    }

    /** The control: decides and formats through the queries and {@code ShownText} only. */
    public static final class UsesQueriesAndText {

        private UsesQueriesAndText() {}

        static String text(ShownCount count, ShownRate rate) {
            if (count.isZero() || rate.isHidden() || rate.hasNoTests()) {
                return ShownText.count(count);
            }
            return ShownText.count(count, "result", "results");
        }
    }
}

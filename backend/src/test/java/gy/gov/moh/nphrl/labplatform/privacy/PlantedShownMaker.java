package gy.gov.moh.nphrl.labplatform.privacy;

import java.util.function.BiFunction;

/**
 * Planted violations of {@code PrivacyArchitectureTest}'s constructor rule (plan M4.8a): a class other than
 * {@link SmallCounts} that makes a shown value, by a call and by a constructor reference, and one other than
 * {@link ShownText} that makes a mark. In the test sources' {@code privacy} package only because the constructors are
 * package-private; never used by a test as a shown value.
 */
public final class PlantedShownMaker {

    private PlantedShownMaker() {}

    /** A second maker of shown values, by a call. */
    static ShownCount makesACount() {
        return new ShownCount(3L, null);
    }

    /** A second maker of shown values, by a constructor reference. */
    public static final class ByReference {

        private ByReference() {}

        static BiFunction<Long, Integer, ShownCount> maker() {
            return ShownCount::new;
        }
    }

    /** A second maker of figure marks. */
    public static final class MarkMaker {

        private MarkMaker() {}

        static FigureMark makesAMark() {
            return new FigureMark(FigureMark.Kind.COUNT, "planted");
        }
    }
}

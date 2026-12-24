package gy.gov.moh.nphrl.labplatform.privacyplantedclosed;

import com.fasterxml.jackson.annotation.JsonValue;
import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import java.util.List;
import java.util.OptionalLong;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s type rule from the privacy review of unit M4-C2, finding 1, in a
 * test-only package of their own: a sealed interface whose permitted record holds a raw count; a record with a computed
 * getter; a record with an overriding Jackson annotation; the number forms {@code OptionalLong} and {@code short}; open
 * declared types (an interface, an abstract class). Each has a control that passes. The public interface
 * {@link PlantedFigureApi} is the API root whose methods are walked. Never instantiated.
 */
public final class PlantedClosedTypes {

    private PlantedClosedTypes() {}

    /** Sealed: the walk follows its permitted records. */
    sealed interface SealedFigure permits RawFigure, ShownFigure {}

    /** A permitted record with a raw count: refused. */
    record RawFigure(long count) implements SealedFigure {}

    /** The control. */
    record ShownFigure(ShownCount count) implements SealedFigure {}

    /** Returned by the API interface's method: refused. */
    record RawSummary(long count) {}

    /** The control, returned by its other method. */
    record ShownSummary(ShownCount count) {}

    /** A computed getter: Jackson writes {@code "total"}, which no component holds. Refused. */
    record Week(List<ShownCount> days) {
        public long getTotal() {
            return 0;
        }
    }

    /** The control: a non-getter method, which Jackson does not write. */
    record WeekWithHelper(List<ShownCount> days) {
        public int size() {
            return days.size();
        }
    }

    /** A class whose getter is backed by no field: refused. */
    static final class Bean {
        private ShownCount shown;

        public long getTotal() {
            return 0;
        }

        public ShownCount getShown() {
            return shown;
        }
    }

    /** An overriding annotation: Jackson writes the method's value in place of the record. Refused. */
    record Written(ShownCount count) {
        @JsonValue
        public String text() {
            return "";
        }
    }

    /** {@code OptionalLong}: refused. */
    record WithOptionalLong(OptionalLong count) {}

    /** {@code short}: refused. */
    record WithShort(short count) {}

    /** The control for both: a shown count. */
    record WithShown(ShownCount count) {}

    /** An open interface: what Jackson writes for it is decided at run time. */
    interface OpenFigure {}

    /** An open abstract class. */
    abstract static class AbstractFigure {}

    /** Declared with an open interface: refused. */
    record HoldsOpen(OpenFigure figure) {}

    /** Declared with an open abstract class: refused. */
    record HoldsAbstract(AbstractFigure figure) {}

    /** The control: a JDK collection of shown counts. */
    record HoldsList(List<ShownCount> figures) {}

    /** Handler methods, found by their mapping annotations; no Spring stereotype. */
    public static final class Controller {

        private Controller() {}

        @GetMapping("/c/sealed")
        SealedFigure sealed() {
            return null;
        }

        @GetMapping("/c/week")
        Week week() {
            return null;
        }

        @GetMapping("/c/week-helper")
        WeekWithHelper weekWithHelper() {
            return null;
        }

        @GetMapping("/c/bean")
        Bean bean() {
            return null;
        }

        @GetMapping("/c/written")
        Written written() {
            return null;
        }

        @GetMapping("/c/optional")
        WithOptionalLong optional() {
            return null;
        }

        @GetMapping("/c/short")
        WithShort withShort() {
            return null;
        }

        @GetMapping("/c/shown")
        WithShown shown() {
            return null;
        }

        @GetMapping("/c/open")
        HoldsOpen open() {
            return null;
        }

        @GetMapping("/c/abstract")
        HoldsAbstract holdsAbstract() {
            return null;
        }

        @GetMapping("/c/list")
        HoldsList list() {
            return null;
        }
    }
}

package gy.gov.moh.nphrl.labplatform.privacyplantedgenerics;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s type rule for generic bindings (code review round 1 of unit M4-C2,
 * finding 1, and its siblings), in a test-only package of their own. Each raw count is held only through a type
 * variable, so a walk that drops bindings misses it; each control binds the same variable to {@code ShownCount}.
 * Never instantiated.
 */
public final class PlantedGenerics {

    private PlantedGenerics() {}

    /** Codex's first probe: {@code Box<Long>} with {@code T count}. */
    record Box<T>(T count) {}

    /** Codex's second probe: a field of a generic superclass. */
    static class Base<T> {
        T count;
    }

    /** Inherits {@code T count} from {@code Base<Long>}: refused. */
    static final class LongSub extends Base<Long> {}

    /** The control: inherits it from {@code Base<ShownCount>}. */
    static final class ShownSub extends Base<ShownCount> {}

    /** The binding passed on through two superclass levels. */
    static class Middle<T> extends Base<T> {}

    /** {@code Middle<Long>}, so {@code Base}'s {@code T} is {@code Long}: refused. */
    static final class TwoLevels extends Middle<Long> {}

    /** An array of a type variable. */
    record ArrayBox<T>(T[] counts) {}

    /** Returned by a generic handler method, whose variable only its bound gives. */
    record MethodBox<T>(T count) {}

    /** A binding through two levels of containers: {@code Outer<Long>} holds {@code Inner<T>}. */
    record Outer<T>(Inner<T> inner) {}

    record Inner<T>(T count) {}

    /** A record component whose type is a nested generic. */
    record Envelope(Box<Long> box) {}

    /** Bound to a wildcard. */
    record Wrapped<T>(T value) {}

    /** An interface's type argument: the interface holds no field, so the argument binds nothing the rule reads. */
    interface Holder<T> {}

    record Held(ShownCount count) implements Holder<Long> {}

    /** Handler methods, found by their mapping annotations; no Spring stereotype. */
    public static final class Controller {

        private Controller() {}

        @GetMapping("/g/box")
        Box<Long> box() {
            return null;
        }

        @GetMapping("/g/box-shown")
        Box<ShownCount> boxShown() {
            return null;
        }

        @GetMapping("/g/long-sub")
        LongSub longSub() {
            return null;
        }

        @GetMapping("/g/shown-sub")
        ShownSub shownSub() {
            return null;
        }

        @GetMapping("/g/two-levels")
        TwoLevels twoLevels() {
            return null;
        }

        @GetMapping("/g/array")
        ArrayBox<Long> array() {
            return null;
        }

        @GetMapping("/g/method")
        <N extends Number> MethodBox<N> method() {
            return null;
        }

        @GetMapping("/g/outer")
        Outer<Long> outer() {
            return null;
        }

        @GetMapping("/g/outer-shown")
        Outer<ShownCount> outerShown() {
            return null;
        }

        @GetMapping("/g/envelope")
        Envelope envelope() {
            return null;
        }

        @GetMapping("/g/wildcard")
        Wrapped<? extends Number> wildcard() {
            return null;
        }

        @GetMapping("/g/wildcard-shown")
        Wrapped<? extends ShownCount> wildcardShown() {
            return null;
        }

        @GetMapping("/g/held")
        Held held() {
            return null;
        }
    }
}

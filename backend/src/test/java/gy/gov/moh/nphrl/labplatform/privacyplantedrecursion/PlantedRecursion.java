package gy.gov.moh.nphrl.labplatform.privacyplantedrecursion;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s type rule for recursive generics (code review round 1 of unit
 * M4-C2, finding 3, and a sibling), in a test-only package of their own: recursive bounds met unbound (raw), and a
 * declaration whose bindings grow at every step. The walk must end on each; a numeric argument must still be found.
 * Never instantiated.
 */
public final class PlantedRecursion {

    private PlantedRecursion() {}

    /** {@code T extends Comparable<T>}: bound, its numeric argument is found; raw, the bound loops. */
    record Ranked<T extends Comparable<T>>(T value) {}

    /** {@code Enum}'s own recursive parameter, through a variable bounded by it. */
    record Kinded<E extends Enum<E>>(E kind) {}

    /** A self-bounded DTO. */
    record SelfBounded<T extends SelfBounded<T>>(T me, ShownCount count) {}

    /** A binding that grows at every step: {@code Wrap<Long>}, {@code Wrap<List<Long>>}, … */
    record Wrap<T>(Wrap<List<T>> deeper, T value) {}

    /** Handler methods, found by their mapping annotations; no Spring stereotype. */
    @SuppressWarnings("rawtypes")
    public static final class Controller {

        private Controller() {}

        @GetMapping("/r/ranked")
        Ranked<Long> ranked() {
            return null;
        }

        @GetMapping("/r/ranked-raw")
        Ranked rankedRaw() {
            return null;
        }

        @GetMapping("/r/kinded-raw")
        Kinded kindedRaw() {
            return null;
        }

        @GetMapping("/r/self-bounded")
        SelfBounded selfBounded() {
            return null;
        }

        @GetMapping("/r/wrap")
        Wrap<Long> wrap() {
            return null;
        }
    }
}

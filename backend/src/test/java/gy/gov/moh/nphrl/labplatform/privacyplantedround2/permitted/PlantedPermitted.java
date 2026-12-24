package gy.gov.moh.nphrl.labplatform.privacyplantedround2.permitted;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s type rule, code review round 2 of unit M4-C2, finding 5: a generic
 * permitted type is bound through its {@code implements} clause from the sealed parent's arguments, also when the clause
 * nests the variable ({@code List<A>}); a permitted type's variable the clause does not map is reported unresolved.
 * Controls: the same hierarchies bound to {@code ShownCount}. Never instantiated.
 */
public final class PlantedPermitted {

    private PlantedPermitted() {}

    /** Codex's probe. */
    sealed interface GenericFigure<T> permits GenericConcrete {}

    /** The permitted record keeps the parent's variable. */
    record GenericConcrete<T>(T count) implements GenericFigure<T> {}

    /** The variable nested in the clause. */
    sealed interface ListFigure<T> permits ListConcrete {}

    /** Bound through {@code List<A>}. */
    record ListConcrete<A>(List<A> counts) implements ListFigure<List<A>> {}

    /** A permitted type with a variable of its own. */
    sealed interface Loose<T> permits LooseConcrete {}

    /** {@code U} is not mapped from the parent. */
    record LooseConcrete<T, U>(T value, U extra) implements Loose<T> {}

    /** The handlers. */
    public static final class Controller {

        private Controller() {}

        @GetMapping("/permitted/long")
        GenericFigure<Long> raw() {
            return null;
        }

        @GetMapping("/permitted/shown")
        GenericFigure<ShownCount> shown() {
            return null;
        }

        @GetMapping("/permitted/list-long")
        ListFigure<List<Long>> listRaw() {
            return null;
        }

        @GetMapping("/permitted/list-shown")
        ListFigure<List<ShownCount>> listShown() {
            return null;
        }

        @GetMapping("/permitted/loose")
        Loose<ShownCount> loose() {
            return null;
        }
    }
}

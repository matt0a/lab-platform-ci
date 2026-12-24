package gy.gov.moh.nphrl.labplatform.privacyplantedround2.getter;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s answer shape, code review round 2 of unit M4-C2, finding 2: a public
 * method beyond a record's accessors is refused whatever its name, and a class that is not a record or enum is refused,
 * so a field name matching a getter no longer hides it. Controls: a record with only components, and one overriding
 * {@code toString}. Never instantiated.
 */
public final class PlantedGetters {

    private PlantedGetters() {}

    /** Codex's probe: the field is shown, the getter of the same name writes a raw number ({@code {"count":3}}). */
    static final class FieldNamedLikeGetter {

        private ShownCount count;

        public long getCount() {
            return 3;
        }
    }

    /** The same on a record: the component is shown, the getter is raw. */
    record GetterOnRecord(ShownCount count) {
        public long getCount() {
            return 3;
        }
    }

    /** An {@code is} method. */
    record IsMethod(ShownCount count) {
        public boolean isSmall() {
            return true;
        }
    }

    /** The control: components only. */
    record OnlyComponents(ShownCount count, String label) {}

    /** The control: overrides {@code toString}, which Jackson does not write. */
    record WithToString(ShownCount count) {
        @Override
        public String toString() {
            return "shown";
        }
    }

    /** The handlers. */
    public static final class Controller {

        private Controller() {}

        @GetMapping("/getters/field")
        FieldNamedLikeGetter field() {
            return null;
        }

        @GetMapping("/getters/record")
        GetterOnRecord onRecord() {
            return null;
        }

        @GetMapping("/getters/is")
        IsMethod is() {
            return null;
        }

        @GetMapping("/getters/components")
        OnlyComponents components() {
            return null;
        }

        @GetMapping("/getters/to-string")
        WithToString withToString() {
            return null;
        }
    }
}

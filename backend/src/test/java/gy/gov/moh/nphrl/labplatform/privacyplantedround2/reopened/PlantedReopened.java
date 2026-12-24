package gy.gov.moh.nphrl.labplatform.privacyplantedround2.reopened;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Planted cases of {@code PrivacyArchitectureTest}'s answer shape, code review round 2 of unit M4-C2, finding 6: a sealed
 * hierarchy reopened by a {@code non-sealed} interface, by a {@code non-sealed} class, and one level down, is refused at
 * the point where it reopens. The control: a hierarchy closed by a record, a sealed sub-interface, an enum and a final
 * class with no state. Never instantiated.
 */
public final class PlantedReopened {

    private PlantedReopened() {}

    /** Codex's probe. */
    sealed interface Reopens permits ShownLeaf, OpenEnd {}

    /** A closed leaf. */
    record ShownLeaf(ShownCount count) implements Reopens {}

    /** Reopens the hierarchy: anything may implement it. */
    non-sealed interface OpenEnd extends Reopens {}

    /** Reopened by a class. */
    sealed interface ReopensByClass permits OpenClass {}

    /** Anything may extend it. */
    static non-sealed class OpenClass implements ReopensByClass {}

    /** Reopened one level down. */
    sealed interface Deep permits DeepMiddle {}

    /** Closed itself. */
    sealed interface DeepMiddle extends Deep permits DeepOpen {}

    /** Reopens below the middle. */
    non-sealed interface DeepOpen extends DeepMiddle {}

    /** The control. */
    sealed interface Closed permits ClosedLeaf, ClosedMiddle, ClosedFinal {}

    /** The control's record. */
    record ClosedLeaf(ShownCount count) implements Closed {}

    /** The control's sealed sub-interface. */
    sealed interface ClosedMiddle extends Closed permits ClosedEnum {}

    /** The control's enum. */
    enum ClosedEnum implements ClosedMiddle {
        ONLY
    }

    /** The control's final class with no state and no public method. */
    static final class ClosedFinal implements Closed {}

    /** The handlers. */
    public static final class Controller {

        private Controller() {}

        @GetMapping("/reopened/interface")
        Reopens reopens() {
            return null;
        }

        @GetMapping("/reopened/class")
        ReopensByClass byClass() {
            return null;
        }

        @GetMapping("/reopened/deep")
        Deep deep() {
            return null;
        }

        @GetMapping("/reopened/closed")
        Closed closed() {
            return null;
        }
    }
}

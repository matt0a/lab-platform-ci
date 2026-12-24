package gy.gov.moh.nphrl.labplatform.privacyplantedround3.serialised;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Planted cases of {@code PrivacyArchitectureTest} before Codex's round 3 on unit M4-C2 (the fresh reading, finding 1):
 * a handler answering a public interface that is not sealed, directly and in a list. Jackson writes the runtime class,
 * here {@code SummaryImpl} with a raw count, which nothing names. The controls answer a sealed interface and a record.
 * Never instantiated.
 */
public final class PlantedSerialised {

    private PlantedSerialised() {}

    /** Public and not sealed: a service API where it is named from outside, never a serialised value. */
    public interface SummaryView {
        ShownCount open();
    }

    /**
     * Code review round 3, suggestion 6: a second public API interface whose method answers a raw count, so the test can
     * show that an API root is walked through its methods (and the count found) without being refused itself.
     */
    public interface CountingView {
        RawPart part();
    }

    /** The raw count an API method answers. */
    record RawPart(long count) {}

    /** The runtime class Jackson would write. */
    record SummaryImpl(ShownCount open, long total) implements SummaryView {}

    /** The control: sealed and closed. */
    sealed interface SealedView permits SealedImpl {
        ShownCount open();
    }

    /** The control's only implementation. */
    record SealedImpl(ShownCount open) implements SealedView {}

    /** The control: a record. */
    record RecordView(ShownCount open) {}

    /** Answers the interface. */
    public static final class DirectController {

        private DirectController() {}

        @GetMapping("/serialised/direct")
        SummaryView summary() {
            return new SummaryImpl(null, 3);
        }
    }

    /** Answers a list of it. */
    public static final class ListController {

        private ListController() {}

        @GetMapping("/serialised/list")
        List<SummaryView> summaries() {
            return List.of();
        }
    }

    /** The controls. */
    public static final class ControlController {

        private ControlController() {}

        @GetMapping("/serialised/sealed")
        SealedView sealedView() {
            return null;
        }

        @GetMapping("/serialised/record")
        RecordView record() {
            return null;
        }
    }
}

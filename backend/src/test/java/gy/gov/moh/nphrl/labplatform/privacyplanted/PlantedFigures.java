package gy.gov.moh.nphrl.labplatform.privacyplanted;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import gy.gov.moh.nphrl.labplatform.privacy.ShownRate;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Optional;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Planted violations of {@code PrivacyArchitectureTest}'s type rule (plan M4.8a; (f), "Planted violations"), in the
 * test-only package {@code privacyplanted}: a response record with a {@code long count}; a class's field holding an
 * array of counts; a PDF content record with a {@code Long}; an {@code Object}-valued summary line; a content record
 * with a pre-formatted {@code String} count; a {@code List<Long>} bar; and (in {@link PlantedSummary}) a public summary
 * type with a raw count. One control record carries shown values and an allowed page size. Never instantiated.
 *
 * <p>The planted "controller" has handler methods but no stereotype, so it is no Spring component
 * ({@code TestSourceStereotypesTest}); the type rule finds handlers by their mapping annotations.
 */
public final class PlantedFigures {

    private PlantedFigures() {}

    /** A new response record with a raw count. */
    record PlantedCountResponse(String test, long count) {}

    /** A class (not a record) whose field holds counts in an array. */
    static final class PlantedHolder {
        private final Long[] perDay = new Long[0];

        Long[] perDay() {
            return perDay;
        }
    }

    /** The control: shown values and a page size on the allow list. */
    record ShownAndAllowed(ShownCount results, ShownRate positivity, int pageSize) {}

    /** A PDF content record with a raw {@code Long}, and an allowed label. */
    record PlantedPdfContent(String label, Long total, PlantedLine line, PlantedCountText text, PlantedBar bar) {}

    /** A summary line whose value slot can hold a count as {@code Object}. */
    record PlantedLine(ShownCount shown, Object value) {}

    /** A content record with a count already formatted as text. */
    record PlantedCountText(String count) {}

    /** A chart bar with raw counts. */
    record PlantedBar(List<Long> values) {}

    /** Handler methods, found by their mapping annotations; each answer leads to a planted record. */
    static final class PlantedController {

        @GetMapping("/planted/counts")
        ResponseEntity<List<PlantedCountResponse>> counts() {
            return ResponseEntity.ok(List.of());
        }

        @GetMapping("/planted/holder")
        Optional<PlantedHolder> holder() {
            return Optional.empty();
        }

        @GetMapping("/planted/shown")
        ShownAndAllowed shown() {
            return null;
        }
    }

    /** A file writer; its input is the writers' side. */
    interface PlantedWriter {
        void write(PlantedPdfContent content, OutputStream out) throws IOException;
    }
}

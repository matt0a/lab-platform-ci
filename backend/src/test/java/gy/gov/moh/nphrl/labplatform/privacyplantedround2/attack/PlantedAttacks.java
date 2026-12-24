package gy.gov.moh.nphrl.labplatform.privacyplantedround2.attack;

import gy.gov.moh.nphrl.labplatform.privacy.ShownCount;
import gy.gov.moh.nphrl.labplatform.privacyplanted.PlantedSummary;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import tools.jackson.databind.node.ObjectNode;

/**
 * The builder's own attacks on {@code PrivacyArchitectureTest}'s answer rules after code review round 2 of unit M4-C2,
 * each refused: members of type {@code Object}, a map of {@code Object}, a Jackson tree, a {@code Duration}; another
 * package's public record with a raw count held by a listed answer; a record that Jackson writes as an array because it is
 * {@code Iterable}; handler answers that are a bare number, a list of numbers, {@code Object} and
 * {@code ResponseEntity<Object>}. The control holds only admitted JDK value types. Never instantiated.
 */
public final class PlantedAttacks {

    private PlantedAttacks() {}

    /** Any value at run time. */
    record HoldsObject(Object value) {}

    /** Any values at run time. */
    record HoldsMapOfObject(Map<String, Object> values) {}

    /** A Jackson tree: any numbers. */
    record HoldsNode(ObjectNode data) {}

    /** May be written as a number of seconds. */
    record HoldsDuration(Duration delay) {}

    /** Another package's public record with a raw count (that package is not on this test's list). */
    record HoldsForeign(PlantedSummary summary) {}

    /** Written as an array of numbers, being {@code Iterable}. */
    record ActsAsIterable(ShownCount count) implements Iterable<Long> {
        @Override
        public Iterator<Long> iterator() {
            return List.<Long>of().iterator();
        }
    }

    /** The control: admitted JDK value types only. */
    record HoldsValues(
            String label, UUID id, Instant at, LocalDate day, Optional<String> note, List<String> labels, boolean on) {}

    /** The handlers. */
    public static final class Controller {

        private Controller() {}

        @GetMapping("/attack/object")
        HoldsObject object() {
            return null;
        }

        @GetMapping("/attack/map")
        HoldsMapOfObject map() {
            return null;
        }

        @GetMapping("/attack/node")
        HoldsNode node() {
            return null;
        }

        @GetMapping("/attack/duration")
        HoldsDuration duration() {
            return null;
        }

        @GetMapping("/attack/foreign")
        HoldsForeign foreign() {
            return null;
        }

        @GetMapping("/attack/iterable")
        ActsAsIterable iterable() {
            return null;
        }

        @GetMapping("/attack/count")
        long count() {
            return 0;
        }

        @GetMapping("/attack/counts")
        List<Long> counts() {
            return null;
        }

        @GetMapping("/attack/anything")
        Object anything() {
            return null;
        }

        @GetMapping("/attack/wrapped")
        ResponseEntity<Object> wrapped() {
            return null;
        }

        @GetMapping("/attack/values")
        ResponseEntity<List<HoldsValues>> values() {
            return null;
        }
    }
}

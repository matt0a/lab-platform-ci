package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.nio.file.Files;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The screening-tests fixture of M6.6's and M6.7's tests (main-application plan, stage 6, 5e (i): tests use invented
 * fixture releases; step M6.6): the one helper that writes screening-test entries, so that no test defines the file's
 * format. Two test-only screens, named as test data: {@value #SCREEN_A}, related to the marker ESBL, and
 * {@value #SCREEN_B}, related to none.
 *
 * <ul>
 *   <li><b>When the tree has no screening-tests file</b> (none ships yet: the plan does not name every test of release
 *       1, open question M6-Q3), {@link #release} writes the {@code screeningTests} array of a first release with the
 *       two.
 *   <li><b>When the tree has one</b> (once a shipped release exists), it appends the two to the current entries, so the
 *       fixture release repeats every shipped code.
 * </ul>
 *
 * So a test reads its numbers from the tree ({@link #currentNumber}), never as literals. Nothing here names an
 * antibiotic as a choice or gives advice.
 */
final class ScreeningTestsFixture {

    /** A test-only screen related to the marker ESBL. */
    static final String SCREEN_A = "TEST_SCREEN_A";

    /** A test-only screen related to no marker (also the "wrong kind" code of rows 5, 7 and 9: no marker has it). */
    static final String SCREEN_B = "TEST_SCREEN_B";

    /** A third test-only screen, for the "leaves out" case (E37: no shipped file names it). */
    static final String SCREEN_C = "TEST_SCREEN_C";

    private ScreeningTestsFixture() {}

    /** The edit of the fixture release for {@code tree}: the two test-only screens, by the two rules above. */
    static Consumer<ObjectNode> release(ConfigTree tree) {
        boolean shipped = Files.exists(tree.path(ReferenceReleaseReader.currentFile(ReferenceKind.SCREENING_TESTS)));
        return file -> {
            ArrayNode tests = shipped ? (ArrayNode) file.get("screeningTests") : file.putArray("screeningTests");
            add(tests, SCREEN_A, "Test screen A (test only)", "ESBL");
            add(tests, SCREEN_B, "Test screen B (test only)", null);
        };
    }

    /**
     * The edit that makes sure a release holds the two test-only screens: it adds them (creating the array in a first
     * release) unless {@value #SCREEN_A} is already listed, so it may be applied to every release of a tree.
     */
    static Consumer<ObjectNode> ensured() {
        return file -> {
            ArrayNode tests = file.has("screeningTests")
                    ? (ArrayNode) file.get("screeningTests")
                    : file.putArray("screeningTests");
            for (JsonNode test : tests) {
                if (test.get("code").asString().equals(SCREEN_A)) {
                    return;
                }
            }
            add(tests, SCREEN_A, "Test screen A (test only)", "ESBL");
            add(tests, SCREEN_B, "Test screen B (test only)", null);
        };
    }

    /** The edit that adds the test-only {@value #SCREEN_C}, last. */
    static Consumer<ObjectNode> addingScreenC() {
        return file -> add((ArrayNode) file.get("screeningTests"), SCREEN_C, "Test screen C (test only)", null);
    }

    /** The edit that removes {@code code} from a release (so the release leaves it out). */
    static Consumer<ObjectNode> removing(String code) {
        return file -> {
            ArrayNode tests = (ArrayNode) file.get("screeningTests");
            for (int i = tests.size() - 1; i >= 0; i--) {
                if (tests.get(i).get("code").asString().equals(code)) {
                    tests.remove(i);
                }
            }
        };
    }

    /** The edit that changes the entry of {@code code}. */
    static Consumer<ObjectNode> entry(String code, Consumer<ObjectNode> change) {
        return file -> {
            for (JsonNode test : file.get("screeningTests")) {
                if (test.get("code").asString().equals(code)) {
                    change.accept((ObjectNode) test);
                }
            }
        };
    }

    /** The edit that swaps the places of the screens {@code first} and {@code second} in the file (their order). */
    static Consumer<ObjectNode> swapping(String first, String second) {
        return file -> {
            ArrayNode tests = (ArrayNode) file.get("screeningTests");
            int a = -1;
            int b = -1;
            for (int i = 0; i < tests.size(); i++) {
                String code = tests.get(i).get("code").asString();
                a = code.equals(first) ? i : a;
                b = code.equals(second) ? i : b;
            }
            JsonNode atA = tests.get(a);
            tests.set(a, tests.get(b));
            tests.set(b, atA);
        };
    }

    /** The screening-tests release number of the tree's current file; 0 when the tree has none. */
    static int currentNumber(ConfigTree tree) {
        String current = ReferenceReleaseReader.currentFile(ReferenceKind.SCREENING_TESTS);
        return Files.exists(tree.path(current))
                ? tree.read(current).at("/x-release/number").intValue()
                : 0;
    }

    private static void add(ArrayNode tests, String code, String name, String marker) {
        ObjectNode entry = tests.addObject();
        entry.put("code", code);
        entry.put("name", name);
        entry.put("resultKind", "POS_NEG");
        if (marker == null) {
            entry.putNull("relatesToMarker");
        } else {
            entry.put("relatesToMarker", marker);
        }
        entry.put("active", true);
    }
}

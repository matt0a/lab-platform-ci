package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.nio.file.Files;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The markers fixture of M6.1's tests (main-application plan, stage 6, step M6.1, "What is built", as Erratum 1 to 5e,
 * E6 replaces it): the one helper that writes a markers release, so that no test defines the markers file's format. The
 * file's shape is 5e (c)'s (E6): {@code x-illustrative}, {@code x-release} and {@code markers}, each entry with exactly
 * {@code code}, {@code label}, {@code standardName}, {@code eligibleGroups} and {@code active}.
 *
 * <ul>
 *   <li><b>When the tree has no markers file</b> (M6.1 to M6.3, and the reader cases that remove it): culture v3's six
 *       resistance phenotypes, each with its {@code code}, its {@code label} ({@code x-enum-labels}) and its
 *       {@code eligibleGroups} ({@code x-eligible-groups}), <b>read from the tree's v3 file at test time, never
 *       retyped</b>; {@code standardName} the fixture text {@code Test standard name of <code>} (v3 holds none);
 *       {@code active} true.
 *   <li><b>When the tree has a markers file</b> (from M6.4, when {@code markers.json} ships): a note-only release over
 *       the tree's current file, so that it repeats the shipped content exactly and changes no row once markers are
 *       projected.
 * </ul>
 *
 * <p>Plain reference data copied from the form: codes, labels, groups and a flag; no marker ranks an antibiotic or gives
 * advice (D51, D73, D75).
 */
final class MarkersFixture {

    /** The current culture form version whose phenotypes are copied. */
    static final String CULTURE_V3 = "forms/micro/culture.v3.schema.json";

    /** Where the phenotypes are in the culture form (S3b.4). */
    static final String PHENOTYPES = "/properties/isolates/items/properties/phenotypes";

    /** A test-only marker code for the "leaves out" cases: on no form, never shipped. */
    static final String TEST_ONLY_CODE = "TEST_ONLY_MARKER";

    /** The fixture's standard name of a culture v3 marker (v3 holds no standard name). */
    static String standardNameOf(String code) {
        return "Test standard name of " + code;
    }

    private MarkersFixture() {}

    /**
     * The edit of the markers fixture release for {@code tree}, by E6's two rules: culture v3's markers when the tree
     * has no markers file, a note-only release over its current file otherwise. Pass it to
     * {@code tree.addRelease("markers", …)}.
     */
    static Consumer<ObjectNode> release(ConfigTree tree) {
        if (Files.exists(tree.path(ReferenceReleaseReader.currentFile(ReferenceKind.MARKERS)))) {
            return noteOnly("Test fixture: a note-only release over the shipped markers release.");
        }
        return fromCultureV3(tree);
    }

    /**
     * The edit that fills a markers release with culture v3's six markers, read from {@code tree}: each entry
     * {@code code}, {@code label} (the form's {@code x-enum-labels}), {@code standardName}
     * ({@link #standardNameOf}), {@code eligibleGroups} (the form's {@code x-eligible-groups}) and {@code active: true}.
     * For a tree without a markers file only; {@link #release} chooses.
     */
    static Consumer<ObjectNode> fromCultureV3(ConfigTree tree) {
        JsonNode phenotypes = tree.read(CULTURE_V3).at(PHENOTYPES);
        JsonNode codes = phenotypes.at("/items/enum");
        JsonNode labels = phenotypes.at("/items/x-enum-labels");
        JsonNode eligible = phenotypes.get("x-eligible-groups");
        if (!codes.isArray() || codes.size() == 0 || labels.isMissingNode() || eligible == null) {
            throw new IllegalStateException("culture v3 holds no phenotypes at " + PHENOTYPES);
        }
        return root -> {
            ArrayNode markers = root.putArray("markers");
            for (JsonNode code : codes) {
                ObjectNode entry = markers.addObject();
                entry.put("code", code.asString());
                entry.put("label", labels.get(code.asString()).asString());
                entry.put("standardName", standardNameOf(code.asString()));
                ArrayNode groups = entry.putArray("eligibleGroups");
                for (JsonNode group : eligible.get(code.asString())) {
                    groups.add(group.asString());
                }
                entry.put("active", true);
            }
        };
    }

    /**
     * The edit that adds {@link #TEST_ONLY_CODE} to a markers release (a test-only entry, last, with all five keys and no
     * eligible group).
     */
    static Consumer<ObjectNode> addingTestOnlyMarker() {
        return root -> {
            ObjectNode entry = ((ArrayNode) root.get("markers")).addObject();
            entry.put("code", TEST_ONLY_CODE);
            entry.put("label", "Test-only marker");
            entry.put("standardName", standardNameOf(TEST_ONLY_CODE));
            entry.putArray("eligibleGroups");
            entry.put("active", true);
        };
    }

    /** The edit that removes {@link #TEST_ONLY_CODE} from a markers release (so the release leaves it out). */
    static Consumer<ObjectNode> leavingOutTestOnlyMarker() {
        return root -> {
            ArrayNode markers = (ArrayNode) root.get("markers");
            for (int i = markers.size() - 1; i >= 0; i--) {
                if (markers.get(i).get("code").asString().equals(TEST_ONLY_CODE)) {
                    markers.remove(i);
                }
            }
        };
    }

    /** The edit that changes only a release's note (a note-only release). */
    static Consumer<ObjectNode> noteOnly(String note) {
        return root -> ((ObjectNode) root.get(ConfigTree.RELEASE_HEADER)).put("note", note);
    }

    /** The markers release number of the tree's current file, read from the tree (never written in a test). */
    static int currentNumber(ConfigTree tree) {
        return tree.read(ReferenceReleaseReader.currentFile(ReferenceKind.MARKERS))
                .at("/x-release/number")
                .intValue();
    }
}

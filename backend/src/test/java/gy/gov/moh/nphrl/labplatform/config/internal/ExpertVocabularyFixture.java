package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.nio.file.Files;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The expert-vocabulary fixture of M6.6's tests (main-application plan, stage 6, M6.6, "ExpertVocabularyReleasesIT, on
 * test-only releases"). The shipped vocabulary stays empty (M7-Q5), so every wording here is
 * invented and marked as test data, never an instrument wording, and passes the reference text scan: two phenotypes
 * ({@value #PHENOTYPE_A}, related to the marker ESBL; {@value #PHENOTYPE_B}, related to none) and two confidence levels
 * ({@value #HIGH}, {@value #LOW}). The edit appends them to the tree's current file (the shipped empty release, or a
 * first release when the tree has none), so a fixture release repeats every code before it.
 */
final class ExpertVocabularyFixture {

    static final String PHENOTYPE_A = "TEST_PHENOTYPE_A";

    static final String PHENOTYPE_B = "TEST_PHENOTYPE_B";

    static final String HIGH = "TEST_CONFIDENCE_HIGH";

    static final String LOW = "TEST_CONFIDENCE_LOW";

    private ExpertVocabularyFixture() {}

    /** The edit that adds the two test-only phenotypes and the two test-only levels. */
    static Consumer<ObjectNode> release(ConfigTree tree) {
        boolean shipped = Files.exists(tree.path(ReferenceReleaseReader.currentFile(ReferenceKind.EXPERT_VOCABULARY)));
        return file -> {
            ArrayNode phenotypes = shipped ? (ArrayNode) file.get("phenotypes") : file.putArray("phenotypes");
            ArrayNode levels = shipped ? (ArrayNode) file.get("confidenceLevels") : file.putArray("confidenceLevels");
            phenotype(phenotypes, PHENOTYPE_A, "Test phenotype A (test only)", "ESBL");
            phenotype(phenotypes, PHENOTYPE_B, "Test phenotype B (test only)", null);
            level(levels, HIGH, "Test confidence high (test only)");
            level(levels, LOW, "Test confidence low (test only)");
        };
    }

    /**
     * The edit that makes sure a release holds the fixture's wordings: it adds them unless {@value #PHENOTYPE_A} is
     * already listed, so it may be applied to every release of a tree (the shipped release has both arrays).
     */
    static Consumer<ObjectNode> ensured() {
        return file -> {
            for (JsonNode phenotype : file.get("phenotypes")) {
                if (phenotype.get("code").asString().equals(PHENOTYPE_A)) {
                    return;
                }
            }
            ArrayNode phenotypes = (ArrayNode) file.get("phenotypes");
            ArrayNode levels = (ArrayNode) file.get("confidenceLevels");
            phenotype(phenotypes, PHENOTYPE_A, "Test phenotype A (test only)", "ESBL");
            phenotype(phenotypes, PHENOTYPE_B, "Test phenotype B (test only)", null);
            level(levels, HIGH, "Test confidence high (test only)");
            level(levels, LOW, "Test confidence low (test only)");
        };
    }

    /** The edit that changes the phenotype {@code code}. */
    static Consumer<ObjectNode> phenotype(String code, Consumer<ObjectNode> change) {
        return file -> each(file.get("phenotypes"), code, change);
    }

    /** The edit that changes the confidence level {@code code}. */
    static Consumer<ObjectNode> level(String code, Consumer<ObjectNode> change) {
        return file -> each(file.get("confidenceLevels"), code, change);
    }

    /** The expert-vocabulary release number of the tree's current file; 0 when the tree has none. */
    static int currentNumber(ConfigTree tree) {
        String current = ReferenceReleaseReader.currentFile(ReferenceKind.EXPERT_VOCABULARY);
        return Files.exists(tree.path(current))
                ? tree.read(current).at("/x-release/number").intValue()
                : 0;
    }

    private static void each(JsonNode list, String code, Consumer<ObjectNode> change) {
        for (JsonNode entry : list) {
            if (entry.get("code").asString().equals(code)) {
                change.accept((ObjectNode) entry);
            }
        }
    }

    private static void phenotype(ArrayNode list, String code, String label, String marker) {
        ObjectNode entry = list.addObject();
        entry.put("code", code);
        entry.put("label", label);
        entry.put("antibioticClassLabel", "Test class label (test only)");
        if (marker == null) {
            entry.putNull("relatesToMarker");
        } else {
            entry.put("relatesToMarker", marker);
        }
        entry.put("active", true);
    }

    private static void level(ArrayNode list, String code, String label) {
        ObjectNode entry = list.addObject();
        entry.put("code", code);
        entry.put("label", label);
        entry.put("active", true);
    }
}

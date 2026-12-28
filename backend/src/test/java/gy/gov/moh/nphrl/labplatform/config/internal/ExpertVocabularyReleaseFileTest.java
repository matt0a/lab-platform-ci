package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The expert-vocabulary parser, {@link ExpertVocabularyReleaseFile} (main-application plan, stage 6, step M6.6): the
 * shipped empty release is read; key sets are closed at file and at entry level, in both lists (Erratum 2 to 5e,
 * E29); each code once, and no code in both lists; no label is blank (E42). The wordings are test-only.
 */
class ExpertVocabularyReleaseFileTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PATH = "reference/expert-vocabulary.json";

    /** The shipped release 1 is read, empty in both lists (M7-Q5). */
    @Test
    void theShippedEmptyReleaseIsRead() {
        var releases = new ReferenceReleaseReader(new PathMatchingResourcePatternResolver(), "classpath:config/")
                .read()
                .get(ReferenceKind.EXPERT_VOCABULARY);

        assertThat(releases).hasSize(1);
        assertThat(releases.getFirst().codes()).isEmpty();
        ExpertVocabularyReleaseFile.Parsed parsed =
                ExpertVocabularyReleaseFile.parse(releases.getFirst().content(), PATH);
        assertThat(parsed.phenotypes()).isEmpty();
        assertThat(parsed.confidenceLevels()).isEmpty();
    }

    @Test
    void aWellFormedFileIsReadWithItsReferences() {
        ObjectNode file = valid();

        ExpertVocabularyReleaseFile.Parsed parsed = ExpertVocabularyReleaseFile.parse(file, PATH);

        assertThat(parsed.codes()).containsExactly("TEST_PHENOTYPE_A", "TEST_PHENOTYPE_B", "TEST_CONFIDENCE_HIGH");
        assertThat(parsed.confidenceLevels().getFirst().order()).isZero();
        ReferenceReleaseReader.Parsed forReader = parsed.forReader();
        assertThat(forReader.codes()).isEqualTo(parsed.codes());
        assertThat(forReader.lists())
                .containsOnly(
                        Map.entry(
                                ReferenceFields.TargetList.EXPERT_PHENOTYPE,
                                Set.of("TEST_PHENOTYPE_A", "TEST_PHENOTYPE_B")),
                        Map.entry(ReferenceFields.TargetList.EXPERT_CONFIDENCE, Set.of("TEST_CONFIDENCE_HIGH")));
        assertThat(forReader.references())
                .as("row 5: every phenotype's relatesToMarker that is not null")
                .containsExactly(Map.entry(ReferenceFields.EXPERT_PHENOTYPE_RELATES_TO_MARKER, List.of("ESBL")));
    }

    /**
     * A phenotype's label or class label, or a confidence level's label, that is only spaces, only no-break spaces
     * (alone or among spaces) or only a zero-width space is refused with the fixed blank message naming the field's
     * pointer and no text (Erratum 2 to 5e, E42); the empty ones are refused by the shape check (above, and the
     * shape case of an empty confidence label).
     */
    @ParameterizedTest(name = "{0} [{index}]")
    @MethodSource("blankFields")
    void aBlankLabelIsRefusedNamingThePointerOnly(String pointer, String value) {
        ObjectNode file = valid();
        String[] parts = pointer.substring(1).split("/");
        ((ObjectNode) file.get(parts[0]).get(Integer.parseInt(parts[1]))).put(parts[2], value);

        assertThatThrownBy(() -> ExpertVocabularyReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.blankText(PATH, pointer));
    }

    static Stream<Arguments> blankFields() {
        List<Arguments> cases = new ArrayList<>();
        for (String pointer :
                List.of("/phenotypes/1/label", "/phenotypes/1/antibioticClassLabel", "/confidenceLevels/0/label")) {
            for (String value : List.of("   ", "\u00A0", " \u00A0 ", "\u200B")) {
                cases.add(Arguments.of(pointer, value));
            }
        }
        return cases.stream();
    }

    /**
     * A phenotype's label or class label, or a confidence level's label, over {@link ReferenceReleaseReader#TEXT_LIMIT}
     * characters is refused with the fixed message naming the field's pointer and no text (unit M6-U2b's code review,
     * round 1, finding 2), before R6's CHECK would refuse the row and put the label into the start's error.
     */
    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"/phenotypes/1/label", "/phenotypes/1/antibioticClassLabel", "/confidenceLevels/0/label"})
    void aLabelOverTheLimitIsRefusedNamingThePointerOnly(String pointer) {
        ObjectNode file = valid();
        String[] parts = pointer.substring(1).split("/");
        ((ObjectNode) file.get(parts[0]).get(Integer.parseInt(parts[1])))
                .put(parts[2], "q".repeat(ReferenceReleaseReader.TEXT_LIMIT + 1));

        assertThatThrownBy(() -> ExpertVocabularyReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseReader.textTooLong(PATH, pointer))
                .hasMessageNotContaining("qqqq");
    }

    /**
     * The limit itself is allowed in each of the three fields, and characters are counted as PostgreSQL counts them
     * (code points): labels of exactly {@link ReferenceReleaseReader#TEXT_LIMIT} characters, and a phenotype whose
     * label and class label are each 150 characters outside the Basic Multilingual Plane (300 Java {@code char}s, which
     * a count of {@code String.length()} would refuse), are read.
     */
    @Test
    void labelsOfExactlyTheLimitAreReadCountingCodePoints() {
        String atTheLimit = "q".repeat(ReferenceReleaseReader.TEXT_LIMIT);
        String wide = "\uD835\uDC1A".repeat(150);
        ObjectNode file = valid();
        ((ObjectNode) file.get("phenotypes").get(0)).put("label", atTheLimit).put("antibioticClassLabel", atTheLimit);
        ((ObjectNode) file.get("phenotypes").get(1)).put("label", wide).put("antibioticClassLabel", wide);
        ((ObjectNode) file.get("confidenceLevels").get(0)).put("label", atTheLimit);
        assertThat(wide).hasSize(300);

        ExpertVocabularyReleaseFile.Parsed parsed = ExpertVocabularyReleaseFile.parse(file, PATH);

        assertThat(parsed.phenotypes())
                .extracting(
                        ExpertVocabularyReleaseFile.PhenotypeEntry::label,
                        ExpertVocabularyReleaseFile.PhenotypeEntry::antibioticClassLabel)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(atTheLimit, atTheLimit),
                        org.assertj.core.groups.Tuple.tuple(wide, wide));
        assertThat(parsed.confidenceLevels().getFirst().label()).isEqualTo(atTheLimit);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
            strings = {
                "an unknown file key",
                "an unknown phenotype key",
                "an unknown confidence key",
                "a phenotype without its class label",
                "an empty confidence label",
                "no confidenceLevels array"
            })
    void aFileOfTheWrongShapeIsRefused(String change) {
        ObjectNode file = valid();
        ObjectNode phenotype = (ObjectNode) file.get("phenotypes").get(0);
        ObjectNode level = (ObjectNode) file.get("confidenceLevels").get(0);
        switch (change) {
            case "an unknown file key" -> file.put("rank", 1);
            case "an unknown phenotype key" -> phenotype.put("rank", 1);
            case "an unknown confidence key" -> level.put("rank", 1);
            case "a phenotype without its class label" -> phenotype.remove("antibioticClassLabel");
            case "an empty confidence label" -> level.put("label", "");
            case "no confidenceLevels array" -> file.remove("confidenceLevels");
            default -> throw new IllegalArgumentException(change);
        }

        assertThatThrownBy(() -> ExpertVocabularyReleaseFile.parse(file, PATH))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ExpertVocabularyReleaseFile.shape(PATH));
    }

    /** A code in both lists is refused: the kind's "leaves out" check reads both lists' codes together. */
    @Test
    void aCodeInBothListsIsRefused() {
        ObjectNode file = valid();
        ((ObjectNode) file.get("confidenceLevels").get(0)).put("code", "TEST_PHENOTYPE_A");

        assertThatThrownBy(() -> ExpertVocabularyReleaseFile.parse(file, PATH))
                .hasMessage(ExpertVocabularyReleaseFile.codeTwice("TEST_PHENOTYPE_A", PATH));
    }

    private static ObjectNode valid() {
        ObjectNode file = JSON.createObjectNode();
        file.put("x-illustrative", "Illustrative values (Decision D12): a test-only release.");
        file.putObject("x-release")
                .put("number", 2)
                .put("approvedByRole", "BIOINFORMATICS_OFFICER")
                .put("approvedOn", "2026-12-21")
                .put("confirmed", false)
                .put("note", "A test-only release.");
        file.putArray("phenotypes")
                .addObject()
                .put("code", "TEST_PHENOTYPE_A")
                .put("label", "Test phenotype A (test only)")
                .put("antibioticClassLabel", "Test class label (test only)")
                .put("relatesToMarker", "ESBL")
                .put("active", true);
        ((ArrayNode) file.get("phenotypes"))
                .addObject()
                .put("code", "TEST_PHENOTYPE_B")
                .put("label", "Test phenotype B (test only)")
                .put("antibioticClassLabel", "Test class label (test only)")
                .putNull("relatesToMarker")
                .put("active", true);
        file.putArray("confidenceLevels")
                .addObject()
                .put("code", "TEST_CONFIDENCE_HIGH")
                .put("label", "Test confidence high (test only)")
                .put("active", true);
        return file;
    }
}

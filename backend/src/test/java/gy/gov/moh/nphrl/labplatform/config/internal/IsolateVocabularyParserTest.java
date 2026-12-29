package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.AntibioticPanels;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.LabelRun;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Organism;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Panel;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Vocabulary;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The isolate vocabulary of a form version (plan S3b.7): organism groups and phenotype eligibility are read from the
 * form's own {@code x-enum-groups} and {@code x-eligible-groups} (the published Microbiology culture forms v1, v2
 * (S3.13 U2) and v3 (S3b.13 U1c), whose organism vocabularies are identical), never from code; a version that changes
 * a group changes eligibility. From v3 a version also carries its antibiotic panels.
 */
class IsolateVocabularyParserTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path FORMS = Path.of("src/main/resources/config/forms/micro");
    private static final UUID ID = UUID.fromString("01900000-0000-7000-8000-00000000b001");

    @ParameterizedTest(name = "culture v{0}")
    @ValueSource(ints = {1, 2, 3})
    void theCultureFormListsItsOrganismsWithLabelsAndGroups(int version) throws Exception {
        Vocabulary vocabulary = IsolateVocabularyParser.parse(ID, version, culture(version), "isolates");

        assertThat(vocabulary.formSchemaId()).isEqualTo(ID);
        assertThat(vocabulary.version()).isEqualTo(version);
        assertThat(vocabulary.organisms()).hasSize(23);
        assertThat(vocabulary.organisms().getFirst())
                .isEqualTo(new Organism("ESCHERICHIA_COLI", "Escherichia coli", "ENTEROBACTERALES"));
        assertThat(vocabulary.organism("STAPHYLOCOCCUS_AUREUS"))
                .contains(new Organism("STAPHYLOCOCCUS_AUREUS", "Staphylococcus aureus", "S_AUREUS"));
        assertThat(vocabulary.organism("NOT_ON_THE_LIST")).isEmpty();
    }

    /** The definitions' eligibility, as the forms v1 and v2 state it. */
    @ParameterizedTest(name = "culture v{0}")
    @ValueSource(ints = {1, 2, 3})
    void eligibilityFollowsTheFormsGroups(int version) throws Exception {
        Vocabulary vocabulary = IsolateVocabularyParser.parse(ID, version, culture(version), "isolates");

        assertThat(vocabulary.eligible("KLEBSIELLA_PNEUMONIAE", "ESBL")).isTrue();
        assertThat(vocabulary.eligible("KLEBSIELLA_PNEUMONIAE", "CRE")).isTrue();
        assertThat(vocabulary.eligible("KLEBSIELLA_PNEUMONIAE", "MBL")).isTrue();
        assertThat(vocabulary.eligible("KLEBSIELLA_PNEUMONIAE", "MRSA")).isFalse();
        assertThat(vocabulary.eligible("PSEUDOMONAS_AERUGINOSA", "MBL")).isTrue();
        assertThat(vocabulary.eligible("PSEUDOMONAS_AERUGINOSA", "ESBL")).isFalse();
        assertThat(vocabulary.eligible("ACINETOBACTER_BAUMANNII", "MBL")).isTrue();
        assertThat(vocabulary.eligible("STAPHYLOCOCCUS_AUREUS", "MRSA")).isTrue();
        assertThat(vocabulary.eligible("STAPHYLOCOCCUS_AUREUS", "ICR")).isTrue();
        assertThat(vocabulary.eligible("STAPHYLOCOCCUS_AUREUS", "ESBL")).isFalse();
        assertThat(vocabulary.eligible("ENTEROCOCCUS_FAECIUM", "VRE")).isTrue();
        assertThat(vocabulary.eligible("COAG_NEG_STAPHYLOCOCCI", "MRSA"))
                .as("coagulase-negative staphylococci are not S. aureus")
                .isFalse();
        assertThat(vocabulary.eligible("OTHER_ORGANISM", "ESBL")).isFalse();
        assertThat(vocabulary.eligible("NOT_ON_THE_LIST", "ESBL")).isFalse();
        assertThat(vocabulary.eligible("KLEBSIELLA_PNEUMONIAE", "NOT_A_PHENOTYPE"))
                .isFalse();
    }

    /** S3.13 U2 changed wording only: v2's organisms, labels, groups and eligibility are exactly v1's. */
    @Test
    void cultureVersion2HasVersion1sVocabulary() throws Exception {
        Vocabulary v1 = IsolateVocabularyParser.parse(ID, 1, culture(1), "isolates");
        Vocabulary v2 = IsolateVocabularyParser.parse(ID, 2, culture(2), "isolates");

        assertThat(v2.organisms()).isEqualTo(v1.organisms());
        assertThat(v2.eligibleGroups()).isEqualTo(v1.eligibleGroups());
    }

    /**
     * S3b.13 U1c: the published culture v3 keeps v2's organisms and eligibility, and its antibiotic panels are the
     * fixture's (the invented panel, D106).
     */
    @Test
    void cultureVersion3KeepsTheVocabularyAndCarriesTheInventedPanel() throws Exception {
        Vocabulary v2 = IsolateVocabularyParser.parse(ID, 2, culture(2), "isolates");
        Vocabulary v3 = IsolateVocabularyParser.parse(ID, 3, culture(3), "isolates");

        assertThat(v3.organisms()).isEqualTo(v2.organisms());
        assertThat(v3.eligibleGroups()).isEqualTo(v2.eligibleGroups());
        assertThat(v3.antibioticPanels())
                .isEqualTo(IsolateVocabularyParser.parse(ID, 3, cultureWithPanel(), "isolates")
                        .antibioticPanels());
        assertThat(v3.antibioticPanels().illustrative()).isTrue();
        assertThat(v3.onPanel("ESCHERICHIA_COLI", "FOS")).isTrue();
        assertThat(v3.onPanel("KLEBSIELLA_PNEUMONIAE", "FOS")).isFalse();
    }

    /** A (hypothetical, test-only) later version that regroups an organism changes its eligibility. */
    @Test
    void aVersionThatRegroupsAnOrganismChangesItsEligibility() throws Exception {
        ObjectNode schema = (ObjectNode) culture();
        ((ObjectNode) schema.at("/properties/isolates/items/properties/organism/x-enum-groups"))
                .put("OTHER_ORGANISM", "ENTEROBACTERALES");

        Vocabulary vocabulary = IsolateVocabularyParser.parse(ID, 2, schema, "isolates");

        assertThat(vocabulary.eligible("OTHER_ORGANISM", "ESBL")).isTrue();
    }

    @Test
    void aSchemaWithoutTheIsolateHintsIsRefused() throws Exception {
        ObjectNode schema = (ObjectNode) culture();
        ((ObjectNode) schema.at("/properties/isolates/items/properties/organism")).remove("x-enum-groups");

        assertThatThrownBy(() -> IsolateVocabularyParser.parse(ID, 2, schema, "isolates"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> IsolateVocabularyParser.parse(ID, 1, culture(), "not_a_field"))
                .isInstanceOf(IllegalStateException.class);
    }

    // ---- the antibiotic panels of a version's susceptibility results (S3b.13 U1b; fixture versions only) ----

    /** The published versions have no susceptibility results, so no panels. */
    @ParameterizedTest(name = "culture v{0}")
    @ValueSource(ints = {1, 2})
    void thePublishedVersionsHaveNoAntibioticPanels(int version) throws Exception {
        Vocabulary vocabulary = IsolateVocabularyParser.parse(ID, version, culture(version), "isolates");

        assertThat(vocabulary.antibioticPanels()).isEqualTo(AntibioticPanels.NONE);
        assertThat(vocabulary.panelFor("ESCHERICHIA_COLI")).isEmpty();
        assertThat(vocabulary.onPanel("ESCHERICHIA_COLI", "CIP")).isFalse();
    }

    /**
     * A fixture version with the invented panel: the panels in the form's order with their caption runs (italics as
     * stated), the exclusions, the urine-only list, the breakpoint edition and the illustrative flag.
     */
    @Test
    void theFixturePanelIsReadWithItsCaptionRunsExclusionsAndUrineOnlyList() throws Exception {
        Vocabulary vocabulary = IsolateVocabularyParser.parse(ID, 3, cultureWithPanel(), "isolates");
        AntibioticPanels panels = vocabulary.antibioticPanels();

        assertThat(panels.panels())
                .extracting(Panel::group)
                .containsExactly("ENTEROBACTERALES", "P_AERUGINOSA", "A_BAUMANNII", "S_AUREUS", "E_FAECALIS_FAECIUM");
        assertThat(panels.panel("ENTEROBACTERALES").orElseThrow().antibiotics())
                .containsExactly("AMP", "CXM", "CAZ", "IPM", "GEN", "AMK", "CIP", "NOR", "SXT", "NIT", "FOS");
        assertThat(panels.panel("ENTEROBACTERALES").orElseThrow().label())
                .containsExactly(new LabelRun("Enterobacterales", false));
        assertThat(panels.panel("A_BAUMANNII").orElseThrow().label())
                .containsExactly(new LabelRun("Acinetobacter baumannii", true), new LabelRun(" complex", false));
        Panel enterococci = panels.panel("E_FAECALIS_FAECIUM").orElseThrow();
        assertThat(enterococci.label())
                .containsExactly(
                        new LabelRun("Enterococcus faecalis", true),
                        new LabelRun(" and ", false),
                        new LabelRun("E. faecium", true));
        assertThat(enterococci.labelText()).isEqualTo("Enterococcus faecalis and E. faecium");
        assertThat(panels.panel("OTHER")).isEmpty();
        assertThat(panels.exclusions()).hasSize(9);
        assertThat(panels.exclusions().get("SALMONELLA_SPP"))
                .containsExactly("CXM", "IPM", "GEN", "AMK", "NOR", "NIT", "FOS");
        assertThat(panels.urineOnly()).containsExactly("NIT", "NOR", "FOS");
        assertThat(panels.isUrineOnly("FOS")).isTrue();
        assertThat(panels.isUrineOnly("CIP")).isFalse();
        assertThat(panels.breakpoints()).isEqualTo("CLSI M100, 36th edition");
        assertThat(panels.illustrative()).isTrue();

        assertThat(vocabulary.panelFor("KLEBSIELLA_PNEUMONIAE").map(Panel::group))
                .contains("ENTEROBACTERALES");
        assertThat(vocabulary.panelFor("CANDIDA_ALBICANS"))
                .as("OTHER has no panel")
                .isEmpty();
        assertThat(vocabulary.panelFor("NOT_ON_THE_LIST")).isEmpty();
        assertThat(vocabulary.onPanel("ESCHERICHIA_COLI", "FOS")).isTrue();
        assertThat(vocabulary.onPanel("KLEBSIELLA_PNEUMONIAE", "FOS"))
                .as("excluded")
                .isFalse();
        assertThat(vocabulary.onPanel("KLEBSIELLA_PNEUMONIAE", "AMP"))
                .as("excluded")
                .isFalse();
        assertThat(vocabulary.onPanel("KLEBSIELLA_PNEUMONIAE", "CXM")).isTrue();
        assertThat(vocabulary.onPanel("STAPHYLOCOCCUS_AUREUS", "OXA")).isTrue();
        assertThat(vocabulary.onPanel("STAPHYLOCOCCUS_AUREUS", "AMP"))
                .as("not on its panel")
                .isFalse();
        assertThat(vocabulary.onPanel("COAG_NEG_STAPHYLOCOCCI", "OXA"))
                .as("no panel")
                .isFalse();
        assertThat(vocabulary.onPanel("ESCHERICHIA_COLI", "NOT_AN_ANTIBIOTIC")).isFalse();
    }

    /** The illustrative flag follows the hint: a version without {@code x-illustrative-panel} is not illustrative. */
    @Test
    void aVersionWithoutTheIllustrativePanelHintIsNotIllustrative() throws Exception {
        ObjectNode schema = cultureWithPanel();
        CultureSusceptibilityFixture.susceptibility(schema).remove("x-illustrative-panel");

        assertThat(IsolateVocabularyParser.parse(ID, 3, schema, "isolates")
                        .antibioticPanels()
                        .illustrative())
                .isFalse();
    }

    /** A fixture culture v3: the published v2 with the invented panel (the antibiotic names from antibiotics.json). */
    private static ObjectNode cultureWithPanel() throws Exception {
        return CultureSusceptibilityFixture.schema(
                (ObjectNode) culture(2),
                (ObjectNode) JSON.readTree(Files.readString(Path.of("src/main/resources/config/antibiotics.json"))),
                CultureSusceptibilityFixture.Spec.invented(),
                3);
    }

    /** The published culture form v1 (frozen, D31): the base of the test-only changes below. */
    private static JsonNode culture() throws Exception {
        return culture(1);
    }

    private static JsonNode culture(int version) throws Exception {
        return JSON.readTree(Files.readString(FORMS.resolve("culture.v" + version + ".schema.json")));
    }
}

package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import gy.gov.moh.nphrl.labplatform.config.internal.ReferenceFields.Row;
import gy.gov.moh.nphrl.labplatform.config.internal.ReferenceFields.TargetList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The declared reference table, pinned exactly against E22's "The references" (main-application plan, stage 6, 5e (a),
 * added by Erratum 1 to 5e; step M6.4b): a missing, extra or retargeted row fails it. M6.4b declared rows 1 to 3, M6.6
 * rows 4 and 5, M6.7 rows 6 to 10; M6.8 (rows 11 to 17) changes the expected table as a named change. Whether a declared
 * row's values reach the check is {@code ReferenceFieldsIT}'s question, not this class's.
 */
class ReferenceFieldsTest {

    /**
     * Rows 1 to 3 (M6.4b), rows 4 and 5 (M6.6's named change) and, as M6.7's named change, rows 6 to 10. Rows 7 and 9
     * share the field name {@code antibioticCode} (E22's own table) and differ by the membership that refers.
     */
    @Test
    void theDeclaredTableIsRows1To17OfTheReferences() {
        assertThat(ReferenceFields.ROWS)
                .containsExactly(
                        new Row(ReferenceKind.ORGANISMS, "organism", "groupCode", TargetList.ORGANISM_GROUP),
                        new Row(ReferenceKind.ORGANISMS, "organism", "replacedBy", TargetList.ORGANISM),
                        new Row(
                                ReferenceKind.MARKERS,
                                "resistance_marker_group",
                                "eligibleGroups",
                                TargetList.ORGANISM_GROUP),
                        new Row(
                                ReferenceKind.SCREENING_TESTS,
                                "screen_test",
                                "relatesToMarker",
                                TargetList.RESISTANCE_MARKER),
                        new Row(
                                ReferenceKind.EXPERT_VOCABULARY,
                                "expert_phenotype",
                                "relatesToMarker",
                                TargetList.RESISTANCE_MARKER),
                        new Row(ReferenceKind.CARDS, "ast_card_group", "groups", TargetList.ORGANISM_GROUP),
                        new Row(ReferenceKind.CARDS, "ast_card_entry", "antibioticCode", TargetList.ANTIBIOTIC),
                        new Row(ReferenceKind.CARDS, "ast_card_entry", "screenTestCode", TargetList.SCREEN_TEST),
                        new Row(ReferenceKind.CARDS, "ast_card_exclusion", "antibioticCode", TargetList.ANTIBIOTIC),
                        new Row(ReferenceKind.CARDS, "ast_card_exclusion", "organismCode", TargetList.ORGANISM),
                        codeMap(TargetList.ORGANISM),
                        codeMap(TargetList.ANTIBIOTIC),
                        codeMap(TargetList.FACILITY),
                        codeMap(TargetList.AST_CARD),
                        codeMap(TargetList.SCREEN_TEST),
                        codeMap(TargetList.EXPERT_PHENOTYPE),
                        codeMap(TargetList.EXPERT_CONFIDENCE));
    }

    /** Each code kind's maps are checked against that kind's list, and only it (rows 11 to 17). */
    @Test
    void eachCodeKindNamesTheRowOfItsOwnList() {
        assertThat(Arrays.stream(gy.gov.moh.nphrl.labplatform.config.ReferenceCodes.CodeKind.values())
                        .map(kind -> kind.name() + "|"
                                + ReferenceFields.codeMapRow(kind).target())
                        .toList())
                .containsExactly(
                        "ORGANISM|ORGANISM",
                        "ANTIBIOTIC|ANTIBIOTIC",
                        "FACILITY|FACILITY",
                        "AST_CARD|AST_CARD",
                        "SCREEN_TEST|SCREEN_TEST",
                        "EXPERT_PHENOTYPE|EXPERT_PHENOTYPE",
                        "EXPERT_CONFIDENCE|EXPERT_CONFIDENCE");
    }

    /** Rows 11 to 17 (M6.8's named change): a code map's {@code platformCode}, one row per target list. */
    private static Row codeMap(TargetList target) {
        return new Row(ReferenceKind.CODE_MAPS, "reference_code_map", "platformCode", target);
    }

    /**
     * The nine target lists of E22, each with the plural label the cross-kind message names (Erratum 1, E5's table) and
     * the release kind whose files hold it: two lists for organisms and two for the expert vocabulary.
     */
    @Test
    void theNineTargetListsCarryTheirLabelsAndKinds() {
        assertThat(Arrays.stream(TargetList.values())
                        .map(target -> target.name() + "|" + target.label() + "|" + target.kind())
                        .toList())
                .isEqualTo(List.of(
                        "ANTIBIOTIC|antibiotics|ANTIBIOTICS",
                        "FACILITY|facilities|FACILITIES",
                        "ORGANISM|organisms|ORGANISMS",
                        "ORGANISM_GROUP|organism groups|ORGANISMS",
                        "RESISTANCE_MARKER|resistance markers|MARKERS",
                        "SCREEN_TEST|screening tests|SCREENING_TESTS",
                        "EXPERT_PHENOTYPE|expert phenotypes|EXPERT_VOCABULARY",
                        "EXPERT_CONFIDENCE|expert confidence levels|EXPERT_VOCABULARY",
                        "AST_CARD|cards|CARDS"));
    }
}

package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.ReferenceCodes;
import gy.gov.moh.nphrl.labplatform.config.ReferenceKind;
import java.util.List;
import java.util.Objects;

/**
 * <b>The declared reference table</b> (main-application plan, stage 6, 5e (a), "References between code lists", added by
 * Erratum 1 to 5e, E22; step M6.4b): every field of a release file that names a code of a code list, declared once, as
 * (referring kind, referring list or membership, field, target list). The loader's one shared check
 * ({@code ReferenceReleaseLoader}) refuses, on every release file of the referring kind, a value that the target list
 * does not hold; no kind checks its references by itself.
 *
 * <p>M6.4b declared rows 1 to 3 of E22's "The references", M6.6 rows 4 and 5, M6.7 rows 6 to 10 and M6.8 rows 11 to
 * 17. {@code ReferenceFieldsTest} pins the table exactly. Each kind's parser returns, for every release file, the
 * values of exactly its kind's declared fields ({@link ConfigFiles.ReleaseFile#references()}).
 */
final class ReferenceFields {

    /**
     * The nine stable code lists a reference may name (E22). A reference names its target <b>list</b>, never only its
     * target kind: the organisms kind holds two lists (organisms, organism groups), the expert vocabulary two
     * (phenotypes, confidence levels).
     */
    enum TargetList {
        ANTIBIOTIC("antibiotics", ReferenceKind.ANTIBIOTICS),
        FACILITY("facilities", ReferenceKind.FACILITIES),
        ORGANISM("organisms", ReferenceKind.ORGANISMS),
        ORGANISM_GROUP("organism groups", ReferenceKind.ORGANISMS),
        RESISTANCE_MARKER("resistance markers", ReferenceKind.MARKERS),
        SCREEN_TEST("screening tests", ReferenceKind.SCREENING_TESTS),
        EXPERT_PHENOTYPE("expert phenotypes", ReferenceKind.EXPERT_VOCABULARY),
        EXPERT_CONFIDENCE("expert confidence levels", ReferenceKind.EXPERT_VOCABULARY),
        AST_CARD("cards", ReferenceKind.CARDS);

        private final String label;
        private final ReferenceKind kind;

        TargetList(String label, ReferenceKind kind) {
            this.label = label;
            this.kind = kind;
        }

        /** The list's plural label, as the cross-kind message names it (Erratum 1, E5's table). */
        String label() {
            return label;
        }

        /** The release kind whose files hold the list. */
        ReferenceKind kind() {
            return kind;
        }
    }

    /**
     * One declared reference.
     *
     * @param kind the referring release kind
     * @param referring the referring list or membership (a table name), which tells two fields of one name apart
     * @param field the field's name in the file, as the cross-kind message names it
     * @param target the list the field's codes must be in
     */
    record Row(ReferenceKind kind, String referring, String field, TargetList target) {

        Row {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(referring, "referring");
            Objects.requireNonNull(field, "field");
            Objects.requireNonNull(target, "target");
        }
    }

    /** Row 1: an organism's group. */
    static final Row ORGANISM_GROUP_CODE =
            new Row(ReferenceKind.ORGANISMS, "organism", "groupCode", TargetList.ORGANISM_GROUP);

    /** Row 2: an organism's successor (a taxonomic change, 5e (a)). */
    static final Row ORGANISM_REPLACED_BY =
            new Row(ReferenceKind.ORGANISMS, "organism", "replacedBy", TargetList.ORGANISM);

    /** Row 3: a marker's eligible groups (the membership {@code resistance_marker_group}). */
    static final Row MARKER_ELIGIBLE_GROUPS =
            new Row(ReferenceKind.MARKERS, "resistance_marker_group", "eligibleGroups", TargetList.ORGANISM_GROUP);

    /** Row 4: the resistance marker a screening test relates to (M6.6), when it names one. */
    static final Row SCREEN_TEST_RELATES_TO_MARKER =
            new Row(ReferenceKind.SCREENING_TESTS, "screen_test", "relatesToMarker", TargetList.RESISTANCE_MARKER);

    /** Row 5: the resistance marker an expert phenotype wording relates to (M6.6), when it names one. */
    static final Row EXPERT_PHENOTYPE_RELATES_TO_MARKER = new Row(
            ReferenceKind.EXPERT_VOCABULARY, "expert_phenotype", "relatesToMarker", TargetList.RESISTANCE_MARKER);

    /** Row 6: the organism groups a card serves (the membership {@code ast_card_group}; M6.7). */
    static final Row CARD_GROUPS = new Row(ReferenceKind.CARDS, "ast_card_group", "groups", TargetList.ORGANISM_GROUP);

    /** Row 7: an antibiotic entry's antibiotic (the membership {@code ast_card_entry}; M6.7). */
    static final Row CARD_ENTRY_ANTIBIOTIC =
            new Row(ReferenceKind.CARDS, "ast_card_entry", "antibioticCode", TargetList.ANTIBIOTIC);

    /** Row 8: a screen entry's screening test (the membership {@code ast_card_entry}; M6.7). */
    static final Row CARD_ENTRY_SCREEN_TEST =
            new Row(ReferenceKind.CARDS, "ast_card_entry", "screenTestCode", TargetList.SCREEN_TEST);

    /**
     * Row 9: an exclusion's antibiotic (the membership {@code ast_card_exclusion}; M6.7). Its field name is row 7's (E22's
     * own table); the referring membership tells the two rows apart, and each has its own values.
     */
    static final Row CARD_EXCLUSION_ANTIBIOTIC =
            new Row(ReferenceKind.CARDS, "ast_card_exclusion", "antibioticCode", TargetList.ANTIBIOTIC);

    /** Row 10: an exclusion's organism (the membership {@code ast_card_exclusion}; M6.7). */
    static final Row CARD_EXCLUSION_ORGANISM =
            new Row(ReferenceKind.CARDS, "ast_card_exclusion", "organismCode", TargetList.ORGANISM);

    /**
     * Rows 11 to 17 (M6.8): a code map's platform code, one row per code list a map may point into. All seven have the
     * field {@code platformCode} of {@code reference_code_map} and differ by target list; a map's code goes to the row
     * of its {@code codeKind} ({@link #codeMapRow}).
     */
    static final Row CODE_MAP_ORGANISM =
            new Row(ReferenceKind.CODE_MAPS, "reference_code_map", "platformCode", TargetList.ORGANISM);

    /** Row 12. */
    static final Row CODE_MAP_ANTIBIOTIC =
            new Row(ReferenceKind.CODE_MAPS, "reference_code_map", "platformCode", TargetList.ANTIBIOTIC);

    /** Row 13. */
    static final Row CODE_MAP_FACILITY =
            new Row(ReferenceKind.CODE_MAPS, "reference_code_map", "platformCode", TargetList.FACILITY);

    /** Row 14. */
    static final Row CODE_MAP_AST_CARD =
            new Row(ReferenceKind.CODE_MAPS, "reference_code_map", "platformCode", TargetList.AST_CARD);

    /** Row 15. */
    static final Row CODE_MAP_SCREEN_TEST =
            new Row(ReferenceKind.CODE_MAPS, "reference_code_map", "platformCode", TargetList.SCREEN_TEST);

    /** Row 16. */
    static final Row CODE_MAP_EXPERT_PHENOTYPE =
            new Row(ReferenceKind.CODE_MAPS, "reference_code_map", "platformCode", TargetList.EXPERT_PHENOTYPE);

    /** Row 17. */
    static final Row CODE_MAP_EXPERT_CONFIDENCE =
            new Row(ReferenceKind.CODE_MAPS, "reference_code_map", "platformCode", TargetList.EXPERT_CONFIDENCE);

    /** The declared table, in E22's order. */
    static final List<Row> ROWS = List.of(
            ORGANISM_GROUP_CODE,
            ORGANISM_REPLACED_BY,
            MARKER_ELIGIBLE_GROUPS,
            SCREEN_TEST_RELATES_TO_MARKER,
            EXPERT_PHENOTYPE_RELATES_TO_MARKER,
            CARD_GROUPS,
            CARD_ENTRY_ANTIBIOTIC,
            CARD_ENTRY_SCREEN_TEST,
            CARD_EXCLUSION_ANTIBIOTIC,
            CARD_EXCLUSION_ORGANISM,
            CODE_MAP_ORGANISM,
            CODE_MAP_ANTIBIOTIC,
            CODE_MAP_FACILITY,
            CODE_MAP_AST_CARD,
            CODE_MAP_SCREEN_TEST,
            CODE_MAP_EXPERT_PHENOTYPE,
            CODE_MAP_EXPERT_CONFIDENCE);

    private ReferenceFields() {}

    /** The row (11 to 17) whose target is the list a map of {@code kind} points into. */
    static Row codeMapRow(ReferenceCodes.CodeKind kind) {
        return switch (kind) {
            case ORGANISM -> CODE_MAP_ORGANISM;
            case ANTIBIOTIC -> CODE_MAP_ANTIBIOTIC;
            case FACILITY -> CODE_MAP_FACILITY;
            case AST_CARD -> CODE_MAP_AST_CARD;
            case SCREEN_TEST -> CODE_MAP_SCREEN_TEST;
            case EXPERT_PHENOTYPE -> CODE_MAP_EXPERT_PHENOTYPE;
            case EXPERT_CONFIDENCE -> CODE_MAP_EXPERT_CONFIDENCE;
        };
    }

    /** The declared rows whose referring kind is {@code kind}, in the table's order. */
    static List<Row> of(ReferenceKind kind) {
        return ROWS.stream().filter(row -> row.kind() == kind).toList();
    }
}

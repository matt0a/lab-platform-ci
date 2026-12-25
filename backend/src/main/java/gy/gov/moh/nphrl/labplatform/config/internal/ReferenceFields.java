package gy.gov.moh.nphrl.labplatform.config.internal;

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
 * <p>M6.4b declared rows 1 to 3 of E22's "The references" and M6.6 rows 4 and 5; M6.7 adds rows 6 to 10, M6.8 rows 11
 * to 17. {@code ReferenceFieldsTest} pins the table exactly. Each kind's parser returns, for every release file, the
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

    /** The declared table, in E22's order. */
    static final List<Row> ROWS = List.of(
            ORGANISM_GROUP_CODE,
            ORGANISM_REPLACED_BY,
            MARKER_ELIGIBLE_GROUPS,
            SCREEN_TEST_RELATES_TO_MARKER,
            EXPERT_PHENOTYPE_RELATES_TO_MARKER);

    private ReferenceFields() {}

    /** The declared rows whose referring kind is {@code kind}, in the table's order. */
    static List<Row> of(ReferenceKind kind) {
        return ROWS.stream().filter(row -> row.kind() == kind).toList();
    }
}

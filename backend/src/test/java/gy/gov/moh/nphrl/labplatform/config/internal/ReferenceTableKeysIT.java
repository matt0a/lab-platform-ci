package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import org.junit.jupiter.api.Test;

/**
 * The catalogue assertion for the keys and order checks of the new reference tables (main-application plan, stage 6,
 * Erratum 2 to 5e, E36, "Gate, in two parts", part 1; unit M6-U2b's review round 1, finding 3), following
 * {@code AntibioticReleasesIT}'s case for migrations R2 and R3. Read from {@code pg_constraint} on the isolation tests'
 * shared database, so a later migration that drops or changes one of them turns this red:
 *
 * <ul>
 *   <li>every {@code release_id} of migrations R4 (step M6.4: {@code organism_group}, {@code organism},
 *       {@code resistance_marker}, {@code resistance_marker_group}), R6 (step M6.6: {@code screen_test},
 *       {@code expert_phenotype}, {@code expert_confidence}) and R7 (step M6.7: {@code ast_card}, {@code ast_card_group},
 *       {@code ast_card_entry}, {@code ast_card_exclusion}) is a key to {@code reference_release (id)} with
 *       {@code ON DELETE RESTRICT} ({@code confdeltype = 'r'}), so a release a row names can never be deleted from under
 *       it;
 *   <li>every {@code display_order} of those tables is checked {@code >= 0} (the entry's place in its file, from 0);
 *   <li>every name or label CHECK of R6 and R7 holds the parsers' length limit (finding 2; R4's are in
 *       {@code OrganismReleasesIT}).
 * </ul>
 *
 * Migrations are named by their step here, never by number (Amendment 27 (b)).
 */
class ReferenceTableKeysIT extends DepartmentIsolationIT {

    @Test
    void everyReleaseKeyOfTheNewReferenceTablesRestrictsTheDeleteOfItsRelease() {
        assertThat(jdbc.sql("""
                        SELECT conname::text || '|' || conrelid::regclass::text || '|' || confrelid::regclass::text
                               || '|' || confdeltype::text || '|' || pg_get_constraintdef(oid)
                          FROM pg_constraint
                         WHERE contype = 'f' AND conname IN (
                               'organism_group_release_id_fkey', 'organism_release_id_fkey',
                               'resistance_marker_release_id_fkey', 'resistance_marker_group_release_id_fkey',
                               'screen_test_release_id_fkey', 'expert_phenotype_release_id_fkey',
                               'expert_confidence_release_id_fkey', 'ast_card_release_id_fkey',
                               'ast_card_group_release_id_fkey', 'ast_card_entry_release_id_fkey',
                               'ast_card_exclusion_release_id_fkey')
                        """).query(String.class).list())
                .containsExactlyInAnyOrder(
                        key("ast_card"),
                        key("ast_card_entry"),
                        key("ast_card_exclusion"),
                        key("ast_card_group"),
                        key("expert_confidence"),
                        key("expert_phenotype"),
                        key("organism"),
                        key("organism_group"),
                        key("resistance_marker"),
                        key("resistance_marker_group"),
                        key("screen_test"));
    }

    @Test
    void everyDisplayOrderOfTheNewReferenceTablesIsCheckedFromZero() {
        assertThat(jdbc.sql("""
                        SELECT conname::text || '|' || conrelid::regclass::text || '|' || pg_get_constraintdef(oid)
                          FROM pg_constraint
                         WHERE contype = 'c' AND conname IN (
                               'organism_group_display_order_check', 'organism_display_order_check',
                               'screen_test_display_order_check', 'expert_confidence_display_order_check',
                               'ast_card_display_order_check')
                        """).query(String.class).list())
                .containsExactlyInAnyOrder(
                        orderCheck("ast_card"),
                        orderCheck("expert_confidence"),
                        orderCheck("organism"),
                        orderCheck("organism_group"),
                        orderCheck("screen_test"));
    }

    /**
     * The parsers' length limit ({@link ReferenceReleaseReader#TEXT_LIMIT}; unit M6-U2b's code review, round 1, finding
     * 2) is R6's and R7's: each of the five CHECKs that bound a name or label of those migrations holds that same limit,
     * read from the catalogue of this database, as {@code OrganismReleasesIT} does for R4's three. A later migration
     * that changes one turns this red instead of letting a file pass the parser and fail at the row.
     */
    @Test
    void theParsersLengthLimitIsTheLimitOfR6AndR7sChecks() {
        assertThat(jdbc.sql("""
                        SELECT conname::text || '|' || conrelid::regclass::text || '|' || pg_get_constraintdef(oid)
                          FROM pg_constraint
                         WHERE contype = 'c' AND conname IN (
                               'screen_test_name_check', 'expert_phenotype_label_check',
                               'expert_phenotype_antibiotic_class_label_check', 'expert_confidence_label_check',
                               'ast_card_name_check')
                        """).query(String.class).list())
                .containsExactlyInAnyOrder(
                        textCheck("ast_card_name_check", "ast_card", "name"),
                        textCheck("expert_confidence_label_check", "expert_confidence", "label"),
                        textCheck(
                                "expert_phenotype_antibiotic_class_label_check",
                                "expert_phenotype",
                                "antibiotic_class_label"),
                        textCheck("expert_phenotype_label_check", "expert_phenotype", "label"),
                        textCheck("screen_test_name_check", "screen_test", "name"));
    }

    /** The expected catalogue line of a name or label CHECK: not blank, at most the parsers' limit. */
    private static String textCheck(String name, String table, String column) {
        return name + "|" + table + "|CHECK (((btrim(" + column + ") <> ''::text) AND (length(" + column + ") <= "
                + ReferenceReleaseReader.TEXT_LIMIT + ")))";
    }

    /** The expected catalogue line of {@code table}'s key to its release. */
    private static String key(String table) {
        return table + "_release_id_fkey|" + table + "|reference_release|r|FOREIGN KEY (release_id) REFERENCES"
                + " reference_release(id) ON DELETE RESTRICT";
    }

    /** The expected catalogue line of {@code table}'s order check. */
    private static String orderCheck(String table) {
        return table + "_display_order_check|" + table + "|CHECK ((display_order >= 0))";
    }
}

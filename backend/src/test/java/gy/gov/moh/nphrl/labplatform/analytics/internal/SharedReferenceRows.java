package gy.gov.moh.nphrl.labplatform.analytics.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The reference rows a test class sharing the {@link MetricsApiSupport} database may add to but never change (S3.6
 * polish; review of the S3.7 early case, finding 2). On 27 Nov 2026 a later culture form version left behind by one
 * class regrouped an organism for every class after it; this guard catches that kind of leak at the end of the class
 * that caused it instead of in a later, unrelated class.
 *
 * <p>Taken before a class ({@link #take}) and again after it ({@link #fingerprints}), over the rows that existed before
 * the class only, so fixtures that add their own departments, tests, forms or facilities stay allowed:
 *
 * <ul>
 *   <li>{@code department}, {@code test_definition}, {@code facility}, {@code antibiotic}: how many of those rows are
 *       still there, and an MD5 digest of their configured columns (code, name, flags, the test's current form; never
 *       the optimistic-locking version, which a restored row may have moved on); for {@code antibiotic} also, since
 *       stage 6's M6.2, its {@code display_order} and {@code release_id}, and for {@code facility}, since M6.3, its
 *       {@code kind} and {@code release_id};
 *   <li>{@code form_schema}: per test that existed before the class, the number of stored versions and the newest
 *       version number (the 27 Nov leak was a newer version of a configured test);
 *   <li>{@code reference_release} (main-application plan, stage 6, M6.1): how many of the stored releases are still
 *       there, and a digest of every column (the content by its MD5);
 *   <li>{@code organism_group}, {@code organism}, {@code resistance_marker} (stage 6, M6.4): how many of the stable
 *       rows are still there, and a digest of their content columns and {@code release_id} (never {@code version});
 *       {@code resistance_marker_group}: how many of the membership rows are still there, and a digest of every
 *       column;
 *   <li>{@code screen_test}, {@code expert_phenotype}, {@code expert_confidence} (stage 6, M6.6): as the stable rows
 *       above;
 *   <li>{@code ast_card} (stage 6, M6.7): as the stable rows above; {@code ast_card_group}, {@code ast_card_entry},
 *       {@code ast_card_exclusion}: as {@code resistance_marker_group};
 *   <li>{@code reference_code_map} (stage 6, M6.8): as {@code resistance_marker_group}.
 * </ul>
 *
 * One small aggregate query per table before and after each class (the tables hold tens of rows), so the suite is not
 * slowed noticeably. A failure names the class and the table only, never row contents.
 */
final class SharedReferenceRows {

    /** The tables checked, in the order they are reported. */
    static final List<String> TABLES = List.of(
            "department",
            "test_definition",
            "form_schema",
            "facility",
            "antibiotic",
            "reference_release",
            // Stage 6, M6.4: the organism list and the resistance markers.
            "organism_group",
            "organism",
            "resistance_marker",
            "resistance_marker_group",
            // Stage 6, M6.6: the screening tests and the expert vocabulary.
            "screen_test",
            "expert_phenotype",
            "expert_confidence",
            // Stage 6, M6.7: the cards and their memberships.
            "ast_card",
            "ast_card_group",
            "ast_card_entry",
            "ast_card_exclusion",
            // Stage 6, M6.8: the code maps' membership rows.
            "reference_code_map");

    /** The rows that existed before a class, by primary key, and their fingerprints per table. */
    record Snapshot(
            UUID[] departments,
            UUID[] tests,
            UUID[] facilities,
            String[] antibiotics,
            UUID[] releases,
            // Stage 6, M6.4: the stable rows by code, the membership rows by id.
            String[] organismGroups,
            String[] organisms,
            String[] markers,
            UUID[] markerGroups,
            // Stage 6, M6.6: the stable rows by code.
            String[] screenTests,
            String[] expertPhenotypes,
            String[] expertConfidences,
            // Stage 6, M6.7: the cards by code, their membership rows by id.
            String[] cards,
            UUID[] cardGroups,
            UUID[] cardEntries,
            UUID[] cardExclusions,
            // Stage 6, M6.8: the code maps' rows by id.
            UUID[] codeMaps,
            Map<String, String> fingerprints) {}

    private SharedReferenceRows() {}

    /** The reference rows as they are now. */
    static Snapshot take(JdbcClient jdbc) {
        UUID[] departments = ids(jdbc, "SELECT id FROM department");
        UUID[] tests = ids(jdbc, "SELECT id FROM test_definition");
        UUID[] facilities = ids(jdbc, "SELECT id FROM facility");
        String[] antibiotics = jdbc.sql("SELECT code FROM antibiotic")
                .query(String.class)
                .list()
                .toArray(String[]::new);
        // Main-application plan, stage 6, M6.1 (search S9): the stored reference releases. Class B, so no class can
        // change one on a two-account database; the guard still names a removed or edited one where one account owns
        // everything (before stage 4's M4.3).
        UUID[] releases = ids(jdbc, "SELECT id FROM reference_release");
        // Stage 6, M6.4: the organism list and the markers, stable and membership.
        String[] organismGroups = codes(jdbc, "SELECT code FROM organism_group");
        String[] organisms = codes(jdbc, "SELECT code FROM organism");
        String[] markers = codes(jdbc, "SELECT code FROM resistance_marker");
        UUID[] markerGroups = ids(jdbc, "SELECT id FROM resistance_marker_group");
        // Stage 6, M6.6: the screening tests and the expert vocabulary, stable rows only.
        String[] screenTests = codes(jdbc, "SELECT code FROM screen_test");
        String[] expertPhenotypes = codes(jdbc, "SELECT code FROM expert_phenotype");
        String[] expertConfidences = codes(jdbc, "SELECT code FROM expert_confidence");
        // Stage 6, M6.7: the cards, stable and membership.
        String[] cards = codes(jdbc, "SELECT code FROM ast_card");
        UUID[] cardGroups = ids(jdbc, "SELECT id FROM ast_card_group");
        UUID[] cardEntries = ids(jdbc, "SELECT id FROM ast_card_entry");
        UUID[] cardExclusions = ids(jdbc, "SELECT id FROM ast_card_exclusion");
        // Stage 6, M6.8: the code maps, membership rows only.
        UUID[] codeMaps = ids(jdbc, "SELECT id FROM reference_code_map");
        Snapshot rows = new Snapshot(
                departments,
                tests,
                facilities,
                antibiotics,
                releases,
                organismGroups,
                organisms,
                markers,
                markerGroups,
                screenTests,
                expertPhenotypes,
                expertConfidences,
                cards,
                cardGroups,
                cardEntries,
                cardExclusions,
                codeMaps,
                Map.of());
        return new Snapshot(
                departments,
                tests,
                facilities,
                antibiotics,
                releases,
                organismGroups,
                organisms,
                markers,
                markerGroups,
                screenTests,
                expertPhenotypes,
                expertConfidences,
                cards,
                cardGroups,
                cardEntries,
                cardExclusions,
                codeMaps,
                fingerprints(jdbc, rows));
    }

    /** The fingerprints, per table, of the rows {@code before} recorded (as they are now). */
    static Map<String, String> fingerprints(JdbcClient jdbc, Snapshot before) {
        Map<String, String> fingerprints = new LinkedHashMap<>();
        fingerprints.put("department", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', id, code, name, sensitivity, restricted), ',' ORDER BY id)), '')
                          FROM department WHERE id = ANY(:ids)
                        """, before.departments()));
        fingerprints.put("test_definition", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', id, department_id, code, name, result_type, unit, display_decimals,
                                             current_form_schema_id), ',' ORDER BY id)), '')
                          FROM test_definition WHERE id = ANY(:ids)
                        """, before.tests()));
        fingerprints.put("form_schema", fingerprint(jdbc, """
                        SELECT coalesce(string_agg(test_definition_id || ':' || versions || ':' || newest, ','
                                                   ORDER BY test_definition_id), '')
                          FROM (SELECT test_definition_id, count(*) AS versions, max(version) AS newest
                                  FROM form_schema WHERE test_definition_id = ANY(:ids)
                                 GROUP BY test_definition_id) AS per_test
                        """, before.tests()));
        fingerprints.put("facility", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', id, code, name, region, active, is_synthetic, kind,
                                             coalesce(release_id::text, '-')),
                                   ',' ORDER BY id)), '')
                          FROM facility WHERE id = ANY(:ids)
                        """, before.facilities()));
        fingerprints.put("antibiotic", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', code, name, aware_group, active,
                                             coalesce(display_order::text, '-'), coalesce(release_id::text, '-')),
                                   ',' ORDER BY code)), '')
                          FROM antibiotic WHERE code = ANY(:ids)
                        """, before.antibiotics()));
        fingerprints.put("reference_release", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', id, kind, release, checksum, approved_by_role, approved_on, confirmed,
                                             loaded_at, md5(content::text)), ',' ORDER BY id)), '')
                          FROM reference_release WHERE id = ANY(:ids)
                        """, before.releases()));
        // Stage 6, M6.4: every content column and the release that last changed
        // each stable row (never version), and every column of the membership rows.
        fingerprints.put("organism_group", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', code, md5(label::text), display_order, active,
                                             coalesce(release_id::text, '-')), ',' ORDER BY code)), '')
                          FROM organism_group WHERE code = ANY(:ids)
                        """, before.organismGroups()));
        fingerprints.put("organism", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', code, name, group_code, kind, gram, coalesce(replaced_by, '-'),
                                             display_order, active, coalesce(release_id::text, '-')),
                                   ',' ORDER BY code)), '')
                          FROM organism WHERE code = ANY(:ids)
                        """, before.organisms()));
        fingerprints.put("resistance_marker", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', code, label, standard_name, active, coalesce(release_id::text, '-')),
                                   ',' ORDER BY code)), '')
                          FROM resistance_marker WHERE code = ANY(:ids)
                        """, before.markers()));
        fingerprints.put("resistance_marker_group", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', id, release_id, marker_code, group_code), ',' ORDER BY id)), '')
                          FROM resistance_marker_group WHERE id = ANY(:ids)
                        """, before.markerGroups()));
        // Stage 6, M6.6: every content column and release_id of each stable row (never version).
        fingerprints.put("screen_test", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', code, name, result_kind, coalesce(relates_to_marker, '-'),
                                             display_order, active, coalesce(release_id::text, '-')),
                                   ',' ORDER BY code)), '')
                          FROM screen_test WHERE code = ANY(:ids)
                        """, before.screenTests()));
        fingerprints.put("expert_phenotype", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', code, label, antibiotic_class_label, coalesce(relates_to_marker, '-'),
                                             active, coalesce(release_id::text, '-')),
                                   ',' ORDER BY code)), '')
                          FROM expert_phenotype WHERE code = ANY(:ids)
                        """, before.expertPhenotypes()));
        fingerprints.put("expert_confidence", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', code, label, display_order, active, coalesce(release_id::text, '-')),
                                   ',' ORDER BY code)), '')
                          FROM expert_confidence WHERE code = ANY(:ids)
                        """, before.expertConfidences()));
        // Stage 6, M6.7: the card's content columns and release_id (never version); every column of the memberships.
        fingerprints.put("ast_card", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', code, name, display_order, active, coalesce(release_id::text, '-')),
                                   ',' ORDER BY code)), '')
                          FROM ast_card WHERE code = ANY(:ids)
                        """, before.cards()));
        fingerprints.put("ast_card_group", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', id, release_id, card_code, group_code), ',' ORDER BY id)), '')
                          FROM ast_card_group WHERE id = ANY(:ids)
                        """, before.cardGroups()));
        fingerprints.put("ast_card_entry", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', id, release_id, card_code, position, entry_kind,
                                             coalesce(antibiotic_code, '-'), coalesce(screen_test_code, '-'),
                                             urine_only),
                                   ',' ORDER BY id)), '')
                          FROM ast_card_entry WHERE id = ANY(:ids)
                        """, before.cardEntries()));
        fingerprints.put("ast_card_exclusion", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', id, release_id, card_code, antibiotic_code, organism_code),
                                   ',' ORDER BY id)), '')
                          FROM ast_card_exclusion WHERE id = ANY(:ids)
                        """, before.cardExclusions()));
        // Stage 6, M6.8: every column of the code maps' rows.
        fingerprints.put("reference_code_map", fingerprint(jdbc, """
                        SELECT count(*) || '/' || coalesce(md5(string_agg(
                                   concat_ws('|', id, release_id, code_kind, code_system, external_value,
                                             normalised_value, platform_code, direction),
                                   ',' ORDER BY id)), '')
                          FROM reference_code_map WHERE id = ANY(:ids)
                        """, before.codeMaps()));
        return fingerprints;
    }

    private static String[] codes(JdbcClient jdbc, String sql) {
        return jdbc.sql(sql).query(String.class).list().toArray(String[]::new);
    }

    /**
     * Fails if a table's fingerprint differs from the one before the class, naming the class and the first such table
     * only.
     */
    static void assertUnchanged(String testClass, Snapshot before, Map<String, String> after) {
        for (String table : TABLES) {
            if (!before.fingerprints().get(table).equals(after.get(table))) {
                throw new AssertionError(testClass + " changed reference rows of the shared table " + table
                        + " that existed before the class (removed, edited, or a new form version of an existing"
                        + " test): every class sharing the MetricsApiSupport database must leave them as it found"
                        + " them; restore them before the class ends.");
            }
        }
    }

    private static UUID[] ids(JdbcClient jdbc, String sql) {
        return jdbc.sql(sql).query(UUID.class).list().toArray(UUID[]::new);
    }

    private static String fingerprint(JdbcClient jdbc, String sql, Object[] ids) {
        return jdbc.sql(sql).param("ids", ids).query(String.class).single();
    }
}

package gy.gov.moh.nphrl.labplatform.shared;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The append-only tables, in their two classes (main-application plan, step M4.2a; section 5d, part (d), "Two classes
 * of append-only table"). {@code AppendOnlyTablesTest} checks the migrated catalogue against these lists.
 *
 * <ul>
 *   <li><b>Class A, the audit tables</b> ({@link #CLASS_A}): held by the grants and the trigger
 *       {@code labplatform_refuse_change()}. With two accounts (required for a deployment from steps M4.4 and M4.4a,
 *       not yet built), a serving login that holds no grant of the owner's role and owns neither the database nor the
 *       schema (what M4.4a's start check will require) cannot change or delete their rows, and removes
 *       {@code audit_event}'s rows only through the purge function, never younger than its floors. The owner (the
 *       migration account), any login that can become it (a serving login with a grant of the owner's role, such as
 *       the {@code dev} and {@code ci} reset login and the shared test accounts' runtime login), and a superuser are
 *       stopped from accidents only (the owner can set the purge setting itself or disable the trigger; a superuser
 *       can also switch triggers off for its session); an owner of the database or the schema can drop the tables, on
 *       which no trigger fires; with one account the application is the owner, so there only accidents are stopped.
 *       The seed's reset never touches them.
 *   <li><b>Class B, the domain history tables</b> ({@link #CLASS_B}): held by grants, so only with two accounts (with
 *       one, the application owns them). The runtime account holds exactly
 *       {@code SELECT}, {@code INSERT} and {@code MAINTAIN}: the table's own migration revokes {@code UPDATE},
 *       {@code DELETE}, {@code TRUNCATE}, {@code REFERENCES} and {@code TRIGGER} from the runtime role. Its comment
 *       begins with {@link #MARKER}; every foreign key is {@code RESTRICT} or {@code NO ACTION} for delete and update; a
 *       {@code seeded} table carries its own {@code is_synthetic boolean NOT NULL} with no default. Entries are in
 *       deletion order: a table that refers to another class B table comes before it. The seed's reset clears their
 *       synthetic rows first, as the owner, in its own transaction (M4.2b).
 *   <li><b>Neither</b> ({@link #NEITHER_A_NOR_B}): derived and working tables the application rebuilds or empties as
 *       part of its work; ordinary tables, on neither list, each with its reason.
 * </ul>
 *
 * The class B list holds stage 6's {@code reference_release} (M6.1) and stage 5's {@code import_write} (S5.9a);
 * stage M3 (M3.17a's {@code qc_corrective_action_sign_off}) and stage 7 (its susceptibility tables) add theirs. Main
 * code registers no {@link ClassBList} bean: the seed's reset and the start check each take an
 * {@code ObjectProvider<ClassBList>} and use {@link #classB()} when none is given, so only a test that registers its
 * own list changes what they read.
 */
public final class AppendOnlyTables {

    /** The beginning of a class B table's comment. */
    public static final String MARKER = "Append-only (class B):";

    /**
     * A plain table name, which {@link ClassB} requires. Declared before {@link #CLASS_B}: static fields are initialised
     * in declaration order, and {@code CLASS_B}'s first entry (stage 6, M6.1) constructs a {@code ClassB}, whose check
     * reads this field (declared after it, it was still null: found at M6.1's first unit run).
     */
    private static final Pattern TABLE_NAME = Pattern.compile("[a-z_][a-z0-9_]{0,62}");

    /** The two audit tables (class A). */
    public static final List<String> CLASS_A = List.of("audit_event", "audit_read_action");

    /**
     * The class B tables, in deletion order. {@code reference_release} (stage 6, M6.1): the stored reference releases,
     * loaded from configuration at every start, not seeded; it refers to no table. {@code import_write} (stage 5,
     * S5.9a): the write manifest of loads, seeded (its rows carry the flag of the load that wrote them); it refers to
     * {@code import_batch} and {@code app_user}, neither of them class B. Neither entry refers to the other, so their
     * order is free; stage 5's entry follows stage 6's, which was merged first.
     */
    public static final List<ClassB> CLASS_B = List.of(
            // stage 6, M6.1
            new ClassB("reference_release", false),
            // stage 5, S5.9a
            new ClassB("import_write", true));

    /**
     * Derived and working tables, on neither list, each with its reason. A table that does not exist yet on a branch is
     * skipped by name, so a stage adds its row in its own step (stage 5's {@code rollup_pending}).
     */
    public static final Map<String, String> NEITHER_A_NOR_B = neither();

    private AppendOnlyTables() {}

    /** The class B list as the default the seed's reset and the start check read. */
    public static ClassBList classB() {
        return new ClassBList(CLASS_B);
    }

    private static Map<String, String> neither() {
        Map<String, String> tables = new LinkedHashMap<>();
        tables.put("daily_result_stats", "Derived: the daily result rollups, recomputed from the raw results.");
        tables.put(
                "rollup_build_progress",
                "Working: markers of the keys whose rollups were recomputed; the others are rebuilt at startup.");
        tables.put(
                "rollup_version",
                "Working: each department's rollup version, raised by every recompute; part of the metric cache keys.");
        tables.put(
                "qc_backfill_progress",
                "Working: the tests whose QC history the backfill evaluated; deleted by a synthetic seed reset.");
        return Collections.unmodifiableMap(tables);
    }

    /**
     * One class B table.
     *
     * @param table its name in the application's schema
     * @param seeded true for a table that can hold rows derived from synthetic data: it carries its own
     *     {@code is_synthetic}, and the seed's reset deletes its synthetic rows
     */
    public record ClassB(String table, boolean seeded) {

        public ClassB {
            if (table == null || !TABLE_NAME.matcher(table).matches()) {
                throw new IllegalArgumentException("A class B table is named by a plain table name.");
            }
        }
    }

    /** A class B list, in deletion order; the type the seed's reset and the start check take from the context. */
    public record ClassBList(List<ClassB> entries) {

        public ClassBList {
            entries = List.copyOf(entries);
        }
    }
}

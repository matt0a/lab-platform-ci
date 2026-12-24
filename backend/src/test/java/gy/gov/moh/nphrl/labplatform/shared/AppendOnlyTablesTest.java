package gy.gov.moh.nphrl.labplatform.shared;

import static gy.gov.moh.nphrl.labplatform.testsupport.TwoAccountDatabase.DEPLOY;
import static gy.gov.moh.nphrl.labplatform.testsupport.TwoAccountDatabase.OWNER;
import static gy.gov.moh.nphrl.labplatform.testsupport.TwoAccountDatabase.RUNTIME;
import static gy.gov.moh.nphrl.labplatform.testsupport.TwoAccountDatabase.RUNTIME_GROUP;
import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.shared.AppendOnlyTables.ClassB;
import gy.gov.moh.nphrl.labplatform.shared.AppendOnlyTables.ClassBList;
import gy.gov.moh.nphrl.labplatform.testsupport.TwoAccountDatabase;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The two classes of append-only table against the migrated catalogue (main-application plan, step M4.2a; section 5d,
 * part (d), "Declaring a class B table", rules 1 to 9 and the valid fixture).
 *
 * <p>On a {@link TwoAccountDatabase} container of this class's own, migrated as the owner: the real class A tables,
 * the real derived tables and every real class B table merged by then. First the real catalogue with the real list
 * ({@link AppendOnlyTables#classB()}); then <strong>the valid fixture</strong>: three test-only class B tables created by
 * the owner the way a stage's migration would, the injected list being {@code classB()} followed by them, on which all
 * nine rules pass with both logins in place; then each planted fault, made on that valid state and undone after it, is
 * found by exactly the rule it breaks. The logins are named from {@link TwoAccountDatabase}'s constants.
 */
class AppendOnlyTablesTest {

    /** The naming net's suffixes (rule 4). */
    static final List<String> NET_SUFFIXES = List.of("_revision", "_history", "_release", "_correction", "_sign_off");

    /** Tables the naming net matches that are on neither list, each with its reason (reviewed). */
    static final Map<String, String> NET_EXEMPTIONS =
            Map.of("flyway_schema_history", "Flyway's own record of the migrations, not domain history.");

    private static final List<String> FIXTURES = List.of("fixture_b_entry", "fixture_a_entry", "fixture_c_entry");

    private static TwoAccountDatabase.Handle database;
    private static JdbcClient owner;
    private static JdbcClient superuser;

    /** Undo statements of the running case, run as the superuser after it, newest first. */
    private final List<String> undo = new ArrayList<>();

    @BeforeAll
    static void migrateAContainerOfItsOwn() {
        database = TwoAccountDatabase.startNew();
        database.migrate();
        owner = database.ownerJdbc();
        superuser = database.superuserJdbc();
    }

    @AfterAll
    static void stopIt() {
        if (database != null) {
            database.close();
        }
    }

    @AfterEach
    void undoTheCase() {
        for (int i = undo.size() - 1; i >= 0; i--) {
            superuser.sql(undo.get(i)).update();
        }
        undo.clear();
        dropTheFixture();
    }

    // ---- the real catalogue, and the valid fixture ----

    @Test
    void theRealCatalogueKeepsEveryRule() {
        assertThat(findings(AppendOnlyTables.classB(), AppendOnlyTables.NEITHER_A_NOR_B))
                .isEmpty();
        assertThat(AppendOnlyTables.CLASS_A).containsExactly("audit_event", "audit_read_action");
        assertThat(AppendOnlyTables.NEITHER_A_NOR_B)
                .containsOnlyKeys(
                        "daily_result_stats", "rollup_build_progress", "rollup_version", "qc_backfill_progress");
    }

    @Test
    void theValidFixturePassesAllNineRules() {
        ClassBList list = buildTheValidFixture();

        // The real entries first, in their order (startsWith refuses an empty prefix, which classB() is today).
        List<ClassB> real = AppendOnlyTables.classB().entries();
        assertThat(list.entries().subList(0, real.size())).isEqualTo(real);
        assertThat(findings(list, AppendOnlyTables.NEITHER_A_NOR_B)).isEmpty();
        // Not vacuous: the fixture's three tables were read as class B tables.
        assertThat(classBTablesInTheCatalogue(list)).containsAll(FIXTURES);
    }

    // ---- one planted fault per rule, each on the valid fixture's state ----

    @Test
    void rule1AMarkedTableMissingFromTheList() {
        ClassBList list = buildTheValidFixture();
        createClassBTable("fixture_d_entry", "department_id uuid NOT NULL REFERENCES department (id)");

        assertOnly(list, "rule 1");
    }

    @Test
    void rule1AViewOnTheList() {
        ClassBList list = buildTheValidFixture();
        owner.sql("CREATE VIEW fixture_v_entry AS SELECT id FROM fixture_c_entry")
                .update();
        owner.sql("COMMENT ON VIEW fixture_v_entry IS '" + AppendOnlyTables.MARKER + " a view, planted.'")
                .update();
        // Its rights as a class B table would have them, so that only its kind is wrong.
        owner.sql("REVOKE UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER ON fixture_v_entry FROM " + RUNTIME_GROUP)
                .update();

        assertOnly(with(list, new ClassB("fixture_v_entry", false)), "rule 1");
    }

    @Test
    void rule2aDeleteLeftGranted() {
        ClassBList list = buildTheValidFixture();
        owner.sql("GRANT DELETE ON fixture_a_entry TO " + RUNTIME_GROUP).update();

        assertOnly(list, "rule 2a", "rule 2b");
    }

    @Test
    void rule2aAColumnUpdateGrant() {
        ClassBList list = buildTheValidFixture();
        owner.sql("GRANT UPDATE (is_synthetic) ON fixture_a_entry TO " + RUNTIME_GROUP)
                .update();

        assertOnly(list, "rule 2a", "rule 2b");
    }

    @Test
    void rule2aAColumnReferencesGrant() {
        ClassBList list = buildTheValidFixture();
        owner.sql("GRANT REFERENCES (id) ON fixture_a_entry TO " + RUNTIME_GROUP)
                .update();

        assertOnly(list, "rule 2a", "rule 2b");
    }

    @Test
    void rule2aDeleteGrantedToTheDeploymentLogin() {
        ClassBList list = buildTheValidFixture();
        owner.sql("GRANT DELETE ON fixture_b_entry TO " + DEPLOY).update();

        assertOnly(list, "rule 2a");
    }

    @Test
    void rule2aTheDeploymentLoginGivenASetMembershipInTheOwner() {
        ClassBList list = buildTheValidFixture();
        superuser
                .sql("GRANT " + OWNER + " TO " + DEPLOY + " WITH INHERIT FALSE, SET TRUE")
                .update();
        undo.add("REVOKE " + OWNER + " FROM " + DEPLOY);

        assertOnly(list, "rule 2a");
    }

    @Test
    void rule2bUpdateGrantedToTheResetLogin() {
        ClassBList list = buildTheValidFixture();
        owner.sql("GRANT UPDATE ON fixture_c_entry TO " + RUNTIME).update();

        assertOnly(list, "rule 2b");
    }

    @Test
    void rule2bTheOwnerMembershipInherited() {
        ClassBList list = buildTheValidFixture();
        superuser
                .sql("GRANT " + OWNER + " TO " + RUNTIME + " WITH INHERIT TRUE")
                .update();
        undo.add("GRANT " + OWNER + " TO " + RUNTIME + " WITH INHERIT FALSE");

        assertOnly(list, "rule 2b");
    }

    @Test
    void rule2bASecondRoleTheResetLoginMaySet() {
        ClassBList list = buildTheValidFixture();
        superuser.sql("CREATE ROLE fixture_extra_role NOLOGIN").update();
        undo.add("DROP ROLE fixture_extra_role");
        superuser
                .sql("GRANT fixture_extra_role TO " + RUNTIME + " WITH INHERIT FALSE, SET TRUE")
                .update();
        undo.add("REVOKE fixture_extra_role FROM " + RUNTIME);

        assertOnly(list, "rule 2b");
    }

    @Test
    void rule2bTheOwnerMadeAMemberOfAnotherRole() {
        ClassBList list = buildTheValidFixture();
        superuser.sql("CREATE ROLE fixture_outer_role NOLOGIN").update();
        undo.add("DROP ROLE fixture_outer_role");
        superuser.sql("GRANT fixture_outer_role TO " + OWNER).update();
        undo.add("REVOKE fixture_outer_role FROM " + OWNER);

        assertOnly(list, "rule 2b");
    }

    @Test
    void rule3AClassBTableCarryingTheAuditTrigger() {
        ClassBList list = buildTheValidFixture();
        owner.sql("CREATE TRIGGER fixture_c_entry_refuse_change BEFORE UPDATE OR DELETE ON fixture_c_entry"
                        + " FOR EACH ROW EXECUTE FUNCTION labplatform_refuse_change('labplatform.fixture_change')")
                .update();

        assertOnly(list, "rule 3");
    }

    @Test
    void rule4AHistoryTableOnNoList() {
        ClassBList list = buildTheValidFixture();
        owner.sql("CREATE TABLE fixture_result_history (id uuid PRIMARY KEY)").update();
        owner.sql("COMMENT ON TABLE fixture_result_history IS 'Planted: history on no list.'")
                .update();

        assertOnly(list, "rule 4");
    }

    @Test
    void rule5OnDeleteCascade() {
        ClassBList list = buildTheValidFixture();
        replaceTheForeignKeyOfA("ON DELETE CASCADE");

        assertOnly(list, "rule 5");
    }

    @Test
    void rule5OnUpdateSetNull() {
        ClassBList list = buildTheValidFixture();
        replaceTheForeignKeyOfA("ON DELETE RESTRICT ON UPDATE SET NULL");

        assertOnly(list, "rule 5");
    }

    @Test
    void rule5OnUpdateSetDefault() {
        ClassBList list = buildTheValidFixture();
        replaceTheForeignKeyOfA("ON DELETE RESTRICT ON UPDATE SET DEFAULT");

        assertOnly(list, "rule 5");
    }

    @Test
    void rule6ASeededTableWhoseFlagHasADefault() {
        ClassBList list = buildTheValidFixture();
        owner.sql("ALTER TABLE fixture_b_entry ALTER COLUMN is_synthetic SET DEFAULT true")
                .update();

        assertOnly(list, "rule 6");
    }

    @Test
    void rule7TwoClassBTablesInTheWrongOrder() {
        buildTheValidFixture();
        List<ClassB> wrong = new ArrayList<>(AppendOnlyTables.classB().entries());
        wrong.add(new ClassB("fixture_a_entry", true));
        wrong.add(new ClassB("fixture_b_entry", true));
        wrong.add(new ClassB("fixture_c_entry", false));

        assertOnly(new ClassBList(wrong), "rule 7");
    }

    @Test
    void rule8ASecondDefinerFunction() {
        ClassBList list = buildTheValidFixture();
        owner.sql("CREATE FUNCTION fixture_definer() RETURNS integer LANGUAGE sql SECURITY DEFINER"
                        + " SET search_path = pg_catalog, pg_temp AS 'SELECT 1'")
                .update();
        undo.add("DROP FUNCTION fixture_definer()");

        assertOnly(list, "rule 8");
    }

    @Test
    void rule9ADerivedTableThatCarriesTheMarker() {
        ClassBList list = buildTheValidFixture();
        owner.sql("CREATE TABLE fixture_derived_stats (id uuid PRIMARY KEY)").update();
        owner.sql("COMMENT ON TABLE fixture_derived_stats IS '" + AppendOnlyTables.MARKER + " planted.'")
                .update();
        Map<String, String> neither = new LinkedHashMap<>(AppendOnlyTables.NEITHER_A_NOR_B);
        neither.put("fixture_derived_stats", "Planted: derived, and marked as class B.");

        // Rule 1 also sees a marked table missing from the list; rule 9 is the one that names the derived list.
        assertThat(findings(list, neither))
                .anyMatch(finding -> finding.startsWith("rule 9"))
                .allMatch(finding -> finding.startsWith("rule 9") || finding.startsWith("rule 1"));
    }

    // ---- the fixture ----

    /**
     * Three valid test-only class B tables, created by the owner as a stage's migration would, and the injected list:
     * {@code classB()} followed by them, B before A (B refers to A).
     */
    private ClassBList buildTheValidFixture() {
        createClassBTable(
                "fixture_a_entry",
                "result_id uuid NOT NULL REFERENCES result (id) ON DELETE RESTRICT ON UPDATE NO ACTION,"
                        + " is_synthetic boolean NOT NULL");
        createClassBTable(
                "fixture_b_entry",
                "a_id uuid NOT NULL REFERENCES fixture_a_entry (id) ON DELETE NO ACTION ON UPDATE NO ACTION,"
                        + " is_synthetic boolean NOT NULL");
        createClassBTable(
                "fixture_c_entry",
                "department_id uuid NOT NULL REFERENCES department (id) ON DELETE RESTRICT ON UPDATE NO ACTION");
        List<ClassB> entries = new ArrayList<>(AppendOnlyTables.classB().entries());
        entries.add(new ClassB("fixture_b_entry", true));
        entries.add(new ClassB("fixture_a_entry", true));
        entries.add(new ClassB("fixture_c_entry", false));
        return new ClassBList(entries);
    }

    private static void createClassBTable(String table, String columns) {
        owner.sql("CREATE TABLE " + table + " (id uuid PRIMARY KEY, " + columns + ")")
                .update();
        owner.sql("COMMENT ON TABLE " + table + " IS '" + AppendOnlyTables.MARKER + " test-only fixture.'")
                .update();
        owner.sql("REVOKE UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER ON " + table + " FROM " + RUNTIME_GROUP)
                .update();
    }

    private static void replaceTheForeignKeyOfA(String actions) {
        owner.sql("ALTER TABLE fixture_a_entry DROP CONSTRAINT fixture_a_entry_result_id_fkey")
                .update();
        owner.sql("ALTER TABLE fixture_a_entry ADD CONSTRAINT fixture_a_entry_result_id_fkey"
                        + " FOREIGN KEY (result_id) REFERENCES result (id) " + actions)
                .update();
    }

    private static void dropTheFixture() {
        owner.sql("DROP VIEW IF EXISTS fixture_v_entry").update();
        for (String table : List.of(
                "fixture_b_entry",
                "fixture_a_entry",
                "fixture_c_entry",
                "fixture_d_entry",
                "fixture_result_history",
                "fixture_derived_stats")) {
            owner.sql("DROP TABLE IF EXISTS " + table).update();
        }
    }

    private static ClassBList with(ClassBList list, ClassB extra) {
        List<ClassB> entries = new ArrayList<>(list.entries());
        entries.add(extra);
        return new ClassBList(entries);
    }

    private static void assertOnly(ClassBList list, String... rules) {
        List<String> findings = findings(list, AppendOnlyTables.NEITHER_A_NOR_B);
        assertThat(findings).as("findings").isNotEmpty();
        assertThat(findings)
                .as("every finding comes from the planted fault's rule")
                .allMatch(finding -> List.of(rules).stream().anyMatch(rule -> finding.startsWith(rule + ":")));
        for (String rule : rules) {
            assertThat(findings).as(rule).anyMatch(finding -> finding.startsWith(rule + ":"));
        }
    }

    private static Set<String> classBTablesInTheCatalogue(ClassBList list) {
        Set<String> found = new LinkedHashSet<>();
        for (ClassB entry : list.entries()) {
            if (relkind(entry.table()) != null) {
                found.add(entry.table());
            }
        }
        return found;
    }

    // ---- the nine rules ----

    /** Every broken rule, each finding beginning "rule N:"; names and catalogue facts only. */
    static List<String> findings(ClassBList list, Map<String, String> neither) {
        List<String> findings = new ArrayList<>();
        List<String> classB = list.entries().stream().map(ClassB::table).toList();
        Map<String, Boolean> seeded = new HashMap<>();
        list.entries().forEach(entry -> seeded.put(entry.table(), entry.seeded()));

        // 1. Marker and list: every marked table is listed, every listed table is marked and an ordinary table.
        for (String marked : owner.sql("""
                        SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                         WHERE n.nspname = 'public' AND starts_with(coalesce(obj_description(c.oid, 'pg_class'), ''), :marker)
                        """)
                .param("marker", AppendOnlyTables.MARKER)
                .query(String.class)
                .list()) {
            if (!classB.contains(marked)) {
                findings.add("rule 1: " + marked + " carries the marker and is not on the class B list");
            }
        }
        for (String table : classB) {
            String relkind = relkind(table);
            String comment = owner.sql("SELECT coalesce(obj_description(to_regclass(:t), 'pg_class'), '')")
                    .param("t", "public." + table)
                    .query(String.class)
                    .single();
            if (!"r".equals(relkind)) {
                findings.add("rule 1: " + table + " is not an ordinary table (relkind " + relkind + ")");
            }
            if (!comment.startsWith(AppendOnlyTables.MARKER)) {
                findings.add("rule 1: " + table + " does not carry the marker");
            }
        }

        // 2a. The deployment login and the group, and every role either can act as.
        Set<String> deploymentReach = reach(List.of(RUNTIME_GROUP, DEPLOY));
        if (!deploymentReach.equals(Set.of(RUNTIME_GROUP, DEPLOY))) {
            findings.add("rule 2a: the deployment login and the group reach " + deploymentReach);
        }
        for (String role : deploymentReach) {
            exactRights(findings, "rule 2a", role, classB);
        }

        // 2b. The synthetic-reset login: (i) its ordinary rights; (ii) exactly its two memberships; (iii) no other
        // role.
        exactRights(findings, "rule 2b", RUNTIME, classB);
        String auditOwner = owner.sql(
                        "SELECT relowner::regrole::text FROM pg_class WHERE oid = 'public.audit_event'::regclass")
                .query(String.class)
                .single();
        List<String> memberships = owner.sql("""
                        SELECT r.rolname || ' inherit ' || a.inherit_option || ' admin ' || a.admin_option
                             || CASE WHEN r.rolname = :owner THEN ' set ' || a.set_option ELSE '' END
                          FROM pg_auth_members a JOIN pg_roles r ON r.oid = a.roleid JOIN pg_roles m ON m.oid = a.member
                         WHERE m.rolname = :login
                        """)
                .param("owner", auditOwner)
                .param("login", RUNTIME)
                .query(String.class)
                .list();
        Set<String> expectedMemberships =
                Set.of(RUNTIME_GROUP + " inherit true admin false", auditOwner + " inherit false admin false set true");
        if (!new LinkedHashSet<>(memberships).equals(expectedMemberships) || memberships.size() != 2) {
            findings.add("rule 2b: the reset login's memberships are " + memberships);
        }
        long ownerMemberships = owner.sql("SELECT count(*) FROM pg_auth_members a JOIN pg_roles m ON m.oid = a.member"
                        + " WHERE m.rolname = :owner")
                .param("owner", auditOwner)
                .query(Long.class)
                .single();
        if (ownerMemberships != 0) {
            findings.add("rule 2b: the owner role is a member of " + ownerMemberships + " role(s)");
        }
        Set<String> resetReach = reach(List.of(RUNTIME));
        if (!resetReach.equals(Set.of(RUNTIME, RUNTIME_GROUP, auditOwner))) {
            findings.add("rule 2b: the reset login reaches " + resetReach);
        }

        // 3. No class B table carries labplatform_refuse_change(); every class A table does.
        for (String table : classB) {
            if (refuseChangeTriggers(table) > 0) {
                findings.add("rule 3: class B table " + table + " carries labplatform_refuse_change()");
            }
        }
        for (String table : AppendOnlyTables.CLASS_A) {
            if (refuseChangeTriggers(table) == 0) {
                findings.add("rule 3: class A table " + table + " does not carry labplatform_refuse_change()");
            }
        }

        // 4. The naming net.
        for (String table : owner.sql("""
                        SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                         WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p')
                        """).query(String.class).list()) {
            boolean caught = NET_SUFFIXES.stream().anyMatch(table::endsWith);
            if (caught
                    && !AppendOnlyTables.CLASS_A.contains(table)
                    && !classB.contains(table)
                    && !NET_EXEMPTIONS.containsKey(table)) {
                findings.add("rule 4: " + table + " is named like history and is on no list");
            }
        }

        // 5. Referential actions of every foreign key of a class B table: RESTRICT or NO ACTION.
        for (String table : classB) {
            for (String key : owner.sql("""
                            SELECT conname || ' ' || confdeltype::text || confupdtype::text FROM pg_constraint
                             WHERE contype = 'f' AND conrelid = to_regclass(:t)
                               AND (confdeltype NOT IN ('a', 'r') OR confupdtype NOT IN ('a', 'r'))
                            """)
                    .param("t", "public." + table)
                    .query(String.class)
                    .list()) {
                findings.add("rule 5: " + table + " has the referential action " + key);
            }
        }

        // 6. Provenance.
        for (String table : classB) {
            if (relkind(table) == null) {
                continue;
            }
            List<String> flag = owner.sql("""
                            SELECT format_type(a.atttypid, a.atttypmod) || ' ' || a.attnotnull || ' ' || a.atthasdef
                              FROM pg_attribute a
                             WHERE a.attrelid = to_regclass(:t) AND a.attname = 'is_synthetic' AND NOT a.attisdropped
                            """)
                    .param("t", "public." + table)
                    .query(String.class)
                    .list();
            if (seeded.get(table)) {
                if (!flag.equals(List.of("boolean true false"))) {
                    findings.add("rule 6: seeded " + table + " has is_synthetic " + flag);
                }
            } else {
                if (!flag.isEmpty()) {
                    findings.add("rule 6: " + table + " is not seeded and has is_synthetic");
                }
                long intoFlagged = owner.sql("""
                                SELECT count(*) FROM pg_constraint k
                                 WHERE k.contype = 'f' AND k.conrelid = to_regclass(:t)
                                   AND EXISTS (SELECT 1 FROM pg_attribute a WHERE a.attrelid = k.confrelid
                                                AND a.attname = 'is_synthetic' AND NOT a.attisdropped)
                                """)
                        .param("t", "public." + table)
                        .query(Long.class)
                        .single();
                if (intoFlagged > 0) {
                    findings.add("rule 6: " + table + " is not seeded and refers to a table with is_synthetic");
                }
            }
        }

        // 7. Deletion order: a table that refers to another class B table comes before it.
        for (String referencing : classB) {
            for (String referenced : owner.sql("""
                            SELECT DISTINCT r.relname FROM pg_constraint k JOIN pg_class r ON r.oid = k.confrelid
                             WHERE k.contype = 'f' AND k.conrelid = to_regclass(:t)
                            """)
                    .param("t", "public." + referencing)
                    .query(String.class)
                    .list()) {
                if (classB.contains(referenced)
                        && !referenced.equals(referencing)
                        && classB.indexOf(referencing) > classB.indexOf(referenced)) {
                    findings.add("rule 7: " + referencing + " refers to " + referenced + " and comes after it");
                }
            }
        }

        // 8. The only SECURITY DEFINER function in the schema is the purge function.
        List<String> definers = owner.sql("""
                        SELECT p.proname FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
                         WHERE n.nspname = 'public' AND p.prosecdef
                        """).query(String.class).list();
        if (!definers.equals(List.of("labplatform_audit_purge"))) {
            findings.add("rule 8: the definer functions are " + definers);
        }

        // 9. Derived tables stay off both lists, and the runtime group may delete their rows.
        for (Map.Entry<String, String> derived : neither.entrySet()) {
            String table = derived.getKey();
            if (AppendOnlyTables.CLASS_A.contains(table) || classB.contains(table)) {
                findings.add("rule 9: derived table " + table + " is on a class list");
            }
            if (relkind(table) == null) {
                continue; // not on this branch yet: skipped by name
            }
            String comment = owner.sql("SELECT coalesce(obj_description(to_regclass(:t), 'pg_class'), '')")
                    .param("t", "public." + table)
                    .query(String.class)
                    .single();
            if (comment.startsWith(AppendOnlyTables.MARKER)) {
                findings.add("rule 9: derived table " + table + " carries the class B marker");
            }
            if (!privilege(RUNTIME_GROUP, table, "DELETE")) {
                findings.add("rule 9: the runtime group may not delete from derived table " + table);
            }
        }
        return findings;
    }

    /** SELECT, INSERT, MAINTAIN and nothing else, no column UPDATE or REFERENCES, and no ownership, on every table. */
    private static void exactRights(List<String> findings, String rule, String role, List<String> classB) {
        for (String table : classB) {
            if (relkind(table) == null) {
                continue;
            }
            for (String held : List.of("SELECT", "INSERT", "MAINTAIN")) {
                if (!privilege(role, table, held)) {
                    findings.add(rule + ": " + role + " lacks " + held + " on " + table);
                }
            }
            for (String refused : List.of("UPDATE", "DELETE", "TRUNCATE", "REFERENCES", "TRIGGER")) {
                if (privilege(role, table, refused)) {
                    findings.add(rule + ": " + role + " holds " + refused + " on " + table);
                }
            }
            for (String column : List.of("UPDATE", "REFERENCES")) {
                if (owner.sql("SELECT has_any_column_privilege(:role, to_regclass(:t), :p)")
                        .param("role", role)
                        .param("t", "public." + table)
                        .param("p", column)
                        .query(Boolean.class)
                        .single()) {
                    findings.add(rule + ": " + role + " holds column " + column + " on " + table);
                }
            }
            String tableOwner = owner.sql("SELECT relowner::regrole::text FROM pg_class WHERE oid = to_regclass(:t)")
                    .param("t", "public." + table)
                    .query(String.class)
                    .single();
            if (tableOwner.equals(role)) {
                findings.add(rule + ": " + role + " owns " + table);
            }
        }
    }

    /** The roles reachable from {@code start} through pg_auth_members, by inheritance, SET or ADMIN, recursively. */
    private static Set<String> reach(List<String> start) {
        return new LinkedHashSet<>(
                owner.sql("""
                        WITH RECURSIVE reach(oid) AS (
                            SELECT r.oid FROM pg_roles r WHERE r.rolname IN (:start)
                          UNION
                            SELECT m.roleid FROM pg_auth_members m JOIN reach ON m.member = reach.oid
                        )
                        SELECT r.rolname FROM reach JOIN pg_roles r ON r.oid = reach.oid
                        """).param("start", start).query(String.class).list());
    }

    private static boolean privilege(String role, String table, String privilege) {
        return owner.sql("SELECT has_table_privilege(:role, to_regclass(:t), :p)")
                .param("role", role)
                .param("t", "public." + table)
                .param("p", privilege)
                .query(Boolean.class)
                .single();
    }

    private static String relkind(String table) {
        return owner.sql("SELECT relkind::text FROM pg_class WHERE oid = to_regclass(:t)")
                .param("t", "public." + table)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    private static long refuseChangeTriggers(String table) {
        return owner.sql("""
                        SELECT count(*) FROM pg_trigger t
                         WHERE t.tgrelid = to_regclass(:t)
                           AND t.tgfoid = 'public.labplatform_refuse_change()'::regprocedure
                        """).param("t", "public." + table).query(Long.class).single();
    }
}

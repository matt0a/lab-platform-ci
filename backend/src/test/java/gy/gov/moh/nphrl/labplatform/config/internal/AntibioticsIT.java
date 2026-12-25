package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.Antibiotics;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The antibiotic reference list in the database (plan S3b.13 U1a, acceptance row 1; tests first): the startup loader
 * wrote {@code antibiotics.json} into {@code antibiotic} (V32); a changed file creates and updates rows by code;
 * {@code "active": false} keeps the row; a stored row missing from the file stops the load with nothing written; the
 * table's own constraints refuse a bad AWaRe group, a bad code and a duplicate name; and {@link Antibiotics} answers
 * the list in the file's fixed order. The file-level cases (unknown keys, duplicates, bad group or code, a missing file)
 * are in {@code ConfigFileReaderTest}. From the U2 review, {@code GET /api/v1/config/antibiotics}: the whole list, in
 * order, for every signed-in user, an inactive entry included, 401 without a token.
 *
 * <p>Shares the isolation tests' database, where the loader ran at startup: every change is rolled back, so the shared
 * database keeps the real list.
 */
class AntibioticsIT extends DepartmentIsolationIT {

    /** code|name|aware_group|active of the real list, by code. */
    private static final List<String> REAL_ROWS = List.of(
            "AMK|Amikacin|ACCESS|true",
            "AMP|Ampicillin|ACCESS|true",
            "CAZ|Ceftazidime|WATCH|true",
            "CIP|Ciprofloxacin|WATCH|true",
            "CLI|Clindamycin|ACCESS|true",
            "CXM|Cefuroxime|WATCH|true",
            "ERY|Erythromycin|WATCH|true",
            "FOS|Fosfomycin (oral)|WATCH|true",
            "GEN|Gentamicin|ACCESS|true",
            "IPM|Imipenem|WATCH|true",
            "LNZ|Linezolid|RESERVE|true",
            "NIT|Nitrofurantoin|ACCESS|true",
            "NOR|Norfloxacin|WATCH|true",
            "OXA|Oxacillin|ACCESS|true",
            "SXT|Trimethoprim-sulfamethoxazole|ACCESS|true",
            "TZP|Piperacillin-tazobactam|WATCH|true",
            "VAN|Vancomycin|WATCH|true");

    @Autowired
    private ConfigLoader loader;

    @Autowired
    private Antibiotics antibiotics;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    @Autowired
    private ConfigCatalog catalog;

    @Autowired
    private PasswordEncoder passwordEncoder;

    /** The antibiotic reference list endpoint (S3b.13, U2 review). */
    private static final String LIST = "/api/v1/config/antibiotics";

    /** Loads inside one rolled-back transaction (stage 6, M6.0's support; used from M6.2); one per test. */
    private ReferenceReleaseTx transactions;

    @org.junit.jupiter.api.BeforeEach
    void createTheSupport() {
        transactions = new ReferenceReleaseTx(loader, transactionManager, entityManager);
    }

    private ReferenceReleaseTx transactions() {
        return transactions;
    }

    @Test
    void startupLoadedTheAntibioticList() {
        assertThat(antibioticRows()).isEqualTo(REAL_ROWS);
    }

    @Test
    void theListIsAnsweredInTheFilesFixedOrder() {
        assertThat(antibiotics.list())
                .extracting(Antibiotics.Antibiotic::code)
                .containsExactly(
                        "AMP", "OXA", "TZP", "CXM", "CAZ", "IPM", "GEN", "AMK", "CIP", "NOR", "SXT", "NIT", "FOS",
                        "ERY", "CLI", "VAN", "LNZ");
        assertThat(antibiotics.find("FOS"))
                .contains(new Antibiotics.Antibiotic("FOS", "Fosfomycin (oral)", "WATCH", true));
        assertThat(antibiotics.find("LNZ")).contains(new Antibiotics.Antibiotic("LNZ", "Linezolid", "RESERVE", true));
        assertThat(antibiotics.find("XYZ")).isEmpty();
        assertThat(antibiotics.find(null)).isEmpty();
        assertThat(antibiotics.awareEdition()).isEqualTo("WHO AWaRe classification, 2025");
    }

    /**
     * A changed file updates an antibiotic's name, AWaRe group and active flag by code and adds new antibiotics;
     * {@code "active": false} keeps the row. Rolled back. Since culture v3 (current, U1c) titles every antibiotic, the
     * change comes with a new current culture version that follows it (v4: the new CIP name, without the inactive LNZ),
     * as the plan's "When the real panels arrive" requires; v3 keeps its published titles.
     */
    @Test
    void antibioticsAreCreatedAndUpdatedByCodeAndAnInactiveOneKeepsItsRow(@TempDir Path temp) {
        // Since M6.2 the change is a release 2 of the antibiotic list (the shipped file is release 1, stored), loaded
        // inside one rolled-back transaction (plan 5e, "Existing tests and fixtures that change").
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).addRelease("antibiotics", file -> {
            ArrayNode list = (ArrayNode) file.get("antibiotics");
            ((ObjectNode) list.get(16)).put("active", false);
            ((ObjectNode) list.get(8)).put("name", "Ciprofloxacin (test name)");
            ((ObjectNode) list.get(0)).put("aware", "WATCH");
            list.addObject()
                    .put("code", "TST")
                    .put("name", "Test antibiotic (illustrative)")
                    .put("aware", "RESERVE")
                    .put("active", true);
        });
        CultureSusceptibilityFixture.publish(
                tree, 4, CultureSusceptibilityFixture.Spec.invented().without("LNZ"), schema -> {}, true);

        transactions().rollbackAfter(() -> {
            ConfigLoader.LoadSummary summary = transactions().load(tree);
            assertThat(summary.antibiotics()).isEqualTo(18);
            assertThat(summary.antibioticsWritten()).isEqualTo(4);
            assertThat(antibioticRows())
                    .hasSize(18)
                    .contains(
                            "LNZ|Linezolid|RESERVE|false",
                            "CIP|Ciprofloxacin (test name)|WATCH|true",
                            "AMP|Ampicillin|WATCH|true",
                            "TST|Test antibiotic (illustrative)|RESERVE|true");
        });

        assertThat(antibioticRows()).isEqualTo(REAL_ROWS);
    }

    /**
     * Review of U1a and U1b (finding 1): a rename in the list with culture versions that do carry susceptibility
     * results. The published culture v3 (the real one since U1c, with the old name) and a fixture v4 (current, the new
     * name) load and are written; the row takes the new name, v4 is current and the stored v3 keeps its published
     * title. Rolled back. (Before U1c the old-name version was a fixture v3; a fixture over the real v3 is now refused
     * as a changed published version.)
     */
    @Test
    void aRenameKeepsAnOlderCultureVersionWithItsPublishedTitle(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        tree.addRelease("antibiotics", file -> {
            for (tools.jackson.databind.JsonNode antibiotic : file.get("antibiotics")) {
                if (antibiotic.get("code").asString().equals("CIP")) {
                    ((ObjectNode) antibiotic).put("name", "Ciprofloxacin (renamed, test only)");
                }
            }
        });
        CultureSusceptibilityFixture.publish(tree, 4, CultureSusceptibilityFixture.Spec.invented(), schema -> {}, true);

        transactions().rollbackAfter(() -> {
            ConfigLoader.LoadSummary summary = transactions().load(tree);
            assertThat(summary.antibioticsWritten()).isEqualTo(1);
            assertThat(antibioticRows()).contains("CIP|Ciprofloxacin (renamed, test only)|WATCH|true");
            assertThat(cultureTitles())
                    .containsExactly(
                            "v1 false null",
                            "v2 false null",
                            "v3 false Ciprofloxacin",
                            "v4 true Ciprofloxacin (renamed, test only)");
        });

        assertThat(antibioticRows()).isEqualTo(REAL_ROWS);
        assertThat(cultureTitles()).containsExactly("v1 false null", "v2 false null", "v3 true Ciprofloxacin");
    }

    /** Each stored culture version: whether it is current, and the title of its CIP result (null without one). */
    private List<String> cultureTitles() {
        return jdbc.sql("""
                        SELECT 'v' || f.version || ' ' || (t.current_form_schema_id = f.id) || ' '
                               || coalesce(f.schema #>> '{properties,isolates,items,properties,susceptibility,properties,CIP,title}',
                                           'null')
                          FROM form_schema f JOIN test_definition t ON t.id = f.test_definition_id
                         WHERE t.code = 'culture' ORDER BY f.version
                        """).query(String.class).list();
    }

    // ---- GET /api/v1/config/antibiotics (S3b.13, U2 review) ----

    /**
     * Every signed-in user, in every department and none (the Admin, the Director, Haem/Chem, Serology and
     * Microbiology), reads the whole reference list: the 17 entries of {@code antibiotics.json} in its order, each with
     * the file's code, name and AWaRe group, all active, and the AWaRe edition.
     */
    @Test
    void everySignedInUserReadsTheReferenceListInTheFilesOrder() throws Exception {
        JsonNode file = jsonMapper.readTree(
                java.nio.file.Files.readString(Path.of("src/main/resources/config/antibiotics.json")));
        List<String> expected = new java.util.ArrayList<>();
        for (JsonNode entry : file.get("antibiotics")) {
            expected.add(entry.get("code").asString() + "|" + entry.get("name").asString() + "|"
                    + entry.get("aware").asString() + "|true");
        }
        assertThat(expected).hasSize(17);

        for (String user : List.of(ADMIN, DIRECTOR, HAEM_CHEM_ENTRY, SEROLOGY_HEAD, "micro.head", "micro.entry")) {
            MvcResult result = getAs(user, LIST);
            assertThat(result.getResponse().getStatus()).as(user).isEqualTo(200);
            JsonNode body = json(result);
            assertThat(body.propertyNames()).as(user).containsExactlyInAnyOrder("edition", "antibiotics");
            assertThat(body.get("edition").asString())
                    .isEqualTo(file.get("aware").asString());
            assertThat(rows(body)).as(user).containsExactlyElementsOf(expected);
            assertThat(rows(body).get(12)).isEqualTo("FOS|Fosfomycin (oral)|WATCH|true");
        }
    }

    /**
     * The narrowest signed-in login reads it too: a Viewer in Haem/Chem only (plan M3.4: {@code DASHBOARD_READ} and
     * nothing else), who may read no record of any department. The list is reference data, not department-owned and not
     * a record (section 5a, Errata 2, H1 does not apply: there is no record it may not read), so the endpoint's only gate
     * is a sign-in: the Viewer gets the same 200 and the same body as the Admin.
     */
    @Test
    void aViewerOnlyLoginReadsTheSameReferenceList() throws Exception {
        viewerOnlyLogin();
        identityLookup.evictAll();
        assertThat(jdbc.sql("""
                        SELECT r.code FROM user_department_role g
                          JOIN role r ON r.id = g.role_id JOIN app_user u ON u.id = g.user_id
                         WHERE u.username = :username
                        """)
                        .param("username", VIEWER_ONLY)
                        .query(String.class)
                        .list())
                .as("the login's only grant")
                .containsExactly("VIEWER");

        MvcResult viewer = getAs(VIEWER_ONLY, LIST);
        MvcResult admin = getAs(ADMIN, LIST);

        assertThat(viewer.getResponse().getStatus()).isEqualTo(200);
        assertThat(viewer.getResponse().getContentAsString())
                .isEqualTo(admin.getResponse().getContentAsString());
        assertThat(rows(json(viewer))).hasSize(17);
    }

    /** A login holding only the Viewer role, in Haem/Chem (DASHBOARD_READ only); synthetic, test only. */
    private static final String VIEWER_ONLY = "probe.viewer.haem.only";

    /** Creates {@link #VIEWER_ONLY} once per database (the shared one), with the seed password. */
    private void viewerOnlyLogin() {
        boolean exists = jdbc.sql("SELECT count(*) FROM app_user WHERE username = :username")
                        .param("username", VIEWER_ONLY)
                        .query(Long.class)
                        .single()
                > 0;
        if (exists) {
            return;
        }
        java.util.UUID id = java.util.UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Synthetic test login', true, now())
                        """)
                .param("id", id)
                .param("username", VIEWER_ONLY)
                .param("hash", passwordEncoder.encode(SEED_PASSWORD))
                .update();
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = 'VIEWER'
                        """)
                .param("id", java.util.UUID.randomUUID())
                .param("user", id)
                .param("department", HAEM_CHEM)
                .update();
    }

    /** Without a token: the standard 401, before anything is read. */
    @Test
    void theReferenceListNeedsASignIn() throws Exception {
        assertThat(mockMvc.perform(get(LIST)).andReturn().getResponse().getStatus())
                .isEqualTo(401);
    }

    /**
     * An antibiotic made inactive in the file (the test-only config copy, here installed as the loaded list) stays on
     * the list, in its place, with {@code active: false}, because older results may name it. The real list is
     * installed again afterwards.
     */
    @Test
    void anInactiveAntibioticIsListedInItsPlaceWithActiveFalse(@TempDir Path temp) throws Exception {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit(ConfigFileReader.ANTIBIOTICS_FILE, file -> {
            ((ObjectNode) file.get("antibiotics").get(16)).put("active", false);
        });
        // The current culture version may not use an inactive antibiotic: a new current version without it (v4).
        CultureSusceptibilityFixture.publish(
                tree, 4, CultureSusceptibilityFixture.Spec.invented().without("LNZ"), schema -> {}, true);
        ConfigFiles changed = new ConfigFileReader(new PathMatchingResourcePatternResolver(), tree.location()).read();
        ConfigFiles real = catalog.files().orElseThrow();
        String token = tokenFor("micro.entry");

        catalog.replace(changed);
        try {
            List<String> listed = rows(json(getWithToken(token, LIST)));
            assertThat(listed).hasSize(17);
            assertThat(listed.get(16)).isEqualTo("LNZ|Linezolid|RESERVE|false");
            assertThat(listed.subList(0, 16)).allSatisfy(row -> assertThat(row).endsWith("|true"));
            assertThat(antibiotics.find("LNZ"))
                    .contains(new Antibiotics.Antibiotic("LNZ", "Linezolid", "RESERVE", false));
        } finally {
            catalog.replace(real);
        }
        assertThat(rows(json(getWithToken(token, LIST))).get(16)).isEqualTo("LNZ|Linezolid|RESERVE|true");
    }

    /** code|name|awareGroup|active of each listed antibiotic, in the answer's order. */
    private static List<String> rows(JsonNode body) {
        List<String> rows = new java.util.ArrayList<>();
        for (JsonNode antibiotic : body.get("antibiotics")) {
            assertThat(antibiotic.propertyNames()).containsExactlyInAnyOrder("code", "name", "awareGroup", "active");
            rows.add(antibiotic.get("code").asString() + "|"
                    + antibiotic.get("name").asString() + "|"
                    + antibiotic.get("awareGroup").asString() + "|"
                    + antibiotic.get("active").asBoolean());
        }
        return rows;
    }

    /**
     * A stored antibiotic missing from the file stops the load and writes nothing: antibiotics are never removed. Since
     * culture v3 (U1c) names all 17 antibiotics, a code removed from the file is refused when the files are read, before
     * any load (every stored version's codes must be on the list); the loader's own check is reached with a stored row
     * that no form version names (a test-only row, deleted again). The change made before the failure (AMP's AWaRe
     * group) is not written.
     */
    @Test
    void aStoredAntibioticMissingFromTheFileFailsTheLoad(@TempDir Path temp) {
        ConfigTree withoutNor = ConfigTree.copyOfRealConfig(temp.resolve("without-nor"))
                .edit(ConfigFileReader.ANTIBIOTICS_FILE, file -> ((ArrayNode) file.get("antibiotics")).remove(9));
        assertThatThrownBy(() ->
                        new ConfigFileReader(new PathMatchingResourcePatternResolver(), withoutNor.location()).read())
                .as("a code a stored form version names cannot leave the file")
                .isInstanceOf(ConfigLoadException.class)
                .hasMessageContaining("NOR");

        // Since M6.2: the change is a release 2 (AMP's AWaRe group), and the stored row the files do not hold is
        // inserted inside the same rolled-back transaction, before its first load (so no clear is needed). The
        // database holds release 1 and the tree is at release 2 (S < N), so the refusal names the release actually
        // checked, stored release 1 (plan 5e (a), step 3); before the step it named antibiotics.json.
        List<String> before = antibioticRows();
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp.resolve("changed"))
                .addRelease(
                        "antibiotics",
                        file -> ((ObjectNode) file.get("antibiotics").get(0)).put("aware", "WATCH"));
        ConfigFiles changed = new ConfigFileReader(new PathMatchingResourcePatternResolver(), tree.location()).read();

        transactions().rollbackAfter(() -> {
            insert("TST", "Test antibiotic (illustrative)", "ACCESS");
            Throwable failure = catchThrowable(() -> loader.write(changed));

            assertThat(failure)
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage("Antibiotic TST is in the database but missing from release 1 of antibiotics, the last"
                            + " stored release. Antibiotics are never removed (results and older form versions keep"
                            + " them): set \"active\": false instead.");
            entityManager.clear();
            assertThat(antibioticRows())
                    .as("nothing written: AMP keeps its group")
                    .hasSize(18)
                    .contains("AMP|Ampicillin|ACCESS|true", "TST|Test antibiotic (illustrative)|ACCESS|true");
        });
        assertThat(antibioticRows()).isEqualTo(before);
    }

    /**
     * A code is never dropped (plan 5e (a), M6.2): a release that leaves out a code the release before it holds is
     * refused with the fixed message. NOR cannot show it: every stored culture form version names NOR, so a list
     * without it is refused when the files are read (the case above), before any release is processed. So release 2
     * adds a test-only code no form names, and release 3 leaves it out. Nothing is written.
     */
    @Test
    void aReleaseThatLeavesOutACodeIsRefused(@TempDir Path temp) {
        List<String> before = antibioticRows();
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease(
                        "antibiotics",
                        file -> ((ArrayNode) file.get("antibiotics"))
                                .addObject()
                                .put("code", "TST")
                                .put("name", "Test antibiotic (illustrative)")
                                .put("aware", "RESERVE")
                                .put("active", true))
                .addRelease("antibiotics", file -> ((ArrayNode) file.get("antibiotics")).remove(17));

        transactions()
                .rollbackAfter(() -> assertThatThrownBy(() -> transactions().load(tree))
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ReferenceReleaseLoader.leavesOut(
                                gy.gov.moh.nphrl.labplatform.config.ReferenceKind.ANTIBIOTICS, 3, "TST")));

        assertThat(antibioticRows()).isEqualTo(before);
    }

    /** The table refuses what the file check refuses, even when written directly (V32's constraints). */
    @Test
    void theTableRefusesABadGroupABadCodeAndADuplicateName() {
        assertThatThrownBy(() -> insert("TST", "Test antibiotic (illustrative)", "access"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("antibiotic_aware_group_check");
        assertThatThrownBy(() -> insert("tst", "Test antibiotic (illustrative)", "ACCESS"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("antibiotic_code_format_check");
        assertThatThrownBy(() -> insert("TST", "Ciprofloxacin", "WATCH"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("antibiotic_name_key");
        assertThatThrownBy(() -> insert("TST", " ", "WATCH"))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("antibiotic_name_check");
        assertThat(antibioticRows()).isEqualTo(REAL_ROWS);
    }

    /**
     * Reference data, not department-owned: no department_id, and no is_synthetic (V32). Migration R2 (stage 6, M6.2)
     * adds the file order and the release that last changed the row.
     */
    @Test
    void theTableIsReferenceData() {
        List<String> columns = jdbc.sql("""
                        SELECT column_name FROM information_schema.columns
                         WHERE table_schema = 'public' AND table_name = 'antibiotic' ORDER BY ordinal_position
                        """).query(String.class).list();

        assertThat(columns)
                .containsExactly("code", "name", "aware_group", "active", "version", "display_order", "release_id");
    }

    private void insert(String code, String name, String awareGroup) {
        jdbc.sql("INSERT INTO antibiotic (code, name, aware_group, active) VALUES (:code, :name, :aware, true)")
                .param("code", code)
                .param("name", name)
                .param("aware", awareGroup)
                .update();
    }

    /** code|name|aware_group|active of every antibiotic, by code. */
    private List<String> antibioticRows() {
        return jdbc.sql("SELECT code || '|' || name || '|' || aware_group || '|' || active FROM antibiotic"
                        + " ORDER BY code")
                .query(String.class)
                .list();
    }
}

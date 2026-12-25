package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentCatalog;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The config loader inside the running application (plan S1.7), sharing the isolation tests' context and
 * database: it already ran at startup, so running it again must change nothing; it works without an HTTP request
 * (its own system scope) and fails closed without one; and it empties the config cache.
 */
class ConfigLoaderIT extends DepartmentIsolationIT {

    private static final List<String> CONFIGURED = List.of(
            "haemoglobin",
            "wbc",
            "glucose",
            "creatinine",
            "dengue_igm",
            "hiv_elisa",
            "hiv_rapid",
            "dengue_ns1",
            "hiv_screen",
            "syphilis_rpr",
            "culture");

    @Autowired
    private ConfigLoader loader;

    @Autowired
    private ConfigCatalog catalog;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    /** Loads inside one rolled-back transaction (stage 6, M6.0's support; the facility cases since M6.3). */
    private ReferenceReleaseTx transactions;

    @org.junit.jupiter.api.BeforeEach
    void createTheSupport() {
        transactions = new ReferenceReleaseTx(loader, transactionManager, entityManager);
    }

    @Test
    void startupLoadedEveryConfiguredTestWithItsCurrentVersion() {
        List<String> rows = configRows();

        // S2.15: the retired Dengue NS1 and HIV screen keep their rows and current versions next to the new tests.
        // S3.13 U4a3: and the HIV Ag/Ab ELISA, with no unit of its own (its OD unit is on its limit controls).
        assertThat(rows).hasSize(11);
        assertThat(rows)
                .contains("haem-chem|glucose|NUMERIC|mmol/L|1|v1")
                .contains("haem-chem|creatinine|NUMERIC|mg/dL|2|v2")
                .contains("serology|dengue_igm|QUALITATIVE|null|null|v1")
                .contains("serology|hiv_rapid|QUALITATIVE|null|null|v1")
                .contains("serology|hiv_elisa|QUALITATIVE|null|null|v1")
                .contains("serology|dengue_ns1|QUALITATIVE|null|null|v2")
                .contains("serology|hiv_screen|QUALITATIVE|null|null|v1")
                .contains("serology|syphilis_rpr|QUALITATIVE|null|null|v1")
                .contains("micro|culture|QUALITATIVE|null|null|v3");
        assertThat(jdbc.sql("""
                        SELECT count(*) FROM form_schema f JOIN test_definition t ON t.id = f.test_definition_id
                         WHERE t.code IN (:codes) AND f.checksum ~ '^[0-9a-f]{64}$'
                        """).param("codes", CONFIGURED).query(Long.class).single())
                .as("14 form versions: Dengue NS1 keeps its published v1 next to v2 (S1.13b, D31); the culture v1"
                        + " (S3b.4); dengue IgM and HIV rapid v1 (S2.15); creatinine keeps its published v1 next to"
                        + " v2 (S3.13 U1); the culture keeps its published v1 next to v2 (S3.13 U2); the HIV Ag/Ab"
                        + " ELISA v1 (S3.13 U4a3); the culture's v3 with susceptibility results (S3b.13 U1c)")
                .isEqualTo(15);
    }

    @Test
    void loadingAgainChangesNothing() {
        List<String> before = snapshot();

        ConfigLoader.LoadSummary summary = loader.load();

        // Eleven tests since S3.13 U4a3 (the HIV Ag/Ab ELISA), as configRows() lists them. S3b.13 U1a added the last
        // two counts: the seventeen antibiotics of antibiotics.json, none written again.
        assertThat(summary).isEqualTo(new ConfigLoader.LoadSummary(3, 11, 0, 0, 10, 0, 17, 0));
        assertThat(summary.tests()).isEqualTo(configRows().size());
        assertThat(snapshot()).isEqualTo(before);
        assertThat(AccessContextHolder.current())
                .as("the system scope is closed afterwards")
                .isEmpty();
    }

    /** Without the loader's own system scope, the first read of a department-owned table refuses (fail closed). */
    @Test
    void writingWithoutAScopeFailsClosed() {
        List<String> before = snapshot();
        ConfigFiles files = new ConfigFileReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();

        Throwable failure = catchThrowable(() -> loader.write(files));

        assertThat(failure).isNotNull();
        assertThat(causes(failure))
                .anyMatch(cause -> cause instanceof IllegalStateException
                        && String.valueOf(cause.getMessage()).contains("fail closed"));
        assertThat(snapshot()).isEqualTo(before);
    }

    /**
     * S3b.1: the {@code restricted} flag of a department file is written to its row (and back), like name and
     * sensitivity. Rolled back, so the shared database keeps Haem/Chem and Serology unrestricted (Microbiology is
     * restricted, S3b.2).
     */
    @Test
    void theRestrictedFlagOfADepartmentFileIsWrittenToItsRow(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/serology.json", file -> file.put("restricted", true));
        ConfigFiles restricted =
                new ConfigFileReader(new PathMatchingResourcePatternResolver(), tree.location()).read();
        ConfigFiles real = new ConfigFileReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();
        TransactionTemplate outer = new TransactionTemplate(transactionManager);

        AccessContextHolder.runInSystemScope(
                "config-test",
                () -> outer.executeWithoutResult(status -> {
                    status.setRollbackOnly();
                    loader.write(restricted);
                    entityManager.flush();
                    assertThat(restrictedFlags()).containsExactly("haem-chem|false", "micro|true", "serology|true");
                    loader.write(real);
                    entityManager.flush();
                    assertThat(restrictedFlags()).containsExactly("haem-chem|false", "micro|true", "serology|false");
                }));

        assertThat(restrictedFlags()).containsExactly("haem-chem|false", "micro|true", "serology|false");
    }

    /**
     * Main-application plan M3.6: the {@code sealed} flag of a department file is written to its row (and back), like
     * {@code restricted}. Rolled back, so the shared database keeps every department unsealed.
     */
    @Test
    void theSealedFlagOfADepartmentFileIsWrittenToItsRow(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", file -> {
            file.put("restricted", true);
            file.put("sealed", true);
        });
        ConfigFiles sealed = new ConfigFileReader(new PathMatchingResourcePatternResolver(), tree.location()).read();
        ConfigFiles real = new ConfigFileReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();
        TransactionTemplate outer = new TransactionTemplate(transactionManager);

        AccessContextHolder.runInSystemScope(
                "config-test",
                () -> outer.executeWithoutResult(status -> {
                    status.setRollbackOnly();
                    loader.write(sealed);
                    entityManager.flush();
                    assertThat(sealedFlags()).containsExactly("haem-chem|false", "micro|false", "serology|true");
                    loader.write(real);
                    entityManager.flush();
                    assertThat(sealedFlags()).containsExactly("haem-chem|false", "micro|false", "serology|false");
                }));

        assertThat(sealedFlags()).containsExactly("haem-chem|false", "micro|false", "serology|false");
    }

    private List<String> sealedFlags() {
        return jdbc.sql("SELECT code || '|' || sealed FROM department ORDER BY code")
                .query(String.class)
                .list();
    }

    /**
     * Main-application plan M3.8: the loader writes a department file's {@code identifiedView} flag to its row, and
     * writes it back when the file switches it off again (inside a rolled-back transaction, so the shared database
     * keeps every shipped department off).
     */
    @Test
    void theIdentifiedViewFlagOfADepartmentFileIsWrittenToItsRow(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/serology.json", file -> file.put("identifiedView", true));
        ConfigFiles switchedOn =
                new ConfigFileReader(new PathMatchingResourcePatternResolver(), tree.location()).read();
        ConfigFiles real = new ConfigFileReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();
        TransactionTemplate outer = new TransactionTemplate(transactionManager);

        AccessContextHolder.runInSystemScope(
                "config-test",
                () -> outer.executeWithoutResult(status -> {
                    status.setRollbackOnly();
                    loader.write(switchedOn);
                    entityManager.flush();
                    assertThat(identifiedViewFlags())
                            .containsExactly("haem-chem|false", "micro|false", "serology|true");
                    loader.write(real);
                    entityManager.flush();
                    assertThat(identifiedViewFlags())
                            .containsExactly("haem-chem|false", "micro|false", "serology|false");
                }));

        assertThat(identifiedViewFlags()).containsExactly("haem-chem|false", "micro|false", "serology|false");
    }

    /**
     * Unit M3-U3, review 1, finding 9: once the loader's write of a department's flag commits, the next access context
     * built reads it, with no eviction by anyone else and well inside the catalog cache's 60 s. The catalog is read (and
     * cached) first; the loader then commits Serology's {@code identifiedView} switched on, and the very next context of
     * the Serology lab head holds {@code IDENTIFIED_VIEW} there; writing the real files back switches it off again for
     * the next context, also at once. A rolled-back write drops nothing: the catalog cached before it is still the one
     * served (the same instance). Committed only between the two loads, both inside {@code finally}'s reach, so the
     * shared database ends as it began.
     */
    @Test
    void aFlagTheLoaderCommitsIsReadByTheNextContextAtOnce(@TempDir Path temp) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .edit("departments/serology.json", file -> file.put("identifiedView", true));
        ConfigFiles switchedOn =
                new ConfigFileReader(new PathMatchingResourcePatternResolver(), tree.location()).read();
        ConfigFiles real = new ConfigFileReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();
        accessContexts.evictDepartments();
        DepartmentCatalog cached = accessContexts.catalog();
        assertThat(cached.hasIdentifiedView(SEROLOGY)).as("as shipped").isFalse();
        assertThat(identifiedViewInSerology()).as("as shipped").isFalse();

        TransactionTemplate outer = new TransactionTemplate(transactionManager);
        AccessContextHolder.runInSystemScope(
                "config-test",
                () -> outer.executeWithoutResult(status -> {
                    status.setRollbackOnly();
                    loader.write(switchedOn);
                }));
        assertThat(accessContexts.catalog())
                .as("a rolled-back write drops nothing")
                .isSameAs(cached);

        try {
            AccessContextHolder.runInSystemScope("config-test", () -> loader.write(switchedOn));
            assertThat(identifiedViewFlags()).contains("serology|true");
            assertThat(identifiedViewInSerology())
                    .as("the next context reads the committed flag at once")
                    .isTrue();
        } finally {
            AccessContextHolder.runInSystemScope("config-test", () -> loader.write(real));
        }
        assertThat(identifiedViewFlags()).containsExactly("haem-chem|false", "micro|false", "serology|false");
        assertThat(identifiedViewInSerology())
                .as("and the flag written back is read at once too")
                .isFalse();
    }

    /** Whether the next context built for the Serology lab head holds the identified view in Serology. */
    private boolean identifiedViewInSerology() {
        return accessContextOf(SEROLOGY_HEAD).permissionsIn(SEROLOGY).contains(Permission.IDENTIFIED_VIEW);
    }

    private List<String> identifiedViewFlags() {
        return jdbc.sql("SELECT code || '|' || identified_view FROM department ORDER BY code")
                .query(String.class)
                .list();
    }

    // ---- facilities (S3b.2) ----

    @Test
    void startupLoadedTheFacilityList() {
        assertThat(facilityRows())
                .hasSize(10)
                .contains("GPH|Georgetown Public Hospital|4|true", "NARH|New Amsterdam Regional Hospital|6|true");
    }

    /**
     * A changed list updates a facility's name, region and active flag by code and adds new facilities; the code and
     * id of a stored facility never change. Since M6.3 the change is a release 2 of the facility list (the shipped file
     * is release 1, stored), loaded inside one rolled-back transaction: the changed and added rows carry release 2's
     * id, the other eight keep release 1's (5e (a)). Rolled back, so the shared database keeps the real list.
     */
    @Test
    void facilitiesAreCreatedAndUpdatedByCode(@TempDir Path temp) {
        UUID narh = facilityId("NARH");
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).addRelease("facilities", file -> {
            tools.jackson.databind.node.ArrayNode list = (tools.jackson.databind.node.ArrayNode) file.get("facilities");
            ((tools.jackson.databind.node.ObjectNode) list.get(1))
                    .put("name", "New Amsterdam Hospital (illustrative)")
                    .put("active", false);
            ((tools.jackson.databind.node.ObjectNode) list.get(0)).put("region", 3);
            list.addObject()
                    .put("code", "TEST-NEW")
                    .put("name", "Illustrative test facility")
                    .put("region", 10)
                    .put("active", true);
        });

        transactions.rollbackAfter(() -> {
            ConfigLoader.LoadSummary summary = transactions.load(tree);
            assertThat(summary.facilities()).isEqualTo(11);
            assertThat(summary.facilitiesWritten()).isEqualTo(3);
            assertThat(facilityRows())
                    .hasSize(11)
                    .contains(
                            "NARH|New Amsterdam Hospital (illustrative)|6|false",
                            "GPH|Georgetown Public Hospital|3|true",
                            "TEST-NEW|Illustrative test facility|10|true");
            assertThat(facilityId("NARH")).isEqualTo(narh);
            assertThat(facilityReleases())
                    .as("the written rows carry release 2's id, the other eight keep release 1's")
                    .containsExactly("1|8", "2|3");
        });

        assertThat(facilityRows()).contains("NARH|New Amsterdam Regional Hospital|6|true");
        assertThat(facilityRows()).noneMatch(row -> row.startsWith("TEST-NEW|"));
    }

    /**
     * D66: a synthetic facility (one of the seed's made-up ones) that is not in the file passes the load and is left
     * as it is; a file code equal to a synthetic row's code fails. Both rolled back (the ci profile, where synthetic
     * facilities may exist).
     */
    @Test
    void aSyntheticFacilityNotInTheFilePassesAndAFileCodeEqualToOneFails(@TempDir Path temp) {
        ConfigFiles real = new ConfigFileReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();
        // Since M6.3 the colliding list is a release 2 of the facility list; its refusal keeps today's message.
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease(
                        "facilities",
                        file -> ((tools.jackson.databind.node.ArrayNode) file.get("facilities"))
                                .addObject()
                                .put("code", "SYN-TEST")
                                .put("name", "Illustrative listed facility (test only)")
                                .put("region", 2)
                                .put("active", true));

        transactions.rollbackAfter(() -> {
            jdbc.sql("""
                            INSERT INTO facility (id, code, name, region, active, is_synthetic)
                            VALUES (:id, 'SYN-TEST', 'Made-up facility (test only)', 3, true, true)
                            """).param("id", UUID.randomUUID()).update();

            ConfigLoader.LoadSummary summary = transactions.load(real);
            assertThat(summary.facilitiesWritten()).isZero();
            assertThat(facilityRows()).contains("SYN-TEST|Made-up facility (test only)|3|true");

            assertThatThrownBy(() -> transactions.load(tree))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage("Facility SYN-TEST in facilities.json has the code of a made-up facility of the"
                            + " synthetic seed. Choose another code.");
        });

        assertThat(facilityRows()).noneMatch(row -> row.startsWith("SYN-TEST|"));
    }

    /**
     * A stored real facility missing from the shipped release stops the load and writes nothing: facilities are never
     * removed. Since M6.3 the row is inserted by SQL (not a made-up one) inside a rolled-back transaction, before its
     * first load, and the shipped files are loaded (S = N), so the refusal keeps today's message, naming that code.
     */
    @Test
    void aStoredFacilityMissingFromTheFileFailsTheLoad() {
        List<String> before = facilityRows();
        ConfigFiles real = new ConfigFileReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();

        transactions.rollbackAfter(() -> {
            jdbc.sql("""
                            INSERT INTO facility (id, code, name, region, active)
                            VALUES (:id, 'TSF', 'Test facility (illustrative)', 4, true)
                            """).param("id", UUID.randomUUID()).update();

            assertThatThrownBy(() -> transactions.load(real))
                    .isInstanceOf(ConfigLoadException.class)
                    .hasMessage("Facility TSF is in the database but missing from facilities.json. Facilities are never"
                            + " removed (samples keep them): set \"active\": false to stop offering one.");
        });
        assertThat(facilityRows()).isEqualTo(before);
    }

    /** Since M6.3: a release 2 that leaves out MDRH is refused with the fixed message; nothing is written. */
    @Test
    void aFacilityReleaseThatLeavesOutACodeIsRefused(@TempDir Path temp) {
        List<String> before = facilityRows();
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp).addRelease("facilities", file -> {
            tools.jackson.databind.node.ArrayNode list = (tools.jackson.databind.node.ArrayNode) file.get("facilities");
            list.remove(7);
            ((tools.jackson.databind.node.ObjectNode) list.get(0)).put("name", "Renamed before the failure");
        });

        transactions.rollbackAfter(() -> assertThatThrownBy(() -> transactions.load(tree))
                .isInstanceOf(ConfigLoadException.class)
                .hasMessage(ReferenceReleaseLoader.leavesOut(
                        gy.gov.moh.nphrl.labplatform.config.ReferenceKind.FACILITIES, 2, "MDRH")));
        assertThat(facilityRows()).isEqualTo(before);
    }

    /** release|count of the real facility rows by the release that last changed them, lowest first. */
    private List<String> facilityReleases() {
        return jdbc.sql("""
                        SELECT r.release || '|' || count(*) FROM facility f
                          JOIN reference_release r ON r.id = f.release_id
                         WHERE NOT f.is_synthetic GROUP BY r.release ORDER BY r.release
                        """).query(String.class).list();
    }

    /**
     * Privacy review S3b.2, S5: a department row without a configuration file stops the load before anything is written,
     * so no department ever runs on the permissive defaults (on the hub, no facility required). Rolled back.
     */
    @Test
    void aDepartmentRowWithoutAConfigurationFileFailsTheLoad() {
        List<String> before = snapshot();
        ConfigFiles real = new ConfigFileReader(new PathMatchingResourcePatternResolver(), "classpath:config/").read();
        TransactionTemplate outer = new TransactionTemplate(transactionManager);

        AccessContextHolder.runInSystemScope(
                "config-test",
                () -> outer.executeWithoutResult(status -> {
                    status.setRollbackOnly();
                    jdbc.sql("""
                                    INSERT INTO department
                                           (id, code, name, sensitivity, restricted, sealed, identified_view)
                                    VALUES (:id, 'orphan-fixture', 'Department without a file (test only)', 'STANDARD',
                                            false, false, false)
                                    """).param("id", UUID.randomUUID()).update();

                    Throwable failure = catchThrowable(() -> loader.write(real));

                    assertThat(failure)
                            .isInstanceOf(ConfigLoadException.class)
                            .hasMessage("Department orphan-fixture has no configuration file"
                                    + " (departments/orphan-fixture.json). Every department needs one.");
                }));

        assertThat(snapshot()).isEqualTo(before);
        assertThat(restrictedFlags()).containsExactly("haem-chem|false", "micro|true", "serology|false");
    }

    @Test
    void reloadingEvictsTheConfigCache() throws Exception {
        assertThat(getAs(DIRECTOR, "/api/v1/departments/haem-chem/tests")
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        assertThat(getAs(DIRECTOR, "/api/v1/departments/serology/tests")
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        assertThat(catalog.cachedDepartments()).isEqualTo(2);

        loader.load();

        assertThat(catalog.cachedDepartments()).isZero();
        assertThat(getAs(SEROLOGY_ENTRY, "/api/v1/departments/serology/tests")
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        assertThat(catalog.cachedDepartments()).isEqualTo(1);
    }

    /** department|test|type|unit|decimals|current version, for the configured tests. */
    private List<String> configRows() {
        return jdbc.sql("""
                        SELECT d.code || '|' || t.code || '|' || t.result_type || '|' || coalesce(t.unit, 'null')
                               || '|' || coalesce(t.display_decimals::text, 'null') || '|v' || f.version
                          FROM test_definition t
                          JOIN department d ON d.id = t.department_id
                          JOIN form_schema f ON f.id = t.current_form_schema_id
                         WHERE t.code IN (:codes)
                         ORDER BY 1
                        """).param("codes", CONFIGURED).query(String.class).list();
    }

    /**
     * Every column that could change, of the configured tests, their form schemas, the departments, the facilities and
     * (S3b.13) the antibiotics.
     */
    private List<String> snapshot() {
        List<String> rows = new ArrayList<>(
                jdbc.sql("""
                        SELECT t.id || '|' || t.name || '|' || coalesce(t.unit, '') || '|'
                               || coalesce(t.display_decimals::text, '') || '|' || t.current_form_schema_id || '|'
                               || t.version
                          FROM test_definition t WHERE t.code IN (:codes) ORDER BY t.id
                        """).param("codes", CONFIGURED).query(String.class).list());
        rows.addAll(jdbc.sql("""
                        SELECT f.id || '|' || f.version || '|' || f.checksum || '|' || f.schema::text || '|'
                               || f.ui::text || '|' || f.created_at
                          FROM form_schema f JOIN test_definition t ON t.id = f.test_definition_id
                         WHERE t.code IN (:codes) ORDER BY f.id
                        """).param("codes", CONFIGURED).query(String.class).list());
        rows.addAll(jdbc.sql("SELECT id || '|' || name || '|' || sensitivity || '|' || restricted || '|' || version"
                        + " FROM department ORDER BY id")
                .query(String.class)
                .list());
        rows.addAll(
                jdbc.sql("SELECT id || '|' || code || '|' || name || '|' || region || '|' || active || '|' || version"
                                + " FROM facility ORDER BY id")
                        .query(String.class)
                        .list());
        rows.addAll(jdbc.sql("SELECT code || '|' || name || '|' || aware_group || '|' || active || '|' || version"
                        + " FROM antibiotic ORDER BY code")
                .query(String.class)
                .list());
        return rows;
    }

    /** code|name|region|active of every facility, by code. */
    private List<String> facilityRows() {
        return jdbc.sql("SELECT code || '|' || name || '|' || region || '|' || active FROM facility ORDER BY code")
                .query(String.class)
                .list();
    }

    private UUID facilityId(String code) {
        return jdbc.sql("SELECT id FROM facility WHERE code = :code")
                .param("code", code)
                .query(UUID.class)
                .single();
    }

    private List<String> restrictedFlags() {
        return jdbc.sql("SELECT code || '|' || restricted FROM department ORDER BY code")
                .query(String.class)
                .list();
    }

    private static List<Throwable> causes(Throwable failure) {
        List<Throwable> chain = new ArrayList<>();
        for (Throwable t = failure; t != null && !chain.contains(t); t = t.getCause()) {
            chain.add(t);
        }
        return chain;
    }
}

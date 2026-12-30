package gy.gov.moh.nphrl.labplatform.config.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.LabPlatformApplication;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Real application startups against one throwaway PostgreSQL 17 database (plan step S1.7): the config loader runs
 * during startup, before any request, in its own system scope.
 *
 * <ul>
 *   <li>idempotent across restarts (no new rows, no version increments);
 *   <li>a changed published schema fails startup with a clear, fixed message naming department, test and version,
 *       and writes nothing;
 *   <li>a new {@code v2} referenced by the department file becomes current and {@code v1} is kept;
 *   <li>a department file that matches no seeded department fails startup.
 * </ul>
 *
 * Every test starts from a database without test definitions; the profile is {@code test} (no user seeding).
 */
@Testcontainers
@ExtendWith(OutputCaptureExtension.class)
class ConfigLoaderStartupIT {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
            .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");

    private static final String JWT_SECRET = "fake-test-only-config-startup-jwt-secret-0000000000";

    @TempDir
    Path temp;

    @BeforeEach
    void removeConfigRows() throws SQLException {
        execute("""
                DO $$ BEGIN
                  IF to_regclass('public.test_definition') IS NOT NULL THEN
                    UPDATE test_definition SET current_form_schema_id = NULL;
                    DELETE FROM form_schema;
                    DELETE FROM test_definition;
                  END IF;
                  -- S3b.2: the facility list is loaded afresh too (no sample names a facility in this database).
                  IF to_regclass('public.facility') IS NOT NULL THEN
                    DELETE FROM facility;
                  END IF;
                  -- S3b.13: so is the antibiotic list (no result names an antibiotic in this database).
                  IF to_regclass('public.antibiotic') IS NOT NULL THEN
                    DELETE FROM antibiotic;
                  END IF;
                  -- Stage 6, M6.7: the cards' memberships, then the cards (before the screening tests their entries
                  -- name, though no key joins them).
                  IF to_regclass('public.ast_card') IS NOT NULL THEN
                    DELETE FROM ast_card_exclusion;
                    DELETE FROM ast_card_entry;
                    DELETE FROM ast_card_group;
                    DELETE FROM ast_card;
                  END IF;
                  -- Stage 6, M6.6: the screening tests and the expert vocabulary (stable rows only).
                  IF to_regclass('public.screen_test') IS NOT NULL THEN
                    DELETE FROM screen_test;
                    DELETE FROM expert_phenotype;
                    DELETE FROM expert_confidence;
                  END IF;
                  -- Stage 6, M6.4: the markers' memberships and markers, then the organisms and their
                  -- groups (no isolate names an organism in this database).
                  IF to_regclass('public.resistance_marker_group') IS NOT NULL THEN
                    DELETE FROM resistance_marker_group;
                    DELETE FROM resistance_marker;
                    DELETE FROM organism;
                    DELETE FROM organism_group;
                  END IF;
                  -- Stage 6, M6.8: the code maps (membership rows only, keyed to the releases).
                  IF to_regclass('public.reference_code_map') IS NOT NULL THEN
                    DELETE FROM reference_code_map;
                  END IF;
                  -- Main-application plan, stage 6, M6.1: the releases last (later steps clear their reference tables
                  -- before this line). This container's one account is its superuser, so the class B revokes on
                  -- reference_release do not stop the delete. Their audit rows stay: no test here counts them.
                  IF to_regclass('public.reference_release') IS NOT NULL THEN
                    DELETE FROM reference_release;
                  END IF;
                END $$""");
    }

    @Test
    void aRestartWithUnchangedFilesWritesNothing(CapturedOutput output) throws SQLException {
        start(null).close();
        List<String> afterFirst = snapshot();
        // 10 tests and 13 form versions (Dengue NS1 v1 and v2 since S1.13b; the culture since S3b.4; dengue IgM and
        // HIV rapid since S2.15, next to the retired Dengue NS1 and HIV screen; creatinine v1 and v2 since S3.13 U1;
        // culture v1 and v2 since S3.13 U2), and from S3.13 U4a3 the HIV Ag/Ab ELISA and its v1; from S3b.13 U1c the
        // culture's v3 (susceptibility results).
        assertThat(afterFirst).hasSize(11 + 15);
        assertThat(creatinineVersions()).containsExactly("creatinine v1 false", "creatinine v2 true");
        assertThat(cultureVersions()).containsExactly("culture v1 false", "culture v2 false", "culture v3 true");
        assertThat(output.getAll())
                .contains("System scope opened: config-load")
                .contains("Department configuration loaded: 3 departments, 11 tests (11 new), 15 new form schema"
                        + " versions, 10 facilities (10 new or changed), 17 antibiotics (17 new or changed)");

        start(null).close();

        assertThat(snapshot()).isEqualTo(afterFirst);
        assertThat(output.getAll())
                .contains("Department configuration loaded: 3 departments, 11 tests (0 new), 0 new form schema"
                        + " versions, 10 facilities (0 new or changed), 17 antibiotics (0 new or changed)");
    }

    /**
     * S2.15 adoption: a database loaded with the files before S2.15 (Dengue NS1 and HIV screen current, no dengue IgM
     * or HIV rapid) starts with the S2.15 files: the two new tests and their v1 are added, and every row the earlier
     * load wrote stays exactly as it was (the retired tests' rows, current versions and published checksums).
     */
    @Test
    void aDatabaseLoadedBeforeS215KeepsEveryRowAndGainsTheNewTests(CapturedOutput output) throws SQLException {
        ConfigTree before = ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", file -> {
            ArrayNode tests = (ArrayNode) file.get("tests");
            for (int i = tests.size() - 1; i >= 0; i--) {
                ObjectNode test = (ObjectNode) tests.get(i);
                test.remove("retired");
                // The HIV Ag/Ab ELISA (S3.13 U4a3) did not exist before S2.15 either.
                if (List.of("dengue_igm", "hiv_rapid", "hiv_elisa")
                        .contains(test.get("code").asString())) {
                    tests.remove(i);
                }
            }
            for (JsonNode entry : file.at("/dashboard/kpis")) {
                if (entry.has("test")) {
                    ((ObjectNode) entry).put("test", "dengue_ns1");
                }
            }
            for (JsonNode entry : file.at("/dashboard/charts")) {
                if (entry.has("test")) {
                    ((ObjectNode) entry).put("test", "dengue_ns1");
                }
            }
            ((ObjectNode) file.get("qc")).remove("tests");
            ((ObjectNode) file.get("qc")).putArray("tests");
        });
        start(before.location()).close();
        List<String> earlier = snapshot();
        // 8 tests and 12 form versions: the copy keeps today's Haem/Chem and Microbiology files, so creatinine v1 and
        // v2 (S3.13 U1) and culture v1, v2 (S3.13 U2) and v3 (S3b.13 U1c) are loaded too.
        assertThat(earlier).hasSize(8 + 12);
        assertThat(creatinineVersions()).containsExactly("creatinine v1 false", "creatinine v2 true");
        assertThat(cultureVersions()).containsExactly("culture v1 false", "culture v2 false", "culture v3 true");
        assertThat(query("SELECT code FROM test_definition ORDER BY code"))
                .doesNotContain("dengue_igm", "hiv_rapid", "hiv_elisa");

        start(null).close();

        List<String> upgraded = snapshot();
        // S3.13 U4a3: the upgrade also adds the HIV Ag/Ab ELISA and its v1.
        assertThat(upgraded).hasSize(11 + 15).containsAll(earlier);
        assertThat(creatinineVersions()).containsExactly("creatinine v1 false", "creatinine v2 true");
        assertThat(cultureVersions()).containsExactly("culture v1 false", "culture v2 false", "culture v3 true");
        assertThat(output.getAll())
                .contains("Department configuration loaded: 3 departments, 11 tests (3 new), 3 new form schema"
                        + " versions, 10 facilities (0 new or changed), 17 antibiotics (0 new or changed)");
        assertThat(query("""
                        SELECT t.code || ' v' || f.version FROM test_definition t
                          JOIN form_schema f ON f.id = t.current_form_schema_id
                         WHERE t.code IN ('dengue_igm', 'hiv_rapid', 'hiv_elisa', 'dengue_ns1', 'hiv_screen')
                         ORDER BY t.code"""))
                .containsExactly("dengue_igm v1", "dengue_ns1 v2", "hiv_elisa v1", "hiv_rapid v1", "hiv_screen v1");
    }

    @Test
    void aChangedPublishedSchemaFailsStartupAndWritesNothing(CapturedOutput output) throws SQLException {
        start(null).close();
        List<String> published = snapshot();
        ConfigTree changed = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "forms/haem-chem/glucose.v1.schema.json",
                        schema -> ((tools.jackson.databind.node.ObjectNode)
                                        ConfigTree.valueField(schema).get("x-reference-range"))
                                .put("high", 7.0))
                // A new test in the same load must not be written either (one transaction).
                .addVersion("serology", "hiv_screen", 2, schema -> {})
                .reference("serology", "hiv_screen", 2);

        Throwable failure = catchThrowable(() -> start(changed.location()).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage("Published form schema changed: department haem-chem, test glucose, version 1."
                                + " Its files no longer match the published copy in the database."));
        assertThat(output.getAll())
                .contains("APPLICATION FAILED TO START")
                .contains("The department configuration could not be loaded: Published form schema changed:"
                        + " department haem-chem, test glucose, version 1.")
                .contains("add a new version file (v<N+1>) instead");
        assertThat(snapshot()).isEqualTo(published);
    }

    @Test
    void aNewVersionBecomesCurrentAndThePublishedOneIsKept() throws SQLException {
        start(null).close();
        List<String> v1Rows = query("SELECT f.id || '|' || f.checksum FROM form_schema f JOIN test_definition t"
                + " ON t.id = f.test_definition_id WHERE t.code = 'glucose'");
        ConfigTree withV2 = ConfigTree.copyOfRealConfig(temp)
                .addVersion("haem-chem", "glucose", 2, schema -> {
                    ConfigTree.valueField(schema).put("x-decimals", 2);
                    ConfigTree.valueField(schema).put("x-unit", "mmol/L");
                })
                .reference("haem-chem", "glucose", 2);

        start(withV2.location()).close();

        assertThat(query("SELECT f.version || '|' || (t.current_form_schema_id = f.id) FROM form_schema f"
                        + " JOIN test_definition t ON t.id = f.test_definition_id WHERE t.code = 'glucose'"
                        + " ORDER BY f.version"))
                .containsExactly("1|false", "2|true");
        assertThat(query("SELECT f.id || '|' || f.checksum FROM form_schema f JOIN test_definition t"
                        + " ON t.id = f.test_definition_id WHERE t.code = 'glucose' AND f.version = 1"))
                .as("v1 is kept unchanged")
                .isEqualTo(v1Rows);
        assertThat(query("SELECT unit || '|' || display_decimals FROM test_definition WHERE code = 'glucose'"))
                .as("unit and decimals follow the current version")
                .containsExactly("mmol/L|2");

        // And a restart with v2 in place is idempotent too.
        List<String> afterV2 = snapshot();
        start(withV2.location()).close();
        assertThat(snapshot()).isEqualTo(afterV2);
    }

    /** A new version whose by-sex ranges contradict its critical limits never reaches the flag configuration. */
    @Test
    void aNewVersionWithInconsistentRangesFailsStartupAndWritesNothing(CapturedOutput output) throws SQLException {
        start(null).close();
        List<String> published = snapshot();
        ConfigTree inconsistent = ConfigTree.copyOfRealConfig(temp)
                .addVersion(
                        "haem-chem",
                        "haemoglobin",
                        2,
                        schema -> ((tools.jackson.databind.node.ObjectNode)
                                        ConfigTree.valueField(schema).get("x-critical-range"))
                                .put("low", 12.5))
                .reference("haem-chem", "haemoglobin", 2);

        Throwable failure = catchThrowable(() -> start(inconsistent.location()).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ConfigFileReader.RANGES_INCONSISTENT
                                + "department haem-chem, test haemoglobin, version 2."));
        assertThat(output.getAll()).contains("APPLICATION FAILED TO START");
        assertThat(snapshot()).isEqualTo(published);
    }

    /**
     * S2.5 review: a dashboard entry its metric cannot serve (here a QC status KPI compared with the previous period)
     * stops the application at startup, instead of answering 500 at the first dashboard request.
     */
    @Test
    void aDashboardEntryItsMetricCannotServeFailsStartupAndWritesNothing(CapturedOutput output) throws SQLException {
        start(null).close();
        List<String> loaded = snapshot();
        ConfigTree unsupported = ConfigTree.copyOfRealConfig(temp)
                .edit(
                        "departments/haem-chem.json",
                        file -> ((tools.jackson.databind.node.ObjectNode)
                                        file.get("dashboard").get("kpis").get(4))
                                .put("compare", "previous"));

        Throwable failure = catchThrowable(() -> start(unsupported.location()).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ConfigFileReaderTest.COMPARE_UNSUPPORTED + ": departments/haem-chem.json."));
        assertThat(output.getAll()).contains("APPLICATION FAILED TO START");
        assertThat(snapshot()).isEqualTo(loaded);
    }

    @Test
    void aDepartmentThatIsNotSeededFailsStartup(CapturedOutput output) throws SQLException {
        ConfigTree unknown = ConfigTree.copyOfRealConfig(temp);
        tools.jackson.databind.node.ObjectNode microbiology =
                unknown.read("departments/serology.json").put("code", "microbiology");
        microbiology.putArray("tests");
        // No tests, so no QC configuration and no dashboard either (their entries must name tests of the file, S2.5).
        microbiology.remove("qc");
        microbiology.remove("dashboard");
        unknown.write("departments/microbiology.json", microbiology);

        Throwable failure = catchThrowable(() -> start(unknown.location()).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage("departments/microbiology.json describes a department that does not exist."
                                + " Departments are reference data (migration V4)."));
        assertThat(output.getAll()).contains("APPLICATION FAILED TO START");
        assertThat(snapshot())
                .as("nothing written, not even the valid departments")
                .isEmpty();
    }

    /**
     * Privacy review S3b.2, S5: a department row (here added after the migrations, as a migration without its file would)
     * stops startup; nothing is written.
     */
    @Test
    void aDepartmentRowWithoutAConfigurationFileFailsStartup(CapturedOutput output) throws SQLException {
        start(null).close();
        execute("""
                INSERT INTO department (id, code, name, sensitivity, restricted, sealed, identified_view)
                VALUES ('01900000-0000-7000-8000-0000000001ee', 'orphan-fixture', 'Department without a file (test only)',
                        'STANDARD', false, false, false)""");
        try {
            execute("""
                    UPDATE test_definition SET current_form_schema_id = NULL;
                    DELETE FROM form_schema;
                    DELETE FROM test_definition;
                    DELETE FROM facility;
                    DELETE FROM antibiotic""");

            Throwable failure = catchThrowable(() -> start(null).close());

            assertThat(causes(failure))
                    .anySatisfy(cause -> assertThat(cause)
                            .isInstanceOf(ConfigLoadException.class)
                            .hasMessage("Department orphan-fixture has no configuration file"
                                    + " (departments/orphan-fixture.json). Every department needs one."));
            assertThat(output.getAll()).contains("APPLICATION FAILED TO START");
            assertThat(snapshot()).as("nothing written").isEmpty();
            assertThat(query("SELECT count(*)::text FROM facility")).containsExactly("0");
            assertThat(query("SELECT count(*)::text FROM antibiotic")).containsExactly("0");
        } finally {
            execute("DELETE FROM department WHERE code = 'orphan-fixture'");
        }
    }

    /**
     * D66: a made-up facility of the synthetic seed (a synthetic facility row) belongs only where the seed runs; under
     * any other profile (here {@code test}) startup fails before anything is written.
     */
    @Test
    void aSyntheticFacilityRowFailsStartupOutsideTheDevDemoAndCiProfiles(CapturedOutput output) throws SQLException {
        start(null).close();
        execute("""
                INSERT INTO facility (id, code, name, region, active, is_synthetic)
                VALUES ('01900000-0000-7000-8000-0000000003ee', 'DEMO-A', 'Demo Hospital A (made-up)', 4, true, true)""");
        try {
            execute("""
                    UPDATE test_definition SET current_form_schema_id = NULL;
                    DELETE FROM form_schema;
                    DELETE FROM test_definition""");

            Throwable failure = catchThrowable(() -> start(null).close());

            assertThat(causes(failure))
                    .anySatisfy(cause -> assertThat(cause)
                            .isInstanceOf(ConfigLoadException.class)
                            .hasMessage(ConfigLoader.SYNTHETIC_FACILITY_OUTSIDE_PROFILES));
            assertThat(output.getAll()).contains("APPLICATION FAILED TO START");
            assertThat(snapshot()).as("nothing written").isEmpty();
        } finally {
            execute("DELETE FROM facility WHERE is_synthetic");
        }
    }

    // ---- main-application plan, stage 6, M6.2b, case (j): no release stored yet (S = 0) ----

    /**
     * When no release is stored yet (S = 0, the first start of a kind), there is no step 3: release 1 is processed first,
     * and a stored row whose code release 1 does not hold is refused in S3b.13's words (5e (a), "When no release is
     * stored yet"; Erratum E22). This container's one account is its superuser, so the configuration rows and the
     * releases can be cleared; on the shared database release 1 is stored and the runtime account cannot remove it. The
     * case starts the application first, because only a start migrates this container, and passes alone or in any order.
     */
    @Test
    void aStoredRowOutsideRelease1IsRefusedWhenNoReleaseIsStored() throws SQLException {
        start(null).close();
        removeConfigRows();
        execute("INSERT INTO antibiotic (code, name, aware_group, active)"
                + " VALUES ('TSZ', 'Test antibiotic Z (illustrative)', 'ACCESS', true)");
        assertThat(query("SELECT count(*)::text FROM reference_release WHERE kind = 'ANTIBIOTICS'"))
                .as("S = 0")
                .containsExactly("0");
        assertThat(query("SELECT code || '|' || coalesce(release_id::text, 'null') FROM antibiotic"))
                .containsExactly("TSZ|null");

        Throwable failure = catchThrowable(() -> start(null).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage("Antibiotic TSZ is in the database but missing from antibiotics.json. Antibiotics"
                                + " are never removed (results and older form versions keep them): set \"active\":"
                                + " false instead."));
        assertThat(query("SELECT count(*)::text FROM reference_release WHERE kind = 'ANTIBIOTICS'"))
                .containsExactly("0");
        assertThat(query("SELECT code FROM antibiotic")).containsExactly("TSZ");
    }

    /**
     * M6.4, with the main session's ruling on Erratum 2's open point O4 (24 Dec 2026, about 10:10): with no release
     * stored and two organisms release files, a stored organism whose code is in release 2 only is checked against
     * release 1 and refused naming release 1, the release it was checked against. Nothing is written.
     */
    @Test
    void aRowInRelease2OnlyIsRefusedNamingRelease1WhenNoReleaseIsStored() throws SQLException {
        start(null).close();
        removeConfigRows();
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp)
                .addRelease(
                        "organisms",
                        file -> ((ArrayNode) file.get("organisms"))
                                .addObject()
                                .put("code", "TST_ORGANISM")
                                .put("name", "Test organism (illustrative)")
                                .put("groupCode", "OTHER")
                                .put("kind", "SPECIES")
                                .put("gram", "OTHER")
                                .putNull("replacedBy")
                                .put("active", true));
        execute("INSERT INTO organism (code, name, group_code, kind, gram, display_order, active)"
                + " VALUES ('TST_ORGANISM', 'Test organism (illustrative)', 'OTHER', 'SPECIES', 'OTHER', 23, true)");
        assertThat(query("SELECT count(*)::text FROM reference_release WHERE kind = 'ORGANISMS'"))
                .as("S = 0")
                .containsExactly("0");

        Throwable failure = catchThrowable(() -> start(tree.location()).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage("Organism code TST_ORGANISM is in the database but missing from release 1 of"
                                + " organisms."));
        assertThat(query("SELECT count(*)::text FROM reference_release WHERE kind = 'ORGANISMS'"))
                .containsExactly("0");
        assertThat(query("SELECT code FROM organism")).containsExactly("TST_ORGANISM");
    }

    /**
     * No release stored and two release files (S = 0, N = 2), the stored row's code in release 2 only: the row is
     * checked against release 1, and the refusal names release 1, not the current file, followed by the kind's second
     * sentence (Erratum 2 to 5e, E32, New (3)); for antibiotics, then for facilities, each on a database cleared
     * as the case above clears it. Nothing is written.
     */
    @Test
    void aRowInRelease2OnlyIsRefusedNamingRelease1WhenNoReleaseIsStoredAndTwoFilesExist() throws SQLException {
        start(null).close();
        removeConfigRows();
        ConfigTree antibiotics = ConfigTree.copyOfRealConfig(temp.resolve("antibiotics"))
                .addRelease(
                        "antibiotics",
                        file -> ((ArrayNode) file.get("antibiotics"))
                                .addObject()
                                .put("code", "TST")
                                .put("name", "Test antibiotic (illustrative)")
                                .put("aware", "RESERVE")
                                .put("active", true));
        execute("INSERT INTO antibiotic (code, name, aware_group, active)"
                + " VALUES ('TST', 'Test antibiotic (illustrative)', 'RESERVE', true)");

        Throwable antibioticFailure =
                catchThrowable(() -> start(antibiotics.location()).close());

        assertThat(causes(antibioticFailure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage("Antibiotic TST is in the database but missing from release 1 of antibiotics."
                                + " Antibiotics are never removed (results and older form versions keep them): set"
                                + " \"active\": false instead."));
        assertThat(query("SELECT count(*)::text FROM reference_release")).containsExactly("0");
        assertThat(query("SELECT code FROM antibiotic")).containsExactly("TST");

        removeConfigRows();
        ConfigTree facilities = ConfigTree.copyOfRealConfig(temp.resolve("facilities"))
                .addRelease(
                        "facilities",
                        file -> ((ArrayNode) file.get("facilities"))
                                .addObject()
                                .put("code", "TST-F")
                                .put("name", "Test facility (illustrative)")
                                .put("region", 4)
                                .put("active", true));
        execute("INSERT INTO facility (id, code, name, region, active) VALUES"
                + " ('01900000-0000-7000-8000-0000000003f2', 'TST-F', 'Test facility (illustrative)', 4, true)");

        Throwable facilityFailure =
                catchThrowable(() -> start(facilities.location()).close());

        assertThat(causes(facilityFailure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage("Facility TST-F is in the database but missing from release 1 of facilities."
                                + " Facilities are never removed (samples keep them): set \"active\": false to stop"
                                + " offering one."));
        assertThat(query("SELECT count(*)::text FROM reference_release")).containsExactly("0");
        assertThat(query("SELECT code FROM facility")).containsExactly("TST-F");
    }

    /**
     * M6.6, with Erratum 2 to 5e, E32 New (5) (owed by each step that builds a kind): with no release stored and
     * two release files, a stored row whose code is in release 2 only is checked against release 1 and refused naming
     * release 1. For the screening tests (two test-only fixture releases: no file ships), then for the expert
     * vocabulary's second list, its confidence levels (the shipped empty release 1 and a release 2 adding the
     * fixture's wordings), each on a database cleared as above. Nothing is written.
     */
    @Test
    void aScreeningTestOrAConfidenceLevelInRelease2OnlyIsRefusedNamingRelease1WhenNoReleaseIsStored()
            throws SQLException {
        start(null).close();
        removeConfigRows();
        ConfigTree screens = ConfigTree.copyOfRealConfig(temp.resolve("screens"))
                .addRelease("screening-tests", ScreeningTestsFixture.ensured())
                .addRelease("screening-tests", ScreeningTestsFixture.addingScreenC());
        execute("INSERT INTO screen_test (code, name, result_kind, display_order, active)"
                + " VALUES ('TEST_SCREEN_C', 'Test screen C (test only)', 'POS_NEG', 2, true)");
        assertThat(query("SELECT count(*)::text FROM reference_release"))
                .as("S = 0")
                .containsExactly("0");

        Throwable screenFailure = catchThrowable(() -> start(screens.location()).close());

        assertThat(causes(screenFailure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage("Screening test code TEST_SCREEN_C is in the database but missing from release 1"
                                + " of screening-tests."));
        assertThat(query("SELECT count(*)::text FROM reference_release")).containsExactly("0");
        assertThat(query("SELECT code FROM screen_test")).containsExactly("TEST_SCREEN_C");

        removeConfigRows();
        ConfigTree vocabulary = ConfigTree.copyOfRealConfig(temp.resolve("vocabulary"))
                .addRelease("expert-vocabulary", ExpertVocabularyFixture.ensured());
        execute("INSERT INTO expert_confidence (code, label, display_order, active)"
                + " VALUES ('TEST_CONFIDENCE_LOW', 'Test confidence low (test only)', 1, true)");
        assertThat(query("SELECT count(*)::text FROM reference_release"))
                .as("S = 0")
                .containsExactly("0");

        Throwable vocabularyFailure =
                catchThrowable(() -> start(vocabulary.location()).close());

        assertThat(causes(vocabularyFailure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage("Expert confidence code TEST_CONFIDENCE_LOW is in the database but missing from"
                                + " release 1 of expert-vocabulary."));
        assertThat(query("SELECT count(*)::text FROM reference_release")).containsExactly("0");
        assertThat(query("SELECT code FROM expert_confidence")).containsExactly("TEST_CONFIDENCE_LOW");
    }

    /**
     * M6.7, with Erratum 2 to 5e, E32 New (5) (owed by each step that builds a kind): with no release stored and two
     * cards release files (the fixture cards, then a release adding the test-only TEST_GN2; no card release ships), a
     * stored card whose code is in release 2 only is checked against release 1 and refused naming release 1, on a
     * database cleared as above. The tree also holds the test-only screening tests the fixture cards' screen entries
     * name. Nothing is written.
     */
    @Test
    void aCardInRelease2OnlyIsRefusedNamingRelease1WhenNoReleaseIsStored() throws SQLException {
        start(null).close();
        removeConfigRows();
        ConfigTree cards = ConfigTree.copyOfRealConfig(temp.resolve("cards"))
                .addRelease("screening-tests", ScreeningTestsFixture.ensured())
                .addRelease("cards", CardsFixture.ensured())
                .addRelease("cards", CardsFixture.addingGn2());
        execute("INSERT INTO ast_card (code, name, display_order, active)"
                + " VALUES ('TEST_GN2', 'Test Gram-negative card 2 (test only)', 2, true)");
        assertThat(query("SELECT count(*)::text FROM reference_release"))
                .as("S = 0")
                .containsExactly("0");

        Throwable failure = catchThrowable(() -> start(cards.location()).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage("Card code TEST_GN2 is in the database but missing from release 1 of cards."));
        assertThat(query("SELECT count(*)::text FROM reference_release")).containsExactly("0");
        assertThat(query("SELECT code FROM ast_card")).containsExactly("TEST_GN2");
    }

    // ---- the upgrade path every existing database takes (unit M6-U1b's review, round 1) ----

    /**
     * The null rule's main case (5e (a)): a database that ran before migrations R2 and R3 holds antibiotic and facility
     * rows with no release id and no display order, and no stored release (S = 0). Made here on this container (its
     * superuser): a first start, then the release ids and orders set to null and the releases deleted. The next start
     * gives every row release 1's id and, for antibiotics, its index in the file; it counts nothing as new or changed,
     * and release 1's new audit rows count 0, 0 and 0.
     */
    @Test
    void anUpgradedDatabaseGetsRelease1WithoutCountingAnyRow(CapturedOutput output) throws SQLException {
        start(null).close();
        execute("UPDATE antibiotic SET display_order = NULL, release_id = NULL");
        execute("UPDATE facility SET release_id = NULL");
        // Since M6.4: a database from before R2 and R3 had no organism or marker tables either; their rows, which
        // key to the releases, are removed, and the second start creates them as a first start of those kinds.
        execute("DELETE FROM resistance_marker_group");
        execute("DELETE FROM resistance_marker");
        execute("DELETE FROM organism");
        execute("DELETE FROM organism_group");
        // Since M6.6: the same for the screening tests and the expert vocabulary (empty after the shipped start; the
        // deletes keep the case right once a release of either kind holds rows).
        execute("DELETE FROM screen_test");
        execute("DELETE FROM expert_phenotype");
        execute("DELETE FROM expert_confidence");
        // Since M6.7: the cards and their memberships (empty after the shipped start, which holds no card release; the
        // deletes keep the case right once one ships, and the memberships key to the releases).
        execute("DELETE FROM ast_card_exclusion");
        execute("DELETE FROM ast_card_entry");
        execute("DELETE FROM ast_card_group");
        execute("DELETE FROM ast_card");
        // Since M6.8: the code maps (release 1 ships from decision D347; its rows key to the releases), created by the
        // second start as a first start of their kind.
        execute("DELETE FROM reference_code_map");
        execute("DELETE FROM reference_release");
        assertThat(query("SELECT count(*)::text FROM reference_release")).containsExactly("0");
        String lastAudit = query("SELECT coalesce(max(occurred_at)::text, '-infinity') FROM audit_event")
                .getFirst();
        int before = output.getAll().length();

        start(null).close();

        assertThat(output.getAll().substring(before))
                .contains("10 facilities (0 new or changed), 17 antibiotics (0 new or changed)");
        List<String> antibioticFile = new ArrayList<>();
        for (JsonNode entry : ConfigTree.copyOfRealConfig(temp)
                .read(ConfigFileReader.ANTIBIOTICS_FILE)
                .get("antibiotics")) {
            antibioticFile.add(entry.get("code").asString() + "|" + antibioticFile.size() + "|r1");
        }
        assertThat(query("""
                        SELECT a.code || '|' || a.display_order || '|r' || r.release FROM antibiotic a
                          JOIN reference_release r ON r.id = a.release_id ORDER BY a.display_order"""))
                .as("every antibiotic has release 1's id and its index in the file")
                .containsExactlyElementsOf(antibioticFile);
        List<String> facilitiesOfRelease1 = query("""
                SELECT count(*)::text FROM facility f JOIN reference_release r ON r.id = f.release_id
                 WHERE NOT f.is_synthetic AND r.release = 1 AND r.kind = 'FACILITIES'""");
        assertThat(facilitiesOfRelease1).as("every facility has release 1's id").containsExactly("10");
        assertThat(query("""
                        SELECT diff->>'kind' || ' ' || (diff->>'release') || ' ' || (diff->>'added') || '/'
                               || (diff->>'changed') || '/' || (diff->>'retired')
                          FROM audit_event WHERE action = 'REFERENCE_RELEASE_LOADED' AND occurred_at > '%s'::timestamptz
                         ORDER BY diff->>'kind'""".formatted(lastAudit)))
                .as("every release audit row of the second start: the upgraded kinds count nothing; organisms and"
                        + " markers, removed above, are a first start of their kinds; the expert vocabulary's"
                        + " release 1 (M6.6) is a first start of a kind whose lists are empty; the code maps' release 1"
                        + " (decision D347), removed above, is a first start of its kind: its 17 rows added")
                .containsExactly(
                        "ANTIBIOTICS 1 0/0/0",
                        "CODE_MAPS 1 17/0/0",
                        "EXPERT_VOCABULARY 1 0/0/0",
                        "FACILITIES 1 0/0/0",
                        "MARKERS 1 6/0/0",
                        "ORGANISMS 1 29/0/0");
        // Decision D347 (restored after the merge with unit M6-U2b; unit M6-U3's code review round 1, finding 3): the
        // code maps' release 1 is recorded as not confirmed.
        assertThat(query("""
                        SELECT diff->>'kind' || ' ' || (diff->>'release') || ' ' || (diff->>'added') || '/'
                               || (diff->>'changed') || '/' || (diff->>'retired') || ' ' || (diff->>'confirmed')
                          FROM audit_event WHERE action = 'REFERENCE_RELEASE_LOADED' AND occurred_at > '%s'::timestamptz
                           AND diff->>'kind' = 'CODE_MAPS'""".formatted(lastAudit))).containsExactly("CODE_MAPS 1 17/0/0 false");
        assertThat(query("SELECT count(*)::text FROM reference_code_map")).containsExactly("17");
    }

    // ---- the release-id check with no release of the kind stored (Erratum 3 to 5e, E49; step M6.9b) ----

    /**
     * "None stored" (register item 148; Erratum 3 to 5e, E49 and E67): after a first start, by SQL on this container
     * (its superuser), every antibiotic's {@code release_id} set to null and the antibiotics releases deleted (their
     * audit rows stay), then AMP's {@code release_id} set to the id of the stored facilities release 1. The next start,
     * on the same tree, is refused before release 1 of antibiotics is processed, with the release-id message naming
     * {@code Antibiotic}, AMP and {@code antibiotics}; nothing is written: no antibiotics release stored, no new audit
     * row of a loaded release, AMP keeps the id the set-up gave it. A normal start cannot reach this state (the
     * facilities load first in the same transaction, and the key needs an existing release); the case proves the
     * loader's one call on the path with no stored release, which a call inside the branch for a stored release would
     * miss (planted fault (5)).
     */
    @Test
    void aReleaseIdOfAnotherKindsReleaseIsRefusedWhenNoReleaseOfTheKindIsStored() throws SQLException {
        start(null).close();
        execute("UPDATE antibiotic SET release_id = NULL");
        execute("DELETE FROM reference_release WHERE kind = 'ANTIBIOTICS'");
        execute("""
                UPDATE antibiotic SET release_id = (SELECT id FROM reference_release
                                                     WHERE kind = 'FACILITIES' AND release = 1)
                 WHERE code = 'AMP'""");
        assertThat(query("SELECT count(*)::text FROM reference_release WHERE kind = 'ANTIBIOTICS'"))
                .as("S = 0 for antibiotics")
                .containsExactly("0");
        assertThat(query("SELECT a.code || '|' || r.kind || ' ' || r.release FROM antibiotic a"
                        + " JOIN reference_release r ON r.id = a.release_id"))
                .as("only AMP carries a release id, the facilities release's")
                .containsExactly("AMP|FACILITIES 1");
        List<String> audit = releaseAuditRows();

        Throwable failure = catchThrowable(() -> start(null).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ReferenceReleaseLoader.foreignReleaseId(
                                "Antibiotic", "AMP", gy.gov.moh.nphrl.labplatform.config.ReferenceKind.ANTIBIOTICS)));
        assertThat(query("SELECT count(*)::text FROM reference_release WHERE kind = 'ANTIBIOTICS'"))
                .as("no antibiotics release stored")
                .containsExactly("0");
        assertThat(releaseAuditRows()).as("no new audit row").isEqualTo(audit);
        assertThat(query("SELECT a.code || '|' || r.kind || ' ' || r.release FROM antibiotic a"
                        + " JOIN reference_release r ON r.id = a.release_id"))
                .as("AMP keeps the id the set-up gave it; no other antibiotic gained one")
                .containsExactly("AMP|FACILITIES 1");
    }

    /** The audit rows of every reference release loaded on this container, as stored, oldest first. */
    private static List<String> releaseAuditRows() throws SQLException {
        return query("SELECT id::text FROM audit_event WHERE action = 'REFERENCE_RELEASE_LOADED' ORDER BY id");
    }

    // ---- the start-up form check without an organism list (unit M6-U2a's code review, round 1, suggestion 3) ----

    /**
     * A published form version holds isolates (the shipped culture form) and the organism list has no release: no
     * {@code reference/organisms.json} and no organisms release stored. The start stops with the fixed message of the
     * form check (not with an unexplained error), and nothing is written. The markers file is removed too, because its
     * eligible groups name organism groups, which without the organisms file the shared reference check would refuse
     * first. Only this container can hold "no organisms release stored": on the shared database release 1 is stored, and
     * a missing file there is refused as a stored release whose file is gone.
     */
    @Test
    void aFormVersionWithIsolatesStopsTheStartWhenTheOrganismListHasNoRelease() throws Exception {
        ConfigTree tree = ConfigTree.copyOfRealConfig(temp);
        Files.delete(tree.path(ConfigTree.currentReleaseFile("organisms")));
        Files.delete(tree.path(ConfigTree.currentReleaseFile("markers")));

        Throwable failure = catchThrowable(() -> start(tree.location()).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage("A published form version holds isolates, but the organisms list has no release:"
                                + " reference/organisms.json is missing."));
        assertThat(snapshot()).as("nothing written").isEmpty();
        assertThat(query("SELECT count(*)::text FROM reference_release")).containsExactly("0");
    }

    // ---- the form check's reach over the stored form versions (decision D336 (1); step M6.9e) ----

    /**
     * (a) The dropped test (register item 141; Erratum 3 to 5e, E44, E66 and E67): a first start with a tree whose
     * Microbiology file holds a second, test-only isolates test ({@value #ISOLATES_TEST}, its version 1 a copy of the
     * culture's current version); then, by SQL, its stored version lists {@value #UNLISTED}, a code no organism release
     * holds. The next start runs on the shipped tree, where the test is no longer in the department's file, so today's
     * walk does not reach it: the start is refused with the form check's message naming the department, the test, the
     * version and the code; nothing is written. The culture stays in the file, so the AMR dashboard's rule (a test with
     * an isolates field) does not refuse the tree first.
     */
    @Test
    void aStoredIsolatesFormOfATestDroppedFromItsFileIsCheckedForItsOrganisms() throws SQLException {
        start(withTestOnlyIsolatesTest(temp.resolve("first")).location()).close();
        addToTheStoredOrganisms(ISOLATES_TEST, 1, UNLISTED);
        List<String> before = snapshot();
        ConfigTree shipped = ConfigTree.copyOfRealConfig(temp.resolve("shipped"));

        Throwable failure = catchThrowable(() -> start(shipped.location()).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ConfigLoader.formOrganismMissing(
                                "micro", ISOLATES_TEST, 1, UNLISTED, organismsReleaseNumber(shipped))));
        assertThat(snapshot()).as("nothing written").isEqualTo(before);
    }

    /**
     * (b) The test whose file lost its isolates field: the first start and the SQL edit as in (a); the next tree keeps
     * the test-only test in the Microbiology file but without its {@code isolatesField} (its form files unchanged), so
     * today's walk, which takes only tests with an isolates field, does not reach it. The start is refused with the
     * same message; nothing is written.
     */
    @Test
    void aStoredIsolatesFormOfATestWhoseFileLostItsIsolatesFieldIsCheckedForItsOrganisms() throws SQLException {
        start(withTestOnlyIsolatesTest(temp.resolve("first")).location()).close();
        addToTheStoredOrganisms(ISOLATES_TEST, 1, UNLISTED);
        List<String> before = snapshot();
        ConfigTree lost = withTestOnlyIsolatesTest(temp.resolve("lost")).edit("departments/micro.json", file -> {
            for (JsonNode test : file.get("tests")) {
                if (test.get("code").asString().equals(ISOLATES_TEST)) {
                    ((ObjectNode) test).remove("isolatesField");
                }
            }
        });

        Throwable failure = catchThrowable(() -> start(lost.location()).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ConfigLoader.formOrganismMissing(
                                "micro", ISOLATES_TEST, 1, UNLISTED, organismsReleaseNumber(lost))));
        assertThat(snapshot()).as("nothing written").isEqualTo(before);
    }

    /**
     * (c) The control: a stored test of another department, absent from its file, whose stored schema holds no
     * isolates group. After a first start on the shipped tree, the next tree's Serology file no longer holds the
     * retired HIV screen (no dashboard or QC entry may name a retired test, so nothing else refers to it). The start
     * succeeds, and the stored test and its version are kept: a test missing from its file is not refused for that
     * alone (decision D336 (1), against option (A)).
     */
    @Test
    void aStoredFormWithoutAnIsolatesGroupOfATestDroppedFromItsFileDoesNotStopTheStart() throws SQLException {
        start(null).close();
        List<String> before = snapshot();
        ConfigTree dropped = ConfigTree.copyOfRealConfig(temp).edit("departments/serology.json", file -> {
            ArrayNode tests = (ArrayNode) file.get("tests");
            for (int i = tests.size() - 1; i >= 0; i--) {
                if (tests.get(i).get("code").asString().equals("hiv_screen")) {
                    tests.remove(i);
                }
            }
        });

        start(dropped.location()).close();

        assertThat(snapshot())
                .as("the dropped test and its version are kept, nothing changed")
                .isEqualTo(before);
        assertThat(query("SELECT code FROM test_definition WHERE code = 'hiv_screen'"))
                .containsExactly("hiv_screen");
    }

    /**
     * (d) A stored value that is not a code (Erratum 4 to 5e, E160): (a)'s set-up, with {@value #NOT_A_CODE}, a value
     * outside the code format that no message holds otherwise, in the stored organism enum in place of the unlisted
     * code. The start is refused with the same message, which names the value by its position in the enum, counted from
     * 0, and never repeats it; nothing is written. Possible only by a hand edit of {@code form_schema}.
     */
    @Test
    void aStoredOrganismValueThatIsNotACodeIsNamedByItsPositionAndNeverEchoed() throws SQLException {
        start(withTestOnlyIsolatesTest(temp.resolve("first")).location()).close();
        int position = addToTheStoredOrganisms(ISOLATES_TEST, 1, NOT_A_CODE);
        List<String> before = snapshot();
        ConfigTree shipped = ConfigTree.copyOfRealConfig(temp.resolve("shipped"));

        Throwable failure = catchThrowable(() -> start(shipped.location()).close());

        assertThat(position).as("the value is the enum's last, not its first").isPositive();
        assertThat(causes(failure))
                .as("no message of the failed start repeats the value")
                .isNotEmpty()
                .allSatisfy(cause -> assertThat(String.valueOf(cause.getMessage()))
                        .doesNotContain(NOT_A_CODE)
                        .doesNotContainIgnoringCase("qqqq")
                        .doesNotContainIgnoringCase("zzzz"))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ConfigLoader.formOrganismMissing(
                                "micro",
                                ISOLATES_TEST,
                                1,
                                "at position " + position,
                                organismsReleaseNumber(shipped))));
        assertThat(snapshot()).as("nothing written").isEqualTo(before);
    }

    /**
     * (e) The culture itself, the real path (Erratum 4 to 5e, E159): after a first start on the shipped tree, the
     * culture's stored current version lists {@value #UNLISTED}. The next tree's Microbiology file has no dashboard
     * (the AMR dashboard's rule refuses a file without an isolates test before anything is written), and keeps the
     * culture without its {@code isolatesField}, so today's walk does not reach it. The start is refused by the form
     * check, naming Microbiology, the culture, its current version and the code; nothing is written.
     */
    @Test
    void theCulturesStoredFormIsCheckedWhenItsFileLosesTheDashboardAndTheIsolatesField() throws SQLException {
        start(null).close();
        ConfigTree stripped = ConfigTree.copyOfRealConfig(temp);
        String form = stripped.read("departments/micro.json")
                .at("/tests/0/formSchema")
                .asString();
        int current = Integer.parseInt(form.substring(form.lastIndexOf(".v") + 2));
        addToTheStoredOrganisms("culture", current, UNLISTED);
        List<String> before = snapshot();
        stripped.edit("departments/micro.json", file -> {
            assertThat(file.at("/tests/0/code").asString()).isEqualTo("culture");
            assertThat(file.remove("dashboard")).as("the shipped dashboard").isNotNull();
            assertThat(((ObjectNode) file.get("tests").get(0)).remove("isolatesField"))
                    .as("the culture's isolates field")
                    .isNotNull();
        });

        Throwable failure = catchThrowable(() -> start(stripped.location()).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ConfigLoader.formOrganismMissing(
                                "micro", "culture", current, UNLISTED, organismsReleaseNumber(stripped))));
        assertThat(snapshot()).as("nothing written").isEqualTo(before);
    }

    /** The test-only isolates test of the reach cases (M6.9e): a code no shipped file uses. */
    private static final String ISOLATES_TEST = "tst_isolates";

    /** An organism code no organism release holds (Erratum 3 to 5e, E67, M6.9e's cases). */
    private static final String UNLISTED = "TST_UNLISTED";

    /** A stored organism value outside the code format (Erratum 4 to 5e, E160): letters no message holds otherwise. */
    private static final String NOT_A_CODE = "qqqq zzzz";

    /**
     * The shipped configuration with a second isolates test in Microbiology: {@value #ISOLATES_TEST}, whose version 1
     * is a copy of the culture's current version ({@code $id} and UI version adjusted) and whose file entry is a copy
     * of the culture's (code, name and form reference changed), isolates field included.
     */
    private static ConfigTree withTestOnlyIsolatesTest(Path directory) {
        ConfigTree tree = ConfigTree.copyOfRealConfig(directory);
        String current =
                tree.read("departments/micro.json").at("/tests/0/formSchema").asString();
        ObjectNode schema = tree.read(current + ".schema.json");
        schema.put("$id", "nphrl:micro/" + ISOLATES_TEST + "/v1");
        tree.write("forms/micro/" + ISOLATES_TEST + ".v1.schema.json", schema);
        ObjectNode ui = tree.read(current + ".ui.json");
        ui.put("version", 1);
        tree.write("forms/micro/" + ISOLATES_TEST + ".v1.ui.json", ui);
        return tree.edit("departments/micro.json", file -> {
            ObjectNode test = ((ObjectNode) file.get("tests").get(0)).deepCopy();
            test.put("code", ISOLATES_TEST);
            test.put("name", "Isolates test (test only)");
            test.put("formSchema", "forms/micro/" + ISOLATES_TEST + ".v1");
            ((ArrayNode) file.get("tests")).add(test);
        });
    }

    /**
     * By SQL on this container: the stored version {@code version} of {@code test} lists {@code value} last in its
     * isolates group's organism enum (its checksum is left as stored, so the published-version check still matches the
     * unchanged file). Returns the value's position in the enum, counted from 0.
     */
    private static int addToTheStoredOrganisms(String test, int version, String value) throws SQLException {
        execute("""
                UPDATE form_schema f
                   SET schema = jsonb_set(f.schema, '{properties,isolates,items,properties,organism,enum}',
                                          (f.schema #> '{properties,isolates,items,properties,organism,enum}')
                                              || '["%s"]'::jsonb)
                  FROM test_definition t
                 WHERE t.id = f.test_definition_id AND t.code = '%s' AND f.version = %d""".formatted(value, test, version));
        List<String> positions = query("""
                SELECT (o.position - 1)::text
                  FROM form_schema f
                  JOIN test_definition t ON t.id = f.test_definition_id
                 CROSS JOIN LATERAL jsonb_array_elements_text(
                           f.schema #> '{properties,isolates,items,properties,organism,enum}')
                           WITH ORDINALITY AS o(value, position)
                 WHERE t.code = '%s' AND f.version = %d AND o.value = '%s'""".formatted(test, version, value));
        assertThat(positions).as("the stored version lists the value once").hasSize(1);
        return Integer.parseInt(positions.getFirst());
    }

    /** The organisms release number of {@code tree}'s current file (read from the tree, never written). */
    private static int organismsReleaseNumber(ConfigTree tree) {
        return tree.read(ConfigTree.currentReleaseFile("organisms"))
                .at("/x-release/number")
                .intValue();
    }

    // ---- the reference text scan at a start (unit M6-U1a's reviews) ----

    /**
     * A missing word list stops the start before any release file is read (the reader loads the list first, on every
     * read, whether or not a release file exists). The list is hidden from the start by a resource
     * loader that does not find it at its classpath location (the list is read from the application's classpath, never
     * from the configuration location). Nothing is written.
     */
    @Test
    void aMissingWordListStopsTheStartWithItsFixedMessage(CapturedOutput output) throws Exception {
        Throwable failure = withWordList(
                null, loader -> catchThrowable(() -> start(null, loader).close()));

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ReferenceTextScan.listMissing(ReferenceTextScan.WORD_LIST)));
        assertThat(output.getAll()).contains("APPLICATION FAILED TO START");
        assertThat(snapshot()).as("nothing written").isEmpty();
    }

    /** An empty word list (comments only) stops the start in the same way. */
    @Test
    void anEmptyWordListStopsTheStartWithItsFixedMessage() throws Exception {
        Path empty = Files.writeString(temp.resolve("empty-word-list.txt"), "# no word at all\n\n");

        Throwable failure = withWordList(
                empty, loader -> catchThrowable(() -> start(null, loader).close()));

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(ReferenceTextScan.listEmpty(ReferenceTextScan.WORD_LIST)));
        assertThat(snapshot()).as("nothing written").isEmpty();
    }

    /**
     * A scan hit at a start: the whole failure report on the console carries the scan's fixed message and never the text
     * found (unit M6-U1a's privacy review, note 8). The note under test holds a listed word and a marker phrase.
     */
    @Test
    void aScanHitStopsTheStartAndTheReportHoldsNoTextOfTheFile(CapturedOutput output) throws Exception {
        ConfigTree tree = ReferenceReleaseReaderTest.freshMarkers(temp);
        tree.addRelease("markers", MarkersFixture.release(tree))
                .addRelease("markers", MarkersFixture.noteOnly("Marks the first-line agents, wording QX7Z."));
        // Release 2, the current file, holds the hit; release 1 (now its history copy) is clean.
        String expected = ReferenceTextScan.refused(
                gy.gov.moh.nphrl.labplatform.config.ReferenceKind.MARKERS, 2, "/x-release/note", CURRENT_MARKERS);

        Throwable failure = catchThrowable(() -> start(tree.location()).close());

        assertThat(causes(failure))
                .anySatisfy(cause -> assertThat(cause)
                        .isInstanceOf(ConfigLoadException.class)
                        .hasMessage(expected));
        assertThat(output.getAll())
                .contains("APPLICATION FAILED TO START")
                .contains(expected)
                .doesNotContain("QX7Z")
                .doesNotContain("Marks the first-line agents");
        assertThat(snapshot()).as("nothing written").isEmpty();
    }

    private static final String CURRENT_MARKERS = "reference/markers.json";

    /**
     * Runs {@code work} on a start whose resource loader answers the word list's location
     * ({@link ReferenceTextScan#WORD_LIST_LOCATION}) with {@code list} (null: a resource that does not exist) and every
     * other location as the default loader does, with the application's own class loader. Only resources change: a
     * swapped class loader would break the start elsewhere (proxies of package-private repositories, found at the first
     * run of this case).
     */
    private static <T> T withWordList(Path list, java.util.function.Function<ResourceLoader, T> work) {
        ResourceLoader loader = new DefaultResourceLoader(ConfigLoaderStartupIT.class.getClassLoader()) {
            @Override
            public Resource getResource(String location) {
                if (!location.equals(ReferenceTextScan.WORD_LIST_LOCATION)) {
                    return super.getResource(location);
                }
                return list == null
                        ? new ClassPathResource("config/reference/no-such-word-list.txt", getClassLoader())
                        : new FileSystemResource(list);
            }
        };
        return work.apply(loader);
    }

    // ---- helpers ----

    /** Starts the application in the test profile; {@code location} null = the packaged configuration. */
    private static ConfigurableApplicationContext start(String location) {
        return start(location, null);
    }

    /** The same, with {@code resourceLoader} (null: Spring's default) as the application's resource loader. */
    private static ConfigurableApplicationContext start(String location, ResourceLoader resourceLoader) {
        SpringApplication application = new SpringApplication(LabPlatformApplication.class);
        application.setRegisterShutdownHook(false);
        if (resourceLoader != null) {
            application.setResourceLoader(resourceLoader);
        }
        List<String> args = new ArrayList<>(List.of(
                "--spring.profiles.active=test",
                "--labplatform.identity.mode=local",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.docker.compose.enabled=false",
                "--server.port=0",
                "--labplatform.security.jwt-secret=" + JWT_SECRET));
        if (location != null) {
            args.add("--labplatform.config.location=" + location);
        }
        return application.run(args.toArray(String[]::new));
    }

    /** Creatinine's form versions, oldest first, each with whether it is the current one (S3.13 U1). */
    private static List<String> creatinineVersions() throws SQLException {
        return query("""
                SELECT t.code || ' v' || f.version || ' ' || (t.current_form_schema_id = f.id) FROM form_schema f
                  JOIN test_definition t ON t.id = f.test_definition_id
                 WHERE t.code = 'creatinine' ORDER BY f.version""");
    }

    /** The culture's form versions, oldest first, each with whether it is the current one (S3.13 U2). */
    private static List<String> cultureVersions() throws SQLException {
        return query("""
                SELECT t.code || ' v' || f.version || ' ' || (t.current_form_schema_id = f.id) FROM form_schema f
                  JOIN test_definition t ON t.id = f.test_definition_id
                 WHERE t.code = 'culture' ORDER BY f.version""");
    }

    /** Every column of test_definition and form_schema that a load could change. */
    private static List<String> snapshot() throws SQLException {
        List<String> rows = new ArrayList<>(query("""
                SELECT t.id || '|' || t.department_id || '|' || t.code || '|' || t.name || '|' || t.result_type
                       || '|' || coalesce(t.unit, '') || '|' || coalesce(t.display_decimals::text, '') || '|'
                       || coalesce(t.current_form_schema_id::text, '') || '|' || t.version
                  FROM test_definition t ORDER BY t.id"""));
        rows.addAll(query("""
                SELECT f.id || '|' || f.test_definition_id || '|' || f.version || '|' || f.checksum || '|'
                       || f.schema::text || '|' || f.ui::text || '|' || f.created_at
                  FROM form_schema f ORDER BY f.id"""));
        return rows;
    }

    private static List<String> query(String sql) throws SQLException {
        List<String> rows = new ArrayList<>();
        try (Connection connection = connect();
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                rows.add(rs.getString(1));
            }
        }
        return rows;
    }

    private static void execute(String sql) throws SQLException {
        try (Connection connection = connect();
                Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static Connection connect() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static List<Throwable> causes(Throwable failure) {
        List<Throwable> chain = new ArrayList<>();
        for (Throwable t = failure; t != null && !chain.contains(t); t = t.getCause()) {
            chain.add(t);
        }
        return chain;
    }
}

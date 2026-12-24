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
                INSERT INTO department (id, code, name, sensitivity, restricted)
                VALUES ('01900000-0000-7000-8000-0000000001ee', 'orphan-fixture', 'Department without a file (test only)',
                        'STANDARD', false)""");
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

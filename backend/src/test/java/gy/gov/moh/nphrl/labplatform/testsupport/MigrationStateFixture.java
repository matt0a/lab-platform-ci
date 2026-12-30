package gy.gov.moh.nphrl.labplatform.testsupport;

import gy.gov.moh.nphrl.labplatform.MigrationVersions;
import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.config.internal.ShippedConfiguration;
import gy.gov.moh.nphrl.labplatform.config.internal.ShippedConfiguration.CultureVersion;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * How a migration test builds its earlier state (main-application plan, stage 6, 5e "Migrations", step M6.5; used by
 * {@code OrganismKeyMigrationIT} and later by stage 7's letter move): a PostgreSQL 17 container of its own, migrated by
 * Flyway to a version found by its description ({@link MigrationVersions#of}), then filled <b>by SQL and without the
 * application</b> with the rows a later application start must accept.
 *
 * <ul>
 *   <li>Flyway runs with the application's own placeholders: {@code app_role} empty, the one-account set-up the Compose
 *       and CI databases use ({@code application.yaml}), so the class B revokes of the reference store are skipped as
 *       there. The container's account is its superuser, as {@code ConfigLoaderStartupIT}'s.
 *   <li>The departments come from the migrations. The culture test and every shipped culture form version are inserted
 *       with their <b>published checksums, computed by the loader's own reader</b> ({@link ShippedConfiguration}), so
 *       the later start does not refuse "Published form schema changed". The shipped antibiotics are inserted with the
 *       columns they have had since their table was created, equal to the shipped file.
 *   <li><b>Version-aware</b> (it asks the database, {@code to_regclass}, rather than trusting the version): before
 *       migration R4 there is no {@code organism} table and no organism row is written; at or after it, the organism
 *       groups and organisms of the shipped organism release are inserted (with no release id, which the next start
 *       fills under the null rule) before any isolate, because R5's key checks every new isolate.
 *   <li>Each isolate gets a patient, a Microbiology sample and a culture result of its own, under the culture version
 *       the caller names. Synthetic values only: a role login, patient codes {@code P-} and six characters of the
 *       synthetic alphabet, accession numbers of the synthetic form.
 *   <li>For stage 7's letter move (step M7.4) a culture can also be written piece by piece, with the flags the case
 *       needs: {@link #patient}, {@link #culture} (its category and specimen), {@link #isolateOf} (up to three per
 *       culture) and {@link #letter}, which writes the old letters table only, as letters were written before step
 *       M7.3.
 * </ul>
 *
 * A later application start on this container is made by the test, by hand (as {@code ConfigLoaderStartupIT.start}
 * does), with {@link #jdbcUrl()}, {@link #username()} and {@link #password()}, and closed by the test. Not a Spring
 * component (no stereotype), so {@code TestSourceStereotypesTest} holds.
 */
public final class MigrationStateFixture implements AutoCloseable {

    /** The migration that creates the organism tables (R4), by description. */
    public static final String ORGANISM_TABLES = "amr_r4_create_organism_and_marker_tables";

    private static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

    private final PostgreSQLContainer container;
    private final JdbcClient jdbc;
    private final SqlFixtures fixtures;
    private final AtomicInteger next = new AtomicInteger();
    private final Map<Integer, UUID> cultureVersions = new TreeMap<>();
    private UUID cultureTest;
    private UUID enteredBy;
    private boolean organismsWritten;

    private MigrationStateFixture(String targetVersion) {
        container = new PostgreSQLContainer(DockerImageName.parse("postgres:17"))
                .withCommand("postgres", "-c", "fsync=off", "-c", "log_error_verbosity=terse");
        container.start();
        try {
            var flyway = Flyway.configure()
                    .dataSource(container.getJdbcUrl(), container.getUsername(), container.getPassword())
                    .locations("classpath:db/migration")
                    .placeholders(Map.of("app_role", ""));
            if (targetVersion != null) {
                flyway.target(targetVersion);
            }
            flyway.load().migrate();
        } catch (RuntimeException e) {
            container.stop();
            throw e;
        }
        jdbc = JdbcClient.create(
                new DriverManagerDataSource(container.getJdbcUrl(), container.getUsername(), container.getPassword()));
        fixtures = new SqlFixtures(jdbc);
    }

    /** A container of its own, migrated up to and including the migration named {@code description}. */
    public static MigrationStateFixture migratedTo(String description) {
        return new MigrationStateFixture(MigrationVersions.of(description));
    }

    /** A container of its own, migrated to the latest migration. */
    public static MigrationStateFixture migratedToLatest() {
        return new MigrationStateFixture(null);
    }

    public JdbcClient jdbc() {
        return jdbc;
    }

    public String jdbcUrl() {
        return container.getJdbcUrl();
    }

    public String username() {
        return container.getUsername();
    }

    public String password() {
        return container.getPassword();
    }

    /** Whether {@code table} exists in this database now. */
    public boolean hasTable(String table) {
        return jdbc.sql("SELECT to_regclass(:table) IS NOT NULL")
                .param("table", "public." + table)
                .query(Boolean.class)
                .single();
    }

    /**
     * Writes one culture isolate of {@code organismCode} under culture form version {@code cultureVersion}, with its own
     * patient, sample and result; the reference rows a later start needs are written first, once. Returns the isolate's
     * id.
     */
    public UUID isolate(int cultureVersion, String organismCode) {
        writeReferenceRows();
        UUID formSchema = Objects.requireNonNull(
                cultureVersions.get(cultureVersion), () -> "No shipped culture version " + cultureVersion);
        int n = next.incrementAndGet();
        Instant receivedAt = Instant.parse("2026-11-02T13:00:00Z").plusSeconds(60L * n);
        UUID patient = fixtures.patient(patientCode(n));
        UUID sample =
                fixtures.sample(SeededDepartments.MICRO_ID, patient, "NPHRL-261102-%04d".formatted(n), receivedAt);
        UUID result = fixtures.qualitativeResult(
                SeededDepartments.MICRO_ID, sample, cultureTest, formSchema, receivedAt, enteredBy);
        UUID isolate = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result_isolate (id, result_id, department_id, position, organism_code,
                                                    screen_complete, phenotypes)
                        VALUES (:id, :result, :department, 1, :organism, false, '{}')
                        """)
                .param("id", isolate)
                .param("result", result)
                .param("department", SeededDepartments.MICRO_ID)
                .param("organism", organismCode)
                .update();
        return isolate;
    }

    /**
     * A coded patient of its own ({@code P-} and six characters of the synthetic alphabet) with the given flag, for the
     * cultures of {@link #culture}; returns its id. Stage 7's letter move (step M7.4) writes several cultures of one
     * patient, so the first-isolate rule has something to leave out.
     */
    public UUID patient(boolean synthetic) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, is_synthetic, created_at)
                        VALUES (:id, :code, 'U', '25-34', 4, :synthetic, now())
                        """)
                .param("id", id)
                .param("code", patientCode(next.incrementAndGet()))
                .param("synthetic", synthetic)
                .update();
        return id;
    }

    /**
     * A Microbiology sample of {@code patient} and its culture result under culture form version {@code cultureVersion}
     * (stage 7, step M7.4), with the given flag on both: the result's {@code interpretation} and the attributes'
     * {@code category} are {@code category} (for example {@code ORGANISM_ISOLATED} or {@code REJECTED}), and the
     * attributes' {@code specimen} is {@code specimen} (with {@code specimen_other} {@code WOUND} for {@code OTHER}).
     * Received on 2 November 2026, 13:00 UTC, plus one minute for each row number the fixture has handed out so far, so
     * a later call is received later; entered and released one hour after it. No isolate is written
     * ({@link #isolateOf}). The reference rows a later start needs are written first, once. Returns the result's id.
     */
    public UUID culture(UUID patient, int cultureVersion, String category, String specimen, boolean synthetic) {
        writeReferenceRows();
        UUID formSchema = Objects.requireNonNull(
                cultureVersions.get(cultureVersion), () -> "No shipped culture version " + cultureVersion);
        String attributes = "{\"specimen\": \"" + code(specimen) + "\""
                + ("OTHER".equals(specimen) ? ", \"specimen_other\": \"WOUND\"" : "")
                + ", \"category\": \"" + code(category) + "\"}";
        int n = next.incrementAndGet();
        Instant receivedAt = Instant.parse("2026-11-02T13:00:00Z").plusSeconds(60L * n);
        UUID sample = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO sample (id, accession_no, patient_id, department_id, received_at, priority,
                                            is_synthetic, created_at)
                        VALUES (:id, :accession, :patient, :department, :receivedAt, 'ROUTINE', :synthetic, now())
                        """)
                .param("id", sample)
                .param("accession", "NPHRL-261102-%04d".formatted(n))
                .param("patient", Objects.requireNonNull(patient, "patient"))
                .param("department", SeededDepartments.MICRO_ID)
                .param("receivedAt", SqlFixtures.utc(receivedAt))
                .param("synthetic", synthetic)
                .update();
        UUID result = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, interpretation, attributes, status, entered_by, entered_at,
                                            released_at, is_synthetic)
                        VALUES (:id, :sample, :department, :test, :schema, :receivedAt, :category,
                                CAST(:attributes AS jsonb), 'ENTERED', :enteredBy, :enteredAt, :enteredAt, :synthetic)
                        """)
                .param("id", result)
                .param("sample", sample)
                .param("department", SeededDepartments.MICRO_ID)
                .param("test", cultureTest)
                .param("schema", formSchema)
                .param("receivedAt", SqlFixtures.utc(receivedAt))
                .param("category", category)
                .param("attributes", attributes)
                .param("enteredBy", enteredBy)
                .param("enteredAt", SqlFixtures.utc(receivedAt.plusSeconds(3600)))
                .param("synthetic", synthetic)
                .update();
        return result;
    }

    /**
     * Isolate {@code position} (1 to 3) of the culture {@code result}, of {@code organismCode}, screened, with no
     * phenotype, with the given flag (stage 7, step M7.4); returns its id. Before migration R4 no organism row is
     * needed; after it the shipped organism list was written by {@link #culture} (through the reference rows).
     */
    public UUID isolateOf(UUID result, int position, String organismCode, boolean synthetic) {
        UUID isolate = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result_isolate (id, result_id, department_id, position, organism_code,
                                                    screen_complete, phenotypes, is_synthetic)
                        VALUES (:id, :result, :department, CAST(:position AS smallint), :organism, true,
                                CAST('{}' AS text[]), :synthetic)
                        """)
                .param("id", isolate)
                .param("result", Objects.requireNonNull(result, "result"))
                .param("department", SeededDepartments.MICRO_ID)
                .param("position", position)
                .param("organism", organismCode)
                .param("synthetic", synthetic)
                .update();
        return isolate;
    }

    /**
     * One susceptibility letter of {@code isolate} as the platform wrote letters <b>before stage 7's step M7.3</b>: a
     * row of the old letters table ({@code result_isolate_susceptibility}, V33) only, with a new UUIDv7 id and the given
     * flag; nothing in {@code ast_test} or {@code ast_result} (stage 7, step M7.4: the earlier state migration A3
     * copies). Valid at any version where that table exists. Returns the letter's id.
     */
    public UUID letter(UUID isolate, String antibiotic, String letter, boolean synthetic) {
        UUID id = UuidV7.next();
        jdbc.sql("""
                        INSERT INTO result_isolate_susceptibility (id, isolate_id, department_id, antibiotic_code,
                                                                   interpretation, is_synthetic)
                        VALUES (:id, :isolate, :department, :antibiotic, :letter, :synthetic)
                        """)
                .param("id", id)
                .param("isolate", Objects.requireNonNull(isolate, "isolate"))
                .param("department", SeededDepartments.MICRO_ID)
                .param("antibiotic", antibiotic)
                .param("letter", letter)
                .param("synthetic", synthetic)
                .update();
        return id;
    }

    @Override
    public void close() {
        container.stop();
    }

    /** {@code value} itself if it is a code of capitals, digits and underscores; it goes into the attributes' text. */
    private static String code(String value) {
        if (value == null || !value.matches("[A-Z][A-Z0-9_]*")) {
            throw new IllegalArgumentException("Not a code: " + value);
        }
        return value;
    }

    /** The rows a later start needs, written once: a user, the culture test and its versions, the antibiotics, and,
     * where the table exists, the organism list. */
    private void writeReferenceRows() {
        if (cultureTest == null) {
            enteredBy = fixtures.user("micro.entry");
            cultureTest = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO test_definition (id, department_id, code, name, result_type)
                            VALUES (:id, :department, 'culture', :name, 'QUALITATIVE')
                            """)
                    .param("id", cultureTest)
                    .param("department", SeededDepartments.MICRO_ID)
                    .param("name", ShippedConfiguration.cultureName())
                    .update();
            for (CultureVersion version : ShippedConfiguration.cultureVersions()) {
                UUID id = UUID.randomUUID();
                jdbc.sql("""
                                INSERT INTO form_schema
                                    (id, department_id, test_definition_id, version, schema, ui, checksum, created_at)
                                VALUES (:id, :department, :test, :version, CAST(:schema AS jsonb), CAST(:ui AS jsonb),
                                        :checksum, now())
                                """)
                        .param("id", id)
                        .param("department", SeededDepartments.MICRO_ID)
                        .param("test", cultureTest)
                        .param("version", version.version())
                        .param("schema", version.schemaJson())
                        .param("ui", version.uiJson())
                        .param("checksum", version.checksum())
                        .update();
                cultureVersions.put(version.version(), id);
            }
            for (ShippedConfiguration.AntibioticRow antibiotic : ShippedConfiguration.antibiotics()) {
                jdbc.sql("""
                                INSERT INTO antibiotic (code, name, aware_group, active)
                                VALUES (:code, :name, :aware, :active)
                                """)
                        .param("code", antibiotic.code())
                        .param("name", antibiotic.name())
                        .param("aware", antibiotic.awareGroup())
                        .param("active", antibiotic.active())
                        .update();
            }
        }
        // Only into an empty table: after a later application start the loader has filled it (the case of an isolate
        // written after that start), and the fixture never writes over the loader's rows.
        if (!organismsWritten && hasTable("organism") && organismRows() == 0) {
            for (ShippedConfiguration.OrganismGroupRow group : ShippedConfiguration.organismGroups()) {
                jdbc.sql("""
                                INSERT INTO organism_group (code, label, display_order, active)
                                VALUES (:code, CAST(:label AS jsonb), :order, :active)
                                """)
                        .param("code", group.code())
                        .param("label", group.labelJson())
                        .param("order", group.displayOrder())
                        .param("active", group.active())
                        .update();
            }
            for (ShippedConfiguration.OrganismRow organism : ShippedConfiguration.organisms()) {
                jdbc.sql("""
                                INSERT INTO organism (code, name, group_code, kind, gram, replaced_by, display_order,
                                                      active)
                                VALUES (:code, :name, :group, :kind, :gram, :replacedBy, :order, :active)
                                """)
                        .param("code", organism.code())
                        .param("name", organism.name())
                        .param("group", organism.groupCode())
                        .param("kind", organism.kind())
                        .param("gram", organism.gram())
                        .param("replacedBy", organism.replacedBy())
                        .param("order", organism.displayOrder())
                        .param("active", organism.active())
                        .update();
            }
            organismsWritten = true;
        }
    }

    private long organismRows() {
        return jdbc.sql("SELECT count(*) FROM organism").query(Long.class).single();
    }

    /** {@code P-} and six characters of the synthetic alphabet, distinct for each {@code n}. */
    private static String patientCode(int n) {
        StringBuilder code = new StringBuilder("P-");
        int value = n;
        for (int i = 0; i < 6; i++) {
            code.append(ALPHABET.charAt(value % ALPHABET.length()));
            value /= ALPHABET.length();
        }
        return code.toString();
    }
}

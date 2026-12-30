package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusFile;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusSamples;
import gy.gov.moh.nphrl.labplatform.imports.corpus.HostileFiles;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Test support of the upload's integration tests (main-application plan 5c, steps S5.10 to S5.10a): the corpus's
 * synthetic samples registered on the shared database, a typed result written as typed entry would have left it, the
 * corpus by name, the catalogue scan for marker tokens of (k), and the clean-up of loads.
 *
 * <p>Synthetic data only: the corpus's accession numbers and patient codes ({@link CorpusSamples}). Each helper is
 * idempotent where it registers, so the classes that share one database (every {@code DepartmentIsolationIT} subclass)
 * can call it before each test.
 */
final class UploadFixtures {

    static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    private UploadFixtures() {}

    /**
     * Registers every corpus sample of Haem/Chem and Serology that is not registered yet (patient and sample, by plain
     * SQL, as {@code DepartmentIsolationIT.departmentRows} writes its fixtures), and answers accession number to sample
     * id for all of them.
     */
    static Map<String, UUID> registerCorpusSamples(JdbcClient jdbc) {
        Map<String, UUID> ids = new LinkedHashMap<>();
        for (CorpusSamples.Sample sample : Stream.concat(
                        CorpusSamples.HAEM_CHEM.stream(), CorpusSamples.SEROLOGY.stream())
                .toList()) {
            UUID department = sample.department().equals(SyntheticFiles.HAEM_CHEM)
                    ? SeededDepartments.HAEM_CHEM_ID
                    : SeededDepartments.SEROLOGY_ID;
            jdbc.sql("""
                            INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                            VALUES (:id, :code, :sex, '25-34', 4, now())
                            ON CONFLICT (patient_code) DO NOTHING
                            """)
                    .param("id", UUID.randomUUID())
                    .param("code", sample.patientCode())
                    .param("sex", sample.sex())
                    .update();
            UUID patient = jdbc.sql("SELECT id FROM patient WHERE patient_code = :code")
                    .param("code", sample.patientCode())
                    .query(UUID.class)
                    .single();
            jdbc.sql("""
                            INSERT INTO sample (id, accession_no, patient_id, department_id, received_at, priority,
                                                created_at)
                            VALUES (:id, :accession, :patient, :department, :receivedAt, 'ROUTINE', now())
                            ON CONFLICT (accession_no) DO NOTHING
                            """)
                    .param("id", UUID.randomUUID())
                    .param("accession", sample.accessionNo())
                    .param("patient", patient)
                    .param("department", department)
                    .param("receivedAt", SqlFixtures.utc(receivedAt(sample)))
                    .update();
            ids.put(
                    sample.accessionNo(),
                    jdbc.sql("SELECT id FROM sample WHERE accession_no = :accession")
                            .param("accession", sample.accessionNo())
                            .query(UUID.class)
                            .single());
        }
        return ids;
    }

    /** The sample's receipt as an instant (the corpus writes it in Guyana local time). */
    static Instant receivedAt(CorpusSamples.Sample sample) {
        return sample.receivedAt().atZone(GUYANA).toInstant();
    }

    /**
     * A released typed glucose-like result of {@code testCode} (a Haem/Chem test with one {@code value} field) for the
     * corpus sample {@code accessionNo}, written by SQL as typed entry would have left it: the test's newest form
     * version, the value column from {@code value}, released three hours after receipt, entered by
     * {@code haemchem.entry}.
     */
    static UUID typedNumericResult(JdbcClient jdbc, String testCode, String accessionNo, String value) {
        UUID department = SeededDepartments.HAEM_CHEM_ID;
        Map<String, Object> form = jdbc.sql("""
                        SELECT t.id AS test_id, f.id AS form_id
                          FROM test_definition t
                          JOIN form_schema f ON f.test_definition_id = t.id
                         WHERE t.department_id = :department AND t.code = :code
                         ORDER BY f.version DESC
                         LIMIT 1
                        """)
                .param("department", department)
                .param("code", testCode)
                .query()
                .singleRow();
        CorpusSamples.Sample sample = CorpusSamples.HAEM_CHEM.stream()
                .filter(s -> s.accessionNo().equals(accessionNo))
                .findFirst()
                .orElseThrow();
        UUID sampleId = jdbc.sql("SELECT id FROM sample WHERE accession_no = :accession")
                .param("accession", accessionNo)
                .query(UUID.class)
                .single();
        UUID enteredBy = jdbc.sql("SELECT id FROM app_user WHERE username = 'haemchem.entry'")
                .query(UUID.class)
                .single();
        Instant received = receivedAt(sample);
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, value_numeric, interpretation, flags, attributes, status,
                                            entered_by, entered_at, released_at)
                        VALUES (:id, :sample, :department, :test, :schema, :receivedAt, CAST(:value AS numeric),
                                NULL, CAST('{}' AS text[]), CAST(:attributes AS jsonb), 'ENTERED',
                                :enteredBy, :releasedAt, :releasedAt)
                        """)
                .param("id", id)
                .param("sample", sampleId)
                .param("department", department)
                .param("test", form.get("test_id"))
                .param("schema", form.get("form_id"))
                .param("receivedAt", SqlFixtures.utc(received))
                .param("value", value)
                .param("attributes", "{\"value\": " + value + "}")
                .param("enteredBy", enteredBy)
                .param("releasedAt", SqlFixtures.utc(received.plusSeconds(3 * 3600)))
                .update();
        return id;
    }

    /**
     * Removes every load no manifest row refers to (this class's tests write none) with its staged rows, and every
     * result of a corpus sample with its components (none of them is referred to by an alert or an isolate: the
     * fixtures make none). The shared database's other rows stay.
     */
    static void removeLoadsAndCorpusResults(JdbcClient jdbc) {
        jdbc.sql("""
                        DELETE FROM import_row
                         WHERE batch_id NOT IN (SELECT batch_id FROM import_write)
                        """).update();
        jdbc.sql("""
                        DELETE FROM import_batch b
                         WHERE NOT EXISTS (SELECT 1 FROM import_write w WHERE w.batch_id = b.id)
                           AND NOT EXISTS (SELECT 1 FROM import_row r WHERE r.batch_id = b.id)
                        """).update();
        List<String> numbers = new ArrayList<>();
        CorpusSamples.HAEM_CHEM.forEach(sample -> numbers.add(sample.accessionNo()));
        CorpusSamples.SEROLOGY.forEach(sample -> numbers.add(sample.accessionNo()));
        String[] accessions = numbers.toArray(String[]::new);
        jdbc.sql("""
                        DELETE FROM result_component
                         WHERE result_id IN (SELECT r.id FROM result r JOIN sample s ON s.id = r.sample_id
                                              WHERE s.accession_no = ANY(:numbers))
                        """).param("numbers", accessions).update();
        jdbc.sql("""
                        DELETE FROM result
                         WHERE sample_id IN (SELECT id FROM sample WHERE accession_no = ANY(:numbers))
                        """).param("numbers", accessions).update();
    }

    /**
     * A role-style login with {@code passwordHash} and one department grant per entry of {@code grants} (department id to
     * role code; a null id for a laboratory-wide role), created once per database (S5.10d: a Viewer, and E88's account
     * that holds an import permission in one department and only sees another). Synthetic: the username describes the grants, never a person.
     */
    static void login(JdbcClient jdbc, String username, String passwordHash, Map<UUID, String> grants) {
        long exists = jdbc.sql("SELECT count(*) FROM app_user WHERE username = :username")
                .param("username", username)
                .query(Long.class)
                .single();
        if (exists > 0) {
            return;
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Synthetic test login', true, now())
                        """)
                .param("id", id)
                .param("username", username)
                .param("hash", passwordHash)
                .update();
        grants.forEach((department, role) -> jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, CAST(:department AS uuid), r.id, r.all_departments
                          FROM role r WHERE r.code = :role
                        """)
                .param("id", UUID.randomUUID())
                .param("user", id)
                .param("department", department)
                .param("role", role)
                .update());
    }

    /**
     * A synthetic glucose load of {@code department} written by plain SQL as the upload leaves one, with the next number
     * and no staged row: {@code STAGED} (one {@code NEW} row counted), {@code REFUSED} or {@code NOTHING_TO_LOAD},
     * created by {@code creator} at {@code createdAt}; version 0. For the cases whose load no upload can make: many at
     * chosen times, one in a sealed department, one in a context whose gate is closed.
     */
    static UUID load(JdbcClient jdbc, UUID department, UUID creator, String status, Instant createdAt) {
        boolean staged = status.equals("STAGED");
        UUID id = UuidV7.next();
        jdbc.sql("""
                        INSERT INTO import_batch (id, department_id, batch_no, test_code, profile_version, status,
                                                  outcome_code, file_sha256, file_bytes, new_rows, same_rows,
                                                  different_rows, invalid_rows, classification_version,
                                                  operation_generation, finished_at, created_by, created_at, version,
                                                  is_synthetic)
                        SELECT :id, :department, COALESCE(MAX(batch_no), 0) + 1, 'glucose', 1, :status,
                               CAST(:outcome AS text), :sha, 10, :newRows, 0, 0, 0, 1, 0,
                               CAST(:finishedAt AS timestamptz), :creator, :createdAt, 0, true
                          FROM import_batch WHERE department_id = :department
                        """)
                .param("id", id)
                .param("department", department)
                .param("status", status)
                .param("outcome", status.equals("REFUSED") ? "HEADER_NOT_THE_TEMPLATE" : null)
                .param("sha", id.toString().replace("-", "").repeat(2))
                .param("newRows", staged ? 1 : 0)
                .param("finishedAt", staged ? null : SqlFixtures.utc(createdAt))
                .param("creator", creator)
                .param("createdAt", SqlFixtures.utc(createdAt))
                .update();
        return id;
    }

    /** The corpus file named {@code name} (synthetic and hostile files alike). */
    static CorpusFile file(String name) {
        return Stream.concat(SyntheticFiles.all().stream(), HostileFiles.all().stream())
                .filter(file -> file.name().equals(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no corpus file named " + name));
    }

    /**
     * Every text, {@code varchar}, array-of-text, {@code json} and {@code jsonb} column of every table of the public
     * schema, scanned for {@code pattern} (a PostgreSQL regular expression): the catalogue scan of plan 5c (k). Answers
     * {@code table.column} for each column where a value matches, never the value.
     */
    static List<String> columnsMatching(JdbcClient jdbc, Pattern pattern) {
        List<Map<String, Object>> columns = jdbc.sql("""
                        SELECT c.table_name, c.column_name
                          FROM information_schema.columns c
                          JOIN information_schema.tables t
                            ON t.table_schema = c.table_schema AND t.table_name = c.table_name
                         WHERE c.table_schema = 'public' AND t.table_type = 'BASE TABLE'
                           AND (c.data_type IN ('text', 'character varying', 'json', 'jsonb')
                                OR (c.data_type = 'ARRAY' AND c.udt_name IN ('_text', '_varchar')))
                         ORDER BY c.table_name, c.column_name
                        """).query().listOfRows();
        List<String> found = new ArrayList<>();
        for (Map<String, Object> column : columns) {
            String table = (String) column.get("table_name");
            String name = (String) column.get("column_name");
            long hits = jdbc.sql("SELECT count(*) FROM " + quoted(table) + " WHERE CAST(" + quoted(name)
                            + " AS text) ~ :pattern")
                    .param("pattern", pattern.pattern())
                    .query(Long.class)
                    .single();
            if (hits > 0) {
                found.add(table + "." + name);
            }
        }
        return found;
    }

    private static String quoted(String identifier) {
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }
}

package gy.gov.moh.nphrl.labplatform;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Inserts the rows that tests of one module need from other modules (users, tests, form schemas, patients,
 * samples) with plain SQL, so a module's tests never depend on another module's entities. Synthetic values only:
 * role-style usernames, a fake BCrypt-shaped hash that is no real password, codes like {@code P-7F3K9Q}.
 */
public final class SqlFixtures {

    /** BCrypt-shaped (passes app_user_password_hash_bcrypt_check) but not the hash of any password. */
    private static final String FAKE_BCRYPT = "$2a$10$" + "a".repeat(53);

    private static final String CHECKSUM = "c".repeat(64);

    private final JdbcClient jdbc;

    public SqlFixtures(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** A user with a role-style login (e.g. {@code haemchem.entry}); returns its id. */
    public UUID user(String username) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Synthetic test user', true, now())
                        """)
                .param("id", id)
                .param("username", username)
                .param("hash", FAKE_BCRYPT)
                .update();
        return id;
    }

    /** A NUMERIC test of the department; returns its id. */
    public UUID numericTest(UUID departmentId, String code, String unit) {
        return test(departmentId, code, "NUMERIC", unit, 1);
    }

    /** A QUALITATIVE test of the department; returns its id. */
    public UUID qualitativeTest(UUID departmentId, String code) {
        return test(departmentId, code, "QUALITATIVE", null, null);
    }

    private UUID test(UUID departmentId, String code, String resultType, String unit, Integer decimals) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO test_definition (id, department_id, code, name, result_type, unit, display_decimals)
                        VALUES (:id, :department, :code, :name, :resultType, :unit, CAST(:decimals AS smallint))
                        """)
                .param("id", id)
                .param("department", departmentId)
                .param("code", code)
                .param("name", "Synthetic " + code)
                .param("resultType", resultType)
                .param("unit", unit)
                .param("decimals", decimals)
                .update();
        return id;
    }

    /** Form schema version {@code version} of the test (minimal schema and UI); returns its id. */
    public UUID formSchema(UUID departmentId, UUID testDefinitionId, int version) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO form_schema
                            (id, department_id, test_definition_id, version, schema, ui, checksum, created_at)
                        VALUES (:id, :department, :test, :version, '{"type": "object"}'::jsonb,
                                '{"version": 1, "layout": []}'::jsonb, :checksum, now())
                        """)
                .param("id", id)
                .param("department", departmentId)
                .param("test", testDefinitionId)
                .param("version", version)
                .param("checksum", CHECKSUM)
                .update();
        return id;
    }

    /** A coded patient (sex U, age band 25-34, region 4); returns its id. */
    public UUID patient(String patientCode) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                        VALUES (:id, :code, 'U', '25-34', 4, now())
                        """).param("id", id).param("code", patientCode).update();
        return id;
    }

    /** A routine sample of the department received at {@code receivedAt}; returns its id. */
    public UUID sample(UUID departmentId, UUID patientId, String accessionNo, Instant receivedAt) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO sample (id, accession_no, patient_id, department_id, received_at, priority, created_at)
                        VALUES (:id, :accession, :patient, :department, :receivedAt, 'ROUTINE', now())
                        """)
                .param("id", id)
                .param("accession", accessionNo)
                .param("patient", patientId)
                .param("department", departmentId)
                .param("receivedAt", utc(receivedAt))
                .update();
        return id;
    }

    /**
     * A qualitative result ({@code interpretation = 'POS'}) for the sample and test, entered by {@code enteredBy}
     * one hour after {@code receivedAt} (which must be the sample's); returns its id.
     */
    public UUID qualitativeResult(
            UUID departmentId,
            UUID sampleId,
            UUID testDefinitionId,
            UUID formSchemaId,
            Instant receivedAt,
            UUID enteredBy) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, interpretation, status, entered_by, entered_at, released_at)
                        VALUES (:id, :sample, :department, :test, :schema, :receivedAt, 'POS', 'ENTERED', :enteredBy,
                                :enteredAt, :enteredAt)
                        """)
                .param("id", id)
                .param("sample", sampleId)
                .param("department", departmentId)
                .param("test", testDefinitionId)
                .param("schema", formSchemaId)
                .param("receivedAt", utc(receivedAt))
                .param("enteredBy", enteredBy)
                .param("enteredAt", utc(receivedAt.plusSeconds(3600)))
                .update();
        return id;
    }

    /** A component {@code code} of the result (interpretation {@code NEG}); returns its id. */
    public UUID resultComponent(UUID departmentId, UUID resultId, String code) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result_component (id, result_id, department_id, code, display_order, interpretation)
                        VALUES (:id, :result, :department, :code, 0, 'NEG')
                        """)
                .param("id", id)
                .param("result", resultId)
                .param("department", departmentId)
                .param("code", code)
                .update();
        return id;
    }

    /** Isolate {@code position} of the result (S3b.4): Klebsiella pneumoniae, screen complete, CRE; returns its id. */
    public UUID resultIsolate(UUID departmentId, UUID resultId, int position) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result_isolate (id, result_id, department_id, position, organism_code,
                                                    screen_complete, phenotypes)
                        VALUES (:id, :result, :department, :position, 'KLEBSIELLA_PNEUMONIAE', true, '{CRE}')
                        """)
                .param("id", id)
                .param("result", resultId)
                .param("department", departmentId)
                .param("position", position)
                .update();
        return id;
    }

    /** A numeric QC lot (level 1, target mean 5.0, SD 0.15) of the test; returns its id. */
    public UUID numericQcLot(UUID departmentId, UUID testDefinitionId, String lotNo, Instant validFrom) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, lot_no,
                                            target_mean, target_sd, valid_from)
                        VALUES (:id, :department, :test, 'NUMERIC', 1, :lotNo, 5.0, 0.15, :validFrom)
                        """)
                .param("id", id)
                .param("department", departmentId)
                .param("test", testDefinitionId)
                .param("lotNo", lotNo)
                .param("validFrom", utc(validFrom))
                .update();
        return id;
    }

    /** An accepted QC run of the test at {@code runAt}; returns its id. */
    public UUID qcRun(UUID departmentId, UUID testDefinitionId, Instant runAt) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_run (id, department_id, test_definition_id, run_at, status)
                        VALUES (:id, :department, :test, :runAt, 'ACCEPTED')
                        """)
                .param("id", id)
                .param("department", departmentId)
                .param("test", testDefinitionId)
                .param("runAt", utc(runAt))
                .update();
        return id;
    }

    /** An unevaluated numeric QC reading in the run against the (numeric) lot; returns its id. */
    public UUID numericQcMeasurement(
            UUID departmentId,
            UUID testDefinitionId,
            UUID qcRunId,
            UUID qcLotId,
            double value,
            Instant measuredAt,
            UUID enteredBy) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_measurement (id, department_id, test_definition_id, control_type, qc_run_id,
                                                    qc_lot_id, value_numeric, measured_at, entered_by)
                        VALUES (:id, :department, :test, 'NUMERIC', :run, :lot, :value, :measuredAt, :enteredBy)
                        """)
                .param("id", id)
                .param("department", departmentId)
                .param("test", testDefinitionId)
                .param("run", qcRunId)
                .param("lot", qcLotId)
                .param("value", value)
                .param("measuredAt", utc(measuredAt))
                .param("enteredBy", enteredBy)
                .update();
        return id;
    }

    /** An instant as a UTC {@link OffsetDateTime}, the type the PostgreSQL driver binds to timestamptz. */
    public static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}

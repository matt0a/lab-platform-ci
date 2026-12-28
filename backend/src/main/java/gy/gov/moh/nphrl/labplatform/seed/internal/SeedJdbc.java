package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.ExecutionScope;
import gy.gov.moh.nphrl.labplatform.results.ResultFlag;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Patient;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Result;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Sample;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.Isolate;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.LetterTest;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.MicroSample;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.Susceptibility;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Lot;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Measurement;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Run;
import gy.gov.moh.nphrl.labplatform.shared.AppendOnlyTables.ClassB;
import gy.gov.moh.nphrl.labplatform.shared.BoundedLockWaits;
import gy.gov.moh.nphrl.labplatform.shared.EntryProperties;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * The seed's only SQL (plan S1.9/S1.10): JDBC batch inserts of synthetic rows, the safety counts, the reset, the
 * advisory locks, an {@code ANALYZE} of the demo-data tables after each component that wrote rows, one
 * read of {@code app_user} (the data-entry and lab-head logins' ids) and one of the patient codes in
 * use (S3b.8). Allow-listed for native SQL in {@code DataAccessArchitectureTest} as approved dev tooling: it writes
 * {@code patient}, {@code sample} and {@code result} (S1.9; Microbiology samples with their {@code facility_id} and the
 * cultures' {@code result_isolate} rows, S3b.8, and the isolates' {@code result_isolate_susceptibility} rows, S3b.13,
 * with, from main-application plan stage 7's M7.3, their {@code ast_test} and {@code ast_result} rows, reading the
 * setting's id from {@code interpretation_setting}),
 * {@code qc_lot}, {@code qc_run} and {@code qc_measurement} (S1.10) and
 * the per-day {@code accession_counter} (only ever raised, S2.14) directly, bypassing the accessioning, results and qc
 * modules, and creates the seed's made-up facilities in {@code facility} (synthetic rows only, D66); its reset also
 * deletes those and synthetic {@code result_component} rows (children of {@code result}), synthetic
 * {@code result_isolate_susceptibility} rows (children of {@code result_isolate}, S3b.13), synthetic {@code ast_result}
 * and {@code ast_test} rows (children of {@code result_isolate}, main-application plan stage 7, M7.2), synthetic
 * {@code qc_corrective_action} rows (children of {@code qc_run}, S2.6b), and synthetic {@code notification} and
 * {@code alert_event} rows (S3.3; alerts point at runs and, from S3b.11, results).
 *
 * <p>Native SQL is not covered by the department filter, so every method first checks that it runs inside the
 * seed's {@code SystemScope("seed")} and a transaction (fail closed otherwise). That scope sees every department,
 * which is what the seed needs: the refusal check ({@link #nonSyntheticRows()}) and the reset are deliberately
 * database-wide, and inserts carry the department of each row from the configuration, so no
 * {@code department_id = ANY(:allowed)} restriction applies. Table names come only from {@link SeedTable} and, for the
 * reset's class B phase ({@link #deleteSyntheticClassB}), from the class B list.
 *
 * <p>Inserted rows always set {@code is_synthetic = true}; deletes only ever touch {@code is_synthetic} rows.
 */
@Component
@SeedEnabled
class SeedJdbc {

    /** Reason of the seed's system scope. */
    static final String SCOPE_REASON = "seed";

    /** Key of the transaction-scoped advisory lock that serialises seed runs. */
    static final long LOCK_KEY = 0x4e5048524c5345L; // "NPHRLSE"

    /**
     * Every table with an {@code is_synthetic} column (demo-data tables, plan §2.3); the refusal check covers all of
     * them. {@code SyntheticSeedIT} compares this list with the schema, so a new demo-data table must be added here.
     */
    enum SeedTable {
        PATIENT("patient"),
        SAMPLE("sample"),
        RESULT("result"),
        RESULT_COMPONENT("result_component"),
        /** Culture isolates (S3b.4), written by the Microbiology seed (S3b.8); a reset deletes them before results. */
        RESULT_ISOLATE("result_isolate"),
        /**
         * The isolates' susceptibility results (V33, S3b.13), written by the Microbiology seed after the isolates (the
         * seeded letters, U4b); a reset deletes the synthetic ones (seeded, or entered through the API in dev) before
         * their isolates.
         */
        RESULT_ISOLATE_SUSCEPTIBILITY("result_isolate_susceptibility"),
        /**
         * The isolates' susceptibility tests (main-application plan, stage 7, migration A2): a reset deletes the synthetic
         * ones after their results ({@link #AST_RESULT}) and before their isolates (composite foreign key).
         */
        AST_TEST("ast_test"),
        /**
         * The susceptibility tests' results (stage 7, migration A2): a reset deletes the synthetic ones first, before
         * their tests.
         */
        AST_RESULT("ast_result"),
        QC_LOT("qc_lot"),
        QC_RUN("qc_run"),
        QC_MEASUREMENT("qc_measurement"),
        /**
         * Corrective actions (S2.6b): the seed writes none, but a reset deletes those recorded on synthetic runs
         * before the runs (plan S2.3b, seed ordering: dependent Stage 2 rows go with their synthetic runs).
         */
        QC_CORRECTIVE_ACTION("qc_corrective_action"),
        /**
         * In-app notifications (S3.3): the seed writes none (its data loads raise no alerts), but a reset deletes them
         * first, before their alerts.
         */
        NOTIFICATION("notification"),
        /**
         * Alerts (S3.3): the seed writes none, but a reset deletes them (after their notifications) before the
         * synthetic runs and results they point at (plan S2.3b, seed ordering).
         */
        ALERT_EVENT("alert_event"),
        /**
         * Loads of results from files (main-application plan 5c (l), S5.3): the seed writes none. Registered for the
         * refusal check (a non-synthetic load makes the seed refuse) and the schema comparison; a reset deletes the
         * synthetic loads and their staged rows through {@code imports.SyntheticLoads} ({@link ImportsSeedComponent}),
         * never here. This literal is the one place outside the imports module that names the table (K5).
         */
        IMPORT_BATCH("import_batch"),
        /**
         * The write manifest of loads (main-application plan 5c (f), S5.9a; class B, section 5d (d)): the seed writes
         * none. Registered for the refusal check, the schema comparison and the {@code ANALYZE}; the reset deletes its
         * synthetic rows in the class B phase ({@link #deleteSyntheticClassB}), as the owner, never through
         * {@link #deleteSynthetic}, which no component calls for it.
         */
        IMPORT_WRITE("import_write"),
        /**
         * The seed's made-up facilities (V30, D66): written and reset by {@link MadeUpFacilitiesSeed}, after every
         * synthetic sample is gone. Left out of the refusal check, because the real facilities are rightly
         * non-synthetic.
         */
        FACILITY("facility", false);

        private final String tableName;
        private final boolean refusalChecked;
        private final String countSql;
        private final String deleteSql;
        private final String nonSyntheticSql;

        SeedTable(String table) {
            this(table, true);
        }

        SeedTable(String table, boolean refusalChecked) {
            this.tableName = table;
            this.refusalChecked = refusalChecked;
            this.countSql = "SELECT count(*) FROM " + table + " WHERE is_synthetic";
            this.deleteSql = "DELETE FROM " + table + " WHERE is_synthetic";
            this.nonSyntheticSql = "SELECT count(*) FROM " + table + " WHERE NOT is_synthetic";
        }

        String tableName() {
            return tableName;
        }

        /** True if a non-synthetic row here makes the seed refuse ({@link #nonSyntheticRows()}). */
        boolean refusalChecked() {
            return refusalChecked;
        }
    }

    /** The longest {@link #analyzeSeedTables()} waits for a table (autovacuum gives way after about a second). */
    static final Duration ANALYZE_LOCK_WAIT = Duration.ofSeconds(60);

    /** {@code ANALYZE} of every demo-data table: fixed table names from {@link SeedTable}, never input. */
    private static final String ANALYZE_SEED_TABLES = "ANALYZE "
            + Arrays.stream(SeedTable.values()).map(SeedTable::tableName).collect(Collectors.joining(", "));

    /** The demo-data tables with a {@code department_id}, which can be counted and reset per department (S3b.8). */
    private static final Set<SeedTable> DEPARTMENT_TABLES = EnumSet.of(
            SeedTable.SAMPLE,
            SeedTable.RESULT,
            SeedTable.RESULT_COMPONENT,
            SeedTable.RESULT_ISOLATE,
            SeedTable.RESULT_ISOLATE_SUSCEPTIBILITY,
            SeedTable.AST_TEST,
            SeedTable.AST_RESULT);

    private static final String INSERT_PATIENT = """
            INSERT INTO patient (id, patient_code, sex, age_band, region, created_at, is_synthetic)
            VALUES (?, ?, ?, ?, ?, ?, true)
            """;

    private static final int[] PATIENT_TYPES = {
        Types.OTHER, Types.VARCHAR, Types.VARCHAR, Types.VARCHAR, Types.SMALLINT, Types.TIMESTAMP_WITH_TIMEZONE
    };

    /** A Microbiology sample (S3b.8): as {@link #INSERT_SAMPLE}, with the sending facility. */
    private static final String INSERT_MICRO_SAMPLE = """
            INSERT INTO sample (id, accession_no, patient_id, department_id, facility_id, collected_at, received_at,
                                priority, created_at, is_synthetic)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, true)
            """;

    private static final int[] MICRO_SAMPLE_TYPES = {
        Types.OTHER,
        Types.VARCHAR,
        Types.OTHER,
        Types.OTHER,
        Types.OTHER,
        Types.TIMESTAMP_WITH_TIMEZONE,
        Types.TIMESTAMP_WITH_TIMEZONE,
        Types.VARCHAR,
        Types.TIMESTAMP_WITH_TIMEZONE
    };

    /** A culture's isolate (S3b.8), as result entry writes it (S3b.4): in the Microbiology department. */
    private static final String INSERT_ISOLATE = """
            INSERT INTO result_isolate (id, result_id, department_id, position, organism_code, screen_complete,
                                        phenotypes, is_synthetic)
            VALUES (?, ?, ?, ?, ?, ?, CAST(? AS text[]), true)
            """;

    private static final int[] ISOLATE_TYPES = {
        Types.OTHER, Types.OTHER, Types.OTHER, Types.SMALLINT, Types.VARCHAR, Types.BOOLEAN, Types.VARCHAR
    };

    private static final String INSERT_SUSCEPTIBILITY = """
            INSERT INTO result_isolate_susceptibility (id, isolate_id, department_id, antibiotic_code, interpretation,
                                                       is_synthetic)
            VALUES (?, ?, ?, ?, ?, true)
            """;

    private static final int[] SUSCEPTIBILITY_TYPES = {
        Types.OTHER, Types.OTHER, Types.OTHER, Types.VARCHAR, Types.VARCHAR
    };

    /**
     * An isolate's letters test (main-application plan, stage 7, M7.3, design choice (c)): source {@code FORM_LETTERS},
     * no card, Microbiology's form-statement setting found on its unique key, the culture's entry time and user, the
     * isolate's flag. No row when the isolate or the setting is missing; the caller refuses that.
     */
    private static final String INSERT_LETTER_TEST = """
            INSERT INTO ast_test (id, department_id, isolate_id, source, card_code, interpretation_setting_id,
                                  recorded_at, recorded_by, is_synthetic)
            SELECT ?, i.department_id, i.id, 'FORM_LETTERS', NULL, s.id, r.entered_at, r.entered_by, i.is_synthetic
              FROM result_isolate i
              JOIN result r ON r.id = i.result_id AND r.department_id = i.department_id
              JOIN interpretation_setting s
                ON s.department_id = i.department_id AND s.standard = 'CLSI'
               AND s.guideline_text = ? AND s.origin = 'FORM_STATEMENT'
               AND s.parameter_set_name IS NULL AND s.parameter_set_modified_on IS NULL AND s.software_version IS NULL
             WHERE i.id = ?
            """;

    /** The test's id, the statement ({@link MicroSeedGenerator#FORM_STATEMENT}), the isolate. */
    private static final int[] LETTER_TEST_TYPES = {Types.OTHER, Types.VARCHAR, Types.OTHER};

    /**
     * A letter's result under its isolate's letters test (stage 7, M7.3): the old row's id, letter and flag, copied from
     * the row just written, {@code TESTED}, {@code NOT_RECORDED}, {@code REPORTED}. No row when the test is missing.
     */
    private static final String INSERT_LETTER_RESULT = """
            INSERT INTO ast_result (id, ast_test_id, department_id, antibiotic_code, outcome, category, method,
                                    reported, is_synthetic)
            SELECT t.id, a.id, t.department_id, t.antibiotic_code, 'TESTED', t.interpretation, 'NOT_RECORDED',
                   'REPORTED', t.is_synthetic
              FROM result_isolate_susceptibility t
              JOIN ast_test a ON a.isolate_id = t.isolate_id AND a.department_id = t.department_id
                             AND a.source = 'FORM_LETTERS'
             WHERE t.id = ?
            """;

    private static final int[] LETTER_RESULT_TYPES = {Types.OTHER};

    private static final String INSERT_SAMPLE = """
            INSERT INTO sample (id, accession_no, patient_id, department_id, collected_at, received_at, priority,
                                created_at, is_synthetic)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, true)
            """;

    private static final int[] SAMPLE_TYPES = {
        Types.OTHER,
        Types.VARCHAR,
        Types.OTHER,
        Types.OTHER,
        Types.TIMESTAMP_WITH_TIMEZONE,
        Types.TIMESTAMP_WITH_TIMEZONE,
        Types.VARCHAR,
        Types.TIMESTAMP_WITH_TIMEZONE
    };

    /** Entered by the department's data-entry login with status {@code ENTERED}, as result entry does (D8). */
    private static final String INSERT_RESULT = """
            INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id, received_at,
                                value_numeric, interpretation, flags, attributes, status, entered_by, entered_at,
                                released_at, is_synthetic)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS text[]), CAST(? AS jsonb), 'ENTERED', ?, ?, ?, true)
            """;

    private static final int[] RESULT_TYPES = {
        Types.OTHER,
        Types.OTHER,
        Types.OTHER,
        Types.OTHER,
        Types.OTHER,
        Types.TIMESTAMP_WITH_TIMEZONE,
        Types.NUMERIC,
        Types.VARCHAR,
        Types.VARCHAR,
        Types.VARCHAR,
        Types.OTHER,
        Types.TIMESTAMP_WITH_TIMEZONE,
        Types.TIMESTAMP_WITH_TIMEZONE
    };

    /** Writes result attributes as JSON text; decimals keep their exact text (e.g. {@code 13.0}). */
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static final String INSERT_LOT = """
            INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, control_name, lot_no,
                                target_mean, target_sd, expected_value, limit_side, limit_value, valid_from, valid_to,
                                is_synthetic)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, true)
            """;

    private static final int[] LOT_TYPES = {
        Types.OTHER,
        Types.OTHER,
        Types.OTHER,
        Types.VARCHAR,
        Types.SMALLINT,
        Types.VARCHAR,
        Types.VARCHAR,
        Types.NUMERIC,
        Types.NUMERIC,
        Types.VARCHAR,
        Types.VARCHAR,
        Types.NUMERIC,
        Types.TIMESTAMP_WITH_TIMEZONE,
        Types.TIMESTAMP_WITH_TIMEZONE
    };

    private static final String INSERT_RUN = """
            INSERT INTO qc_run (id, department_id, test_definition_id, run_at, status, is_synthetic)
            VALUES (?, ?, ?, ?, 'ACCEPTED', true)
            """;

    private static final int[] RUN_TYPES = {Types.OTHER, Types.OTHER, Types.OTHER, Types.TIMESTAMP_WITH_TIMEZONE};

    private static final String INSERT_MEASUREMENT = """
            INSERT INTO qc_measurement (id, department_id, test_definition_id, control_type, qc_run_id, qc_lot_id,
                                        value_numeric, value_text, measured_at, entered_by, is_synthetic)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, true)
            """;

    private static final int[] MEASUREMENT_TYPES = {
        Types.OTHER,
        Types.OTHER,
        Types.OTHER,
        Types.VARCHAR,
        Types.OTHER,
        Types.OTHER,
        Types.NUMERIC,
        Types.VARCHAR,
        Types.TIMESTAMP_WITH_TIMEZONE,
        Types.OTHER
    };

    /**
     * Raises a day's server accession counter to at least the day's highest seeded sequence number (plan S2.14), with
     * the same row upsert (and so the same row lock) as generation and supplied-number registration. Never lowers it.
     */
    private static final String ADVANCE_ACCESSION_COUNTER = """
            INSERT INTO accession_counter (day, last_number) VALUES (?, ?)
            ON CONFLICT (day) DO UPDATE SET last_number = GREATEST(accession_counter.last_number, EXCLUDED.last_number)
            """;

    private static final int[] ACCESSION_COUNTER_TYPES = {Types.DATE, Types.INTEGER};

    /** Transaction-local ({@code true}): PostgreSQL drops it when the transaction ends, also on a rollback. */
    private static final String SET_LOCK_TIMEOUT = "SELECT set_config('lock_timeout', CAST(:value AS text), true)";

    /** PostgreSQL's {@code lock_not_available}, raised when {@code lock_timeout} expires. */
    private static final String LOCK_NOT_AVAILABLE = "55P03";

    private final JdbcClient jdbc;
    private final JdbcTemplate template;
    private final String qcLockTimeout;
    private final BoundedLockWaits lockWaits;
    private final EntryProperties entry;

    /** How long {@link #analyzeSeedTables()} waits for a table; {@link #ANALYZE_LOCK_WAIT} outside tests. */
    private volatile Duration analyzeLockWait = ANALYZE_LOCK_WAIT;

    /**
     * @param qcLockTimeout {@code labplatform.qc.lock-timeout}, the longest wait for one per-test QC lock (validated at
     *     startup by the QC module's settings)
     * @param entry {@code labplatform.entry.lock-timeout}, the longest wait for one accession counter row (S2.14)
     */
    SeedJdbc(
            JdbcClient jdbc,
            JdbcTemplate template,
            @Value("${labplatform.qc.lock-timeout:PT30S}") String qcLockTimeout,
            BoundedLockWaits lockWaits,
            EntryProperties entry) {
        this.jdbc = jdbc;
        this.template = template;
        this.qcLockTimeout = DurationStyle.detectAndParse(qcLockTimeout).toMillis() + "ms";
        this.lockWaits = lockWaits;
        this.entry = entry;
    }

    /**
     * Refreshes the planner's statistics of every demo-data table, inside the seed transaction ({@code ANALYZE} sees
     * the transaction's own rows). The seed loads tens of thousands of rows and then queries them in the same
     * transaction, so it cannot rely on autovacuum, which only sees committed work. Without this, statistics that say
     * "no rows in many pages" (a database analysed after a rolled-back or reset seed) made the next component's count
     * of patients with samples run as a nested loop over the whole sample index for every patient: minutes instead of
     * milliseconds ({@code QcLockTimeoutIT} timed out on CI twice, 22 Nov 2026). It also leaves correct statistics
     * for the rollup build and the QC backfill that start when the seed commits.
     *
     * <p>{@code ANALYZE} takes SHARE UPDATE EXCLUSIVE on each table and keeps it until the seed commits. That does not
     * conflict with any read or write of rows; it conflicts only with another {@code ANALYZE} or {@code VACUUM} and
     * with schema changes. Autovacuum gives way by itself after a second; a manual one from another session does
     * not, so the wait is bounded like every other wait of the seed (code review of this fix), by a fixed
     * {@link #ANALYZE_LOCK_WAIT} that is well above the second autovacuum needs, whatever the configured QC and
     * entry limits are. The transaction's previous limit is put back afterwards.
     *
     * <p>{@code ANALYZE} writes {@code reltuples} and {@code relpages} in place, so they survive a rollback: a seed
     * that fails after this leaves row estimates that are too high until the next analyse. That is harmless (an
     * overestimate leads to hash joins, never to the per-row loop above).
     *
     * @throws SeedStatisticsLockTimeoutException if a table is not granted in time; the seed transaction is aborted
     *     and rolls back completely
     */
    void analyzeSeedTables() {
        requireSeedTransaction();
        try {
            lockWaits.boundOnly(analyzeLockWait, () -> template.execute(ANALYZE_SEED_TABLES));
        } catch (DataAccessException failure) {
            if (BoundedLockWaits.isLockTimeout(failure)) {
                throw new SeedStatisticsLockTimeoutException();
            }
            throw failure;
        }
    }

    /** For tests of the timeout only: a wait short enough to test. Production code never calls this. */
    void analyzeLockWait(Duration wait) {
        this.analyzeLockWait = Objects.requireNonNull(wait, "wait");
    }

    /** Waits for any other seed run to finish (transaction-scoped advisory lock). */
    void lock() {
        requireSeedTransaction();
        jdbc.sql("SELECT pg_advisory_xact_lock(:key)").param("key", LOCK_KEY).query(rs -> {});
    }

    /**
     * Takes the per-test QC lock (transaction-scoped), the same lock every QC write and the QC evaluation take
     * (plan S2.3a): {@code hashtextextended('qc:' || department_id || ':' || test_definition_id, 0)}. Held until the
     * seed transaction ends, so no QC entry or evaluation of that test interleaves with the seed's writes or reset.
     *
     * <p>The wait is bounded by {@code labplatform.qc.lock-timeout}, like every QC lock wait (S2.3b review): the
     * transaction's previous {@code lock_timeout} is put back once the lock is held.
     *
     * @throws SeedLockTimeoutException if the lock is not granted in time; the seed transaction is aborted
     */
    void lockQcTest(UUID departmentId, UUID testDefinitionId) {
        requireSeedTransaction();
        String previous = jdbc.sql("SELECT current_setting('lock_timeout')")
                .query(String.class)
                .single();
        setLockTimeout(qcLockTimeout);
        try {
            jdbc.sql("""
                            SELECT pg_advisory_xact_lock(
                                hashtextextended('qc:' || CAST(:department AS text) || ':' || CAST(:test AS text), 0))
                            """)
                    .param("department", departmentId)
                    .param("test", testDefinitionId)
                    .query(rs -> {});
        } catch (DataAccessException failure) {
            if (isLockTimeout(failure)) {
                throw new SeedLockTimeoutException();
            }
            throw failure;
        }
        setLockTimeout(previous);
    }

    private void setLockTimeout(String value) {
        jdbc.sql(SET_LOCK_TIMEOUT).param("value", value).query(String.class).single();
    }

    private static boolean isLockTimeout(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && LOCK_NOT_AVAILABLE.equals(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Rows with {@code is_synthetic = false} in any demo-data table the seed writes (not {@code facility}, whose real
     * rows are rightly non-synthetic); the seed refuses unless 0.
     */
    long nonSyntheticRows() {
        requireSeedTransaction();
        long total = 0;
        for (SeedTable table : SeedTable.values()) {
            if (table.refusalChecked()) {
                total += jdbc.sql(table.nonSyntheticSql).query(Long.class).single();
            }
        }
        return total;
    }

    /** Synthetic rows in {@code table}. */
    long count(SeedTable table) {
        requireSeedTransaction();
        return jdbc.sql(table.countSql).query(Long.class).single();
    }

    /** Deletes the synthetic rows of {@code table}; returns how many. */
    int deleteSynthetic(SeedTable table) {
        requireSeedTransaction();
        return jdbc.sql(table.deleteSql).update();
    }

    /** The owner of the audit log, which is the migration account: the role the class B phase acts as. */
    private static final String OWNER_OF_THE_AUDIT_LOG =
            "SELECT relowner::regrole::text FROM pg_class WHERE oid = 'public.audit_event'::regclass";

    /**
     * The class B phase of a reset (main-application plan M4.2b; section 5d, part (d), "The seed's reset with class B
     * tables", parts 1 and 2): deletes the synthetic rows of every {@code seeded} entry, in the list's order, with
     * {@code DELETE FROM public.<table> WHERE is_synthetic} (schema-qualified, so a temporary table of the same name is
     * never the one emptied), as the owner of the audit log: {@code SET LOCAL ROLE <owner>} before the deletes and
     * {@code SET LOCAL ROLE NONE} after them, on the seed transaction's own connection, so the role also ends with the
     * transaction whatever happens. With one account (the current user already is the owner) the switch is skipped.
     * Table names come only from the class B list ({@link ClassB} refuses anything but a plain name); the owner's name
     * only from the catalogue. With no {@code seeded} entry there is nothing to delete, so the phase neither reads the
     * owner nor switches to it (the privacy review of unit M4-C1a, note 4): such a reset needs no grant of the owner's
     * role.
     *
     * @param endOfDeletion run after the last delete and before {@code SET LOCAL ROLE NONE} (a test's probe); with no
     *     seeded entry, run once with no switch made
     * @return the rows deleted per seeded table, by name, in the list's order (0 for a table with nothing to delete)
     */
    Map<String, Long> deleteSyntheticClassB(List<ClassB> entries, Runnable endOfDeletion) {
        requireSeedTransaction();
        if (entries.stream().noneMatch(ClassB::seeded)) {
            endOfDeletion.run();
            return Map.of();
        }
        String owner = jdbc.sql(OWNER_OF_THE_AUDIT_LOG).query(String.class).single();
        String current =
                jdbc.sql("SELECT quote_ident(current_user)").query(String.class).single();
        boolean switchRole = !owner.equals(current);
        if (switchRole) {
            jdbc.sql("SET LOCAL ROLE " + owner).update();
        }
        Map<String, Long> deleted = new LinkedHashMap<>();
        for (ClassB entry : entries) {
            if (entry.seeded()) {
                deleted.put(
                        entry.table(), (long) jdbc.sql("DELETE FROM public." + entry.table() + " WHERE is_synthetic")
                                .update());
            }
        }
        endOfDeletion.run();
        if (switchRole) {
            jdbc.sql("SET LOCAL ROLE NONE").update();
        }
        return deleted;
    }

    /** Synthetic rows of {@code table} in one of {@code departments} (S3b.8); only tables with a department. */
    long countIn(SeedTable table, Collection<UUID> departments) {
        requireSeedTransaction();
        return jdbc.sql(departmentSql(table, "SELECT count(*)"))
                .param("departments", departments.toArray(UUID[]::new))
                .query(Long.class)
                .single();
    }

    /** Deletes the synthetic rows of {@code table} in {@code departments}; returns how many (S3b.8). */
    int deleteSyntheticIn(SeedTable table, Collection<UUID> departments) {
        requireSeedTransaction();
        return jdbc.sql(departmentSql(table, "DELETE"))
                .param("departments", departments.toArray(UUID[]::new))
                .update();
    }

    private static String departmentSql(SeedTable table, String verb) {
        if (!DEPARTMENT_TABLES.contains(table)) {
            throw new IllegalArgumentException("not a table with a department");
        }
        return verb + " FROM " + table.tableName() + " WHERE is_synthetic AND department_id = ANY(:departments)";
    }

    /** Synthetic patients with at least one sample in one of {@code departments} (S3b.8). */
    long countPatientsWithSamplesIn(Collection<UUID> departments) {
        requireSeedTransaction();
        return jdbc.sql("""
                        SELECT count(*) FROM patient p
                         WHERE p.is_synthetic
                           AND EXISTS (SELECT 1 FROM sample s
                                        WHERE s.patient_id = p.id AND s.department_id = ANY(:departments))
                        """)
                .param("departments", departments.toArray(UUID[]::new))
                .query(Long.class)
                .single();
    }

    /** The synthetic patients with a synthetic sample in one of {@code departments} (S3b.8 review). */
    List<UUID> syntheticPatientsWithSamplesIn(Collection<UUID> departments) {
        requireSeedTransaction();
        return jdbc.sql("""
                        SELECT DISTINCT s.patient_id FROM sample s JOIN patient p ON p.id = s.patient_id
                         WHERE s.is_synthetic AND p.is_synthetic AND s.department_id = ANY(:departments)
                        """)
                .param("departments", departments.toArray(UUID[]::new))
                .query(UUID.class)
                .list();
    }

    /**
     * Deletes those of {@code patients} that are synthetic and have no sample left (a department's reset, after its
     * samples; S3b.8 review: never another department's patients); returns how many.
     */
    int deleteSyntheticPatientsWithoutSamples(Collection<UUID> patients) {
        requireSeedTransaction();
        return jdbc.sql("""
                        DELETE FROM patient p
                         WHERE p.is_synthetic AND p.id = ANY(:patients)
                           AND NOT EXISTS (SELECT 1 FROM sample s WHERE s.patient_id = p.id)
                        """).param("patients", patients.toArray(UUID[]::new)).update();
    }

    /**
     * Creates or updates the seed's made-up facilities by code (D66), marked synthetic and active. Never touches a real
     * facility: a code taken by a non-synthetic row fails (the file may not use the reserved prefix, so it cannot
     * happen unless the database was edited by hand).
     *
     * @param facilities code, name and region of each made-up facility
     * @throws IllegalStateException if a code belongs to a real facility
     */
    void upsertSyntheticFacilities(List<SyntheticFacility> facilities) {
        requireSeedTransaction();
        for (SyntheticFacility facility : facilities) {
            jdbc.sql("""
                            INSERT INTO facility (id, code, name, region, active, is_synthetic)
                            VALUES (:id, :code, :name, :region, true, true)
                            ON CONFLICT (code) DO UPDATE
                               SET name = EXCLUDED.name, region = EXCLUDED.region, active = true,
                                   version = facility.version + 1
                             WHERE facility.is_synthetic
                               AND (facility.name <> EXCLUDED.name OR facility.region <> EXCLUDED.region
                                    OR NOT facility.active)
                            """)
                    .param("id", UuidV7.next())
                    .param("code", facility.code())
                    .param("name", facility.name())
                    .param("region", (short) facility.region())
                    .update();
            boolean synthetic = jdbc.sql("SELECT is_synthetic FROM facility WHERE code = :code")
                    .param("code", facility.code())
                    .query(Boolean.class)
                    .single();
            if (!synthetic) {
                throw new IllegalStateException(
                        "A made-up facility's code belongs to a real facility, so the synthetic seed writes nothing.");
            }
        }
    }

    /** A made-up facility of the seed (D66). */
    record SyntheticFacility(String code, String name, int region) {}

    /**
     * Every patient code in use (S3b.8), so a new seeded patient never takes one. Codes are identifiers: never log
     * them.
     */
    Set<String> patientCodes() {
        requireSeedTransaction();
        return new HashSet<>(
                jdbc.sql("SELECT patient_code FROM patient").query(String.class).list());
    }

    /**
     * The ids of the given logins (missing ones are absent from the map). Read-only and reads no department data, so
     * besides the seed's own scope it is also allowed in any other system scope with a transaction: the seed's
     * corrective actions ({@link PlantedCorrectiveActions}) look up the lab-head login inside the QC backfill's unit
     * (S2.6b review, round 2). System scopes are opened only by allow-listed entry points.
     */
    Map<String, UUID> userIds(Collection<String> usernames) {
        requireSystemTransaction();
        Map<String, UUID> ids = new HashMap<>();
        jdbc.sql("SELECT username, id FROM app_user WHERE username IN (:usernames)")
                .param("usernames", List.copyOf(usernames))
                .query((rs, row) -> Map.entry(rs.getString("username"), rs.getObject("id", UUID.class)))
                .list()
                .forEach(entry -> ids.put(entry.getKey(), entry.getValue()));
        return ids;
    }

    void insertPatients(List<Patient> patients) {
        requireSeedTransaction();
        template.batchUpdate(
                INSERT_PATIENT,
                patients.stream()
                        .map(p -> new Object[] {
                            p.id(), p.patientCode(), p.sex(), p.ageBand(), (short) p.region(), utc(p.createdAt())
                        })
                        .toList(),
                PATIENT_TYPES);
    }

    /** Samples are registered on receipt: {@code created_at} is {@code received_at}. */
    void insertSamples(List<Sample> samples) {
        requireSeedTransaction();
        template.batchUpdate(
                INSERT_SAMPLE,
                samples.stream()
                        .map(s -> new Object[] {
                            s.id(),
                            s.accessionNo(),
                            s.patientId(),
                            s.departmentId(),
                            utc(s.collectedAt()),
                            utc(s.receivedAt()),
                            s.priority(),
                            utc(s.receivedAt())
                        })
                        .toList(),
                SAMPLE_TYPES);
    }

    /**
     * Microbiology samples (S3b.8), each with its facility; registered on receipt ({@code created_at} is
     * {@code received_at}).
     */
    void insertMicroSamples(List<MicroSample> samples) {
        requireSeedTransaction();
        template.batchUpdate(
                INSERT_MICRO_SAMPLE,
                samples.stream()
                        .map(s -> new Object[] {
                            s.id(),
                            s.accessionNo(),
                            s.patientId(),
                            SeededDepartments.MICRO_ID,
                            Objects.requireNonNull(s.facilityId(), "facility"),
                            utc(s.collectedAt()),
                            utc(s.receivedAt()),
                            s.priority(),
                            utc(s.receivedAt())
                        })
                        .toList(),
                MICRO_SAMPLE_TYPES);
    }

    /** The cultures' isolates (S3b.8), in the Microbiology department, as result entry writes them. */
    void insertIsolates(List<Isolate> isolates) {
        requireSeedTransaction();
        template.batchUpdate(
                INSERT_ISOLATE,
                isolates.stream()
                        .map(i -> new Object[] {
                            i.id(),
                            i.resultId(),
                            SeededDepartments.MICRO_ID,
                            (short) i.position(),
                            i.organism(),
                            i.screenComplete(),
                            phenotypeArray(i.phenotypes())
                        })
                        .toList(),
                ISOLATE_TYPES);
    }

    /**
     * The isolates' susceptibility results (S3b.13), in the Microbiology department, as result entry writes them: one
     * row per isolate and antibiotic with a letter. Call after {@link #insertIsolates} (the composite foreign key to
     * {@code result_isolate} needs the isolates first).
     */
    void insertSusceptibilities(List<Susceptibility> susceptibilities) {
        requireSeedTransaction();
        template.batchUpdate(
                INSERT_SUSCEPTIBILITY,
                susceptibilities.stream()
                        .map(s -> new Object[] {
                            s.id(), s.isolateId(), SeededDepartments.MICRO_ID, s.antibioticCode(), s.interpretation()
                        })
                        .toList(),
                SUSCEPTIBILITY_TYPES);
    }

    /**
     * The letters in the new tables (main-application plan, stage 7, M7.3): each isolate's letters test, then each
     * letter's {@code ast_result} row with the letter's id, copied from the row {@link #insertSusceptibilities} just
     * wrote. Call after it. Every row must be written: a missing isolate, setting or test refuses the seed (its
     * transaction rolls back), so the two tables never differ.
     *
     * @param tests one per isolate with letters
     * @param letters the letters just written to the old table
     * @throws IllegalStateException if a test or a result was not written
     */
    void insertLetterTests(List<LetterTest> tests, List<Susceptibility> letters) {
        requireSeedTransaction();
        int[][] testRows = template.batchUpdate(
                INSERT_LETTER_TEST,
                tests.stream().map(t -> new Object[] {t.id(), t.isolateId()}).toList(),
                tests.size() + 1,
                (statement, test) -> {
                    statement.setObject(1, test[0], LETTER_TEST_TYPES[0]);
                    statement.setObject(2, MicroSeedGenerator.FORM_STATEMENT, LETTER_TEST_TYPES[1]);
                    statement.setObject(3, test[1], LETTER_TEST_TYPES[2]);
                });
        // PLANTED FAULT (step M7.6), never committed: the last letter is not copied to ast_result.
        List<Susceptibility> copied = letters.subList(0, letters.size() - 1);
        int[][] resultRows = template.batchUpdate(
                INSERT_LETTER_RESULT,
                copied.stream().map(l -> new Object[] {l.id()}).toList(),
                copied.size() + 1,
                (statement, letter) -> statement.setObject(1, letter[0], LETTER_RESULT_TYPES[0]));
        if (written(testRows) != tests.size() || written(resultRows) != copied.size()) {
            throw new IllegalStateException(
                    "A seeded letters test or result could not be written, so the synthetic seed writes nothing.");
        }
    }

    /** The rows a batch wrote, over its chunks (a driver that reports no count fails closed). */
    private static long written(int[][] chunks) {
        long total = 0;
        for (int[] chunk : chunks) {
            for (int count : chunk) {
                if (count < 0) {
                    return -1;
                }
                total += count;
            }
        }
        return total;
    }

    /**
     * Raises each day's {@code accession_counter} row to at least its highest seeded sequence number, in the seed's
     * transaction (plan S2.14): {@code last_number = GREATEST(existing, highest)}, creating a missing row. Days are
     * written in date order, so concurrent registrations lock the rows in a consistent order. The counter holds only
     * a number per day, never an accession number, patient or department.
     *
     * <p>Each row's lock wait is bounded (Codex review of S2.14) through {@link BoundedLockWaits} by
     * {@code labplatform.entry.lock-timeout}, the same limit as sample registration, the only other writer of these
     * rows: the seed never waits on a counter longer than a registration would, and the setting is already validated
     * at startup ({@code EntryProperties}), so no new property is needed. The transaction's previous limit is put back
     * afterwards.
     *
     * @param highestByDay Guyana day → the day's highest seeded sequence number (1 to 9999)
     * @throws SeedCounterLockTimeoutException if a counter row is not granted in time; the seed transaction is aborted
     *     and rolls back completely
     */
    void advanceAccessionCounters(Map<LocalDate, Integer> highestByDay) {
        requireSeedTransaction();
        List<Object[]> rows = new TreeMap<>(highestByDay)
                .entrySet().stream()
                        .map(day -> new Object[] {java.sql.Date.valueOf(day.getKey()), day.getValue()})
                        .toList();
        try {
            lockWaits.boundOnly(
                    entry.lockTimeout(),
                    () -> template.batchUpdate(ADVANCE_ACCESSION_COUNTER, rows, ACCESSION_COUNTER_TYPES));
        } catch (DataAccessException failure) {
            if (BoundedLockWaits.isLockTimeout(failure)) {
                throw new SeedCounterLockTimeoutException();
            }
            throw failure;
        }
    }

    /**
     * @param enteredBy department id → the user recorded as having entered its results
     */
    void insertResults(List<Result> results, Map<UUID, UUID> enteredBy) {
        requireSeedTransaction();
        template.batchUpdate(
                INSERT_RESULT,
                results.stream()
                        .map(r -> new Object[] {
                            r.id(),
                            r.sampleId(),
                            r.departmentId(),
                            r.testDefinitionId(),
                            r.formSchemaId(),
                            utc(r.receivedAt()),
                            r.valueNumeric(),
                            r.interpretation(),
                            flagsArray(r.flags()),
                            JSON.writeValueAsString(r.attributes()),
                            Objects.requireNonNull(enteredBy.get(r.departmentId()), "user for the department"),
                            utc(r.enteredAt()),
                            utc(r.releasedAt())
                        })
                        .toList(),
                RESULT_TYPES);
    }

    /** PostgreSQL array literal of flag names, e.g. {@code {HIGH}} (enum names only, never other text). */
    private static String flagsArray(List<ResultFlag> flags) {
        return flags.stream().map(Enum::name).collect(Collectors.joining(",", "{", "}"));
    }

    /** PostgreSQL array literal of phenotype codes, e.g. {@code {ESBL,CRE}} (fixed upper-case codes only). */
    private static String phenotypeArray(List<String> codes) {
        for (String code : codes) {
            if (!code.matches("[A-Z]{3,4}")) {
                throw new IllegalArgumentException("not a phenotype code");
            }
        }
        return codes.stream().collect(Collectors.joining(",", "{", "}"));
    }

    void insertQcLots(List<Lot> lots) {
        requireSeedTransaction();
        template.batchUpdate(
                INSERT_LOT,
                lots.stream()
                        .map(lot -> new Object[] {
                            lot.id(),
                            lot.departmentId(),
                            lot.testDefinitionId(),
                            lot.controlType(),
                            lot.level(),
                            lot.controlName(),
                            lot.lotNo(),
                            lot.targetMean(),
                            lot.targetSd(),
                            lot.expectedValue(),
                            lot.limitSide(),
                            lot.limitValue(),
                            utc(lot.validFrom()),
                            utc(lot.validTo())
                        })
                        .toList(),
                LOT_TYPES);
    }

    void insertQcRuns(List<Run> runs) {
        requireSeedTransaction();
        template.batchUpdate(
                INSERT_RUN,
                runs.stream()
                        .map(run ->
                                new Object[] {run.id(), run.departmentId(), run.testDefinitionId(), utc(run.runAt())})
                        .toList(),
                RUN_TYPES);
    }

    /**
     * @param enteredBy department id → the user recorded as having entered its readings
     */
    void insertQcMeasurements(List<Measurement> measurements, Map<UUID, UUID> enteredBy) {
        requireSeedTransaction();
        template.batchUpdate(
                INSERT_MEASUREMENT,
                measurements.stream()
                        .map(m -> new Object[] {
                            m.id(),
                            m.departmentId(),
                            m.testDefinitionId(),
                            m.controlType(),
                            m.runId(),
                            m.lotId(),
                            m.valueNumeric(),
                            m.valueText(),
                            utc(m.measuredAt()),
                            Objects.requireNonNull(enteredBy.get(m.departmentId()), "user for the department")
                        })
                        .toList(),
                MEASUREMENT_TYPES);
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    /** Fail closed: only inside a system scope (any reason) and a transaction; see {@link #userIds}. */
    private static void requireSystemTransaction() {
        boolean systemScope = AccessContextHolder.current()
                .map(context -> context.scope() instanceof ExecutionScope.SystemScope)
                .orElse(false);
        if (!systemScope || !TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("This seed lookup runs only in a system scope and transaction.");
        }
    }

    /** Fail closed: only inside the seed's system scope and a transaction. */
    private static void requireSeedTransaction() {
        boolean seedScope = AccessContextHolder.current()
                .map(context -> context.scope() instanceof ExecutionScope.SystemScope system
                        && SCOPE_REASON.equals(system.reason()))
                .orElse(false);
        if (!seedScope || !TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Seed SQL runs only in the seed's system scope and transaction.");
        }
    }
}

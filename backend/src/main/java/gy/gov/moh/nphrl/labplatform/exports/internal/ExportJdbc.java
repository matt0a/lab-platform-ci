package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.config.ResultForms.TestLabel;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The exports' only SQL (plan S3.1): the row count and the rows of one department's results received in a period,
 * released or not; and (plan S3b.12) the count and rows of the Microbiology culture export, one row per culture with its
 * isolates ({@code result}, {@code sample}, {@code patient}, {@code result_isolate}; the facility is read as the
 * sample's facility id and named through {@code Facilities}). Allow-listed for native SQL in
 * {@code DataAccessArchitectureTest}.
 *
 * <p><b>Scoping.</b> Native SQL is not covered by the department filter, so both statements carry
 * {@code department_id = ANY(:allowed)} on {@code result}, where {@code allowed} comes from the current access scope,
 * besides the requested department; a department the scope cannot see is refused before any SQL runs. Each row's
 * sample is checked too (same department as its result, within {@code allowed}): a row that fails the check fails the
 * whole export, so it can never reach a file. Fails closed without a scope or outside a transaction. Both statements run in the caller's transaction, so in
 * its REPEATABLE READ snapshot the count and the rows describe the same moment.
 *
 * <p><b>What is read.</b> Exactly the allow-listed columns of {@link ExportColumn}: typed result columns (never
 * {@code value_text} or {@code attributes}), the sample's priority and times, and the coded patient's region, sex and
 * age band. No patient code, accession number, row id or user id is selected, so none can reach Java, a file or a log.
 *
 * <p><b>Membership</b> (plan S3.1, amended after Codex round 1). Exactly the results the dashboard's metrics count for
 * the period: {@code received_at} in {@code [from, to)} (whole Guyana days), released or not; an unreleased result has
 * no release time and no turnaround. Rows are ordered by receipt time, then test and result id, so the
 * same snapshot always gives the same file.
 */
@Component
class ExportJdbc {

    /**
     * The rows' count from {@code result} alone. The joins of {@link #ROWS} cannot change it: every result has exactly
     * one sample of its own department ({@code result (sample_id, department_id) → sample (id, department_id)}, not
     * null) and that sample exactly one patient ({@code sample.patient_id}, not null), so the counts are equal, and
     * {@link ExportService} refuses a file whose streamed rows differ from it. Counting one table is one index range
     * scan ({@code result (department_id, received_at)}) that cannot be mis-planned: with the joins, a database whose
     * statistics are missing (right after a bulk load such as the synthetic seed, before autoanalyze) could join the
     * samples by department with a filter instead of by id, and the count took 20 to 55 seconds (S3.1 review round 2).
     */
    static final String COUNT = """
            SELECT count(*)
              FROM result r
             WHERE r.department_id = :department AND r.department_id = ANY(:allowed)
               AND r.received_at >= :from AND r.received_at < :to
            """;

    /**
     * The rows. Turnaround minutes exactly as {@code ResultMetricsJdbc} computes them for {@code results.tat_*} (double
     * precision epoch seconds / 60), so the summary's percentiles equal the dashboard's; null while a result is not
     * released.
     *
     * <p>The sample and the patient are joined by their ids only, so each is one primary-key lookup per row whatever the
     * table statistics say. A department condition on {@code sample} in the join or the filter would, through the
     * requested department, let the planner reach the samples by department instead; with statistics missing (right
     * after a bulk load such as the synthetic seed, before autoanalyze) it did, filtering every sample of the department
     * for each result: 20 to 55 seconds (S3.1 review round 2). The sample's department is therefore checked per row in
     * {@code sample_in_scope} instead, which cannot steer the plan; the composite key
     * {@code result (sample_id, department_id) → sample (id, department_id)} makes a failing row impossible anyway.
     */
    static final String ROWS = """
            SELECT r.test_definition_id, r.value_numeric, r.interpretation, r.flags,
                   s.priority, s.collected_at, r.received_at, r.released_at,
                   CAST(extract(epoch FROM r.released_at - r.received_at) AS double precision) / 60 AS minutes,
                   p.region, p.sex, p.age_band,
                   (r.is_synthetic AND s.is_synthetic AND p.is_synthetic) AS synthetic,
                   (s.department_id = r.department_id AND s.department_id = ANY(:allowed)) AS sample_in_scope
              FROM result r
              JOIN sample s ON s.id = r.sample_id
              JOIN patient p ON p.id = s.patient_id
             WHERE r.department_id = :department AND r.department_id = ANY(:allowed)
               AND r.received_at >= :from AND r.received_at < :to
             ORDER BY r.received_at, r.test_definition_id, r.id
            """;

    /**
     * The Microbiology culture export's count (plan S3b.12): the department's cultures (results of its isolate tests)
     * received in the period, of one facility or all. The sample is joined by its id only, for the facility filter; its
     * department is checked per row in an aggregate ({@code outside}), never in the join or the filter, so it cannot
     * steer the plan towards the samples' department index (S3.1's plan-stability rule). The caller fails the export
     * when {@code outside} is not 0.
     */
    static final String CULTURE_COUNT = """
            SELECT count(*) AS n,
                   count(*) FILTER (
                       WHERE NOT (s.department_id = r.department_id AND s.department_id = ANY(:allowed))) AS outside
              FROM result r
              JOIN sample s ON s.id = r.sample_id
             WHERE r.department_id = :department AND r.department_id = ANY(:allowed)
               AND r.test_definition_id = ANY(:tests)
               AND r.received_at >= :from AND r.received_at < :to
               AND (:allFacilities OR s.facility_id = :facility)
            """;

    /**
     * The Microbiology culture export's rows (plan S3b.12), one per culture in receipt order (the result id orders equal
     * times only and is never selected). Exactly the allow-listed fields of {@link CultureColumn}: the sample's facility
     * id (its code and name come from {@code Facilities}), the specimen group from {@code attributes ->> 'specimen'} and
     * nothing else of the attributes, the category, the receipt and entry times, the coded patient's sex, the result's
     * form version (read to name the organisms, never written) and the isolates as one ordered {@code jsonb_agg} of
     * (position, organism code, screen complete, phenotypes): no isolate id, result id, sample id, patient code,
     * accession number, user, free text, other-specimen site, age band or region. Sample and patient are joined by id
     * only (as {@link #ROWS}); the sample's department is checked per row in {@code sample_in_scope}; the isolates carry
     * {@code department_id = ANY(:allowed)} and their result's department.
     */
    static final String CULTURE_ROWS = """
            SELECT s.facility_id,
                   CASE r.attributes ->> 'specimen' WHEN 'BLOOD' THEN 'BLOOD' WHEN 'URINE' THEN 'URINE'
                        ELSE 'OTHER' END AS specimen,
                   r.interpretation AS category, r.received_at, r.entered_at, p.sex, r.form_schema_id,
                   (SELECT jsonb_agg(jsonb_build_object(
                               'position', i.position, 'organism', i.organism_code,
                               'screenComplete', i.screen_complete, 'phenotypes', i.phenotypes) ORDER BY i.position)
                      FROM result_isolate i
                     WHERE i.result_id = r.id AND i.department_id = r.department_id
                       AND i.department_id = ANY(:allowed)) AS isolates,
                   (r.is_synthetic AND s.is_synthetic AND p.is_synthetic) AS synthetic,
                   (s.department_id = r.department_id AND s.department_id = ANY(:allowed)) AS sample_in_scope
              FROM result r
              JOIN sample s ON s.id = r.sample_id
              JOIN patient p ON p.id = s.patient_id
             WHERE r.department_id = :department AND r.department_id = ANY(:allowed)
               AND r.test_definition_id = ANY(:tests)
               AND r.received_at >= :from AND r.received_at < :to
               AND (:allFacilities OR s.facility_id = :facility)
             ORDER BY r.received_at, r.id
            """;

    /** The facility parameter when no facility is filtered (never a facility id: ids are UUIDv7). */
    private static final UUID NO_FACILITY_FILTER = new UUID(0, 0);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** Rows fetched per round trip, so a large export is streamed rather than loaded at once. */
    static final int FETCH_SIZE = 1000;

    private final JdbcClient jdbc;

    ExportJdbc(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The number of rows the export of {@code department} over {@code [from, to)} has. */
    long count(UUID department, Instant from, Instant to) {
        UUID[] allowed = requireVisible(department);
        return jdbc.sql(COUNT)
                .param("department", department)
                .param("allowed", allowed)
                .param("from", utc(from))
                .param("to", utc(to))
                .query(Long.class)
                .single();
    }

    /**
     * Streams the rows of the export, numbered from 1, to {@code sink}.
     *
     * @param tests the department's test labels by id (a result of a test missing here fails the export)
     * @return the number of rows streamed
     */
    long stream(UUID department, Instant from, Instant to, Map<UUID, TestLabel> tests, Consumer<ExportRow> sink) {
        UUID[] allowed = requireVisible(department);
        long[] rows = {0};
        jdbc.sql(ROWS)
                .withFetchSize(FETCH_SIZE)
                .param("department", department)
                .param("allowed", allowed)
                .param("from", utc(from))
                .param("to", utc(to))
                .query(rs -> {
                    sink.accept(row(rs, ++rows[0], tests));
                });
        return rows[0];
    }

    /**
     * The number of cultures the culture export of {@code department} over {@code [from, to)} has, of {@code facility}
     * (an id) or every facility (null).
     *
     * @param tests the department's isolate tests
     * @throws IllegalStateException when a counted culture's sample is outside its department or the scope (fixed text)
     */
    long countCultures(UUID department, Collection<UUID> tests, Instant from, Instant to, UUID facility) {
        UUID[] allowed = requireVisible(department);
        Map<String, Object> counted = jdbc.sql(CULTURE_COUNT)
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("from", utc(from))
                .param("to", utc(to))
                .param("allFacilities", facility == null)
                .param("facility", facility == null ? NO_FACILITY_FILTER : facility)
                .query()
                .singleRow();
        if (((Number) counted.get("outside")).longValue() != 0) {
            throw new IllegalStateException("An exported culture has a sample outside its department.");
        }
        return ((Number) counted.get("n")).longValue();
    }

    /**
     * Streams the cultures of the culture export, numbered from 1, to {@code sink}.
     *
     * @return the number of cultures streamed
     */
    long streamCultures(
            UUID department,
            Collection<UUID> tests,
            Instant from,
            Instant to,
            UUID facility,
            Consumer<CultureRecord> sink) {
        UUID[] allowed = requireVisible(department);
        long[] rows = {0};
        jdbc.sql(CULTURE_ROWS)
                .withFetchSize(FETCH_SIZE)
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("from", utc(from))
                .param("to", utc(to))
                .param("allFacilities", facility == null)
                .param("facility", facility == null ? NO_FACILITY_FILTER : facility)
                .query(rs -> {
                    sink.accept(culture(rs, ++rows[0]));
                });
        return rows[0];
    }

    /**
     * One culture as read, before the organism and facility names are looked up (no identifier is part of it).
     *
     * @param row row number in this file, from 1
     * @param facilityId the sample's facility, or null
     * @param formSchemaId the result's form version (to name the organisms; never written)
     * @param isolates the isolates in position order
     */
    record CultureRecord(
            long row,
            UUID facilityId,
            String specimen,
            String category,
            Instant receivedAt,
            Instant enteredAt,
            String sex,
            UUID formSchemaId,
            List<StoredIsolate> isolates,
            boolean synthetic) {

        CultureRecord {
            isolates = List.copyOf(isolates);
        }
    }

    /** One stored isolate: position, organism code, screen and phenotype codes in stored order. */
    record StoredIsolate(int position, String organismCode, boolean screenComplete, List<String> phenotypes) {

        StoredIsolate {
            phenotypes = List.copyOf(phenotypes);
        }
    }

    private static CultureRecord culture(ResultSet rs, long number) throws SQLException {
        if (!rs.getBoolean("sample_in_scope")) {
            // Fixed text, no identifier: the export fails (500) and nothing is written.
            throw new IllegalStateException("An exported culture has a sample outside its department.");
        }
        return new CultureRecord(
                number,
                rs.getObject("facility_id", UUID.class),
                rs.getString("specimen"),
                rs.getString("category"),
                instant(rs, "received_at"),
                instant(rs, "entered_at"),
                rs.getString("sex"),
                rs.getObject("form_schema_id", UUID.class),
                isolates(rs.getString("isolates")),
                rs.getBoolean("synthetic"));
    }

    /** The ordered {@code jsonb_agg} of a culture's isolates; empty when it has none. */
    private static List<StoredIsolate> isolates(String json) {
        if (json == null) {
            return List.of();
        }
        List<StoredIsolate> isolates = new ArrayList<>();
        for (JsonNode entry : JSON.readTree(json)) {
            List<String> phenotypes = new ArrayList<>();
            JsonNode stored = entry.get("phenotypes");
            if (stored != null && stored.isArray()) {
                stored.forEach(phenotype -> phenotypes.add(phenotype.asString()));
            }
            isolates.add(new StoredIsolate(
                    entry.get("position").asInt(),
                    entry.get("organism").asString(),
                    entry.get("screenComplete").asBoolean(),
                    phenotypes));
        }
        return isolates;
    }

    private static ExportRow row(ResultSet rs, long number, Map<UUID, TestLabel> tests) throws SQLException {
        if (!rs.getBoolean("sample_in_scope")) {
            // Fixed text, no identifier: the export fails (500) and nothing is written.
            throw new IllegalStateException("An exported result has a sample outside its department.");
        }
        UUID test = rs.getObject("test_definition_id", UUID.class);
        TestLabel label = tests.get(test);
        if (label == null) {
            throw new IllegalStateException("An exported result has a test without a label.");
        }
        return new ExportRow(
                number,
                test,
                label.code(),
                label.name(),
                rs.getBigDecimal("value_numeric"),
                label.numeric() ? label.unit() : null,
                label.numeric() ? label.displayDecimals() : null,
                rs.getString("interpretation"),
                flags(rs.getArray("flags")),
                rs.getString("priority"),
                instant(rs, "collected_at"),
                instant(rs, "received_at"),
                instant(rs, "released_at"),
                minutes(rs),
                rs.getInt("region"),
                rs.getString("sex"),
                rs.getString("age_band"),
                rs.getBoolean("synthetic"));
    }

    private static List<String> flags(Array array) throws SQLException {
        if (array == null) {
            return List.of();
        }
        try {
            return List.of((String[]) array.getArray());
        } finally {
            array.free();
        }
    }

    private static Double minutes(ResultSet rs) throws SQLException {
        double minutes = rs.getDouble("minutes");
        return rs.wasNull() ? null : minutes;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    /** The departments the current scope may see, refusing any other department; inside a transaction only. */
    private UUID[] requireVisible(UUID department) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Export SQL runs only inside a transaction.");
        }
        AccessContext context = AccessContextHolder.require();
        if (!context.canSeeDepartment(department)) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
        if (context.allDepartments()) {
            return jdbc.sql("SELECT id FROM department")
                    .query(UUID.class)
                    .list()
                    .toArray(UUID[]::new);
        }
        return context.departmentIds().toArray(UUID[]::new);
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}

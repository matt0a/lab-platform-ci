package gy.gov.moh.nphrl.labplatform.analytics.internal;

import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.AntibiogramRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.CultureRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.IsolateRow;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrFigures.OrganismIsolateRow;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The SQL of the {@code amr.*} metrics (plan S3b.7): Microbiology cultures and their first isolates, aggregated from the
 * raw {@code result}, {@code sample} and {@code result_isolate} rows on every request (never cached, like the QC
 * metrics, D29). Allow-listed for native SQL in {@code DataAccessArchitectureTest}. The statement texts are in
 * {@link AmrSql} (step M7.0a); this class binds their parameters, runs them and maps their rows.
 *
 * <p><b>Scoping.</b> Native SQL is not covered by the department filter, so every department-owned table in every
 * statement carries {@code department_id = ANY(:allowed)}, where {@code allowed} is the current scope's explicit list
 * (every department only for a scope that covers restricted ones too, the Director; never for the Admin, S3b.1), in
 * addition to the requested department; a department the scope cannot see is refused before any SQL runs. Fails closed
 * without a scope, outside a transaction, or in a transaction weaker than REPEATABLE READ (the figures of one request
 * come from one snapshot, so they are current after a save and consistent with each other).
 *
 * <p><b>What is returned.</b> Counts per (month, facility code, specimen group, category) and per (month, facility
 * code, form version, organism, screen, phenotype set) only, and for {@code amr.organisms} (S3b.15) per (month,
 * facility code, form version, organism, specimen group) with four first-isolate counts. The patient key is used inside
 * the first-isolate statements to deduplicate and never leaves them; no patient code, accession number or row id is
 * selected. Months are Guyana calendar months of the sample's {@code received_at} (the result's copy of it), fixed SQL
 * text.
 *
 * <p>For {@code amr.antibiogram} (S3b.13): per (form version, organism, specimen group) the first isolates and per
 * (form version, organism, specimen group, antibiotic) the S, I and R counts of their counted susceptibility results
 * (since stage 7's step M7.5 the view {@code ast_counted_result}: the reported letters of each isolate's
 * {@code FORM_LETTERS} test; the view is unscoped, so the statement scopes it like every department-owned table, with
 * the requested department and {@code department_id = ANY(:allowed)}); the isolate id is used inside that statement
 * only and never selected.
 */
@Component
class AmrMetricsJdbc {

    /** The facility parameter when no facility is filtered (never a facility id: ids are UUIDv7). */
    private static final UUID NO_FILTER = new UUID(0, 0);

    private final JdbcClient jdbc;

    AmrMetricsJdbc(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Cultures (results of the department's culture {@code tests}) received in {@code [from, to)}, of {@code facility}
     * or every facility (null).
     */
    List<CultureRow> cultures(UUID department, Collection<UUID> tests, Instant from, Instant to, UUID facility) {
        UUID[] allowed = requireReadable(department);
        List<CultureRow> rows = new ArrayList<>();
        jdbc.sql(AmrSql.CULTURES)
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("from", ResultMetricsJdbc.utc(from))
                .param("to", ResultMetricsJdbc.utc(to))
                .param("allFacilities", facility == null)
                .param("facility", facility == null ? NO_FILTER : facility)
                .query(rs -> {
                    rows.add(new CultureRow(
                            rs.getString("month"),
                            rs.getString("facility"),
                            rs.getString("specimen"),
                            rs.getString("category"),
                            rs.getLong("n")));
                });
        return rows;
    }

    /**
     * First isolates of the cultures received in {@code [from, to)}, deduplicated nationally, then kept for
     * {@code facility} or every facility (null).
     */
    List<IsolateRow> firstIsolates(UUID department, Collection<UUID> tests, Instant from, Instant to, UUID facility) {
        UUID[] allowed = requireReadable(department);
        List<IsolateRow> rows = new ArrayList<>();
        jdbc.sql(AmrSql.FIRST_ISOLATES)
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("from", ResultMetricsJdbc.utc(from))
                .param("to", ResultMetricsJdbc.utc(to))
                .param("allFacilities", facility == null)
                .param("facility", facility == null ? NO_FILTER : facility)
                .query(rs -> {
                    String[] phenotypes = (String[]) rs.getArray("phenotypes").getArray();
                    rows.add(new IsolateRow(
                            rs.getString("month"),
                            rs.getString("facility"),
                            rs.getObject("form_schema_id", UUID.class),
                            rs.getString("organism_code"),
                            rs.getBoolean("screen_complete"),
                            Set.of(phenotypes),
                            rs.getLong("n")));
                });
        return rows;
    }

    /**
     * The isolates of {@code amr.organisms} received in {@code [from, to)} under its four deduplication keys
     * ({@link AmrSql#ORGANISM_ISOLATES}), deduplicated nationally, then kept for {@code facility} or every facility (null).
     */
    List<OrganismIsolateRow> organismIsolates(
            UUID department, Collection<UUID> tests, Instant from, Instant to, UUID facility) {
        UUID[] allowed = requireReadable(department);
        List<OrganismIsolateRow> rows = new ArrayList<>();
        jdbc.sql(AmrSql.ORGANISM_ISOLATES)
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("from", ResultMetricsJdbc.utc(from))
                .param("to", ResultMetricsJdbc.utc(to))
                .param("allFacilities", facility == null)
                .param("facility", facility == null ? NO_FILTER : facility)
                .query(rs -> {
                    rows.add(new OrganismIsolateRow(
                            rs.getString("month"),
                            rs.getString("facility"),
                            rs.getObject("form_schema_id", UUID.class),
                            rs.getString("organism_code"),
                            rs.getString("specimen"),
                            rs.getLong("first_overall"),
                            rs.getLong("first_in_specimen"),
                            rs.getLong("first_in_month"),
                            rs.getLong("first_in_specimen_month")));
                });
        return rows;
    }

    /**
     * The antibiogram's rows ({@link AmrSql#ANTIBIOGRAM}) of the cultures received in {@code [from, to)}: first isolates
     * deduplicated nationally, then kept for {@code facility} or every facility (null), with their letters. A total
     * row carries the first isolates and no letters, an antibiotic row its S, I and R and no first isolates (each
     * set's other counts are not read).
     */
    List<AntibiogramRow> antibiogram(UUID department, Collection<UUID> tests, Instant from, Instant to, UUID facility) {
        UUID[] allowed = requireReadable(department);
        List<AntibiogramRow> rows = new ArrayList<>();
        jdbc.sql(AmrSql.ANTIBIOGRAM)
                .param("department", department)
                .param("allowed", allowed)
                .param("tests", tests.toArray(UUID[]::new))
                .param("from", ResultMetricsJdbc.utc(from))
                .param("to", ResultMetricsJdbc.utc(to))
                .param("allFacilities", facility == null)
                .param("facility", facility == null ? NO_FILTER : facility)
                .query(rs -> {
                    boolean total = rs.getInt("isolate_total") == 1;
                    rows.add(new AntibiogramRow(
                            rs.getObject("form_schema_id", UUID.class),
                            rs.getString("organism_code"),
                            rs.getString("specimen"),
                            total ? null : rs.getString("antibiotic_code"),
                            total,
                            total ? rs.getLong("first_isolates") : 0,
                            total ? 0 : rs.getLong("susceptible"),
                            total ? 0 : rs.getLong("intermediate"),
                            total ? 0 : rs.getLong("resistant")));
                });
        return rows;
    }

    /**
     * A REPEATABLE READ (or stricter) transaction and a department the current scope may see; returns the scope's
     * departments.
     */
    private UUID[] requireReadable(UUID department) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Metric SQL runs only inside a transaction.");
        }
        Integer isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        if (isolation == null || isolation < TransactionDefinition.ISOLATION_REPEATABLE_READ) {
            throw new IllegalStateException("AMR metrics are read in one REPEATABLE READ snapshot.");
        }
        AccessContext context = AccessContextHolder.require();
        if (!context.canSeeDepartment(department)) {
            throw new AccessDeniedException("Not permitted in this department.");
        }
        return ResultMetricsJdbc.allowed(jdbc, context);
    }
}

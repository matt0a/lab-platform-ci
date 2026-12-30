package gy.gov.moh.nphrl.labplatform.results.internal;

import static gy.gov.moh.nphrl.labplatform.SqlFixtures.utc;
import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.WithSystemScope;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The results list access path (plan step S1.4) over 10,000 results across two departments.
 *
 * <ul>
 *   <li><b>Correctness (always, CI included):</b> one department's first page within a 30-day {@code received_at}
 *       range contains only that department's rows, inside the range, newest first, with the true total.
 *   <li><b>Timing (local only, opt-in):</b> the same query must come back in under 50 ms (median of several runs
 *       after a warm-up; all runs logged, plus {@code EXPLAIN (ANALYZE, BUFFERS)} as diagnostic evidence, the plan
 *       shape is not asserted). Performance gates run locally only, never in CI (plan D26: CI timings are
 *       unreliable). Run it with: {@code cd backend && ./mvnw -B verify -Dlabplatform.perf=true}
 * </ul>
 *
 * <p>Rows are generated deterministically in SQL (no randomness) and rolled back with each test's transaction. The
 * log contains no patient codes or accession numbers: only department ids, timestamps and plan text.
 */
@WithSystemScope
@DataJpaTest(showSql = false)
@Import(TestcontainersConfiguration.class)
class ResultsListPerformanceIT {

    private static final Logger log = LoggerFactory.getLogger(ResultsListPerformanceIT.class);

    private static final UUID HAEM_CHEM = SeededDepartments.HAEM_CHEM_ID;
    private static final UUID SEROLOGY = SeededDepartments.SEROLOGY_ID;
    /** {@link SeededDepartments#SEROLOGY_ID} as an annotation constant (checked equal in the test). */
    private static final String SEROLOGY_ID_TEXT = "01900000-0000-7000-8000-000000000102";

    private static final int ROWS = 10_000;
    private static final int DAYS = 180;
    private static final Instant FIRST_DAY = Instant.parse("2026-05-21T11:30:00Z");
    private static final Instant FROM = FIRST_DAY.plus(Duration.ofDays(100));
    private static final Instant TO = FROM.plus(Duration.ofDays(30));
    private static final int PAGE_SIZE = 50;
    private static final long LIMIT_MS = 50;
    private static final int WARM_UP_RUNS = 3;
    private static final int MEASURED_RUNS = 7;

    @Autowired
    private ResultRepository results;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcClient jdbc;

    private static final PageRequest FIRST_PAGE =
            PageRequest.of(0, PAGE_SIZE, Sort.by(Sort.Direction.DESC, "receivedAt"));

    @Test
    void oneDepartmentsResultsInADateRangeComeBackAlone() {
        insertMixedDepartmentResults();

        for (UUID department : List.of(HAEM_CHEM, SEROLOGY)) {
            long expectedTotal = countInRange(department);
            assertThat(expectedTotal)
                    .as("fixture puts rows of each department in the range")
                    .isGreaterThan(PAGE_SIZE);
            entityManager.clear();

            Page<Result> page = results.findByDepartmentReceivedBetween(department, FROM, TO, FIRST_PAGE);

            assertFirstPageOfOneDepartment(page, department, expectedTotal);
        }
    }

    /**
     * The same access path under a single-department user scope (Serology data entry), opened before the test
     * transaction: the filter alone returns exactly Serology's rows, even when the query names Haem/Chem.
     */
    @Test
    @WithSystemScope.AsDepartmentUser(department = SEROLOGY_ID_TEXT)
    void underASerologyUserScopeExactlySerologysRowsComeBack() {
        assertThat(UUID.fromString(SEROLOGY_ID_TEXT)).isEqualTo(SEROLOGY);
        insertMixedDepartmentResults();
        entityManager.clear();
        List<UUID> expectedInRange = jdbc.sql("""
                        SELECT id FROM result
                         WHERE department_id = :department AND received_at >= :from AND received_at < :to
                        """)
                .param("department", SEROLOGY)
                .param("from", utc(FROM))
                .param("to", utc(TO))
                .query(UUID.class)
                .list();
        long serologyInTable = jdbc.sql("SELECT count(*) FROM result WHERE department_id = :department")
                .param("department", SEROLOGY)
                .query(Long.class)
                .single();
        assertThat(expectedInRange).hasSizeGreaterThan(PAGE_SIZE);

        Page<Result> everything = results.findByDepartmentReceivedBetween(
                SEROLOGY, FROM, TO, PageRequest.of(0, ROWS, Sort.by(Sort.Direction.DESC, "receivedAt")));
        Page<Result> namingHaemChem = results.findByDepartmentReceivedBetween(HAEM_CHEM, FROM, TO, FIRST_PAGE);
        Page<Result> firstPage = results.findByDepartmentReceivedBetween(SEROLOGY, FROM, TO, FIRST_PAGE);

        assertThat(everything.getContent())
                .extracting(Result::getId)
                .containsExactlyInAnyOrderElementsOf(expectedInRange);
        assertThat(everything.getTotalElements()).isEqualTo(expectedInRange.size());
        assertThat(namingHaemChem.getContent()).isEmpty();
        assertThat(namingHaemChem.getTotalElements()).isZero();
        assertFirstPageOfOneDepartment(firstPage, SEROLOGY, expectedInRange.size());
        assertThat(results.count()).isEqualTo(serologyInTable);
    }

    /** Opt-in local performance gate (plan D26): {@code ./mvnw -B verify -Dlabplatform.perf=true}. */
    @Test
    @EnabledIfSystemProperty(named = "labplatform.perf", matches = "true")
    void oneDepartmentsResultsInADateRangeComeBackInUnder50Ms() {
        insertMixedDepartmentResults();
        long expectedTotal = countInRange(HAEM_CHEM);

        PageRequest firstPage = FIRST_PAGE;
        for (int i = 0; i < WARM_UP_RUNS; i++) {
            entityManager.clear();
            results.findByDepartmentReceivedBetween(HAEM_CHEM, FROM, TO, firstPage);
        }

        List<Long> timingsMicros = new ArrayList<>();
        Page<Result> page = null;
        for (int i = 0; i < MEASURED_RUNS; i++) {
            entityManager.clear(); // no first-level cache hits: every run loads its rows from the database
            long start = System.nanoTime();
            page = results.findByDepartmentReceivedBetween(HAEM_CHEM, FROM, TO, firstPage);
            page.getContent().forEach(Result::getAttributes); // touch the mapped state
            timingsMicros.add((System.nanoTime() - start) / 1_000);
        }

        assertFirstPageOfOneDepartment(page, HAEM_CHEM, expectedTotal);

        List<Long> sorted = timingsMicros.stream().sorted().toList();
        long medianMicros = sorted.get(sorted.size() / 2);
        log.info(
                "Results list (page of {} out of {} matching, {} rows in table): runs {} us, median {} us",
                PAGE_SIZE,
                expectedTotal,
                ROWS,
                timingsMicros,
                medianMicros);
        logExplain();

        assertThat(medianMicros)
                .as("median results-list query time in microseconds (runs: %s)", timingsMicros)
                .isLessThan(LIMIT_MS * 1_000);
    }

    /** Only the requested department, only the range, newest first, and the true total. */
    private static void assertFirstPageOfOneDepartment(Page<Result> page, UUID department, long expectedTotal) {
        assertThat(page.getContent()).hasSize(PAGE_SIZE);
        assertThat(page.getContent()).allSatisfy(result -> {
            assertThat(result.getDepartmentId()).isEqualTo(department);
            assertThat(result.getReceivedAt()).isAfterOrEqualTo(FROM).isBefore(TO);
        });
        assertThat(page.getContent()).extracting(Result::getReceivedAt).isSortedAccordingTo(Collections.reverseOrder());
        assertThat(page.getTotalElements()).isEqualTo(expectedTotal);
    }

    /**
     * 10,000 samples with one result each: two thirds Haem/Chem (glucose), one third Serology (Dengue NS1), spread
     * over 180 days. Values derive from the row number, so the data is the same on every run.
     */
    private void insertMixedDepartmentResults() {
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        UUID enteredBy = fixtures.user("perf.entry");
        UUID glucose = fixtures.numericTest(HAEM_CHEM, "glucose", "mmol/L");
        UUID ns1 = fixtures.qualitativeTest(SEROLOGY, "dengue_ns1");
        UUID glucoseV1 = fixtures.formSchema(HAEM_CHEM, glucose, 1);
        UUID ns1V1 = fixtures.formSchema(SEROLOGY, ns1, 1);

        // Ten patients P-PERF22 ... P-PERFBB (valid code characters only).
        jdbc.sql("""
                        INSERT INTO patient (id, patient_code, sex, age_band, region, created_at)
                        SELECT gen_random_uuid(),
                               'P-PERF' || repeat(substr('23456789AB', n + 1, 1), 2),
                               (ARRAY['F', 'M'])[1 + n % 2], '25-34', 1 + n, now()
                          FROM generate_series(0, 9) AS n
                        """).update();

        // Samples: accession NPHRL-<day>-<sequence>, unique because (i % 180, i / 180) is unique per i.
        int samples = jdbc.sql("""
                        INSERT INTO sample (id, accession_no, patient_id, department_id, collected_at, received_at,
                                            priority, created_at)
                        SELECT gen_random_uuid(),
                               'NPHRL-' || to_char(DATE '2026-05-21' + (i % :days), 'YYMMDD')
                                   || '-' || lpad((i / :days + 1)::text, 4, '0'),
                               p.id,
                               CASE WHEN i % 3 = 0 THEN CAST(:serology AS uuid) ELSE CAST(:haem AS uuid) END,
                               CAST(:firstDay AS timestamptz) + make_interval(days => i % :days, mins => (i % 7) * 37 - 60),
                               CAST(:firstDay AS timestamptz) + make_interval(days => i % :days, mins => (i % 7) * 37),
                               CASE WHEN i % 10 = 0 THEN 'URGENT' ELSE 'ROUTINE' END,
                               now()
                          FROM generate_series(1, :rows) AS i
                          JOIN (SELECT id, row_number() OVER (ORDER BY patient_code) - 1 AS n
                                  FROM patient WHERE patient_code LIKE 'P-PERF%') p ON p.n = i % 10
                        """)
                .param("days", DAYS)
                .param("rows", ROWS)
                .param("serology", SEROLOGY)
                .param("haem", HAEM_CHEM)
                .param("firstDay", utc(FIRST_DAY))
                .update();
        assertThat(samples).isEqualTo(ROWS);

        int inserted = jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, value_numeric, interpretation, flags, attributes, status,
                                            entered_by, entered_at, released_at)
                        SELECT gen_random_uuid(), s.id, s.department_id,
                               CASE WHEN haem THEN CAST(:glucose AS uuid) ELSE CAST(:ns1 AS uuid) END,
                               CASE WHEN haem THEN CAST(:glucoseV1 AS uuid) ELSE CAST(:ns1V1 AS uuid) END,
                               s.received_at,
                               CASE WHEN haem THEN round(3.5 + (abs(hashtext(s.accession_no)) % 60) / 10.0, 1) END,
                               CASE WHEN NOT haem THEN
                                   CASE WHEN abs(hashtext(s.accession_no)) % 10 = 0 THEN 'POS' ELSE 'NEG' END END,
                               CASE WHEN haem AND abs(hashtext(s.accession_no)) % 60 > 26 THEN '{HIGH}'::text[]
                                    ELSE '{}'::text[] END,
                               CASE WHEN haem THEN '{"analyser": "A1"}'::jsonb
                                    ELSE '{"kit_lot": "NS1-2611"}'::jsonb END,
                               'ENTERED', CAST(:enteredBy AS uuid),
                               s.received_at + interval '4 hours', s.received_at + interval '4 hours'
                          FROM (SELECT *, department_id = CAST(:haem AS uuid) AS haem FROM sample) s
                        """)
                .param("glucose", glucose)
                .param("ns1", ns1)
                .param("glucoseV1", glucoseV1)
                .param("ns1V1", ns1V1)
                .param("enteredBy", enteredBy)
                .param("haem", HAEM_CHEM)
                .update();
        assertThat(inserted).isEqualTo(ROWS);

        // What autovacuum would do after a bulk load: give the planner statistics for the new rows.
        jdbc.sql("ANALYZE sample").update();
        jdbc.sql("ANALYZE result").update();
    }

    private long countInRange(UUID departmentId) {
        return jdbc.sql("""
                        SELECT count(*) FROM result
                         WHERE department_id = :department AND received_at >= :from AND received_at < :to
                        """)
                .param("department", departmentId)
                .param("from", utc(FROM))
                .param("to", utc(TO))
                .query(Long.class)
                .single();
    }

    /** Logs the plans of the page query and its count query (diagnostic evidence, not asserted). */
    private void logExplain() {
        String where = " FROM result WHERE department_id = :department AND received_at >= :from AND received_at < :to";
        explain("page", "SELECT *" + where + " ORDER BY received_at DESC LIMIT " + PAGE_SIZE);
        explain("count", "SELECT count(*)" + where);
    }

    private void explain(String label, String sql) {
        List<String> plan = jdbc.sql("EXPLAIN (ANALYZE, BUFFERS) " + sql)
                .param("department", HAEM_CHEM)
                .param("from", utc(FROM))
                .param("to", utc(TO))
                .query(String.class)
                .list();
        log.info("EXPLAIN (ANALYZE, BUFFERS) results list {} query:\n{}", label, String.join("\n", plan));
    }
}

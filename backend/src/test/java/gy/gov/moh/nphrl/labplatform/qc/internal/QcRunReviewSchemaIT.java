package gy.gov.moh.nphrl.labplatform.qc.internal;

import static gy.gov.moh.nphrl.labplatform.ConstraintAssertions.assertViolates;
import static gy.gov.moh.nphrl.labplatform.SqlFixtures.utc;
import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * V11 and V12 (plan S2.3a) on PostgreSQL 17: {@code qc_run.review_state} and {@code review_changed_at} with their
 * CHECKs, the status without CLOSED, and V12's conversion of a CLOSED run on an upgraded database. Direct SQL; each
 * test rolls back (the upgrade test uses its own schema, dropped afterwards).
 */
@DataJpaTest
@Import(TestcontainersConfiguration.class)
class QcRunReviewSchemaIT {

    private static final UUID HAEM_CHEM = SeededDepartments.HAEM_CHEM_ID;
    private static final Instant AT = Instant.parse("2026-11-16T12:00:00Z");

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private DataSource dataSource;

    private UUID test;

    @BeforeEach
    void fixtures() {
        test = new SqlFixtures(jdbc).numericTest(HAEM_CHEM, "review" + Long.toString(System.nanoTime(), 36), "mmol/L");
    }

    @Test
    void aNewRunHasNoReviewAndNoReviewTime() {
        UUID run = new SqlFixtures(jdbc).qcRun(HAEM_CHEM, test, AT);

        Map<String, Object> row = jdbc.sql("SELECT review_state, review_changed_at FROM qc_run WHERE id = :id")
                .param("id", run)
                .query()
                .singleRow();
        assertThat(row.get("review_state")).isEqualTo("NONE");
        assertThat(row.get("review_changed_at")).isNull();
    }

    @Test
    void closedIsNoLongerAStatus() {
        assertViolates("qc_run_status_check", () -> insertRun("CLOSED", "CLOSED", AT));
    }

    @Test
    void unknownReviewStateIsRejected() {
        assertViolates("qc_run_review_state_check", () -> insertRun("REJECTED", "PENDING", AT));
    }

    @ParameterizedTest(name = "OPEN review with status {0}")
    @CsvSource({"ACCEPTED", "WARNING"})
    void anOpenReviewNeedsARejectedRun(String status) {
        assertViolates("qc_run_review_state_status_check", () -> insertRun(status, "OPEN", AT));
    }

    @Test
    void anOpenReviewNeedsItsTime() {
        assertViolates("qc_run_review_changed_at_check", () -> insertRun("REJECTED", "OPEN", null));
    }

    /** A closed run whose pattern later stopped being rejected keeps its CLOSED review; a cleared review is NONE. */
    @ParameterizedTest(name = "status {0}, review {1}")
    @CsvSource({
        "REJECTED, OPEN",
        "REJECTED, CLOSED",
        "WARNING,  CLOSED",
        "ACCEPTED, CLOSED",
        "REJECTED, NONE",
        "ACCEPTED, NONE"
    })
    void allowedCombinations(String status, String review) {
        UUID run = insertRun(status, review, AT);

        assertThat(jdbc.sql("SELECT status || '/' || review_state FROM qc_run WHERE id = :id")
                        .param("id", run)
                        .query(String.class)
                        .single())
                .isEqualTo(status + "/" + review);
    }

    @Test
    void theOpenReviewIndexCoversOnlyOpenRuns() {
        String definition = jdbc.sql("SELECT indexdef FROM pg_indexes WHERE indexname = :name")
                .param("name", "qc_run_department_open_review_idx")
                .query(String.class)
                .single();

        assertThat(definition).contains("(department_id, run_at)").contains("review_state = 'OPEN'");
    }

    /**
     * An upgraded database: V1-V11 applied, a run stored as CLOSED (the old V5 status), then V12. The run becomes
     * REJECTED with review CLOSED, its version moves on, and other runs are untouched.
     */
    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void v12ConvertsAClosedRunToARejectedRunWithAClosedReview() {
        String schema = "v12_upgrade_" + Long.toString(System.nanoTime(), 36);
        try {
            flyway(schema, "11").migrate();
            UUID upgradeTest = UUID.randomUUID();
            jdbc.sql("INSERT INTO " + schema + ".test_definition (id, department_id, code, name, result_type, unit,"
                            + " display_decimals) VALUES (:id, :department, 'glucose', 'Synthetic glucose', 'NUMERIC',"
                            + " 'mmol/L', 1)")
                    .param("id", upgradeTest)
                    .param("department", HAEM_CHEM)
                    .update();
            UUID closed = upgradeRun(schema, upgradeTest, "CLOSED");
            UUID warning = upgradeRun(schema, upgradeTest, "WARNING");

            flyway(schema, "12").migrate();

            Map<String, Object> converted = jdbc.sql("SELECT status, review_state, review_changed_at, version FROM "
                            + schema + ".qc_run WHERE id = :id")
                    .param("id", closed)
                    .query()
                    .singleRow();
            assertThat(converted.get("status")).isEqualTo("REJECTED");
            assertThat(converted.get("review_state")).isEqualTo("CLOSED");
            assertThat(converted.get("review_changed_at")).isNotNull();
            assertThat(converted.get("version")).isEqualTo(1L);
            Map<String, Object> untouched = jdbc.sql(
                            "SELECT status, review_state, version FROM " + schema + ".qc_run WHERE id = :id")
                    .param("id", warning)
                    .query()
                    .singleRow();
            assertThat(untouched)
                    .containsEntry("status", "WARNING")
                    .containsEntry("review_state", "NONE")
                    .containsEntry("version", 0L);
        } finally {
            jdbc.sql("DROP SCHEMA IF EXISTS " + schema + " CASCADE").update();
        }
    }

    private Flyway flyway(String schema, String target) {
        return Flyway.configure()
                .dataSource(dataSource)
                .schemas(schema)
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    private UUID upgradeRun(String schema, UUID upgradeTest, String status) {
        UUID id = UUID.randomUUID();
        jdbc.sql("INSERT INTO " + schema + ".qc_run (id, department_id, test_definition_id, run_at, status)"
                        + " VALUES (:id, :department, :test, :runAt, :status)")
                .param("id", id)
                .param("department", HAEM_CHEM)
                .param("test", upgradeTest)
                .param("runAt", utc(AT))
                .param("status", status)
                .update();
        return id;
    }

    private UUID insertRun(String status, String review, Instant reviewChangedAt) {
        UUID id = UUID.randomUUID();
        OffsetDateTime changedAt = reviewChangedAt == null ? null : utc(reviewChangedAt);
        jdbc.sql("""
                        INSERT INTO qc_run (id, department_id, test_definition_id, run_at, status, review_state,
                                            review_changed_at)
                        VALUES (:id, :department, :test, :runAt, :status, :review, :changedAt)
                        """)
                .param("id", id)
                .param("department", HAEM_CHEM)
                .param("test", test)
                .param("runAt", utc(AT))
                .param("status", status)
                .param("review", review)
                .param("changedAt", changedAt, java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .update();
        return id;
    }
}

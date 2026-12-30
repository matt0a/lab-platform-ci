package gy.gov.moh.nphrl.labplatform.qc.internal;

import static gy.gov.moh.nphrl.labplatform.SqlFixtures.utc;
import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * The QC plausible range through the API (plan S2.16, D69), on PostgreSQL 17 with the whole application and the real
 * configuration: a numeric control reading outside the minimum and maximum of the value field in the test's current
 * form (glucose 0.5-60.0 mmol/L, creatinine 0.10-35.00 mg/dL) is a 400 with the field message, on create
 * ({@code readings[i].value}) and on add-reading ({@code value}), with nothing written and no review opened; both bounds
 * are accepted; the existing lot errors win; and a range never swallows a real QC failure (a +6 SD reading is stored,
 * flagged 1-3s, its run REJECTED and its review opened). A limit control of the HIV Ag/Ab ELISA (S3.13 U4a3, D107)
 * is checked against the range of its qualitative form's value field, 0.000 to 4.000 OD, from the QC configuration.
 *
 * <p>The configured tests are shared with the rest of this database, so every test here uses its own control lots,
 * in use only for one day in 2001: far outside any period another test reads, and never part of another lot's history.
 */
@ExtendWith(OutputCaptureExtension.class)
class QcPlausibleRangeApiIT extends QcApiSupport {

    private static final String GLUCOSE_MESSAGE = "Enter a glucose value between 0.5 and 60.0 mmol/L.";
    private static final String CREATININE_MESSAGE = "Enter a creatinine value between 0.10 and 35.00 mg/dL.";
    private static final String ELISA_MESSAGE = "Enter an HIV Ag/Ab ELISA value between 0.000 and 4.000 OD.";

    /** Each lot pair gets its own day of 2001. */
    private static final AtomicLong NEXT_DAY = new AtomicLong();

    private static final Instant YEAR_2001 = Instant.parse("2001-01-01T12:00:00Z");

    /** A configured test with fresh lots of level 1 and 2, in use only on {@code runAt}'s day. */
    private record Configured(QcTest test, UUID level1, UUID level2, Instant runAt) {}

    private Configured glucose() {
        // Targets as configured: level 1 5.0 ± 0.15, level 2 15.0 ± 0.4 mmol/L.
        return configured("glucose", "5.0", "0.15", "15.0", "0.4");
    }

    private Configured creatinine() {
        // Targets as configured (S3.13 U1): level 1 0.90 ± 0.03, level 2 5.10 ± 0.12 mg/dL.
        return configured("creatinine", "0.90", "0.03", "5.10", "0.12");
    }

    private Configured configured(String code, String mean1, String sd1, String mean2, String sd2) {
        UUID testId = jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = :code")
                .param("department", HAEM_CHEM)
                .param("code", code)
                .query(UUID.class)
                .single();
        QcTest test = new QcTest(HAEM_CHEM, "haem-chem", testId, code);
        Instant day = YEAR_2001.plus(NEXT_DAY.getAndIncrement(), ChronoUnit.DAYS);
        return new Configured(test, lot(test, 1, mean1, sd1, day), lot(test, 2, mean2, sd2, day), day);
    }

    private UUID lot(QcTest test, int level, String mean, String sd, Instant day) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, lot_no,
                                            target_mean, target_sd, valid_from, valid_to)
                        VALUES (:id, :department, :test, 'NUMERIC', :level, :lotNo, :mean, :sd, :from, :to)
                        """)
                .param("id", id)
                .param("department", test.departmentId())
                .param("test", test.id())
                .param("level", level)
                .param("lotNo", "PR-L" + level + "-" + id.toString().substring(0, 8))
                .param("mean", new BigDecimal(mean))
                .param("sd", new BigDecimal(sd))
                .param("from", utc(day.minus(12, ChronoUnit.HOURS)))
                .param("to", utc(day.plus(12, ChronoUnit.HOURS)))
                .update();
        return id;
    }

    /** The configured HIV Ag/Ab ELISA with fresh limit lots of its four controls (D107), in use only on one day. */
    private record Elisa(QcTest test, List<UUID> levels, Instant runAt) {}

    private Elisa elisa() {
        UUID testId = jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = :code")
                .param("department", SEROLOGY)
                .param("code", "hiv_elisa")
                .query(UUID.class)
                .single();
        QcTest test = new QcTest(SEROLOGY, "serology", testId, "hiv_elisa");
        Instant day = YEAR_2001.plus(NEXT_DAY.getAndIncrement(), ChronoUnit.DAYS);
        return new Elisa(
                test,
                List.of(
                        limitLot(test, 1, "Negative control mean", "BELOW", "0.150", day),
                        limitLot(test, 2, "Highest negative control", "BELOW", "0.170", day),
                        limitLot(test, 3, "Antibody positive control", "ABOVE", "0.900", day),
                        limitLot(test, 4, "Antigen positive control", "ABOVE", "0.900", day)),
                day);
    }

    private UUID limitLot(QcTest test, int level, String name, String side, String limit, Instant day) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, control_name,
                                            lot_no, limit_side, limit_value, valid_from, valid_to)
                        VALUES (:id, :department, :test, 'LIMIT', :level, :name, :lotNo, :side, :limit, :from, :to)
                        """)
                .param("id", id)
                .param("department", test.departmentId())
                .param("test", test.id())
                .param("level", level)
                .param("name", name)
                .param("lotNo", "PR-HIVE-" + id.toString().substring(0, 8))
                .param("side", side)
                .param("limit", new BigDecimal(limit))
                .param("from", utc(day.minus(12, ChronoUnit.HOURS)))
                .param("to", utc(day.plus(12, ChronoUnit.HOURS)))
                .update();
        return id;
    }

    private MvcResult create(Configured qc, List<Map<String, Object>> readings) throws Exception {
        return postQcAs(HAEM_CHEM_ENTRY, QC_RUNS, "haem-chem", runBody(qc.test(), qc.runAt(), readings));
    }

    private MvcResult add(UUID runId, Map<String, Object> reading) throws Exception {
        return postQcAs(HAEM_CHEM_ENTRY, readingsPath(runId), "haem-chem", reading);
    }

    /** The {@code errors} of a 400 Problem as {@code field: message}, in order. */
    private List<String> errors(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(400);
        List<String> errors = new ArrayList<>();
        json(result)
                .get("errors")
                .forEach(error -> errors.add(error.get("field").asString() + ": "
                        + error.get("message").asString()));
        return errors;
    }

    private long openReviews(QcTest test) {
        return jdbc.sql("SELECT count(*) FROM qc_run WHERE test_definition_id = :test AND review_state = 'OPEN'")
                .param("test", test.id())
                .query(Long.class)
                .single();
    }

    // ---- create ----

    @Nested
    class OnCreate {

        @Test
        void aReadingBelowTheMinimumIsRefusedWithTheFieldMessageAndWritesNothing() throws Exception {
            Configured glucose = glucose();
            QcCounts before = qcCounts(glucose.test());
            long open = openReviews(glucose.test());

            List<String> errors =
                    errors(create(glucose, List.of(reading(glucose.level1(), 0.49), reading(glucose.level2(), 15.0))));

            assertThat(errors).containsExactly("readings[0].value: " + GLUCOSE_MESSAGE);
            assertThat(qcCounts(glucose.test())).isEqualTo(before);
            assertThat(openReviews(glucose.test())).isEqualTo(open);
        }

        @Test
        void aReadingAboveTheMaximumIsRefusedWithTheFieldMessageAndWritesNothing() throws Exception {
            Configured glucose = glucose();
            QcCounts before = qcCounts(glucose.test());
            long open = openReviews(glucose.test());

            List<String> errors =
                    errors(create(glucose, List.of(reading(glucose.level1(), 5.0), reading(glucose.level2(), 99999))));
            List<String> negative =
                    errors(create(glucose, List.of(reading(glucose.level1(), -1), reading(glucose.level2(), 60.01))));

            assertThat(errors).containsExactly("readings[1].value: " + GLUCOSE_MESSAGE);
            assertThat(negative)
                    .containsExactly("readings[0].value: " + GLUCOSE_MESSAGE, "readings[1].value: " + GLUCOSE_MESSAGE);
            assertThat(qcCounts(glucose.test())).isEqualTo(before);
            assertThat(openReviews(glucose.test())).isEqualTo(open);
        }

        @Test
        void readingsExactlyOnEitherBoundAreAccepted() throws Exception {
            Configured glucose = glucose();

            JsonNode run = enterRun(
                    HAEM_CHEM_ENTRY,
                    glucose.test(),
                    glucose.runAt(),
                    List.of(reading(glucose.level1(), 0.5), reading(glucose.level2(), 60.0)));

            assertThat(run.at("/readings/0/valueNumeric").decimalValue()).isEqualByComparingTo("0.5");
            assertThat(run.at("/readings/1/valueNumeric").decimalValue()).isEqualByComparingTo("60.0");
            // Both are far outside their lots' limits: the range lets the Westgard rules judge them.
            assertThat(run.get("status").asString()).isEqualTo("REJECTED");
        }

        @Test
        void theBoundsOfATestWithTwoDecimalsAreCheckedAndNamedTheSameWay() throws Exception {
            Configured creatinine = creatinine();
            QcCounts before = qcCounts(creatinine.test());

            assertThat(errors(create(
                            creatinine,
                            List.of(reading(creatinine.level1(), 0.09), reading(creatinine.level2(), 5.10)))))
                    .containsExactly("readings[0].value: " + CREATININE_MESSAGE);
            assertThat(errors(create(
                            creatinine,
                            List.of(reading(creatinine.level1(), 0.90), reading(creatinine.level2(), 35.01)))))
                    .containsExactly("readings[1].value: " + CREATININE_MESSAGE);
            assertThat(qcCounts(creatinine.test())).isEqualTo(before);

            JsonNode run = enterRun(
                    HAEM_CHEM_ENTRY,
                    creatinine.test(),
                    creatinine.runAt(),
                    List.of(reading(creatinine.level1(), 0.10), reading(creatinine.level2(), 35.00)));
            assertThat(run.get("readings")).hasSize(2);
        }

        @Test
        void anOutOfRangeValueOnAWrongLotGetsTheExistingLotErrorOnly() throws Exception {
            Configured glucose = glucose();
            UUID otherTestLot = numericLot(numericTest(HAEM_CHEM), 1);
            UUID notInUse =
                    lot(glucose.test(), 1, "5.0", "0.15", glucose.runAt().plus(30, ChronoUnit.DAYS));
            QcCounts before = qcCounts(glucose.test());

            List<String> otherTest =
                    errors(create(glucose, List.of(reading(otherTestLot, 99999), reading(glucose.level2(), 15.0))));
            List<String> retired =
                    errors(create(glucose, List.of(reading(notInUse, -5), reading(glucose.level2(), 99999))));

            assertThat(otherTest).containsExactly("readings[0].lotId: is not a control lot of this test");
            assertThat(retired)
                    .as("the range is checked only once every lot check passed")
                    .containsExactly("readings[0].lotId: " + QcEvaluationService.LOT_NOT_IN_USE);
            assertThat(qcCounts(glucose.test())).isEqualTo(before);
        }

        @Test
        void anOutOfRangeValueOfTheWrongKindIsStillAValueKindError() throws Exception {
            Configured glucose = glucose();

            assertThat(errors(create(glucose, List.of(reading(glucose.level1(), "99999")))))
                    .containsExactly("readings[0].value: must be a number for this control");
        }
    }

    // ---- add a reading ----

    @Nested
    class OnAddReading {

        @Test
        void aReadingOutsideTheRangeIsRefusedOnFieldValueAndWritesNothing() throws Exception {
            Configured glucose = glucose();
            JsonNode run =
                    enterRun(HAEM_CHEM_ENTRY, glucose.test(), glucose.runAt(), List.of(reading(glucose.level1(), 5.0)));
            QcCounts before = qcCounts(glucose.test());
            long open = openReviews(glucose.test());

            List<String> below = errors(add(id(run), reading(glucose.level2(), 0.4)));
            List<String> above = errors(add(id(run), reading(glucose.level2(), 60.1)));

            assertThat(below).containsExactly("value: " + GLUCOSE_MESSAGE);
            assertThat(above).containsExactly("value: " + GLUCOSE_MESSAGE);
            assertThat(qcCounts(glucose.test())).isEqualTo(before);
            assertThat(openReviews(glucose.test())).isEqualTo(open);
        }

        @Test
        void aReadingExactlyOnABoundIsAdded() throws Exception {
            Configured low = glucose();
            Configured high = glucose();
            JsonNode lowRun = enterRun(HAEM_CHEM_ENTRY, low.test(), low.runAt(), List.of(reading(low.level1(), 5.0)));
            JsonNode highRun =
                    enterRun(HAEM_CHEM_ENTRY, high.test(), high.runAt(), List.of(reading(high.level1(), 5.0)));

            JsonNode atMinimum = addReading(HAEM_CHEM_ENTRY, low.test(), id(lowRun), reading(low.level2(), 0.5));
            JsonNode atMaximum = addReading(HAEM_CHEM_ENTRY, high.test(), id(highRun), reading(high.level2(), 60.0));

            assertThat(atMinimum.get("readings")).hasSize(2);
            assertThat(atMaximum.get("readings")).hasSize(2);
        }

        @Test
        void anOutOfRangeValueOnALevelTheRunHasGetsTheExistingLotError() throws Exception {
            Configured glucose = glucose();
            JsonNode run =
                    enterRun(HAEM_CHEM_ENTRY, glucose.test(), glucose.runAt(), List.of(reading(glucose.level1(), 5.0)));

            assertThat(errors(add(id(run), reading(glucose.level1(), 99999))))
                    .containsExactly("lotId: " + QcEvaluationService.CONTROL_REPEATED);
        }
    }

    // ---- limit controls (S3.13 U4a3, D107): the range of the qualitative form's value field ----

    @Nested
    class LimitControls {

        @Test
        void aReadingAboveTheMaximumIsRefusedWithTheFieldMessageOnCreateAndWritesNothing() throws Exception {
            Elisa elisa = elisa();
            QcCounts before = qcCounts(elisa.test());

            List<String> errors = errors(postQcAs(
                    SEROLOGY_ENTRY,
                    QC_RUNS,
                    "serology",
                    runBody(
                            elisa.test(),
                            elisa.runAt(),
                            List.of(
                                    reading(elisa.levels().get(0), 0.065),
                                    reading(elisa.levels().get(1), 0.090),
                                    reading(elisa.levels().get(2), 2.100),
                                    reading(elisa.levels().get(3), 4.001)))));

            assertThat(errors).containsExactly("readings[3].value: " + ELISA_MESSAGE);
            assertThat(qcCounts(elisa.test())).isEqualTo(before);
        }

        @Test
        void aReadingOutsideTheRangeIsRefusedOnAddReading() throws Exception {
            Elisa elisa = elisa();
            JsonNode run = enterRun(
                    SEROLOGY_ENTRY,
                    elisa.test(),
                    elisa.runAt(),
                    List.of(reading(elisa.levels().get(0), 0.065)));
            QcCounts before = qcCounts(elisa.test());

            List<String> above = errors(postQcAs(
                    SEROLOGY_ENTRY,
                    readingsPath(id(run)),
                    "serology",
                    reading(elisa.levels().get(3), 4.001)));
            List<String> below = errors(postQcAs(
                    SEROLOGY_ENTRY,
                    readingsPath(id(run)),
                    "serology",
                    reading(elisa.levels().get(1), -0.001)));

            assertThat(above).containsExactly("value: " + ELISA_MESSAGE);
            assertThat(below).containsExactly("value: " + ELISA_MESSAGE);
            assertThat(qcCounts(elisa.test())).isEqualTo(before);
        }

        @Test
        void readingsExactlyOnEitherBoundAreAcceptedAndStoredAsLimitReadings() throws Exception {
            Elisa elisa = elisa();

            JsonNode run = enterRun(
                    SEROLOGY_ENTRY,
                    elisa.test(),
                    elisa.runAt(),
                    List.of(
                            reading(elisa.levels().get(0), new BigDecimal("0.000")),
                            reading(elisa.levels().get(1), 0.090),
                            reading(elisa.levels().get(2), new BigDecimal("4.000")),
                            reading(elisa.levels().get(3), new BigDecimal("4.000"))));

            // 0.000 is below both negative limits and 4.000 above both positive ones: every control is within its
            // kit limit.
            assertThat(run.get("status").asString()).isEqualTo("ACCEPTED");
            assertThat(run.get("readings")).hasSize(4);
            // Values compared as numbers (0.000 and 0 are the same reading), the rest as stored.
            List<String> stored =
                    jdbc.sql("""
                            SELECT control_type || ' ' || (value_numeric * 1000)::bigint || ' '
                                   || coalesce(z_score::text, 'no z') || ' ' || cardinality(violations)
                              FROM qc_measurement WHERE qc_run_id = :run ORDER BY value_numeric
                            """).param("run", id(run)).query(String.class).list();
            assertThat(stored)
                    .as("milli-OD, z-score, number of rules")
                    .containsExactly("LIMIT 0 no z 0", "LIMIT 90 no z 0", "LIMIT 4000 no z 0", "LIMIT 4000 no z 0");
        }

        @Test
        void aTextValueOnALimitControlIsAValueKindError() throws Exception {
            Elisa elisa = elisa();

            assertThat(errors(postQcAs(
                            SEROLOGY_ENTRY,
                            QC_RUNS,
                            "serology",
                            runBody(
                                    elisa.test(),
                                    elisa.runAt(),
                                    List.of(reading(elisa.levels().get(3), "POSITIVE"))))))
                    .containsExactly("readings[0].value: must be a number for this control");
        }
    }

    // ---- the range never swallows a real QC failure ----

    @Test
    void aReadingAtAboutPlusSixSdInsideTheRangeIsStoredFlaggedAndItsRunRejectedWithAReview() throws Exception {
        Configured glucose = glucose();
        QcCounts before = qcCounts(glucose.test());

        // 5.0 + 6 x 0.15 = 5.9 mmol/L: inside 0.5-60.0, six target SDs above the level 1 mean.
        JsonNode run = enterRun(
                HAEM_CHEM_ENTRY,
                glucose.test(),
                glucose.runAt(),
                List.of(reading(glucose.level1(), 5.9), reading(glucose.level2(), 15.0)));

        assertThat(run.get("status").asString()).isEqualTo("REJECTED");
        assertThat(run.get("reviewState").asString()).isEqualTo("OPEN");
        JsonNode flagged = run.at("/readings/0");
        assertThat(flagged.get("zScore").decimalValue()).isEqualByComparingTo("6");
        assertThat(strings(flagged.get("violations"))).containsExactly("1-2s", "1-3s");
        assertThat(qcCounts(glucose.test()).readings()).isEqualTo(before.readings() + 2);
        assertThat(jdbc.sql("SELECT value_numeric FROM qc_measurement WHERE id = :id")
                        .param("id", UUID.fromString(flagged.get("id").asString()))
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("5.9");
        assertThat(jdbc.sql("SELECT status || '/' || review_state FROM qc_run WHERE id = :id")
                        .param("id", id(run))
                        .query(String.class)
                        .single())
                .isEqualTo("REJECTED/OPEN");
    }

    @Test
    void aPastDatedEntryOnAPreviousLotAtMinusThreePointFiveSdIsAccepted() throws Exception {
        // The seed's previous glucose level 1 lot: target 5.0 - 0.8 x 0.15 = 4.88, SD 0.15; -3.5 SD is 4.355.
        Configured previous = configured("glucose", "4.880", "0.15", "14.680", "0.4");

        JsonNode run = enterRun(
                HAEM_CHEM_ENTRY,
                previous.test(),
                previous.runAt(),
                List.of(reading(previous.level1(), 4.355), reading(previous.level2(), 14.68)));

        assertThat(run.at("/readings/0/zScore").decimalValue()).isEqualByComparingTo("-3.5");
        assertThat(strings(run.at("/readings/0/violations"))).containsExactly("1-2s", "1-3s");
        assertThat(run.get("status").asString()).isEqualTo("REJECTED");
    }

    // ---- privacy: the range is never told to a caller who may not enter there ----

    @Test
    void aCallerWithoutQcEnterGets403WithoutTheRange() throws Exception {
        Configured glucose = glucose();
        QcCounts before = qcCounts(glucose.test());

        MvcResult refused = postWithKey(
                SEROLOGY_ENTRY,
                QC_RUNS,
                runBody(glucose.test(), glucose.runAt(), List.of(reading(glucose.level1(), 99999))),
                UUID.randomUUID().toString());

        assertThat(refused.getResponse().getStatus())
                .as(refused.getResponse().getContentAsString())
                .isEqualTo(403);
        assertThat(refused.getResponse().getContentAsString())
                .doesNotContain("between")
                .doesNotContain("mmol/L");
        assertThat(qcCounts(glucose.test())).isEqualTo(before);
    }

    @Test
    void addingAnOutOfRangeReadingToAnotherDepartmentsRunIs404WithoutTheRange() throws Exception {
        Configured glucose = glucose();
        JsonNode run =
                enterRun(HAEM_CHEM_ENTRY, glucose.test(), glucose.runAt(), List.of(reading(glucose.level1(), 5.0)));
        QcCounts before = qcCounts(glucose.test());

        MvcResult refused =
                postQcAs(SEROLOGY_ENTRY, readingsPath(id(run)), "serology", reading(glucose.level2(), 99999));

        assertThat(refused.getResponse().getStatus())
                .as(refused.getResponse().getContentAsString())
                .isEqualTo(404);
        assertThat(refused.getResponse().getContentAsString())
                .doesNotContain("between")
                .doesNotContain("mmol/L");
        assertThat(qcCounts(glucose.test())).isEqualTo(before);
    }

    @Test
    void kitControlsAreUnaffected() throws Exception {
        QcTest kit = kitTest(SEROLOGY);
        UUID positive = kitLot(kit, "Positive control", "POS");

        JsonNode run = enterRun(SEROLOGY_ENTRY, kit, T, List.of(reading(positive, "POS")));

        assertThat(run.get("status").asString()).isEqualTo("ACCEPTED");
    }

    @Test
    void aNumericTestWithoutAConfiguredFormHasNoRangeAndSaysSoInOneWarning(CapturedOutput output) throws Exception {
        // A test made by a fixture is not in the configuration files, so it has no current form and no range.
        QcTest test = numericTest(HAEM_CHEM);
        UUID level1 = numericLot(test, 1);
        UUID level2 = numericLot(test, 2);
        int start = output.getOut().length();

        JsonNode run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 100.25)));
        addReading(HAEM_CHEM_ENTRY, test, id(run), reading(level2, 200.75));

        assertThat(run.get("status").asString()).isEqualTo("ACCEPTED");
        List<String> warnings = output.getOut()
                .substring(start)
                .lines()
                .filter(line -> line.contains("without a plausible range check"))
                .toList();
        assertThat(warnings)
                .as("one line per save, naming the test code only")
                .hasSize(2)
                .allSatisfy(line -> assertThat(line)
                        .contains("WARN")
                        .contains("test " + test.code() + " ")
                        .doesNotContain("100.25")
                        .doesNotContain("200.75")
                        .doesNotContain(id(run).toString()));

        // A configured test with its range logs nothing.
        Configured glucose = glucose();
        int configuredStart = output.getOut().length();
        enterRun(HAEM_CHEM_ENTRY, glucose.test(), glucose.runAt(), List.of(reading(glucose.level1(), 5.0)));
        assertThat(output.getOut().substring(configuredStart)).doesNotContain("without a plausible range check");
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asString()));
        return values;
    }
}

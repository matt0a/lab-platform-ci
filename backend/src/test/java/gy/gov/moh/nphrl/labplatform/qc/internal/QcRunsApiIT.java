package gy.gov.moh.nphrl.labplatform.qc.internal;

import static gy.gov.moh.nphrl.labplatform.LockWaits.awaitBlockedBy;
import static gy.gov.moh.nphrl.labplatform.SqlFixtures.utc;
import static gy.gov.moh.nphrl.labplatform.qc.internal.QcRunRowLocks.bumpRunVersionAndHoldIt;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import gy.gov.moh.nphrl.labplatform.CreateHooks;
import gy.gov.moh.nphrl.labplatform.OffsetPagingRejection;
import gy.gov.moh.nphrl.labplatform.qc.QcMeasurementRecorded;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparationState;
import gy.gov.moh.nphrl.labplatform.qc.QcPreparingException;
import gy.gov.moh.nphrl.labplatform.qc.QcReadiness;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import java.sql.Connection;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * QC runs and readings through the API (plan S2.6a), written against the S2.6a acceptance list, on PostgreSQL 17 with
 * the whole application:
 *
 * <ul>
 *   <li>entry: a run with both levels in one transaction, evaluated in it (z-scores, violations, derived status,
 *       review state), a 1-3s value flagged and the run REJECTED with review OPEN, a missing level added later,
 *       categorical kit controls;
 *   <li>validation: a lot of another test, not in use on the run's date or repeating a level, a value of the wrong
 *       kind: 400 with field errors and nothing written;
 *   <li>isolation: another department's lot or run is 404 and writes nothing; reads of another department are 404;
 *       Admin cannot enter QC (D36); QC_READ alone cannot enter;
 *   <li>the S1.8b set on the whole operation: concurrent replay, a lost response then a retry, a failure injected
 *       mid-transaction (no run, no readings, no audit or idempotency row), key reuse, a replay after access was
 *       revoked; the single retry on a stale version (S2.3a) and 409 after a second one; survival across a restart is
 *       {@code QcRunRestartIT};
 *   <li>the QC readiness contract on every read (S2.5): 503 with {@code Retry-After} while PREPARING, FAILED or
 *       DISABLED, the evaluated values after recovery to READY;
 *   <li>keyset paging of the runs list with {@code cursor} (plan M1.11): every run once and in order both ways, ties
 *       on the run time broken by id, filters and the department on every page, a replayed or forged cursor only a
 *       position, and the readiness contract on a cursor page.
 * </ul>
 */
@ExtendWith(OutputCaptureExtension.class)
class QcRunsApiIT extends QcApiSupport {

    private static final Duration WAIT = Duration.ofSeconds(30);

    @Autowired
    private CreateHooks.Hook hook;

    @Autowired
    private QcReadinessSwitch.Switch readiness;

    @Autowired
    private QcBackfill backfill;

    @Autowired
    private DataSource dataSource;

    @AfterEach
    void restore() {
        hook.disarm();
        readiness.release();
    }

    // ---- entry ----

    @Nested
    class Entry {

        @Test
        void aRunWithBothLevelsIsCreatedAndEvaluatedInOneTransaction() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID level2 = numericLot(test, 2);
            QcCounts before = qcCounts(test);
            String token = tokenFor(HAEM_CHEM_ENTRY);
            String key = issueKeyWithToken(token, QC_KIND, test.department());

            MvcResult created = postWithTokenAndKey(
                    token, QC_RUNS, runBody(test, T, List.of(reading(level2, 199), reading(level1, 100.5))), key);

            assertThat(created.getResponse().getStatus())
                    .as(created.getResponse().getContentAsString())
                    .isEqualTo(201);
            JsonNode run = json(created);
            assertThat(run.get("department").asString()).isEqualTo("haem-chem");
            assertThat(run.get("test").asString()).isEqualTo(test.code());
            assertThat(Instant.parse(run.get("runAt").asString())).isEqualTo(T);
            assertThat(run.get("status").asString()).isEqualTo("ACCEPTED");
            assertThat(run.get("reviewState").asString()).isEqualTo("NONE");
            JsonNode readings = run.get("readings");
            assertThat(readings).hasSize(2);
            assertThat(readings.get(0).get("level").asInt()).isEqualTo(1);
            assertThat(readings.get(0).get("lotId").asString()).isEqualTo(level1.toString());
            assertThat(readings.get(0).get("controlType").asString()).isEqualTo("numeric");
            assertThat(readings.get(0).get("zScore").decimalValue()).isEqualByComparingTo("0.5");
            assertThat(readings.get(0).get("violations")).isEmpty();
            assertThat(readings.get(0).get("evaluatedAt").isNull()).isFalse();
            assertThat(readings.get(1).get("level").asInt()).isEqualTo(2);
            assertThat(readings.get(1).get("zScore").decimalValue()).isEqualByComparingTo("-1");
            assertThat(Instant.parse(readings.get(1).get("measuredAt").asString()))
                    .as("every reading is measured at the run's time")
                    .isEqualTo(T);

            assertThat(qcCounts(test))
                    .isEqualTo(new QcCounts(
                            before.runs() + 1,
                            before.readings() + 2,
                            before.qcAuditRows() + 2,
                            before.idempotencyRecords() + 1));
            assertThat(auditActionsOfRun(id(run)))
                    .containsExactly("QC_MEASUREMENT_RECORDED", "QC_MEASUREMENT_RECORDED");
            JsonNode operation = json(getWithToken(token, OPERATIONS + "/" + key));
            assertThat(operation.get("status").asString()).isEqualTo("COMPLETED");
            assertThat(operation.get("kind").asString()).isEqualTo(QC_KIND);
            assertThat(operation.at("/resource/href").asString()).isEqualTo(QC_RUNS + "/" + id(run));
            MvcResult recovered =
                    getWithToken(token, operation.at("/resource/href").asString());
            assertThat(recovered.getResponse().getStatus()).isEqualTo(200);
            assertThat(json(recovered)).isEqualTo(run);
        }

        @Test
        void aOneThreeSValueIsFlaggedAndTheRunIsRejectedWithItsReviewOpen() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID level2 = numericLot(test, 2);

            JsonNode run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 103.4), reading(level2, 200)));

            assertThat(run.get("status").asString()).isEqualTo("REJECTED");
            assertThat(run.get("reviewState").asString()).isEqualTo("OPEN");
            JsonNode flagged = run.at("/readings/0");
            assertThat(flagged.get("zScore").decimalValue()).isEqualByComparingTo("3.4");
            assertThat(strings(flagged.get("violations"))).containsExactly("1-2s", "1-3s");
            assertThat(run.at("/readings/1/violations")).isEmpty();
            assertThat(jdbc.sql("SELECT status || '/' || review_state FROM qc_run WHERE id = :id")
                            .param("id", id(run))
                            .query(String.class)
                            .single())
                    .isEqualTo("REJECTED/OPEN");
            assertThat(auditActionsOfRun(id(run)))
                    .containsExactlyInAnyOrder(
                            "QC_MEASUREMENT_RECORDED", "QC_MEASUREMENT_RECORDED", "QC_RUN_REJECT_RULES_ADDED");
        }

        @Test
        void aMissingLevelIsAddedLaterAndTheRunReevaluated() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID level2 = numericLot(test, 2);
            JsonNode first = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 102.5)));
            assertThat(first.get("status").asString()).isEqualTo("WARNING");

            JsonNode run = addReading(HAEM_CHEM_ENTRY, test, id(first), reading(level2, 197.5));

            assertThat(id(run)).isEqualTo(id(first));
            assertThat(run.get("readings")).hasSize(2);
            assertThat(strings(run.at("/readings/1/violations")))
                    .as("within-run R-4s on the reading that completes the pair")
                    .contains("R-4s");
            assertThat(run.get("status").asString()).isEqualTo("REJECTED");
            assertThat(run.get("reviewState").asString()).isEqualTo("OPEN");
            assertThat(Instant.parse(run.at("/readings/1/measuredAt").asString()))
                    .isEqualTo(T);
        }

        @Test
        void kitControlsAreEnteredAsCodesAndAMismatchRejectsTheRun() throws Exception {
            QcTest test = kitTest(SEROLOGY);
            UUID positive = kitLot(test, "Positive control", "POS");
            UUID negative = kitLot(test, "Negative control", "NEG");

            JsonNode passed =
                    enterRun(SEROLOGY_ENTRY, test, T, List.of(reading(positive, "POS"), reading(negative, "NEG")));
            JsonNode failed = enterRun(
                    SEROLOGY_ENTRY,
                    test,
                    T.plus(1, ChronoUnit.DAYS),
                    List.of(reading(positive, "NEG"), reading(negative, "NEG")));

            assertThat(passed.get("status").asString()).isEqualTo("ACCEPTED");
            assertThat(passed.get("readings")).allSatisfy(reading -> {
                assertThat(reading.get("controlType").asString()).isEqualTo("categorical");
                assertThat(reading.get("zScore").isNull()).isTrue();
                assertThat(reading.get("valueNumeric").isNull()).isTrue();
                assertThat(reading.get("level").isNull()).isTrue();
                assertThat(reading.get("violations")).isEmpty();
            });
            assertThat(passed.at("/readings/0/controlName").asString()).isEqualTo("Negative control");
            assertThat(failed.get("status").asString()).isEqualTo("REJECTED");
            assertThat(failed.get("reviewState").asString()).isEqualTo("OPEN");
            JsonNode mismatch = failed.at("/readings/1");
            assertThat(mismatch.get("controlName").asString()).isEqualTo("Positive control");
            assertThat(mismatch.get("valueText").asString()).isEqualTo("NEG");
            assertThat(mismatch.get("expectedValue").asString()).isEqualTo("POS");
            assertThat(strings(mismatch.get("violations"))).containsExactly("KIT_CONTROL_MISMATCH");
        }

        @Test
        void aKitControlNeedsACodeAndANumericLevelANumber() throws Exception {
            QcTest kit = kitTest(SEROLOGY);
            UUID positive = kitLot(kit, "Positive control", "POS");
            QcTest numeric = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(numeric, 1);
            QcCounts kitBefore = qcCounts(kit);
            QcCounts numericBefore = qcCounts(numeric);

            assertThat(fieldErrors(postQcAs(
                            SEROLOGY_ENTRY, QC_RUNS, kit.department(), runBody(kit, T, List.of(reading(positive, 1))))))
                    .containsExactly("readings[0].value");
            assertThat(fieldErrors(postQcAs(
                            SEROLOGY_ENTRY,
                            QC_RUNS,
                            kit.department(),
                            runBody(kit, T, List.of(reading(positive, "pos"))))))
                    .containsExactly("readings[0].value");
            assertThat(fieldErrors(postQcAs(
                            HAEM_CHEM_ENTRY,
                            QC_RUNS,
                            numeric.department(),
                            runBody(numeric, T, List.of(reading(level1, "100.5"))))))
                    .containsExactly("readings[0].value");
            assertThat(fieldErrors(postQcAs(
                            HAEM_CHEM_ENTRY,
                            QC_RUNS,
                            numeric.department(),
                            runBody(numeric, T, List.of(reading(level1, true))))))
                    .containsExactly("readings[0].value");

            assertThat(qcCounts(kit)).isEqualTo(kitBefore);
            assertThat(qcCounts(numeric)).isEqualTo(numericBefore);
        }
    }

    // ---- limit controls (S3.13 U4a5, D107: the HIV Ag/Ab ELISA) ----

    @Nested
    class LimitControls {

        /**
         * Rows 17 and 18: every ELISA reading of the create, add-reading, get-run and list-runs responses carries
         * {@code controlType "limit"}, its level and its control name, no z-score, expected value or text; the
         * antigen positive control on its limit (0.900) rejects the run with KIT_LIMIT on level 4 and opens the review.
         */
        @Test
        void limitReadingsCarryTheirTypeLevelAndNameAndAReadingOnTheKitLimitRejectsTheRun() throws Exception {
            QcTest test = kitTest(SEROLOGY);
            List<UUID> lots = elisaLots(test);

            JsonNode created = enterRun(
                    SEROLOGY_ENTRY,
                    test,
                    T,
                    List.of(
                            reading(lots.get(2), new java.math.BigDecimal("0.901")),
                            reading(lots.get(0), new java.math.BigDecimal("0.149")),
                            reading(lots.get(1), new java.math.BigDecimal("0.169"))));
            assertThat(created.get("status").asString()).isEqualTo("ACCEPTED");
            assertThat(created.get("reviewState").asString()).isEqualTo("NONE");
            assertLimitReadings(created, List.of(1, 2, 3));

            JsonNode added = addReading(
                    SEROLOGY_ENTRY, test, id(created), reading(lots.get(3), new java.math.BigDecimal("0.900")));
            assertThat(added.get("status").asString()).isEqualTo("REJECTED");
            assertThat(added.get("reviewState").asString()).isEqualTo("OPEN");
            assertLimitReadings(added, List.of(1, 2, 3, 4));
            assertThat(strings(added.at("/readings/3/violations"))).containsExactly("KIT_LIMIT");
            assertThat(added.at("/readings/3/controlName").asString()).isEqualTo("Antigen positive control");
            assertThat(added.at("/readings/3/valueNumeric").decimalValue()).isEqualByComparingTo("0.900");
            for (int i = 0; i < 3; i++) {
                assertThat(added.at("/readings/" + i + "/violations"))
                        .as("level %d", i + 1)
                        .isEmpty();
            }
            assertThat(auditActionsOfRun(id(created))).contains("QC_RUN_REJECT_RULES_ADDED");

            JsonNode got = json(getAs(SEROLOGY_ENTRY, QC_RUNS + "/" + id(created)));
            assertLimitReadings(got, List.of(1, 2, 3, 4));
            assertThat(got).isEqualTo(added);
            JsonNode listed = json(getAs(SEROLOGY_HEAD, QC_RUNS + "?department=serology&test=" + test.code()));
            assertThat(listed.get("items")).hasSize(1);
            assertLimitReadings(listed.at("/items/0"), List.of(1, 2, 3, 4));

            // Row 18: a whole run entered at once with the antigen positive control on its limit.
            JsonNode onTheLimit = enterRun(
                    SEROLOGY_ENTRY,
                    test,
                    T.plus(1, ChronoUnit.DAYS),
                    List.of(
                            reading(lots.get(0), new java.math.BigDecimal("0.065")),
                            reading(lots.get(1), new java.math.BigDecimal("0.080")),
                            reading(lots.get(2), new java.math.BigDecimal("2.100")),
                            reading(lots.get(3), new java.math.BigDecimal("0.900"))));
            assertThat(onTheLimit.get("status").asString()).isEqualTo("REJECTED");
            assertThat(onTheLimit.get("reviewState").asString()).isEqualTo("OPEN");
            assertLimitReadings(onTheLimit, List.of(1, 2, 3, 4));
            List<String> rules = new ArrayList<>();
            onTheLimit
                    .get("readings")
                    .forEach(reading -> rules.add(
                            reading.get("level").asInt() + ":" + String.join(",", strings(reading.get("violations")))));
            assertThat(rules).containsExactly("1:", "2:", "3:", "4:KIT_LIMIT");
        }

        @Test
        void aLimitControlNeedsANumberAndATextValueIs400AndWritesNothing() throws Exception {
            QcTest test = kitTest(SEROLOGY);
            List<UUID> lots = elisaLots(test);
            QcCounts before = qcCounts(test);

            assertThat(fieldErrors(postQcAs(
                            SEROLOGY_ENTRY,
                            QC_RUNS,
                            test.department(),
                            runBody(test, T, List.of(reading(lots.get(3), "0.900"))))))
                    .containsExactly("readings[0].value");
            assertThat(fieldErrors(postQcAs(
                            SEROLOGY_ENTRY,
                            QC_RUNS,
                            test.department(),
                            runBody(test, T, List.of(reading(lots.get(3), "POSITIVE"))))))
                    .containsExactly("readings[0].value");
            assertThat(qcCounts(test)).isEqualTo(before);
        }

        /**
         * Row 17: the configured HIV Ag/Ab ELISA's limit lots list their side, limit, unit (OD, from the form's value
         * field) and decimals (3); numeric and kit lots carry none of these; a Haem/Chem user gets 404.
         */
        @Test
        void theLotsLookupGivesALimitLotsSideLimitUnitAndDecimals() throws Exception {
            UUID testId = jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = :code")
                    .param("department", SEROLOGY)
                    .param("code", "hiv_elisa")
                    .query(UUID.class)
                    .single();
            QcTest elisa = new QcTest(SEROLOGY, "serology", testId, "hiv_elisa");
            // Lots of their own, in use on one far day only, so other tests' lots and runs are never affected.
            Instant day = Instant.parse("2003-01-01T12:00:00Z")
                    .plus(java.util.concurrent.ThreadLocalRandom.current().nextInt(3000), ChronoUnit.DAYS);
            Instant from = day.minus(12, ChronoUnit.HOURS);
            Instant to = day.plus(12, ChronoUnit.HOURS);
            List<UUID> ours = List.of(
                    limitLot(elisa, 1, "Negative control mean", "BELOW", "0.150", from, to),
                    limitLot(elisa, 2, "Highest negative control", "BELOW", "0.170", from, to),
                    limitLot(elisa, 3, "Antibody positive control", "ABOVE", "0.900", from, to),
                    limitLot(elisa, 4, "Antigen positive control", "ABOVE", "0.900", from, to));

            JsonNode lots = json(getAs(SEROLOGY_ENTRY, QC_LOTS + "?department=serology&test=hiv_elisa"));

            assertThat(lots)
                    .as("every lot of the ELISA is a limit lot with its unit and decimals")
                    .allSatisfy(lot -> {
                        assertThat(lot.get("controlType").asString()).isEqualTo("limit");
                        assertThat(lot.get("unit").asString()).isEqualTo("OD");
                        assertThat(lot.get("displayDecimals").asInt()).isEqualTo(3);
                    });
            List<String> mine = new ArrayList<>();
            lots.forEach(lot -> {
                if (ours.contains(UUID.fromString(lot.get("id").asString()))) {
                    mine.add(lot.get("level").asInt() + "|"
                            + lot.get("controlName").asString() + "|"
                            + lot.get("limitSide").asString() + "|"
                            // Compared as a number: the JSON reader does not keep trailing zeros.
                            + lot.get("limitValue")
                                    .decimalValue()
                                    .stripTrailingZeros()
                                    .toPlainString() + "|"
                            + lot.get("targetMean").isNull() + "|"
                            + lot.get("targetSd").isNull() + "|"
                            + lot.get("expectedValue").isNull());
                }
            });
            assertThat(mine)
                    .containsExactly(
                            "1|Negative control mean|below|0.15|true|true|true",
                            "2|Highest negative control|below|0.17|true|true|true",
                            "3|Antibody positive control|above|0.9|true|true|true",
                            "4|Antigen positive control|above|0.9|true|true|true");

            // Numeric and kit lots carry no limit fields.
            QcTest numeric = numericTest(HAEM_CHEM);
            numericLot(numeric, 1);
            QcTest kit = kitTest(SEROLOGY);
            kitLot(kit, "Positive control", "POS");
            JsonNode numericLots =
                    json(getAs(HAEM_CHEM_ENTRY, QC_LOTS + "?department=haem-chem&test=" + numeric.code()));
            JsonNode kitLots = json(getAs(SEROLOGY_ENTRY, QC_LOTS + "?department=serology&test=" + kit.code()));
            for (JsonNode lot : List.of(numericLots.get(0), kitLots.get(0))) {
                for (String field : List.of("limitSide", "limitValue", "unit", "displayDecimals")) {
                    assertThat(lot.has(field)).as(field).isTrue();
                    assertThat(lot.get(field).isNull()).as(field).isTrue();
                }
            }

            // Isolation: another department's user gets 404, the same as for an unknown department.
            MvcResult foreign = getAs(HAEM_CHEM_ENTRY, QC_LOTS + "?department=serology&test=hiv_elisa");
            assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
            assertThat(withoutInstance(foreign))
                    .isEqualTo(withoutInstance(
                            getAs(HAEM_CHEM_ENTRY, QC_LOTS + "?department=no-such-department&test=hiv_elisa")));
            assertThat(foreign.getResponse().getContentAsString()).doesNotContain("HIVE");
        }

        @Test
        void anotherDepartmentsLimitRunIsNotFound() throws Exception {
            QcTest test = kitTest(SEROLOGY);
            List<UUID> lots = elisaLots(test);
            JsonNode run =
                    enterRun(SEROLOGY_ENTRY, test, T, List.of(reading(lots.get(3), new java.math.BigDecimal("0.840"))));

            MvcResult foreign = getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + id(run));
            assertThat(foreign.getResponse().getStatus()).isEqualTo(404);
            assertThat(withoutInstance(foreign))
                    .isEqualTo(withoutInstance(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + UUID.randomUUID())));
            assertThat(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "?department=serology&test=" + test.code())
                            .getResponse()
                            .getStatus())
                    .isEqualTo(404);
            assertThat(json(getAs(DIRECTOR, QC_RUNS + "/" + id(run)))
                            .at("/readings/0/controlType")
                            .asString())
                    .isEqualTo("limit");
        }

        /**
         * S3.13 U4a review: a Microbiology user (QC_READ in Microbiology only) gets, for a Serology ELISA run, the
         * answer for an unknown run, and for Serology's ELISA runs and lots the answer for an unknown department, with
         * no value, lot number or control name in any of them.
         */
        @Test
        void aMicrobiologyUserGetsTheUnknownAnswerForAnElisaRunItsRunsAndItsLots() throws Exception {
            QcTest test = kitTest(SEROLOGY);
            List<UUID> lots = elisaLots(test);
            JsonNode run =
                    enterRun(SEROLOGY_ENTRY, test, T, List.of(reading(lots.get(3), new java.math.BigDecimal("0.840"))));

            for (String micro : List.of(MICRO_HEAD, MICRO_ENTRY)) {
                MvcResult byId = getAs(micro, QC_RUNS + "/" + id(run));
                assertThat(byId.getResponse().getStatus()).as(micro).isEqualTo(404);
                assertThat(withoutInstance(byId))
                        .as(micro)
                        .isEqualTo(withoutInstance(getAs(micro, QC_RUNS + "/" + UUID.randomUUID())));
                assertThat(byId.getResponse().getContentAsString()).as(micro).doesNotContain(test.code());

                MvcResult runs = getAs(micro, QC_RUNS + "?department=serology&test=" + test.code());
                assertThat(runs.getResponse().getStatus()).as(micro).isEqualTo(404);
                assertThat(withoutInstance(runs))
                        .as(micro)
                        .isEqualTo(withoutInstance(
                                getAs(micro, QC_RUNS + "?department=no-such-department&test=" + test.code())));

                MvcResult limitLots = getAs(micro, QC_LOTS + "?department=serology&test=" + test.code());
                assertThat(limitLots.getResponse().getStatus()).as(micro).isEqualTo(404);
                assertThat(withoutInstance(limitLots))
                        .as(micro)
                        .isEqualTo(withoutInstance(
                                getAs(micro, QC_LOTS + "?department=no-such-department&test=" + test.code())));

                for (MvcResult answer : List.of(byId, runs, limitLots)) {
                    assertThat(answer.getResponse().getContentAsString())
                            .as(micro)
                            .doesNotContain("0.840", "0.900", "HIVE", "Antigen positive control");
                }
            }
            assertThat(json(getAs(SEROLOGY_HEAD, QC_RUNS + "/" + id(run)))
                            .at("/readings/0/controlType")
                            .asString())
                    .as("the run's own department still sees it")
                    .isEqualTo("limit");
        }

        private void assertLimitReadings(JsonNode run, List<Integer> levels) {
            JsonNode readings = run.get("readings");
            assertThat(readings).hasSize(levels.size());
            List<String> names = List.of(
                    "Negative control mean",
                    "Highest negative control",
                    "Antibody positive control",
                    "Antigen positive control");
            for (int i = 0; i < levels.size(); i++) {
                JsonNode reading = readings.get(i);
                int level = levels.get(i);
                assertThat(reading.get("controlType").asString())
                        .as("level %d", level)
                        .isEqualTo("limit");
                assertThat(reading.get("level").asInt()).isEqualTo(level);
                assertThat(reading.get("controlName").asString()).isEqualTo(names.get(level - 1));
                assertThat(reading.get("zScore").isNull()).as("no z-score").isTrue();
                assertThat(reading.get("expectedValue").isNull()).isTrue();
                assertThat(reading.get("valueText").isNull()).isTrue();
                assertThat(reading.get("valueNumeric").isNumber()).isTrue();
                assertThat(reading.get("evaluatedAt").isNull()).isFalse();
            }
        }
    }

    // ---- validation ----

    @Nested
    class Validation {

        @Test
        void aLotOfAnotherTestOrADuplicateLevelIs400WithFieldErrorsAndWritesNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID secondLevel1 = numericLot(test, 1);
            UUID otherTestLot = numericLot(numericTest(HAEM_CHEM), 2);
            QcCounts before = qcCounts(test);

            List<String> otherTest = fieldErrors(postQcAs(
                    HAEM_CHEM_ENTRY,
                    QC_RUNS,
                    test.department(),
                    runBody(test, T, List.of(reading(level1, 100), reading(otherTestLot, 200)))));
            List<String> sameLot = fieldErrors(postQcAs(
                    HAEM_CHEM_ENTRY,
                    QC_RUNS,
                    test.department(),
                    runBody(test, T, List.of(reading(level1, 100), reading(level1, 101)))));
            List<String> sameLevel = fieldErrors(postQcAs(
                    HAEM_CHEM_ENTRY,
                    QC_RUNS,
                    test.department(),
                    runBody(test, T, List.of(reading(level1, 100), reading(secondLevel1, 101)))));

            assertThat(otherTest).containsExactly("readings[1].lotId");
            assertThat(sameLot).containsExactly("readings[1].lotId");
            assertThat(sameLevel).containsExactly("readings[1].lotId");
            assertThat(qcCounts(test)).isEqualTo(before);
        }

        @Test
        void addingALevelTheRunAlreadyHasIs400AndWritesNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID secondLevel1 = numericLot(test, 1);
            JsonNode run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 100)));
            QcCounts before = qcCounts(test);

            assertThat(fieldErrors(postQcAs(HAEM_CHEM_ENTRY, readingsPath(id(run)), "haem-chem", reading(level1, 101))))
                    .containsExactly("lotId");
            assertThat(fieldErrors(
                            postQcAs(HAEM_CHEM_ENTRY, readingsPath(id(run)), "haem-chem", reading(secondLevel1, 101))))
                    .containsExactly("lotId");
            assertThat(qcCounts(test)).isEqualTo(before);
        }

        @Test
        void aLotNotInUseOnTheRunsDateIs400AndWritesNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID notYet = numericLot(test, 1, T.plusSeconds(1), null);
            UUID retired = numericLot(test, 2, T.minus(60, ChronoUnit.DAYS), T);
            UUID current = numericLot(test, 2, T, null);
            QcCounts before = qcCounts(test);

            assertThat(fieldErrors(postQcAs(
                            HAEM_CHEM_ENTRY,
                            QC_RUNS,
                            test.department(),
                            runBody(test, T, List.of(reading(notYet, 100), reading(retired, 200))))))
                    .containsExactly("readings[0].lotId", "readings[1].lotId");
            assertThat(qcCounts(test)).isEqualTo(before);

            JsonNode run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(current, 200)));
            assertThat(run.at("/readings/0/lotId").asString())
                    .as("valid_from is inclusive")
                    .isEqualTo(current.toString());
        }

        @Test
        void missingOrInvalidFieldsAreFieldErrorsAndWriteNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            QcCounts before = qcCounts(test);

            Map<String, Object> empty = new java.util.LinkedHashMap<>();
            empty.put("department", "haem-chem");
            assertThat(fieldErrors(postQcAs(HAEM_CHEM_ENTRY, QC_RUNS, "haem-chem", empty)))
                    .containsExactlyInAnyOrder("testCode", "runAt", "readings");
            assertThat(fieldErrors(postQcAs(HAEM_CHEM_ENTRY, QC_RUNS, "haem-chem", runBody(test, T, List.of()))))
                    .containsExactly("readings");
            assertThat(fieldErrors(postQcAs(
                            HAEM_CHEM_ENTRY, QC_RUNS, "haem-chem", runBody(test, T, List.of(reading(null, null))))))
                    .containsExactlyInAnyOrder("readings[0].lotId", "readings[0].value");
            assertThat(fieldErrors(postQcAs(
                            HAEM_CHEM_ENTRY,
                            QC_RUNS,
                            "haem-chem",
                            runBody(test, Instant.now().plus(1, ChronoUnit.HOURS), List.of(reading(level1, 100))))))
                    .containsExactly("runAt");
            Map<String, Object> unknownMember = runBody(test, T, List.of(reading(level1, 100)));
            unknownMember.put("comment", "x");
            assertThat(fieldErrors(postQcAs(HAEM_CHEM_ENTRY, QC_RUNS, "haem-chem", unknownMember)))
                    .containsExactly("comment");
            assertThat(qcCounts(test)).isEqualTo(before);
        }

        @Test
        void anUnknownTestIs404AndWritesNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            Map<String, Object> body = runBody(test, T, List.of(reading(level1, 100)));
            body.put("testCode", "no_such_test");
            QcCounts before = qcCounts(test);

            MvcResult result = postQcAs(HAEM_CHEM_ENTRY, QC_RUNS, "haem-chem", body);

            assertThat(result.getResponse().getStatus()).isEqualTo(404);
            assertThat(qcCounts(test)).isEqualTo(before);
        }
    }

    // ---- department isolation ----

    @Nested
    class Isolation {

        @Test
        void anotherDepartmentsLotIsNotFoundAndWritesNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            QcTest serology = kitTest(SEROLOGY);
            UUID serologyLot = kitLot(serology, "Positive control", "POS");
            QcCounts before = qcCounts(test);
            JsonNode run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 100)));
            QcCounts afterRun = qcCounts(test);

            MvcResult create = postQcAs(
                    HAEM_CHEM_ENTRY,
                    QC_RUNS,
                    "haem-chem",
                    runBody(test, T, List.of(reading(level1, 100), reading(serologyLot, "POS"))));
            MvcResult add = postQcAs(HAEM_CHEM_ENTRY, readingsPath(id(run)), "haem-chem", reading(serologyLot, "POS"));
            MvcResult unknown =
                    postQcAs(HAEM_CHEM_ENTRY, readingsPath(id(run)), "haem-chem", reading(UUID.randomUUID(), 1));

            for (MvcResult refused : List.of(create, add, unknown)) {
                assertThat(refused.getResponse().getStatus())
                        .as(refused.getResponse().getContentAsString())
                        .isEqualTo(404);
                assertThat(refused.getResponse().getContentAsString()).doesNotContain(serologyLot.toString());
            }
            assertThat(withoutInstance(add)).isEqualTo(withoutInstance(unknown));
            assertThat(afterRun.runs()).isEqualTo(before.runs() + 1);
            assertThat(qcCounts(test)).isEqualTo(afterRun);
            assertThat(qcCounts(serology).readings()).isZero();
        }

        @Test
        void anotherDepartmentsRunIsNotFoundAndWritesNothing() throws Exception {
            QcTest serology = kitTest(SEROLOGY);
            UUID positive = kitLot(serology, "Positive control", "POS");
            UUID negative = kitLot(serology, "Negative control", "NEG");
            JsonNode run = enterRun(SEROLOGY_ENTRY, serology, T, List.of(reading(positive, "POS")));
            QcCounts before = qcCounts(serology);

            MvcResult foreign = postQcAs(HAEM_CHEM_ENTRY, readingsPath(id(run)), "haem-chem", reading(negative, "NEG"));
            MvcResult unknown =
                    postQcAs(HAEM_CHEM_ENTRY, readingsPath(UUID.randomUUID()), "haem-chem", reading(negative, "NEG"));
            MvcResult malformed =
                    postQcAs(HAEM_CHEM_ENTRY, QC_RUNS + "/not-a-run/readings", "haem-chem", reading(negative, "NEG"));
            MvcResult read = getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + id(run));
            MvcResult unknownRead = getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + UUID.randomUUID());

            for (MvcResult refused : List.of(foreign, unknown, malformed, read, unknownRead)) {
                assertThat(refused.getResponse().getStatus())
                        .as(refused.getResponse().getContentAsString())
                        .isEqualTo(404);
            }
            assertThat(withoutInstance(foreign)).isEqualTo(withoutInstance(unknown));
            assertThat(withoutInstance(read)).isEqualTo(withoutInstance(unknownRead));
            assertThat(qcCounts(serology)).isEqualTo(before);
        }

        @Test
        void enteringInADepartmentWithoutQcEnterIs403AndWritesNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            JsonNode run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 100)));
            UUID level2 = numericLot(test, 2);
            String reader = testUser("qcreader.only", Map.of(HAEM_CHEM, List.of(QC_READER_ROLE)));
            QcCounts before = qcCounts(test);

            MvcResult otherDepartment = postWithKey(
                    SEROLOGY_ENTRY,
                    QC_RUNS,
                    runBody(test, T, List.of(reading(level1, 100))),
                    UUID.randomUUID().toString());
            MvcResult readOnly = postWithTokenAndKey(
                    login(reader, SEED_PASSWORD),
                    QC_RUNS,
                    runBody(test, T, List.of(reading(level1, 100))),
                    UUID.randomUUID().toString());
            MvcResult readOnlyAdd = postWithTokenAndKey(
                    login(reader, SEED_PASSWORD),
                    readingsPath(id(run)),
                    reading(level2, 200),
                    UUID.randomUUID().toString());

            assertThat(otherDepartment.getResponse().getStatus()).isEqualTo(403);
            assertThat(readOnly.getResponse().getStatus())
                    .as("QC_READ alone: the coarse gate")
                    .isEqualTo(403);
            assertThat(readOnlyAdd.getResponse().getStatus()).isEqualTo(403);
            assertThat(qcCounts(test)).isEqualTo(before);
        }

        /** D36: Admin is read-only for lab data, QC included. */
        @Test
        void adminCannotEnterQcButCanReadIt() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            JsonNode run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 100)));
            QcCounts before = qcCounts(test);
            String token = tokenFor(ADMIN);

            MvcResult key = issueWithToken(token, QC_KIND, "haem-chem");
            MvcResult create = postWithTokenAndKey(
                    token,
                    QC_RUNS,
                    runBody(test, T, List.of(reading(level1, 100))),
                    UUID.randomUUID().toString());
            MvcResult add = postWithTokenAndKey(
                    token,
                    readingsPath(id(run)),
                    reading(numericLot(test, 2), 200),
                    UUID.randomUUID().toString());

            assertThat(key.getResponse().getStatus()).isEqualTo(403);
            assertThat(create.getResponse().getStatus()).isEqualTo(403);
            assertThat(add.getResponse().getStatus()).isEqualTo(403);
            assertThat(qcCounts(test)).isEqualTo(before);
            assertThat(getWithToken(token, QC_RUNS + "/" + id(run))
                            .getResponse()
                            .getStatus())
                    .isEqualTo(200);
        }

        @Test
        void readsOfAnotherDepartmentAreNotFoundAndListsHoldOnlyTheCallersRuns() throws Exception {
            QcTest haemChem = numericTest(HAEM_CHEM);
            JsonNode haemChemRun =
                    enterRun(HAEM_CHEM_ENTRY, haemChem, T, List.of(reading(numericLot(haemChem, 1), 100)));
            QcTest serology = kitTest(SEROLOGY);
            JsonNode serologyRun = enterRun(
                    SEROLOGY_ENTRY, serology, T, List.of(reading(kitLot(serology, "Positive control", "POS"), "POS")));

            assertThat(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "?department=serology")
                            .getResponse()
                            .getStatus())
                    .isEqualTo(404);
            assertThat(getAs(HAEM_CHEM_ENTRY, QC_LOTS + "?department=serology")
                            .getResponse()
                            .getStatus())
                    .isEqualTo(404);
            assertThat(withoutInstance(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "?department=serology")))
                    .isEqualTo(withoutInstance(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "?department=no-such-department")));

            // An unfiltered list answers only once every stored reading of the department is evaluated (S2.6a
            // review, round 2); other tests of this database write raw readings.
            evaluateStoredReadings(HAEM_CHEM);
            JsonNode own = json(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "?department=haem-chem&size=200"));
            assertThat(own.get("items"))
                    .allSatisfy(item ->
                            assertThat(item.get("department").asString()).isEqualTo("haem-chem"));
            assertThat(ids(own.get("items"))).doesNotContain(id(serologyRun));
            assertThat(ids(json(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "?department=haem-chem&test=" + haemChem.code()))
                            .get("items")))
                    .containsExactly(id(haemChemRun));
            assertThat(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "?department=haem-chem&test=" + serology.code())
                            .getResponse()
                            .getStatus())
                    .as("another department's test is not one of the department's tests")
                    .isEqualTo(404);
            JsonNode lots = json(getAs(HAEM_CHEM_ENTRY, QC_LOTS + "?department=haem-chem"));
            assertThat(lots)
                    .allSatisfy(
                            lot -> assertThat(lot.get("department").asString()).isEqualTo("haem-chem"));

            JsonNode director = json(getAs(DIRECTOR, QC_RUNS + "?department=serology&test=" + serology.code()));
            assertThat(ids(director.get("items"))).containsExactly(id(serologyRun));
        }

        /**
         * M1.11: a cursor is only a position. With a cursor, another department's QC runs list is still 404 like an
         * unknown department, and a cursor taken from (or forged on) another department's run lists only the
         * caller's runs.
         */
        @Test
        void aCursorNeitherOpensAnotherDepartmentsRunsListNorShowsItsRuns() throws Exception {
            Instant day = cursorDay();
            QcTest haemChem = numericTest(HAEM_CHEM);
            QcTest serology = kitTest(SEROLOGY);
            UUID haemChemRun = fixtureRun(haemChem, day.plus(2, ChronoUnit.HOURS), "REJECTED", "OPEN");
            UUID serologyRun = fixtureRun(serology, day.plus(1, ChronoUnit.HOURS), "REJECTED", "OPEN");
            // Newer than both runs and standing on the Haem/Chem run's id.
            String cursor = KeysetCursor.after(day.plus(3, ChronoUnit.HOURS), haemChemRun)
                    .encode();

            MvcResult foreign = getAs(SEROLOGY_ENTRY, QC_RUNS + "?department=haem-chem&cursor=" + cursor);
            MvcResult unknown = getAs(SEROLOGY_ENTRY, QC_RUNS + "?department=no-such-department&cursor=" + cursor);
            for (MvcResult refused : List.of(foreign, unknown)) {
                assertThat(refused.getResponse().getStatus())
                        .as(refused.getResponse().getContentAsString())
                        .isEqualTo(404);
            }
            assertThat(withoutInstance(foreign)).isEqualTo(withoutInstance(unknown));
            assertThat(foreign.getResponse().getContentAsString()).doesNotContain(haemChemRun.toString());

            JsonNode own = json(getAs(
                    SEROLOGY_ENTRY, QC_RUNS + "?department=serology&test=" + serology.code() + "&cursor=" + cursor));
            assertThat(ids(own.get("items"))).containsExactly(serologyRun);
            assertThat(own.get("items"))
                    .allSatisfy(item ->
                            assertThat(item.get("department").asString()).isEqualTo("serology"));
            // The same kind of forged position in the Haem/Chem list of a lab head who may read it: a Serology run's
            // id, older than the Haem/Chem run, read backwards.
            JsonNode haemChemList = json(getAs(
                    HAEM_CHEM_HEAD,
                    QC_RUNS + "?department=haem-chem&test=" + haemChem.code() + "&cursor="
                            + KeysetCursor.before(day, serologyRun).encode()));
            assertThat(ids(haemChemList.get("items"))).containsExactly(haemChemRun);
            assertThat(haemChemList.get("items"))
                    .allSatisfy(item ->
                            assertThat(item.get("department").asString()).isEqualTo("haem-chem"));
        }
    }

    // ---- lookups ----

    @Nested
    class Lookups {

        @Test
        void theRunsListFiltersByTestStatusAndReviewNewestFirstAndPages() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            JsonNode accepted = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(level1, 100)));
            JsonNode warning =
                    enterRun(HAEM_CHEM_ENTRY, test, T.plus(1, ChronoUnit.DAYS), List.of(reading(level1, 97.5)));
            JsonNode rejected =
                    enterRun(HAEM_CHEM_ENTRY, test, T.plus(2, ChronoUnit.DAYS), List.of(reading(level1, 104)));
            String base = QC_RUNS + "?department=haem-chem&test=" + test.code();

            JsonNode all = json(getAs(HAEM_CHEM_ENTRY, base));
            assertThat(ids(all.get("items"))).containsExactly(id(rejected), id(warning), id(accepted));
            assertThat(all.get("totalItems").asLong()).isEqualTo(3);
            assertThat(all.at("/items/0")).isEqualTo(json(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + id(rejected))));
            assertThat(ids(json(getAs(HAEM_CHEM_ENTRY, base + "&status=WARNING"))
                            .get("items")))
                    .containsExactly(id(warning));
            assertThat(ids(json(getAs(HAEM_CHEM_ENTRY, base + "&review=OPEN")).get("items")))
                    .containsExactly(id(rejected));
            assertThat(ids(json(getAs(HAEM_CHEM_ENTRY, base + "&review=NONE&status=ACCEPTED"))
                            .get("items")))
                    .containsExactly(id(accepted));
            // M1.19: the second page by its cursor (it was the second page by number).
            JsonNode firstPage = json(getAs(HAEM_CHEM_ENTRY, base + "&size=2"));
            assertThat(ids(firstPage.get("items"))).containsExactly(id(rejected), id(warning));
            JsonNode secondPage = json(getAs(
                    HAEM_CHEM_ENTRY,
                    base + "&size=2&cursor=" + firstPage.get("nextCursor").asString()));
            assertThat(ids(secondPage.get("items"))).containsExactly(id(accepted));
            assertThat(secondPage.get("nextCursor").isNull()).isTrue();
            assertThat(secondPage.get("totalItems").asLong()).isEqualTo(3);
            assertNoOffsetFields(secondPage);

            assertThat(fieldErrors(getAs(HAEM_CHEM_ENTRY, base + "&status=CLOSED&review=SOMETIMES&size=500")))
                    .containsExactlyInAnyOrder("status", "review", "size");
            assertThat(fieldErrors(getAs(HAEM_CHEM_ENTRY, QC_RUNS))).containsExactly("department");
            assertThat(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "?department=haem-chem&test=no_such_test")
                            .getResponse()
                            .getStatus())
                    .isEqualTo(404);
        }

        @Test
        void theLotsLookupGivesTargetsAndExpectedReadingsOfTheTest() throws Exception {
            QcTest numeric = numericTest(HAEM_CHEM);
            UUID level2 = numericLot(numeric, 2);
            UUID level1 = numericLot(numeric, 1);
            QcTest kit = kitTest(SEROLOGY);
            UUID positive = kitLot(kit, "Positive control", "POS");

            JsonNode lots = json(getAs(HAEM_CHEM_HEAD, QC_LOTS + "?department=haem-chem&test=" + numeric.code()));
            JsonNode kitLots = json(getAs(SEROLOGY_ENTRY, QC_LOTS + "?department=serology&test=" + kit.code()));

            assertThat(lots).hasSize(2);
            assertThat(lots.at("/0/id").asString()).isEqualTo(level1.toString());
            assertThat(lots.at("/0/level").asInt()).isEqualTo(1);
            assertThat(lots.at("/0/targetMean").decimalValue()).isEqualByComparingTo("100");
            assertThat(lots.at("/0/targetSd").decimalValue()).isEqualByComparingTo("1");
            assertThat(lots.at("/0/test").asString()).isEqualTo(numeric.code());
            assertThat(lots.at("/0/validTo").isNull()).isTrue();
            assertThat(lots.at("/1/id").asString()).isEqualTo(level2.toString());
            assertThat(kitLots).hasSize(1);
            assertThat(kitLots.at("/0/id").asString()).isEqualTo(positive.toString());
            assertThat(kitLots.at("/0/controlType").asString()).isEqualTo("categorical");
            assertThat(kitLots.at("/0/expectedValue").asString()).isEqualTo("POS");
            assertThat(kitLots.at("/0/targetMean").isNull()).isTrue();
            assertThat(fieldErrors(getAs(SEROLOGY_ENTRY, QC_LOTS))).containsExactly("department");
        }
    }

    // ---- keyset paging (plan M1.11) ----

    /**
     * {@code cursor} on the runs list. The runs are written with plain SQL on days of 2019 ({@link #cursorDay()}), for
     * test definitions of their own, without readings (so no evaluation ever changes their stored status and review).
     */
    @Nested
    class Cursor {

        @Test
        void aCursorWalkForwardAndBackOver130RunsGivesEveryRunOnceAndInOrder() throws Exception {
            Instant day = cursorDay();
            QcTest test = numericTest(HAEM_CHEM);
            for (int i = 0; i < 130; i++) {
                fixtureRun(test, day.plus(3L * i, ChronoUnit.MINUTES), "ACCEPTED", "NONE");
            }
            String query = "department=haem-chem&test=" + test.code() + "&size=50";
            List<UUID> expected = runsOf(test, null, null);
            assertThat(expected).hasSize(130);

            List<JsonNode> forward = walkForward(query);
            assertThat(forward).extracting(page -> page.get("items").size()).containsExactly(50, 50, 30);
            assertThat(allIds(forward)).as("forward").isEqualTo(expected);
            assertEnds(forward);
            for (JsonNode page : forward) {
                assertThat(page.get("totalItems").asLong()).isEqualTo(130);
                assertThat(page.get("size").asInt()).isEqualTo(50);
            }

            List<JsonNode> backward = walkBackward(query, forward.getLast());
            assertThat(backward).extracting(page -> page.get("items").size()).containsExactly(50, 50, 30);
            assertThat(allIds(backward)).as("backward").isEqualTo(expected);
            assertEnds(backward);
        }

        @Test
        void sixtyRunsWithOneRunTimePageByTheIdWithoutGapsOrRepeats() throws Exception {
            Instant same = cursorDay().plus(90, ChronoUnit.MINUTES);
            QcTest test = numericTest(HAEM_CHEM);
            for (int i = 0; i < 60; i++) {
                fixtureRun(test, same, "ACCEPTED", "NONE");
            }
            String query = "department=haem-chem&test=" + test.code() + "&size=7";
            List<UUID> expected = runsOf(test, null, null);
            assertThat(expected).hasSize(60);

            List<JsonNode> forward = walkForward(query);
            assertThat(forward).hasSize(9);
            assertThat(allIds(forward)).as("forward").isEqualTo(expected);
            assertEnds(forward);

            List<JsonNode> backward = walkBackward(query, forward.getLast());
            assertThat(allIds(backward)).as("backward").isEqualTo(expected);
            assertEnds(backward);
        }

        @Test
        void theFiltersAndTheDepartmentHoldOnEveryCursorPage() throws Exception {
            CursorWindow window = cursorWindow();
            List<String[]> filters = List.of(
                    new String[] {"REJECTED", null},
                    new String[] {null, "OPEN"},
                    new String[] {"REJECTED", "CLOSED"},
                    new String[] {"WARNING", "NONE"});

            for (String[] filter : filters) {
                String status = filter[0];
                String review = filter[1];
                String query = "department=haem-chem&test=" + window.a().code() + "&size=2"
                        + (status == null ? "" : "&status=" + status)
                        + (review == null ? "" : "&review=" + review);
                List<UUID> expected = runsOf(window.a().test(), status, review);
                assertThat(expected).as(query).hasSizeGreaterThan(2);

                List<JsonNode> forward = walkForward(query);
                List<JsonNode> backward = walkBackward(query, forward.getLast());

                assertThat(allIds(forward)).as("forward, %s", query).isEqualTo(expected);
                assertThat(allIds(backward)).as("backward, %s", query).isEqualTo(expected);
                for (JsonNode page : concat(forward, backward)) {
                    assertThat(page.get("totalItems").asLong()).as(query).isEqualTo(expected.size());
                    page.get("items").forEach(item -> {
                        assertThat(item.get("department").asString()).isEqualTo("haem-chem");
                        assertThat(item.get("test").asString())
                                .isEqualTo(window.a().code());
                        if (status != null) {
                            assertThat(item.get("status").asString()).isEqualTo(status);
                        }
                        if (review != null) {
                            assertThat(item.get("reviewState").asString()).isEqualTo(review);
                        }
                    });
                }
            }

            // The whole department, without a test: a page from a position at the end of the window, the next page
            // and back again, each exactly the department's matching runs beyond its position.
            evaluateStoredReadings(HAEM_CHEM);
            String query = "department=haem-chem&status=REJECTED&review=OPEN&size=5";
            KeysetCursor end = KeysetCursor.after(window.day().plus(1, ChronoUnit.DAYS), new UUID(0, 0));
            JsonNode first = runsPage(query + "&cursor=" + end.encode());
            assertThat(runIds(first))
                    .isEqualTo(expectedBeyond(HAEM_CHEM, null, "REJECTED", "OPEN", end, 5))
                    .isEqualTo(List.of(
                            window.a().runs().get(10),
                            window.b().runs().get(8),
                            window.a().runs().get(6),
                            window.b().runs().get(4),
                            window.a().runs().get(2)));
            KeysetCursor next = KeysetCursor.decode(first.get("nextCursor").asString());
            JsonNode second = runsPage(query + "&cursor=" + next.encode());
            assertThat(runIds(second))
                    .startsWith(window.b().runs().get(0))
                    .isEqualTo(expectedBeyond(HAEM_CHEM, null, "REJECTED", "OPEN", next, 5));
            assertThat(runIds(runsPage(
                            query + "&cursor=" + second.get("previousCursor").asString())))
                    .isEqualTo(runIds(first));
            for (JsonNode page : List.of(first, second)) {
                assertThat(runIds(page))
                        .doesNotContainAnyElementsOf(window.serology().runs());
                page.get("items").forEach(item -> {
                    assertThat(item.get("department").asString()).isEqualTo("haem-chem");
                    assertThat(item.get("status").asString()).isEqualTo("REJECTED");
                    assertThat(item.get("reviewState").asString()).isEqualTo("OPEN");
                });
            }
        }

        @Test
        void aCursorReplayedUnderAnotherFilterReturnsOnlyRunsOfTheNewFilter() throws Exception {
            CursorWindow window = cursorWindow();
            String a = "department=haem-chem&test=" + window.a().code();
            JsonNode first = runsPage(a + "&size=3");
            String cursor = first.get("nextCursor").asString();
            KeysetCursor position = KeysetCursor.decode(cursor);

            JsonNode rejected = runsPage(a + "&status=REJECTED&size=50&cursor=" + cursor);
            JsonNode otherTest =
                    runsPage("department=haem-chem&test=" + window.b().code() + "&size=50&cursor=" + cursor);

            assertThat(runIds(rejected))
                    .isEqualTo(expectedBeyond(HAEM_CHEM, window.a().test().id(), "REJECTED", null, position, 50))
                    .isNotEmpty()
                    .doesNotContainAnyElementsOf(runIds(first));
            rejected.get("items")
                    .forEach(item -> assertThat(item.get("status").asString()).isEqualTo("REJECTED"));
            assertThat(runIds(otherTest))
                    .isEqualTo(expectedBeyond(HAEM_CHEM, window.b().test().id(), null, null, position, 50))
                    .isNotEmpty()
                    .doesNotContainAnyElementsOf(window.a().runs());
            otherTest
                    .get("items")
                    .forEach(item -> assertThat(item.get("test").asString())
                            .isEqualTo(window.b().code()));
            // Every filter applies to the count as well; the cursor does not.
            assertThat(rejected.get("totalItems").asLong())
                    .isEqualTo(runsOf(window.a().test(), "REJECTED", null).size());
            assertThat(otherTest.get("totalItems").asLong()).isEqualTo(12);
        }

        @Test
        void aForgedCursorIntoAnotherDepartmentsRunsReturnsOnlyTheCallersRuns() throws Exception {
            CursorWindow window = cursorWindow();
            UUID serologyRun = window.serology().runs().get(5);
            Instant serologyTime = runAt(serologyRun);
            String a = "department=haem-chem&test=" + window.a().code() + "&size=50";

            for (KeysetCursor forged : List.of(
                    KeysetCursor.after(serologyTime, serologyRun), KeysetCursor.before(serologyTime, serologyRun))) {
                JsonNode page = runsPage(a + "&cursor=" + forged.encode());

                assertThat(runIds(page))
                        .isNotEmpty()
                        .doesNotContainAnyElementsOf(window.serology().runs())
                        .isEqualTo(expectedBeyond(HAEM_CHEM, window.a().test().id(), null, null, forged, 50));
                page.get("items")
                        .forEach(item ->
                                assertThat(item.get("department").asString()).isEqualTo("haem-chem"));
            }

            // The whole department, without a test filter.
            evaluateStoredReadings(HAEM_CHEM);
            KeysetCursor forged = KeysetCursor.after(serologyTime, serologyRun);
            JsonNode department = runsPage("department=haem-chem&size=20&cursor=" + forged.encode());
            assertThat(runIds(department))
                    .isNotEmpty()
                    .doesNotContainAnyElementsOf(window.serology().runs())
                    .isEqualTo(expectedBeyond(HAEM_CHEM, null, null, null, forged, 20));
            department
                    .get("items")
                    .forEach(item ->
                            assertThat(item.get("department").asString()).isEqualTo("haem-chem"));

            // The other way round: a Serology reader positioned on a Haem/Chem run still reads only Serology runs.
            UUID haemChemRun = window.a().runs().get(5);
            KeysetCursor intoHaemChem = KeysetCursor.after(runAt(haemChemRun), haemChemRun);
            MvcResult serologyPage = getAs(
                    SEROLOGY_ENTRY,
                    QC_RUNS + "?department=serology&test=" + window.serology().code() + "&size=50&cursor="
                            + intoHaemChem.encode());
            assertThat(serologyPage.getResponse().getStatus()).isEqualTo(200);
            JsonNode serology = json(serologyPage);
            assertThat(runIds(serology))
                    .isEqualTo(expectedBeyond(SEROLOGY, window.serology().test().id(), null, null, intoHaemChem, 50))
                    .isNotEmpty()
                    .doesNotContainAnyElementsOf(window.a().runs());
            serology.get("items")
                    .forEach(item ->
                            assertThat(item.get("department").asString()).isEqualTo("serology"));
        }

        /**
         * M1.19: the page number is gone. Every form of it is refused with one field error and the fixed message,
         * alone, beside valid filters and beside a valid cursor; the same request without it is answered.
         */
        @Test
        void everyFormOfTheRemovedPageNumberIsRefused() throws Exception {
            Instant day = cursorDay();
            QcTest test = numericTest(HAEM_CHEM);
            for (int i = 0; i < 3; i++) {
                fixtureRun(test, day.plus(i, ChronoUnit.HOURS), "ACCEPTED", "NONE");
            }
            List<UUID> newestFirst = runsOf(test, null, null);
            String query = "department=haem-chem&test=" + test.code() + "&size=2";
            String cursor = runsPage(query).get("nextCursor").asString();

            for (String obsolete : OffsetPagingRejection.OBSOLETE_QUERIES) {
                assertOffsetPageRefused(HAEM_CHEM_ENTRY, QC_RUNS + "?department=haem-chem&" + obsolete);
                assertOffsetPageRefused(HAEM_CHEM_ENTRY, QC_RUNS + "?" + query + "&" + obsolete);
                assertOffsetPageRefused(HAEM_CHEM_ENTRY, QC_RUNS + "?" + query + "&cursor=" + cursor + "&" + obsolete);
            }
            assertThat(runIds(runsPage(query + "&cursor=" + cursor))).containsExactly(newestFirst.get(2));
        }

        /**
         * Privacy note N1 on M1.19, the order of checks. The page number is refused while the query is parsed in the
         * controller, before the department is looked up, so a reader who holds {@code QC_READ} in Serology only gets,
         * for Haem/Chem's list, the very same 400 as a Haem/Chem reader: the whole body compared (the answer carries a
         * fixed, path-free {@code instance} and no time, so no field differs per request and none is removed before the
         * comparison). The refusal therefore says nothing about the department. Without the page number the same reader
         * is refused that department with 404, so the department check is real and simply comes later.
         */
        @Test
        void theRefusalOfTheRemovedPageNumberIsTheSameForAnotherDepartmentsList() throws Exception {
            String serologyOnly = testUser("qc.serology.", Map.of(SEROLOGY, List.of("DATA_ENTRY")));
            assertThat(accessContextOf(serologyOnly).canSeeDepartment(HAEM_CHEM))
                    .isFalse();
            assertThat(getAs(serologyOnly, QC_RUNS + "?department=haem-chem")
                            .getResponse()
                            .getStatus())
                    .as("without the page number, another department's list")
                    .isEqualTo(404);

            for (String obsolete : OffsetPagingRejection.OBSOLETE_QUERIES) {
                String path = QC_RUNS + "?department=haem-chem&" + obsolete;
                assertOffsetPageRefused(serologyOnly, path);
                assertOffsetPageRefused(HAEM_CHEM_ENTRY, path);
                assertThat(getAs(serologyOnly, path).getResponse().getContentAsString())
                        .as("the same body for a reader of another department")
                        .isEqualTo(getAs(HAEM_CHEM_ENTRY, path).getResponse().getContentAsString());
            }
        }

        /**
         * Privacy note N1 on M1.19: the coarse gate ({@code @PreAuthorize}, {@code QC_READ}) runs before the method that
         * parses the query, so a signed-in user without {@code QC_READ} anywhere is refused with 403 whatever page
         * number is sent, and the 403 does not repeat the value.
         */
        @Test
        void withoutQcReadTheCoarseGateRefusesBeforeThePageNumberIsRead() throws Exception {
            String noQcRead = testUser(
                    "qc.noqcread.", Map.of(HAEM_CHEM, List.of(testRole("TEST_RESULT_READ_ONLY", "RESULT_READ"))));
            for (String obsolete : OffsetPagingRejection.OBSOLETE_QUERIES) {
                MvcResult refused = getAs(noQcRead, QC_RUNS + "?department=haem-chem&" + obsolete);
                assertThat(refused.getResponse().getStatus()).as("no QC_READ").isEqualTo(403);
                assertThat(refused.getResponse().getContentType()).startsWith("application/problem+json");
                assertThat(refused.getResponse().getContentAsString())
                        .doesNotContain(OffsetPagingRejection.IDENTIFIER_VALUE)
                        .doesNotContain(KeysetCursor.OFFSET_PAGE_REFUSED);
            }
        }

        /** Privacy note N1 on M1.19: without a token the answer is 401 from the security chain, never the 400. */
        @Test
        void withoutATokenTheAnswerIs401NotTheRefusal() throws Exception {
            for (String obsolete : OffsetPagingRejection.OBSOLETE_QUERIES) {
                MvcResult anonymous = mockMvc.perform(
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                        QC_RUNS + "?department=haem-chem&" + obsolete))
                        .andReturn();
                assertThat(anonymous.getResponse().getStatus()).as("no token").isEqualTo(401);
                assertThat(anonymous.getResponse().getContentAsString())
                        .doesNotContain(OffsetPagingRejection.IDENTIFIER_VALUE)
                        .doesNotContain(KeysetCursor.OFFSET_PAGE_REFUSED);
            }
        }

        @Test
        void aCursorBeyondTheLastRunGivesAnEmptyPageWithNoCursors() throws Exception {
            Instant day = cursorDay();
            QcTest test = numericTest(HAEM_CHEM);
            for (int i = 0; i < 3; i++) {
                fixtureRun(test, day.plus(i, ChronoUnit.HOURS), "ACCEPTED", "NONE");
            }
            UUID oldest = runsOf(test, null, null).getLast();

            JsonNode page = runsPage("department=haem-chem&test=" + test.code() + "&cursor="
                    + KeysetCursor.after(runAt(oldest), oldest).encode());

            assertThat(page.get("items").isEmpty()).isTrue();
            assertThat(page.get("nextCursor").isNull()).isTrue();
            assertThat(page.get("previousCursor").isNull()).isTrue();
            assertThat(page.get("totalItems").asLong()).isEqualTo(3);
            assertNoOffsetFields(page);
        }

        @Test
        void aMalformedCursorOrACursorWithAPageIsAFieldErrorThatEchoesNothing() throws Exception {
            String forged = "P-7F3K9Q";
            MvcResult malformed = getAs(HAEM_CHEM_ENTRY, QC_RUNS + "?department=haem-chem&cursor=" + forged);
            String cursor = KeysetCursor.after(T, UUID.randomUUID()).encode();
            MvcResult withPage = getAs(
                    HAEM_CHEM_ENTRY,
                    QC_RUNS + "?department=haem-chem&" + OffsetPagingRejection.FIRST_PAGE + "&cursor=" + cursor);

            assertThat(fieldErrors(malformed)).containsExactly("cursor");
            assertThat(malformed.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(json(malformed).at("/errors/0/message").asString()).isEqualTo(KeysetCursor.INVALID_MESSAGE);
            assertThat(malformed.getResponse().getContentAsString()).doesNotContain(forged);
            // M1.19: the page number is refused as removed (it was refused as "not together with cursor" before).
            assertThat(fieldErrors(withPage)).containsExactly(OffsetPagingRejection.PARAMETER);
            assertThat(json(withPage).at("/errors/0/message").asString()).isEqualTo(KeysetCursor.OFFSET_PAGE_REFUSED);
            assertThat(withPage.getResponse().getContentAsString()).doesNotContain(cursor);
        }

        // ---- extreme times, a run outside the cursor's years, changes between pages (M1-U4 follow-ups) ----

        /**
         * Privacy review of M1-U4, note 2: cursors at the extreme times reach PostgreSQL and are answered. Newest first,
         * the runs after the latest time and the runs before the earliest time are all the test's runs (one full page);
         * the runs after the earliest time and before the latest are none (an empty page). No cursor on any of these
         * pages: there is nothing beyond them.
         */
        @Test
        void cursorsAtTheEarliestAndTheLatestTimeAreAnsweredWithAFullOrAnEmptyPage() throws Exception {
            FiveRuns runs = fiveRuns();
            String query = runs.query() + "&size=50";
            Map<KeysetCursor, List<UUID>> expected = new java.util.LinkedHashMap<>();
            expected.put(KeysetCursor.after(LATEST_CURSOR, new UUID(-1, -1)), runs.newestFirst(4, 3, 2, 1, 0));
            expected.put(KeysetCursor.before(EARLIEST_CURSOR, new UUID(0, 0)), runs.newestFirst(4, 3, 2, 1, 0));
            expected.put(KeysetCursor.after(EARLIEST_CURSOR, new UUID(0, 0)), List.of());
            expected.put(KeysetCursor.before(LATEST_CURSOR, new UUID(-1, -1)), List.of());

            for (Map.Entry<KeysetCursor, List<UUID>> entry : expected.entrySet()) {
                JsonNode page = runsPage(query + "&cursor=" + entry.getKey().encode());

                assertThat(runIds(page)).as(entry.getKey().toString()).isEqualTo(entry.getValue());
                assertThat(page.get("nextCursor").isNull()).isTrue();
                assertThat(page.get("previousCursor").isNull()).isTrue();
                assertThat(page.get("totalItems").asLong()).isEqualTo(5);
            }
        }

        /**
         * Privacy review of M1-U4, note 1, for the runs list: a run before year 1 (written by SQL; entry refuses runs
         * before 2000) cannot be a cursor's boundary, because a cursor holds years 1 to 9999. Its page is still answered
         * (never a 500), with no cursor on that run's side; a boundary run inside the cursor's years keeps its cursor.
         */
        @Test
        void aRunBeforeYearOneIsListedWithNoCursorOnItsSide() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            // 1 June of 1 BC, and noon on 1 January 1600 (after the Gregorian reform, so no calendar conversion of the
            // driver or Hibernate moves it; ResultsListIT pins the conversion of older dates, which can leave a row of
            // year 1 without a cursor): no other test writes runs before 2000. Runs, unlike samples before M1-U5, have
            // been refused before 2000 since QC entry was built (S2.6a), so here such a run comes only from SQL.
            UUID ancient = fixtureRun(test, Instant.parse("0000-06-01T00:00:00Z"), "ACCEPTED", "NONE");
            UUID early = fixtureRun(test, Instant.parse("1600-01-01T12:00:00Z"), "ACCEPTED", "NONE");
            try {
                String query = "department=haem-chem&test=" + test.code() + "&size=1";

                String stored = jdbc.sql(
                                "SELECT string_agg(run_at::text, ' < ' ORDER BY run_at) FROM qc_run WHERE id IN (:ids)")
                        .param("ids", List.of(ancient, early))
                        .query(String.class)
                        .single();
                JsonNode newest = runsPage(query);
                assertThat(newest.get("totalItems").asLong()).as(stored).isEqualTo(2);
                assertThat(runIds(newest)).as(stored).containsExactly(early);
                assertThat(newest.get("previousCursor").isNull()).isTrue();
                JsonNode next =
                        runsPage(query + "&cursor=" + newest.get("nextCursor").asString());
                assertThat(runIds(next)).containsExactly(ancient);
                assertThat(next.get("nextCursor").isNull()).as("the last run").isTrue();
                assertThat(next.get("previousCursor").isNull())
                        .as("no cursor before the run of 1 BC")
                        .isTrue();
                // M1.19: no page numbers; a larger page shows both runs (it replaced the second page by number).
                JsonNode both = runsPage("department=haem-chem&test=" + test.code() + "&size=2");
                assertThat(runIds(both)).containsExactly(early, ancient);
                assertThat(both.get("previousCursor").isNull()).isTrue();
                assertThat(both.get("nextCursor").isNull()).isTrue();
                assertThat(both.get("totalItems").asLong()).isEqualTo(2);
            } finally {
                // Out of every other test's way: no list of another test ever meets these runs.
                deleteRuns(List.of(ancient, early));
            }
        }

        /**
         * Codex review of M1-U4: the boundary run of a cursor is deleted before the next page is asked for. A cursor is
         * a position (a time and an id), not a reference to a run, so the next page is still the runs beyond that
         * position: no run that existed throughout is shown twice or skipped, and the totals count the runs as they
         * are now.
         */
        @Test
        void theBoundaryRunDeletedBetweenPagesLeavesItsPositionValid() throws Exception {
            FiveRuns runs = fiveRuns();
            String query = runs.query() + "&size=2";
            JsonNode first = runsPage(query);
            assertThat(runIds(first)).isEqualTo(runs.newestFirst(4, 3));

            deleteRuns(List.of(runs.at(3)));

            JsonNode second =
                    runsPage(query + "&cursor=" + first.get("nextCursor").asString());
            assertThat(runIds(second)).isEqualTo(runs.newestFirst(2, 1));
            assertThat(second.get("totalItems").asLong()).isEqualTo(4);
            assertNoOffsetFields(second);
            JsonNode third =
                    runsPage(query + "&cursor=" + second.get("nextCursor").asString());
            assertThat(runIds(third)).isEqualTo(runs.newestFirst(0));
            assertThat(third.get("nextCursor").isNull()).isTrue();
            // Back from the second page: only the newest run is left before it, so that page is the first.
            JsonNode back =
                    runsPage(query + "&cursor=" + second.get("previousCursor").asString());
            assertThat(runIds(back)).isEqualTo(runs.newestFirst(4));
            assertThat(back.get("previousCursor").isNull()).isTrue();
            assertThat(back.get("nextCursor").isNull()).isFalse();
        }

        /**
         * Codex review of M1-U4: runs are added on both sides of the boundary between two pages. Going on, the walk
         * shows the run added ahead of it and never the one added behind it (it reads from where it is; a page by
         * number would instead have shown the boundary run again); walking back from the end shows every run, the new
         * ones included, once and in order. Every run that existed throughout is shown exactly once in each direction.
         */
        @Test
        void runsAddedOnBothSidesOfTheBoundaryBetweenPagesAreNeitherRepeatedNorSkipped() throws Exception {
            FiveRuns runs = fiveRuns();
            String query = runs.query() + "&size=2";
            JsonNode first = runsPage(query);
            assertThat(runIds(first)).isEqualTo(runs.newestFirst(4, 3));

            UUID behind = fixtureRun(runs.test(), runs.hour(3).plus(30, ChronoUnit.MINUTES), "ACCEPTED", "NONE");
            UUID ahead = fixtureRun(runs.test(), runs.hour(2).plus(30, ChronoUnit.MINUTES), "ACCEPTED", "NONE");

            JsonNode second =
                    runsPage(query + "&cursor=" + first.get("nextCursor").asString());
            assertThat(runIds(second)).containsExactly(ahead, runs.at(2));
            assertThat(second.get("totalItems").asLong()).isEqualTo(7);
            assertNoOffsetFields(second);
            JsonNode third =
                    runsPage(query + "&cursor=" + second.get("nextCursor").asString());
            assertThat(runIds(third)).isEqualTo(runs.newestFirst(1, 0));
            assertThat(third.get("nextCursor").isNull()).isTrue();

            List<JsonNode> backward = walkBackward(query, third);
            assertThat(allIds(backward))
                    .containsExactly(runs.at(4), behind, runs.at(3), ahead, runs.at(2), runs.at(1), runs.at(0));
            assertThat(backward).extracting(page -> page.get("items").size()).containsExactly(1, 2, 2, 2);
            assertEnds(backward);
        }

        /**
         * Codex review of M1-U4: a cursor sent with another {@code size}. The cursor is only a position, so the next
         * page is the next {@code size} runs from it, with the totals of the filters.
         */
        @Test
        void aChangedSizeOnTheNextPageReadsThatManyRunsFromThePosition() throws Exception {
            FiveRuns runs = fiveRuns();
            JsonNode first = runsPage(runs.query() + "&size=2");
            assertThat(runIds(first)).isEqualTo(runs.newestFirst(4, 3));

            JsonNode second = runsPage(
                    runs.query() + "&size=3&cursor=" + first.get("nextCursor").asString());
            assertThat(runIds(second)).isEqualTo(runs.newestFirst(2, 1, 0));
            assertThat(second.get("size").asInt()).isEqualTo(3);
            assertThat(second.get("totalItems").asLong()).isEqualTo(5);
            assertNoOffsetFields(second);
            assertThat(second.get("nextCursor").isNull()).isTrue();
            JsonNode back = runsPage(runs.query() + "&size=3&cursor="
                    + second.get("previousCursor").asString());
            assertThat(runIds(back)).isEqualTo(runs.newestFirst(4, 3));
            assertThat(back.get("previousCursor").isNull()).isTrue();
            assertThat(back.get("nextCursor").isNull()).isFalse();
        }

        /**
         * The QC readiness contract (S2.5) on a cursor page, 503 with {@code Retry-After} while QC is not READY, and
         * while the read's snapshot holds an unevaluated reading of the test; the page once it is evaluated.
         */
        @Test
        void aCursorPageAnswers503UntilQcIsReadyAndItsTestIsEvaluated() throws Exception {
            Instant day = cursorDay();
            QcTest test = numericTest(HAEM_CHEM);
            List<UUID> oldestFirst = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                oldestFirst.add(fixtureRun(test, day.plus(i, ChronoUnit.HOURS), "ACCEPTED", "NONE"));
            }
            String query = "department=haem-chem&test=" + test.code() + "&size=1";
            String cursor = runsPage(query).get("nextCursor").asString();
            String path = QC_RUNS + "?" + query + "&cursor=" + cursor;

            readiness.force(QcPreparationState.PREPARING);
            try {
                assertPreparing(getAs(HAEM_CHEM_ENTRY, path), oldestFirst);
            } finally {
                readiness.release();
            }

            UUID lot = numericLot(test, 1, day.minus(1, ChronoUnit.DAYS), null);
            try {
                new gy.gov.moh.nphrl.labplatform.SqlFixtures(jdbc)
                        .numericQcMeasurement(
                                HAEM_CHEM, test.id(), oldestFirst.getFirst(), lot, 100, day, userId(ADMIN));
                assertPreparing(getAs(HAEM_CHEM_ENTRY, path), oldestFirst);
            } finally {
                evaluateStoredReadings(HAEM_CHEM);
            }

            assertThat(runIds(runsPage(query + "&cursor=" + cursor))).containsExactly(oldestFirst.get(1));
        }

        private void assertPreparing(MvcResult result, List<UUID> runs) throws Exception {
            assertThat(result.getResponse().getStatus())
                    .as(result.getResponse().getContentAsString())
                    .isEqualTo(503);
            assertThat(result.getResponse().getHeader(HttpHeaders.RETRY_AFTER))
                    .isEqualTo(Long.toString(QcReadiness.RETRY_AFTER.toSeconds()));
            assertThat(json(result).get("title").asString()).isEqualTo(QcPreparingException.TITLE);
            for (UUID run : runs) {
                assertThat(result.getResponse().getContentAsString()).doesNotContain(run.toString());
            }
            assertThat(result.getResponse().getContentAsString()).doesNotContain("ACCEPTED");
        }
    }

    // ---- QC readiness ----

    @Nested
    class Readiness {

        /** While not READY, every QC read answers 503 with Retry-After and no QC values; after recovery, the values. */
        @ParameterizedTest
        @EnumSource(
                value = QcPreparationState.class,
                names = {"PREPARING", "FAILED", "DISABLED"})
        void everyQcReadAnswers503UntilReadyAndTheValuesAfterRecovery(QcPreparationState state) throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            JsonNode run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(numericLot(test, 1), 104)));
            List<String> reads = List.of(
                    QC_RUNS + "?department=haem-chem&test=" + test.code(),
                    QC_RUNS + "/" + id(run),
                    QC_LOTS + "?department=haem-chem&test=" + test.code());

            readiness.force(state);
            try {
                for (String read : reads) {
                    MvcResult unavailable = getAs(HAEM_CHEM_ENTRY, read);

                    assertThat(unavailable.getResponse().getStatus()).as(read).isEqualTo(503);
                    assertThat(unavailable.getResponse().getContentType())
                            .isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                    assertThat(unavailable.getResponse().getHeader(HttpHeaders.RETRY_AFTER))
                            .isEqualTo(Long.toString(QcReadiness.RETRY_AFTER.toSeconds()));
                    assertThat(json(unavailable).get("title").asString()).isEqualTo(QcPreparingException.TITLE);
                    assertThat(unavailable.getResponse().getContentAsString())
                            .doesNotContain(id(run).toString())
                            .doesNotContain("REJECTED")
                            .doesNotContain("ACCEPTED");
                }
                assertThat(getAs(SEROLOGY_ENTRY, QC_RUNS + "/" + id(run))
                                .getResponse()
                                .getStatus())
                        .as("isolation comes first: another department's run is still 404")
                        .isEqualTo(404);
            } finally {
                readiness.release();
            }

            for (String read : reads) {
                assertThat(getAs(HAEM_CHEM_ENTRY, read).getResponse().getStatus())
                        .as(read)
                        .isEqualTo(200);
            }
            JsonNode recovered = json(getAs(HAEM_CHEM_ENTRY, QC_RUNS + "/" + id(run)));
            assertThat(recovered.get("status").asString()).isEqualTo("REJECTED");
            assertThat(strings(recovered.at("/readings/0/violations"))).containsExactly("1-2s", "1-3s");
        }

        /**
         * The real backfill: while stored readings are replaced (a bulk load), a run whose raw reading breaks 1-3s is
         * never shown as the ACCEPTED it is stored as; once the backfill has evaluated it, it reads REJECTED.
         */
        @Test
        void anUnevaluatedRunIsNeverReportedAsAcceptedAndReadsRejectedOnceEvaluated() throws Exception {
            awaitReady();
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            gy.gov.moh.nphrl.labplatform.SqlFixtures fixtures = new gy.gov.moh.nphrl.labplatform.SqlFixtures(jdbc);
            String path = QC_RUNS + "/";
            UUID run;

            backfill.bulkLoadStarted();
            try {
                run = fixtures.qcRun(HAEM_CHEM, test.id(), T);
                fixtures.numericQcMeasurement(HAEM_CHEM, test.id(), run, level1, 103.5, T, userId(ADMIN));
                MvcResult preparing = getAs(HAEM_CHEM_ENTRY, path + run);

                assertThat(preparing.getResponse().getStatus()).isEqualTo(503);
                assertThat(preparing.getResponse().getContentAsString()).doesNotContain("ACCEPTED");
            } finally {
                backfill.bulkLoadFinished();
            }

            awaitReady();
            JsonNode evaluated = json(getAs(HAEM_CHEM_ENTRY, path + run));
            assertThat(evaluated.get("status").asString()).isEqualTo("REJECTED");
            assertThat(evaluated.get("reviewState").asString()).isEqualTo("OPEN");
        }

        private void awaitReady() {
            await().atMost(Duration.ofSeconds(120)).until(() -> backfill.state() == QcPreparationState.READY);
        }
    }

    // ---- S1.8b: idempotent entry, on the whole operation ----

    @Nested
    class Idempotency {

        @Test
        void twoConcurrentEntriesWithTheSameKeyCreateOneRun() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            Map<String, Object> body =
                    runBody(test, T, List.of(reading(numericLot(test, 1), 101), reading(numericLot(test, 2), 203.5)));
            String token = tokenFor(HAEM_CHEM_ENTRY);
            String key = issueKeyWithToken(token, QC_KIND, test.department());
            QcCounts before = qcCounts(test);

            List<MvcResult> results = sameKeyConcurrently(token, QC_RUNS, body, key);

            assertThat(results)
                    .allSatisfy(result -> assertThat(result.getResponse().getStatus())
                            .as(result.getResponse().getContentAsString())
                            .isEqualTo(201));
            assertThat(results.get(1).getResponse().getContentAsString())
                    .isEqualTo(results.get(0).getResponse().getContentAsString());
            assertThat(json(results.get(0)).get("status").asString()).isEqualTo("REJECTED");
            assertThat(qcCounts(test))
                    .as("one run, two readings, their two audit rows and the run's finding, one stored response")
                    .isEqualTo(new QcCounts(
                            before.runs() + 1,
                            before.readings() + 2,
                            before.qcAuditRows() + 3,
                            before.idempotencyRecords() + 1));
        }

        @Test
        void twoConcurrentAdditionsWithTheSameKeyAddOneReading() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            JsonNode run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(numericLot(test, 1), 100)));
            Map<String, Object> body = reading(numericLot(test, 2), 200);
            String token = tokenFor(HAEM_CHEM_ENTRY);
            String key = issueKeyWithToken(token, QC_KIND, test.department());
            QcCounts before = qcCounts(test);

            List<MvcResult> results = sameKeyConcurrently(token, readingsPath(id(run)), body, key);

            assertThat(results)
                    .allSatisfy(result ->
                            assertThat(result.getResponse().getStatus()).isEqualTo(201));
            assertThat(json(results.get(1))).isEqualTo(json(results.get(0)));
            assertThat(qcCounts(test))
                    .isEqualTo(new QcCounts(
                            before.runs(),
                            before.readings() + 1,
                            before.qcAuditRows() + 1,
                            before.idempotencyRecords() + 1));
        }

        @Test
        void aRetryAfterALostResponseReturnsTheStoredResponseAndWritesNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID level2 = numericLot(test, 2);
            Map<String, Object> body = runBody(test, T, List.of(reading(level1, 100.123456789), reading(level2, 200)));
            String token = tokenFor(HAEM_CHEM_ENTRY);
            String key = issueKeyWithToken(token, QC_KIND, test.department());
            MvcResult first = postWithTokenAndKey(token, QC_RUNS, body, key);
            assertThat(first.getResponse().getStatus()).isEqualTo(201);
            Map<String, Object> addition = reading(numericLot(test, 3), 300);
            String addKey = issueKeyWithToken(tokenFor(HAEM_CHEM_HEAD), QC_KIND, test.department());
            MvcResult firstAdd =
                    postWithTokenAndKey(tokenFor(HAEM_CHEM_HEAD), readingsPath(id(json(first))), addition, addKey);
            assertThat(firstAdd.getResponse().getStatus()).isEqualTo(201);
            QcCounts before = qcCounts(test);

            MvcResult retry = postWithTokenAndKey(token, QC_RUNS, body, key);
            MvcResult retryAdd =
                    postWithTokenAndKey(tokenFor(HAEM_CHEM_HEAD), readingsPath(id(json(first))), addition, addKey);

            assertThat(retry.getResponse().getStatus()).isEqualTo(201);
            assertThat(retry.getResponse().getContentAsString())
                    .as("the stored response, decimals and all, exactly")
                    .isEqualTo(first.getResponse().getContentAsString());
            assertThat(retryAdd.getResponse().getStatus()).isEqualTo(201);
            assertThat(retryAdd.getResponse().getContentAsString())
                    .isEqualTo(firstAdd.getResponse().getContentAsString());
            assertThat(qcCounts(test)).isEqualTo(before);
        }

        @Test
        void theSameKeyForADifferentBodyOrPathIsAConflictAndWritesNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            UUID level1 = numericLot(test, 1);
            UUID level2 = numericLot(test, 2);
            Map<String, Object> body = runBody(test, T, List.of(reading(level1, 100)));
            String token = tokenFor(HAEM_CHEM_ENTRY);
            String key = issueKeyWithToken(token, QC_KIND, test.department());
            JsonNode run = json(postWithTokenAndKey(token, QC_RUNS, body, key));
            QcCounts before = qcCounts(test);

            MvcResult otherBody =
                    postWithTokenAndKey(token, QC_RUNS, runBody(test, T, List.of(reading(level1, 101))), key);
            MvcResult otherPath = postWithTokenAndKey(token, readingsPath(id(run)), reading(level2, 200), key);

            for (MvcResult conflict : List.of(otherBody, otherPath)) {
                assertThat(conflict.getResponse().getStatus())
                        .as(conflict.getResponse().getContentAsString())
                        .isEqualTo(409);
            }
            assertThat(qcCounts(test)).isEqualTo(before);
        }

        @Test
        void aMissingKeyOrAKeyOfAnotherKindIsAFieldErrorAndWritesNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            Map<String, Object> body = runBody(test, T, List.of(reading(numericLot(test, 1), 100)));
            String token = tokenFor(HAEM_CHEM_ENTRY);
            String resultKey = issueKeyWithToken(token, "result", "haem-chem");
            QcCounts before = qcCounts(test);

            List<String> missing = fieldErrors(postWithTokenAndKey(token, QC_RUNS, body, null));
            List<String> wrongKind = fieldErrors(postWithTokenAndKey(token, QC_RUNS, body, resultKey));

            assertThat(missing).containsExactly(IDEMPOTENCY_KEY);
            assertThat(wrongKind).containsExactly(IDEMPOTENCY_KEY);
            assertThat(qcCounts(test)).isEqualTo(before);
        }

        @Test
        void aReplayAfterTheDepartmentAccessWasRevokedIsNotFound() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            Map<String, Object> body = runBody(test, T, List.of(reading(numericLot(test, 1), 100)));
            String username = testUser(
                    "qc.twodept.entry", Map.of(HAEM_CHEM, List.of("DATA_ENTRY"), SEROLOGY, List.of("DATA_ENTRY")));
            String token = login(username, SEED_PASSWORD);
            String key = issueKeyWithToken(token, QC_KIND, "haem-chem");
            MvcResult original = postWithTokenAndKey(token, QC_RUNS, body, key);
            assertThat(original.getResponse().getStatus()).isEqualTo(201);
            QcCounts before = qcCounts(test);

            revoke(username, HAEM_CHEM, "DATA_ENTRY");
            MvcResult replay = postWithTokenAndKey(token, QC_RUNS, body, key);

            assertThat(replay.getResponse().getStatus()).isEqualTo(404);
            assertThat(replay.getResponse().getContentAsString())
                    .doesNotContain(id(json(original)).toString())
                    .doesNotContain(test.code());
            assertThat(qcCounts(test)).isEqualTo(before);
        }

        @Test
        void aFailureInjectedMidTransactionLeavesNoRunReadingAuditOrIdempotencyRow() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            Map<String, Object> body =
                    runBody(test, T, List.of(reading(numericLot(test, 1), 104), reading(numericLot(test, 2), 200)));
            String token = tokenFor(HAEM_CHEM_ENTRY);
            String key = issueKeyWithToken(token, QC_KIND, test.department());
            List<Long> seenInside = new ArrayList<>();
            hook.armOnce(event -> {
                UUID runId = ((QcMeasurementRecorded) event).runId();
                seenInside.add(jdbc.sql("SELECT count(*) FROM qc_run WHERE id = :id")
                        .param("id", runId)
                        .query(Long.class)
                        .single());
                seenInside.add(jdbc.sql("SELECT count(*) FROM qc_measurement WHERE qc_run_id = :id")
                        .param("id", runId)
                        .query(Long.class)
                        .single());
                seenInside.add(jdbc.sql("SELECT count(*) FROM idempotency_record WHERE idem_key = :key")
                        .param("key", UUID.fromString(key))
                        .query(Long.class)
                        .single());
                seenInside.add(
                        jdbc.sql("""
                                SELECT count(*) FROM audit_event
                                 WHERE action = 'QC_MEASUREMENT_RECORDED' AND diff ->> 'runId' = CAST(:id AS text)
                                """).param("id", runId).query(Long.class).single());
                throw new IllegalStateException("injected failure in the middle of a QC entry (test only)");
            });
            QcCounts before = qcCounts(test);

            Throwable failure = org.assertj.core.api.Assertions.catchThrowable(
                    () -> postWithTokenAndKey(token, QC_RUNS, body, key));

            assertThat(failure).isNotNull();
            assertThat(seenInside)
                    .as("the run, both readings, the claimed key and the first audit row existed inside the"
                            + " transaction")
                    .containsExactly(1L, 2L, 1L, 1L);
            assertThat(qcCounts(test)).isEqualTo(before);
            assertThat(jdbc.sql("SELECT status FROM operation WHERE id = :key")
                            .param("key", UUID.fromString(key))
                            .query(String.class)
                            .single())
                    .isEqualTo("ISSUED");

            MvcResult retry = postWithTokenAndKey(token, QC_RUNS, body, key);
            assertThat(retry.getResponse().getStatus()).isEqualTo(201);
            assertThat(json(retry).get("status").asString()).isEqualTo("REJECTED");
        }

        /** S2.3a: the single optimistic-lock retry is around the entry's own transaction. */
        @Test
        void aStaleVersionRetriesTheWholeTransactionOnce(CapturedOutput output) throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            JsonNode run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(numericLot(test, 1), 100)));
            Map<String, Object> body = reading(numericLot(test, 2), 204);
            String token = tokenFor(HAEM_CHEM_ENTRY);
            String key = issueKeyWithToken(token, QC_KIND, test.department());
            QcCounts before = qcCounts(test);
            ExecutorService threads = Executors.newSingleThreadExecutor();
            try (Connection interferer = bumpRunVersionAndHoldIt(dataSource, id(run))) {
                Future<MvcResult> add =
                        threads.submit(() -> postWithTokenAndKey(token, readingsPath(id(run)), body, key));
                awaitBlockedBy(jdbc, interferer, WAIT);
                interferer.commit();

                MvcResult added = add.get(WAIT.toSeconds(), TimeUnit.SECONDS);
                assertThat(added.getResponse().getStatus())
                        .as(added.getResponse().getContentAsString())
                        .isEqualTo(201);
                assertThat(json(added).get("status").asString()).isEqualTo("REJECTED");
            } finally {
                threads.shutdownNow();
            }

            assertThat(output.getOut()).containsOnlyOnce("QC entry met a stale version; retrying its transaction once");
            assertThat(output.getOut()).doesNotContain("QC entry met a stale version again");
            assertThat(qcCounts(test))
                    .as("the first attempt left nothing; the retry wrote one reading, its audit rows, one response")
                    .isEqualTo(new QcCounts(
                            before.runs(),
                            before.readings() + 1,
                            before.qcAuditRows() + 2,
                            before.idempotencyRecords() + 1));
        }

        @Test
        void aSecondStaleVersionIs409AndWritesNothing() throws Exception {
            QcTest test = numericTest(HAEM_CHEM);
            JsonNode run = enterRun(HAEM_CHEM_ENTRY, test, T, List.of(reading(numericLot(test, 1), 100)));
            Map<String, Object> body = reading(numericLot(test, 2), 204);
            String token = tokenFor(HAEM_CHEM_ENTRY);
            String key = issueKeyWithToken(token, QC_KIND, test.department());
            QcCounts before = qcCounts(test);
            ExecutorService threads = Executors.newFixedThreadPool(2);
            CountDownLatch retryInside = new CountDownLatch(1);
            CountDownLatch releaseRetry = new CountDownLatch(1);
            try (Connection first = bumpRunVersionAndHoldIt(dataSource, id(run))) {
                Future<MvcResult> add =
                        threads.submit(() -> postWithTokenAndKey(token, readingsPath(id(run)), body, key));
                // The first attempt waits on the run row, after its reading event.
                awaitBlockedBy(jdbc, first, WAIT);
                // The retry's reading event pauses it after it has read the run and before it writes it (S2.6b: no
                // reliance on the order of PostgreSQL's lock queue between a second interferer and the retry).
                hook.armOnce(event -> {
                    retryInside.countDown();
                    try {
                        releaseRetry.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                });
                first.commit();
                assertThat(retryInside.await(WAIT.toSeconds(), TimeUnit.SECONDS))
                        .as("the first attempt met the stale version and the retry started")
                        .isTrue();
                // A second interferer changes the version the retry has read and holds the row when it writes.
                try (Connection held = bumpRunVersionAndHoldIt(dataSource, id(run))) {
                    releaseRetry.countDown();
                    awaitBlockedBy(jdbc, held, WAIT);
                    held.commit();
                }

                MvcResult refused = add.get(WAIT.toSeconds(), TimeUnit.SECONDS);
                assertThat(refused.getResponse().getStatus()).isEqualTo(409);
                assertThat(json(refused).get("title").asString()).isEqualTo(QcEvaluationService.STALE_TITLE);
            } finally {
                releaseRetry.countDown();
                threads.shutdownNow();
            }

            assertThat(qcCounts(test)).isEqualTo(before);
            assertThat(jdbc.sql("SELECT status FROM operation WHERE id = :key")
                            .param("key", UUID.fromString(key))
                            .query(String.class)
                            .single())
                    .isEqualTo("ISSUED");
        }

        /**
         * The first request pauses inside its transaction (after the run and readings were written) until the second,
         * with the same key, is waiting on the key's operation row; then both finish.
         */
        private List<MvcResult> sameKeyConcurrently(String token, String path, Object body, String key)
                throws Exception {
            CountDownLatch firstInside = new CountDownLatch(1);
            CountDownLatch releaseFirst = new CountDownLatch(1);
            hook.armOnce(event -> {
                firstInside.countDown();
                try {
                    releaseFirst.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            ExecutorService threads = Executors.newFixedThreadPool(2);
            try {
                Future<MvcResult> first = threads.submit(() -> postWithTokenAndKey(token, path, body, key));
                assertThat(firstInside.await(30, TimeUnit.SECONDS)).isTrue();
                Future<MvcResult> second = threads.submit(() -> postWithTokenAndKey(token, path, body, key));
                awaitBlockedOn(OPERATION_ROW_LOCK);
                releaseFirst.countDown();
                return List.of(first.get(60, TimeUnit.SECONDS), second.get(60, TimeUnit.SECONDS));
            } finally {
                releaseFirst.countDown();
                threads.shutdownNow();
            }
        }
    }

    // ---- schema ----

    @Test
    void theDatabaseRefusesASecondReadingOfTheSameLotInARun() {
        QcTest test = numericTest(HAEM_CHEM);
        UUID level1 = numericLot(test, 1);
        gy.gov.moh.nphrl.labplatform.SqlFixtures fixtures = new gy.gov.moh.nphrl.labplatform.SqlFixtures(jdbc);
        UUID run = fixtures.qcRun(HAEM_CHEM, test.id(), T);
        fixtures.numericQcMeasurement(HAEM_CHEM, test.id(), run, level1, 100, T, userId(ADMIN));

        assertThat(org.assertj.core.api.Assertions.catchThrowable(
                        () -> fixtures.numericQcMeasurement(HAEM_CHEM, test.id(), run, level1, 101, T, userId(ADMIN))))
                .hasMessageContaining("qc_measurement_run_lot_key");
    }

    // ---- keyset paging helpers (plan M1.11) ----

    /**
     * Next free day of 2019 for the cursor tests' runs. No test names a date in 2019 (the other QC tests use 2001, 2003
     * and 2026; the results cursor tests 2020; other tests 2005 to 2010 and 2022 onwards), and the QC metrics count
     * only runs with readings in the period asked for, so these runs meet no other test's rows and change no other
     * test's figures. A list of a whole department also meets other tests' runs, so the cursor tests compare such a
     * page with the database at the time of the request.
     */
    private static final AtomicInteger CURSOR_DAYS = new AtomicInteger();

    private static Instant cursorDay() {
        return Instant.parse("2019-01-01T00:00:00Z").plus(CURSOR_DAYS.getAndIncrement(), ChronoUnit.DAYS);
    }

    /**
     * A run of {@code test} at {@code runAt} with the given stored status and review state, written with plain SQL and
     * without readings, so no evaluation ever recomputes it.
     */
    private UUID fixtureRun(QcTest test, Instant runAt, String status, String review) {
        UUID run = new gy.gov.moh.nphrl.labplatform.SqlFixtures(jdbc).qcRun(test.departmentId(), test.id(), runAt);
        jdbc.sql("UPDATE qc_run SET status = :status, review_state = :review, review_changed_at = :changed"
                        + " WHERE id = :id")
                .param("status", status)
                .param("review", review)
                .param("changed", "NONE".equals(review) ? null : utc(runAt), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("id", run)
                .update();
        return run;
    }

    /** The earliest and the latest time a cursor can hold ({@code KeysetCursor}: years 1 to 9999, UTC). */
    private static final Instant EARLIEST_CURSOR = Instant.parse("0001-01-01T00:00:00Z");

    private static final Instant LATEST_CURSOR = Instant.parse("9999-12-31T23:59:59.999999999Z");

    /** Five runs of a Haem/Chem test of their own on a cursor day, run {@code i} at hour {@code i}, oldest first. */
    private record FiveRuns(Instant day, QcTest test, List<UUID> oldestFirst) {

        String query() {
            return "department=haem-chem&test=" + test.code();
        }

        Instant hour(int i) {
            return day.plus(i, ChronoUnit.HOURS);
        }

        UUID at(int i) {
            return oldestFirst.get(i);
        }

        /** The ids of the given runs in the given order (for newest-first pages, runs from 4 down). */
        List<UUID> newestFirst(int... runs) {
            List<UUID> ids = new ArrayList<>();
            for (int run : runs) {
                ids.add(at(run));
            }
            return ids;
        }
    }

    private FiveRuns fiveRuns() {
        Instant day = cursorDay();
        QcTest test = numericTest(HAEM_CHEM);
        List<UUID> runs = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            runs.add(fixtureRun(test, day.plus(i, ChronoUnit.HOURS), "ACCEPTED", "NONE"));
        }
        return new FiveRuns(day, test, runs);
    }

    /** Deletes fixture runs (written without readings, so nothing else refers to them). */
    private void deleteRuns(List<UUID> runs) {
        jdbc.sql("DELETE FROM qc_run WHERE id IN (:ids)").param("ids", runs).update();
    }

    /** A test of the window and its runs, oldest first (run {@code i} at hour {@code i} of the window's day). */
    private record WindowTest(QcTest test, List<UUID> runs) {

        String code() {
            return test.code();
        }
    }

    /**
     * Twelve runs one hour apart for each of two Haem/Chem tests and one Serology test, at the same times. Test
     * {@code a} cycles ACCEPTED, WARNING, REJECTED with its review OPEN, REJECTED with its review CLOSED; test
     * {@code b} the same cycle two hours on (its OPEN runs at hours 0, 4 and 8); every Serology run is REJECTED with
     * its review OPEN.
     */
    private record CursorWindow(Instant day, WindowTest a, WindowTest b, WindowTest serology) {}

    private static final String[][] CYCLE = {
        {"ACCEPTED", "NONE"}, {"WARNING", "NONE"}, {"REJECTED", "OPEN"}, {"REJECTED", "CLOSED"}
    };

    private CursorWindow cursorWindow() {
        Instant day = cursorDay();
        WindowTest a = new WindowTest(numericTest(HAEM_CHEM), new ArrayList<>());
        WindowTest b = new WindowTest(numericTest(HAEM_CHEM), new ArrayList<>());
        WindowTest serology = new WindowTest(kitTest(SEROLOGY), new ArrayList<>());
        for (int i = 0; i < 12; i++) {
            Instant at = day.plus(i, ChronoUnit.HOURS);
            a.runs().add(fixtureRun(a.test(), at, CYCLE[i % 4][0], CYCLE[i % 4][1]));
            b.runs().add(fixtureRun(b.test(), at, CYCLE[(i + 2) % 4][0], CYCLE[(i + 2) % 4][1]));
            serology.runs().add(fixtureRun(serology.test(), at, "REJECTED", "OPEN"));
        }
        return new CursorWindow(day, a, b, serology);
    }

    /** Ids of a test's runs in the list's order (run time, then id as PostgreSQL orders uuids, newest first). */
    private List<UUID> runsOf(QcTest test, String status, String review) {
        return expected(test.departmentId(), test.id(), status, review, null, Integer.MAX_VALUE);
    }

    /**
     * The page the list must return for {@code position}: at most {@code size} runs of the department (and of the
     * test, status and review state, where given) beyond it, the nearest ones, newest first.
     */
    private List<UUID> expectedBeyond(
            UUID department, UUID test, String status, String review, KeysetCursor position, int size) {
        return expected(department, test, status, review, position, size);
    }

    private List<UUID> expected(
            UUID department, UUID test, String status, String review, KeysetCursor position, int size) {
        boolean before = position != null && position.direction() == KeysetCursor.Direction.BEFORE;
        StringBuilder sql = new StringBuilder("SELECT id FROM qc_run WHERE department_id = :department");
        Map<String, Object> params = new java.util.HashMap<>();
        params.put("department", department);
        if (test != null) {
            sql.append(" AND test_definition_id = :test");
            params.put("test", test);
        }
        if (status != null) {
            sql.append(" AND status = :status");
            params.put("status", status);
        }
        if (review != null) {
            sql.append(" AND review_state = :review");
            params.put("review", review);
        }
        if (position != null) {
            sql.append(" AND (run_at, id) ").append(before ? ">" : "<").append(" (:at, :id)");
            params.put("at", utc(position.at()));
            params.put("id", position.id());
        }
        String direction = before ? "ASC" : "DESC";
        sql.append(" ORDER BY run_at ").append(direction).append(", id ").append(direction);
        sql.append(" LIMIT :size");
        params.put("size", size);
        List<UUID> ids =
                jdbc.sql(sql.toString()).params(params).query(UUID.class).list();
        return before ? ids.reversed() : ids;
    }

    private Instant runAt(UUID run) {
        return jdbc.sql("SELECT run_at FROM qc_run WHERE id = :id")
                .param("id", run)
                .query(OffsetDateTime.class)
                .single()
                .toInstant();
    }

    /** One page of the runs list as Haem/Chem data entry, asserting 200. */
    private JsonNode runsPage(String query) throws Exception {
        MvcResult result = getAs(HAEM_CHEM_ENTRY, QC_RUNS + "?" + query);
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        return json(result);
    }

    /** Pages from the first, following nextCursor until it is null. */
    private List<JsonNode> walkForward(String query) throws Exception {
        List<JsonNode> pages = new ArrayList<>();
        JsonNode page = runsPage(query);
        pages.add(page);
        while (!cursorOf(page, "nextCursor").isNull()) {
            assertThat(pages).as("a walk that does not end").hasSizeLessThan(100);
            page = runsPage(query + "&cursor=" + page.get("nextCursor").asString());
            pages.add(page);
        }
        return pages;
    }

    /** {@code last} and the pages before it, following previousCursor until it is null; first page first. */
    private List<JsonNode> walkBackward(String query, JsonNode last) throws Exception {
        List<JsonNode> pages = new ArrayList<>();
        JsonNode page = last;
        pages.addFirst(page);
        while (!cursorOf(page, "previousCursor").isNull()) {
            assertThat(pages).as("a walk that does not end").hasSizeLessThan(100);
            page = runsPage(query + "&cursor=" + page.get("previousCursor").asString());
            pages.addFirst(page);
        }
        return pages;
    }

    /** The cursor field, which every page has (a string, or null at that end). */
    private static JsonNode cursorOf(JsonNode page, String field) {
        assertThat(page.has(field)).as(field).isTrue();
        return page.get(field);
    }

    /** No previous page on the first, no next page on the last, both on every other page; no offset field (M1.19). */
    private static void assertEnds(List<JsonNode> pages) {
        for (int i = 0; i < pages.size(); i++) {
            assertThat(cursorOf(pages.get(i), "previousCursor").isNull())
                    .as("previous of page %d", i)
                    .isEqualTo(i == 0);
            assertThat(cursorOf(pages.get(i), "nextCursor").isNull())
                    .as("next of page %d", i)
                    .isEqualTo(i == pages.size() - 1);
            assertNoOffsetFields(pages.get(i));
        }
    }

    private static List<UUID> runIds(JsonNode page) {
        return ids(page.get("items"));
    }

    private static List<UUID> allIds(List<JsonNode> pages) {
        List<UUID> all = new ArrayList<>();
        pages.forEach(page -> all.addAll(runIds(page)));
        return all;
    }

    private static List<JsonNode> concat(List<JsonNode> first, List<JsonNode> second) {
        List<JsonNode> all = new ArrayList<>(first);
        all.addAll(second);
        return all;
    }

    // ---- helpers ----

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asString()));
        return values;
    }

    private static List<UUID> ids(JsonNode items) {
        List<UUID> ids = new ArrayList<>();
        items.forEach(item -> ids.add(id(item)));
        return ids;
    }
}

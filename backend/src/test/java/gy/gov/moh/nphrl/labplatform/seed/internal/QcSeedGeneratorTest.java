package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.ControlLevel;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.KitQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.LimitControl;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.LimitQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.NumericQc;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.QcTest;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.Side;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Lot;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Measurement;
import gy.gov.moh.nphrl.labplatform.seed.internal.QcSeedData.Run;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/**
 * The QC seed generator (plan S1.10, synthetic-data skill) on the real QC configuration, without a database:
 * determinism, volumes, the lot change at day 90, the planted problems exactly as specified, and no other reject
 * pattern (checked by an independent evaluation of the Westgard rules, {@link ReferenceRejectRules}).
 */
class QcSeedGeneratorTest {

    private static final LocalDate ANCHOR = LocalDate.parse("2026-11-16");
    private static final List<QcTest> CONFIG = RealQcConfig.load();
    private static final QcSeedData DATA = generate(ANCHOR);

    private static QcSeedData generate(LocalDate anchor) {
        return new QcSeedGenerator().generate(CONFIG, SeedContext.of(anchor));
    }

    // ---- determinism ----

    @Test
    void theSameSeedAndAnchorGiveIdenticalRows() {
        QcSeedData again = generate(ANCHOR);

        assertThat(again.lots()).isEqualTo(DATA.lots());
        assertThat(again.runs()).isEqualTo(DATA.runs());
        assertThat(again.measurements()).isEqualTo(DATA.measurements());
    }

    /**
     * SHA-256 of {@link #canonical} for {@link SeedContext#SEED} and anchor 2026-11-16, pinning the generated rows
     * across JVMs and JDK updates (random algorithm, Gaussian sampling, rounding). Changing it is a reviewed change:
     * it changes the seeded data, so S2.3b's golden file ({@code qc/seed-evaluation.golden.json}) must be regenerated
     * and its diff reviewed in the same change.
     *
     * <p>S3.13 U4a4b changed it (from {@code b6c7fee6…}): the HIV ELISA's limit lots, runs and readings were added and
     * the lot line gained the limit side and value. {@link #theOtherTestsRowsAreUnchangedByTheElisa} shows that every
     * row of the other seven tests is exactly as before.
     */
    private static final String PINNED_SHA256 = "dc72bf31b717269f80c4ef3ce579536fda2b786f6af32784825e2799a6d156b7";

    /** The pin before S3.13 U4a4b (S3.13 U1): the seven tests of Stage 2, lot lines without the limit fields. */
    private static final String PINNED_SHA256_WITHOUT_ELISA =
            "b6c7fee638c2965c9cad393d934d558ad5011c5264e0754830fb1523c0ab4fdb";

    @Test
    void theGeneratedRowsArePinned() throws java.security.NoSuchAlgorithmException {
        assertThat(sha256(canonical(DATA, true))).isEqualTo(PINNED_SHA256);
    }

    /**
     * S3.13 U4a4b: the HIV ELISA has its own random streams, so adding it leaves every row of the other tests
     * byte-identical: without the ELISA's rows, and in the lot line format of before, the rows give the previous pin.
     */
    @Test
    void theOtherTestsRowsAreUnchangedByTheElisa() throws java.security.NoSuchAlgorithmException {
        UUID elisa = RealQcConfig.testId("hiv_elisa");
        QcSeedData withoutElisa = new QcSeedData(
                DATA.lots().stream()
                        .filter(lot -> !lot.testDefinitionId().equals(elisa))
                        .toList(),
                DATA.runs().stream()
                        .filter(run -> !run.testDefinitionId().equals(elisa))
                        .toList(),
                DATA.measurements().stream()
                        .filter(m -> !m.testDefinitionId().equals(elisa))
                        .toList());

        assertThat(withoutElisa.lots()).hasSize(DATA.lots().size() - 4);
        assertThat(sha256(canonical(withoutElisa, false))).isEqualTo(PINNED_SHA256_WITHOUT_ELISA);
    }

    private static String sha256(String text) throws java.security.NoSuchAlgorithmException {
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return java.util.HexFormat.of().formatHex(digest);
    }

    /**
     * One line per row (lots, runs, readings in generation order), fields separated by {@code |}, nulls as -.
     *
     * @param withLimitFields whether lot lines carry the limit side and value (from S3.13 U4a4b); false gives the
     *     earlier format
     */
    private static String canonical(QcSeedData data, boolean withLimitFields) {
        StringBuilder text = new StringBuilder();
        data.lots().forEach(lot -> {
            List<Object> fields = new ArrayList<>(java.util.Arrays.asList(
                    "lot",
                    lot.id(),
                    lot.departmentId(),
                    lot.testDefinitionId(),
                    lot.testCode(),
                    lot.controlType(),
                    lot.level(),
                    lot.controlName(),
                    lot.lotNo(),
                    lot.targetMean(),
                    lot.targetSd(),
                    lot.expectedValue()));
            if (withLimitFields) {
                fields.add(lot.limitSide());
                fields.add(lot.limitValue());
            }
            fields.add(lot.validFrom());
            fields.add(lot.validTo());
            line(text, fields.toArray());
        });
        data.runs()
                .forEach(run -> line(
                        text, "run", run.id(), run.departmentId(), run.testDefinitionId(), run.runAt(), run.day()));
        data.measurements()
                .forEach(m -> line(
                        text,
                        "reading",
                        m.id(),
                        m.departmentId(),
                        m.testDefinitionId(),
                        m.controlType(),
                        m.runId(),
                        m.lotId(),
                        m.valueNumeric(),
                        m.valueText(),
                        m.measuredAt(),
                        m.day()));
        return text.toString();
    }

    private static void line(StringBuilder text, Object... fields) {
        text.append(java.util.Arrays.stream(fields)
                        .map(field -> field == null
                                ? "-"
                                : field instanceof BigDecimal number ? number.toPlainString() : field.toString())
                        .collect(Collectors.joining("|")))
                .append('\n');
    }

    @Test
    void anotherAnchorMovesTheTimesButKeepsTheReadings() {
        QcSeedData later = generate(ANCHOR.plusDays(7));

        assertThat(later.measurements()).hasSameSizeAs(DATA.measurements());
        for (int i = 0; i < DATA.measurements().size(); i++) {
            Measurement before = DATA.measurements().get(i);
            Measurement after = later.measurements().get(i);
            assertThat(after.valueNumeric()).isEqualTo(before.valueNumeric());
            assertThat(after.valueText()).isEqualTo(before.valueText());
            assertThat(Duration.between(before.measuredAt(), after.measuredAt()))
                    .isEqualTo(Duration.ofDays(7));
        }
    }

    @Test
    void anotherSeedGivesOtherReadings() {
        QcSeedData other = new QcSeedGenerator().generate(CONFIG, new SeedContext(SeedContext.SEED + 1, ANCHOR));

        assertThat(other.measurements())
                .extracting(Measurement::valueNumeric)
                .isNotEqualTo(DATA.measurements().stream()
                        .map(Measurement::valueNumeric)
                        .toList());
    }

    // ---- volumes and shape ----

    /** Monday to Friday days of the 180-day window ending on {@code anchor}, counted by hand. */
    private static int workingDays(LocalDate anchor) {
        int days = 0;
        for (LocalDate day = anchor.minusDays(179); !day.isAfter(anchor); day = day.plusDays(1)) {
            if (day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY) {
                days++;
            }
        }
        return days;
    }

    /** S3.13 U4a4b: the HIV Ag/Ab ELISA runs on the 128 working days of the golden window. */
    private static final int ELISA_RUNS = 128;

    @Test
    void lotsRunsAndReadingsForEveryTestAndDay() {
        assertThat(workingDays(ANCHOR)).as("working days of the golden window").isEqualTo(ELISA_RUNS);
        // S2.15 (D61): haemoglobin and WBC x 3 levels x 2 lots + glucose and creatinine x 2 levels x 2 lots + 3 kit
        // tests (dengue IgM, HIV rapid, syphilis RPR) x 2 controls + (S3.13 U4a4b) the HIV ELISA's 4 limit controls.
        assertThat(DATA.lots()).hasSize(2 * 3 * 2 + 2 * 2 * 2 + 3 * 2 + 4);
        // 7 tests x 180 days, every level or control in every run: 3 + 3 + 2 + 2 numeric readings, 3 x 2 kit readings;
        // and the HIV ELISA on working days only, 4 limit readings per run.
        assertThat(DATA.runs()).hasSize(7 * 180 + ELISA_RUNS);
        assertThat(DATA.measurements()).hasSize((3 + 3 + 2 + 2 + 3 * 2) * 180 + 4 * ELISA_RUNS);

        Map<UUID, List<Run>> runsByTest = DATA.runs().stream().collect(Collectors.groupingBy(Run::testDefinitionId));
        assertThat(runsByTest).hasSize(8);
        UUID elisa = RealQcConfig.testId("hiv_elisa");
        runsByTest.forEach((test, runs) -> {
            if (test.equals(elisa)) {
                // Counted per working day, not per day.
                SeedContext context = SeedContext.of(ANCHOR);
                assertThat(runs.stream().map(Run::day).collect(Collectors.toSet()))
                        .hasSize(ELISA_RUNS)
                        .allSatisfy(day -> assertThat(context.date(day).getDayOfWeek())
                                .isNotIn(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY))
                        .contains(0, 179);
            } else {
                assertThat(runs.stream().map(Run::day).collect(Collectors.toSet()))
                        .hasSize(180)
                        .contains(0, 179);
            }
        });
        Map<UUID, List<Measurement>> byRun =
                DATA.measurements().stream().collect(Collectors.groupingBy(Measurement::runId));
        Map<UUID, Lot> lots = lots();
        assertThat(byRun).hasSize(7 * 180 + ELISA_RUNS);
        byRun.values().forEach(readings -> {
            String test = lots.get(readings.getFirst().lotId()).testCode();
            int expected = Set.of("haemoglobin", "wbc").contains(test) ? 3 : test.equals("hiv_elisa") ? 4 : 2;
            assertThat(readings).as(test).hasSize(expected);
            Set<String> controls = readings.stream()
                    .map(m -> lots.get(m.lotId()))
                    .map(lot -> lot.level() != null ? "L" + lot.level() : lot.controlName())
                    .collect(Collectors.toSet());
            assertThat(controls).as(test).hasSize(expected);
        });
    }

    /** S2.15 (D61): haematology runs a third control level with its own illustrative targets; biochemistry stays at two. */
    @Test
    void haematologyHasAThirdControlLevelWithItsOwnTargets() {
        assertThat(lot("haemoglobin", 3, "HGB-L3-2611").targetMean()).isEqualByComparingTo("17.5");
        assertThat(lot("haemoglobin", 3, "HGB-L3-2611").targetSd()).isEqualByComparingTo("0.3");
        assertThat(lot("haemoglobin", 3, "HGB-L3-2608").targetMean()).isEqualByComparingTo("17.26");
        assertThat(lot("wbc", 3, "WBC-L3-2611").targetMean()).isEqualByComparingTo("2.5");
        assertThat(lot("wbc", 3, "WBC-L3-2611").targetSd()).isEqualByComparingTo("0.12");
        assertThat(lot("wbc", 3, "WBC-L3-2608").targetMean()).isEqualByComparingTo("2.404");
        Map<String, Set<Integer>> levels = DATA.lots().stream()
                .filter(lot -> lot.level() != null)
                .collect(Collectors.groupingBy(Lot::testCode, Collectors.mapping(Lot::level, Collectors.toSet())));
        assertThat(levels)
                .containsOnlyKeys("haemoglobin", "wbc", "glucose", "creatinine", "hiv_elisa")
                .containsEntry("haemoglobin", Set.of(1, 2, 3))
                .containsEntry("wbc", Set.of(1, 2, 3))
                .containsEntry("glucose", Set.of(1, 2))
                .containsEntry("creatinine", Set.of(1, 2))
                // S3.13 U4a4b: the HIV ELISA's limit controls carry levels 1 to 4 (and their names).
                .containsEntry("hiv_elisa", Set.of(1, 2, 3, 4));
        // Level 3 carries no planted problem: it never completes a reject rule.
        assertThat(ReferenceRejectRules.rejects(DATA)).noneMatch(finding -> finding.contains(" L3 "));
    }

    @Test
    void numericLotsTakeTheirTargetsFromTheQcConfiguration() {
        for (QcTest test : CONFIG) {
            if (!(test instanceof NumericQc numeric)) {
                continue;
            }
            for (ControlLevel level : numeric.levels()) {
                Lot current = lot(numeric.testCode(), level.level(), level.lot());
                assertThat(current.targetMean()).isEqualByComparingTo(level.mean());
                assertThat(current.targetSd()).isEqualByComparingTo(level.sd());
                assertThat(current.departmentId()).isEqualTo(numeric.departmentId());
                assertThat(current.testDefinitionId()).isEqualTo(numeric.testDefinitionId());
            }
        }
        assertThat(lot("glucose", 2, "GLU-L2-2611").targetMean()).isEqualByComparingTo("15.0");
        assertThat(lot("glucose", 2, "GLU-L2-2611").targetSd()).isEqualByComparingTo("0.4");
    }

    @Test
    void kitLotsExpectTheConfiguredReadingAndAreReadEveryDay() {
        List<Lot> kitLots = DATA.lots().stream()
                .filter(lot -> lot.controlType().equals(QcSeedData.CATEGORICAL))
                .toList();
        assertThat(kitLots)
                .extracting(Lot::testCode, Lot::controlName, Lot::expectedValue, Lot::lotNo)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(
                                "dengue_igm", "Positive control", "POSITIVE", "DENGUE-IGM-PC-01"),
                        org.assertj.core.groups.Tuple.tuple(
                                "dengue_igm", "Negative control", "NEGATIVE", "DENGUE-IGM-NC-01"),
                        org.assertj.core.groups.Tuple.tuple(
                                "hiv_rapid", "Positive control", "POSITIVE", "HIV-RAPID-PC-01"),
                        org.assertj.core.groups.Tuple.tuple(
                                "hiv_rapid", "Negative control", "NEGATIVE", "HIV-RAPID-NC-01"),
                        org.assertj.core.groups.Tuple.tuple(
                                "syphilis_rpr", "Positive control", "REACTIVE", "SYPHILIS-RPR-PC-01"),
                        org.assertj.core.groups.Tuple.tuple(
                                "syphilis_rpr", "Negative control", "NON_REACTIVE", "SYPHILIS-RPR-NC-01"));
        kitLots.forEach(lot -> {
            assertThat(lot.level()).isNull();
            assertThat(lot.targetMean()).isNull();
            assertThat(lot.targetSd()).isNull();
            assertThat(lot.validFrom()).isEqualTo(SeedContext.of(ANCHOR).dayStart(0));
            assertThat(lot.validTo()).isNull();
        });
    }

    // ---- lot change at day 90 ----

    @Test
    void everyNumericLevelChangesLotAtDay90() {
        SeedContext context = SeedContext.of(ANCHOR);
        Map<UUID, Lot> lots = lots();
        for (QcTest test : CONFIG) {
            if (!(test instanceof NumericQc numeric)) {
                continue;
            }
            for (ControlLevel level : numeric.levels()) {
                Lot current = lot(numeric.testCode(), level.level(), level.lot());
                Lot previous = lot(numeric.testCode(), level.level(), QcSeedGenerator.previousLotNumber(level.lot()));
                assertThat(previous.validFrom()).isEqualTo(context.dayStart(0));
                assertThat(previous.validTo()).isEqualTo(context.dayStart(90)).isEqualTo(current.validFrom());
                assertThat(current.validTo()).isNull();
                // Slightly different target mean (0.8 SD lower), same SD.
                assertThat(previous.targetMean())
                        .isEqualByComparingTo(level.mean().subtract(level.sd().multiply(new BigDecimal("0.8"))));
                assertThat(previous.targetSd()).isEqualByComparingTo(level.sd());

                List<Measurement> readings = DATA.measurements().stream()
                        .filter(m -> lots.get(m.lotId()).testCode().equals(numeric.testCode())
                                && lots.get(m.lotId()).level() == level.level())
                        .toList();
                assertThat(readings).hasSize(180);
                readings.forEach(m -> {
                    assertThat(m.lotId()).isEqualTo(m.day() < 90 ? previous.id() : current.id());
                    Lot used = lots.get(m.lotId());
                    assertThat(m.measuredAt()).isAfterOrEqualTo(used.validFrom());
                    if (used.validTo() != null) {
                        assertThat(m.measuredAt()).isBefore(used.validTo());
                    }
                });
            }
        }
        assertThat(lot("glucose", 1, "GLU-L1-2608").targetMean()).isEqualByComparingTo("4.88");
    }

    @Test
    void previousLotNumbersAreThreeMonthsEarlier() {
        assertThat(QcSeedGenerator.previousLotNumber("GLU-L1-2611")).isEqualTo("GLU-L1-2608");
        assertThat(QcSeedGenerator.previousLotNumber("CRE-L2-2602")).isEqualTo("CRE-L2-2511");
        assertThat(QcSeedGenerator.previousLotNumber("LOT-A")).isEqualTo("LOT-A-P");
        assertThat(QcSeedGenerator.previousLotNumber("X-2613")).isEqualTo("X-2613-P");
    }

    // ---- planted problems ----

    @Test
    void glucoseLevel2DaysFrom150To165AreAllBetween1Point1And1Point9Sd() {
        List<BigDecimal> zs = zScores("glucose", 2, 150, 165);

        assertThat(zs)
                .hasSize(16)
                .allSatisfy(z -> assertThat(z).isBetween(new BigDecimal("1.1"), new BigDecimal("1.9")));
    }

    @Test
    void creatinineLevel1Day120IsExactly3Point4Sd() {
        assertThat(zScores("creatinine", 1, 120, 120))
                .singleElement()
                .satisfies(z -> assertThat(z).isEqualByComparingTo("3.4"));
        // S3.13 U1: 0.90 + 3.4 × 0.03 mg/dL, exact at scale 4.
        assertThat(reading("creatinine", 1, 120).valueNumeric()).isEqualByComparingTo("1.002");
    }

    @Test
    void haemoglobinLevel1Days60And61AreMinus2Point3AndMinus2Point4Sd() {
        List<BigDecimal> zs = zScores("haemoglobin", 1, 60, 61);

        assertThat(zs.get(0)).isEqualByComparingTo("-2.3");
        assertThat(zs.get(1)).isEqualByComparingTo("-2.4");
        // Days 60-61 use the previous lot (target 12.8, SD 0.25).
        assertThat(reading("haemoglobin", 1, 60).valueNumeric()).isEqualByComparingTo("12.225");
        assertThat(reading("haemoglobin", 1, 61).valueNumeric()).isEqualByComparingTo("12.2");
    }

    @Test
    void dengueIgmPositiveControlReadsNegativeOnDay140AndEveryOtherKitControlReadsItsExpectedValue() {
        Map<UUID, Lot> lots = lots();
        List<String> mismatches = new ArrayList<>();
        DATA.measurements().stream()
                .filter(m -> m.controlType().equals(QcSeedData.CATEGORICAL))
                .forEach(m -> {
                    Lot lot = lots.get(m.lotId());
                    assertThat(m.valueNumeric()).isNull();
                    if (!m.valueText().equals(lot.expectedValue())) {
                        mismatches.add(lot.testCode() + " " + lot.controlName() + " day " + m.day() + " reads "
                                + m.valueText() + " expected " + lot.expectedValue());
                    }
                });

        assertThat(mismatches).containsExactly("dengue_igm Positive control day 140 reads NEGATIVE expected POSITIVE");
    }

    @Test
    void thePlantedPatternsAreTheOnlyRejectFindings() {
        List<String> expected = new ArrayList<>();
        expected.add("creatinine L1 day 120 1-3s");
        expected.add("haemoglobin L1 day 61 2-2s");
        // 4-1s from the 4th day of the shift, 10x from the 10th.
        expected.addAll(ReferenceRejectRules.range("glucose L2", 153, 165, "4-1s"));
        expected.addAll(ReferenceRejectRules.range("glucose L2", 159, 165, "10x"));

        assertThat(ReferenceRejectRules.rejects(DATA)).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void theShiftHasNo1To2sWarningsAndTheOutliersDo() {
        TreeSet<String> warnings = ReferenceRejectRules.warnings(DATA);

        assertThat(warnings)
                .contains("creatinine L1 day 120 1-2s", "haemoglobin L1 day 60 1-2s", "haemoglobin L1 day 61 1-2s")
                .noneMatch(w -> w.startsWith("glucose L2 day 1") && day(w) >= 150 && day(w) <= 165);
        // Normal noise still produces some ordinary warnings (the data is not trimmed to look perfect).
        assertThat(warnings.size()).isGreaterThan(10);
    }

    @Test
    void everyNumericTestHasA30DayWindowWithoutRejectFindings() {
        TreeSet<String> rejects = ReferenceRejectRules.rejects(DATA);
        for (QcTest test : CONFIG) {
            if (!(test instanceof NumericQc numeric)) {
                continue;
            }
            Set<Integer> rejectDays = rejects.stream()
                    .filter(f -> f.startsWith(numeric.testCode() + " "))
                    .map(QcSeedGeneratorTest::day)
                    .collect(Collectors.toSet());
            boolean clean = false;
            for (int start = 0; start + 30 <= 180 && !clean; start++) {
                int from = start;
                clean = rejectDays.stream().noneMatch(d -> d >= from && d < from + 30);
            }
            assertThat(clean).as("30 clean days for %s", numeric.testCode()).isTrue();
        }
    }

    @Test
    void noZScoreLiesOnARuleLimit() {
        Map<UUID, Lot> lots = lots();
        DATA.measurements().stream()
                .filter(m -> m.controlType().equals(QcSeedData.NUMERIC))
                .forEach(m -> {
                    BigDecimal z =
                            ReferenceRejectRules.z(m, lots.get(m.lotId())).abs();
                    for (int limit = 0; limit <= 3; limit++) {
                        assertThat(z.subtract(BigDecimal.valueOf(limit)).abs().doubleValue())
                                .as("z of a reading on day %s", m.day())
                                .isGreaterThanOrEqualTo(QcSeedGenerator.THRESHOLD_MARGIN);
                    }
                });
    }

    @Test
    void readingsCarryTwoDecimalsMoreThanTheTestDisplays() {
        Map<UUID, Lot> lots = lots();
        Map<String, Integer> decimals = CONFIG.stream()
                .filter(NumericQc.class::isInstance)
                .map(NumericQc.class::cast)
                .collect(Collectors.toMap(NumericQc::testCode, NumericQc::displayDecimals));
        DATA.measurements().stream()
                .filter(m -> m.controlType().equals(QcSeedData.NUMERIC))
                .forEach(m -> assertThat(m.valueNumeric().scale())
                        .isEqualTo(decimals.get(lots.get(m.lotId()).testCode()) + 2));
        assertThat(decimals).containsEntry("creatinine", 2).containsEntry("glucose", 1);
    }

    // ---- times ----

    @Test
    void runsAndReadingsHappenAtPlausibleTimesOnTheirDay() {
        SeedContext context = SeedContext.of(ANCHOR);
        Map<UUID, Run> runs = DATA.runs().stream().collect(Collectors.toMap(Run::id, Function.identity()));
        Map<UUID, Lot> lots = lots();
        for (Run run : DATA.runs()) {
            ZonedDateTime local = run.runAt().atZone(SeedContext.ZONE);
            assertThat(local.toLocalDate()).isEqualTo(context.date(run.day()));
        }
        DATA.measurements().stream()
                .collect(Collectors.groupingBy(Measurement::runId))
                .forEach((runId, readings) -> {
                    Run run = runs.get(runId);
                    List<Measurement> ordered = readings.stream()
                            .sorted(Comparator.comparing(Measurement::measuredAt))
                            .toList();
                    assertThat(ordered.get(0).measuredAt()).isEqualTo(run.runAt());
                    LocalTime first = run.runAt().atZone(SeedContext.ZONE).toLocalTime();
                    LocalTime last = ordered.getLast()
                            .measuredAt()
                            .atZone(SeedContext.ZONE)
                            .toLocalTime();
                    switch (ordered.get(0).controlType()) {
                        case QcSeedData.NUMERIC -> {
                            assertThat(first).isBetween(LocalTime.of(7, 0), LocalTime.of(8, 15));
                            assertThat(lots.get(ordered.get(0).lotId()).level()).isEqualTo(1);
                            for (int i = 1; i < ordered.size(); i++) {
                                assertThat(lots.get(ordered.get(i).lotId()).level())
                                        .isEqualTo(i + 1);
                                assertThat(Duration.between(
                                                ordered.get(i - 1).measuredAt(),
                                                ordered.get(i).measuredAt()))
                                        .isBetween(Duration.ofMinutes(3), Duration.ofMinutes(9));
                            }
                        }
                        case QcSeedData.CATEGORICAL -> {
                            assertThat(first).isBetween(LocalTime.of(9, 0), LocalTime.of(11, 0));
                            assertThat(lots.get(ordered.get(0).lotId()).controlName())
                                    .isEqualTo("Positive control");
                            assertThat(Duration.between(
                                            ordered.get(0).measuredAt(),
                                            ordered.get(1).measuredAt()))
                                    .isBetween(Duration.ofMinutes(2), Duration.ofMinutes(6));
                        }
                        case QcSeedData.LIMIT -> {
                            // S3.13 U4a4b: one plate, its four controls read at the run's instant.
                            assertThat(first).isBetween(LocalTime.of(9, 0), LocalTime.of(11, 0));
                            assertThat(readings)
                                    .extracting(m -> lots.get(m.lotId()).level())
                                    .containsExactly(1, 2, 3, 4);
                            assertThat(readings)
                                    .extracting(Measurement::measuredAt)
                                    .containsOnly(run.runAt());
                        }
                        default ->
                            throw new AssertionError(
                                    "unknown control type " + ordered.get(0).controlType());
                    }
                    assertThat(last).isBefore(LocalTime.of(12, 0));
                    readings.forEach(m -> assertThat(m.day()).isEqualTo(run.day()));
                });
    }

    @Test
    void dayNumbersCountFromTheFirstDayToTheAnchor() {
        SeedContext context = SeedContext.of(ANCHOR);

        assertThat(context.date(179)).isEqualTo(ANCHOR);
        assertThat(context.date(0)).isEqualTo(LocalDate.parse("2026-05-21"));
        assertThat(context.date(90)).isEqualTo(LocalDate.parse("2026-08-19"));
        assertThat(context.dayStart(90)).isEqualTo(java.time.Instant.parse("2026-08-19T04:00:00Z"));
        assertThatThrownBy(() -> context.date(180)).isInstanceOf(IllegalArgumentException.class);
    }

    // ---- ids ----

    @Test
    void idsAreUniqueTimeOrderedUuidV7() {
        List<UUID> ids = new ArrayList<>();
        DATA.lots().forEach(lot -> ids.add(lot.id()));
        DATA.runs().forEach(run -> ids.add(run.id()));
        DATA.measurements().forEach(m -> ids.add(m.id()));

        assertThat(ids).doesNotHaveDuplicates().allSatisfy(id -> {
            assertThat(id.version()).isEqualTo(7);
            assertThat(id.variant()).isEqualTo(2);
        });
        DATA.measurements()
                .forEach(m -> assertThat(m.id().getMostSignificantBits() >>> 16)
                        .isEqualTo(m.measuredAt().toEpochMilli()));
    }

    // ---- configuration mismatch ----

    @Test
    void refusesAConfigurationWithoutThePlantedTests() {
        List<QcTest> withoutCreatinine = CONFIG.stream()
                .filter(test -> !test.testCode().equals("creatinine"))
                .toList();
        List<QcTest> withoutDengue = CONFIG.stream()
                .filter(test -> !(test instanceof KitQc kit && kit.testCode().equals("dengue_igm")))
                .toList();

        assertThatThrownBy(() -> new QcSeedGenerator().generate(withoutCreatinine, SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("control level that is not configured");
        assertThatThrownBy(() -> new QcSeedGenerator().generate(withoutDengue, SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("kit control that is not configured");
    }

    // ---- plausible range (S2.16, D69) ----

    @Test
    void everySeededReadingOnTheCurrentAndThePreviousLotsLiesInsideThePlausibleRange() {
        Map<UUID, Lot> lots = lots();
        Map<String, NumericQc> numeric = CONFIG.stream()
                .filter(NumericQc.class::isInstance)
                .map(NumericQc.class::cast)
                .collect(Collectors.toMap(NumericQc::testCode, Function.identity()));
        Map<String, LimitQc> limit = CONFIG.stream()
                .filter(LimitQc.class::isInstance)
                .map(LimitQc.class::cast)
                .collect(Collectors.toMap(LimitQc::testCode, Function.identity()));
        Set<String> lotNumbers = new TreeSet<>();
        Set<String> limitControls = new TreeSet<>();

        // One branch per control type (S3.13 U4a4b); any other type fails.
        DATA.measurements().forEach(m -> {
            Lot lot = lots.get(m.lotId());
            switch (m.controlType()) {
                case QcSeedData.NUMERIC -> {
                    lotNumbers.add(lot.lotNo());
                    assertThat(numeric.get(lot.testCode()).plausibleRange().contains(m.valueNumeric()))
                            .as("%s level %d day %d", lot.testCode(), lot.level(), m.day())
                            .isTrue();
                }
                case QcSeedData.CATEGORICAL -> assertThat(m.valueNumeric()).isNull();
                case QcSeedData.LIMIT -> {
                    limitControls.add(lot.testCode() + " " + lot.lotNo() + " L" + lot.level());
                    assertThat(limit.get(lot.testCode()).plausibleRange().contains(m.valueNumeric()))
                            .as("%s level %d day %d", lot.testCode(), lot.level(), m.day())
                            .isTrue();
                    assertThat(m.valueNumeric()).isBetween(BigDecimal.ZERO, new BigDecimal("4.000"));
                    assertThat(m.valueNumeric().scale()).isEqualTo(3);
                }
                default -> throw new AssertionError("unknown control type " + m.controlType());
            }
        });
        // Every numeric level's previous and current lot was checked.
        long levels = numeric.values().stream()
                .mapToLong(test -> test.levels().size())
                .sum();
        assertThat(lotNumbers).hasSize((int) (2 * levels));
        // Every configured limit control's lot was checked.
        assertThat(limitControls)
                .containsExactly(
                        "hiv_elisa HIVE-2611 L1",
                        "hiv_elisa HIVE-2611 L2",
                        "hiv_elisa HIVE-2611 L3",
                        "hiv_elisa HIVE-2611 L4");
        assertThat(limit.get("hiv_elisa").plausibleRange().contains(new BigDecimal("4.001")))
                .isFalse();
    }

    @Test
    void refusesBeforeGeneratingAnythingWhenAPreviousLotWouldLeaveThePlausibleRange() {
        // Glucose level 1 with SD 0.44: the configured lot fits (5.0 - 4.4 = 0.6, the minimum is 0.5) and the loader
        // accepts it, but the previous lot the seed derives (mean 5.0 - 0.8 x 0.44 = 4.648) reaches 0.248.
        List<QcTest> config = CONFIG.stream()
                .map(test ->
                        test instanceof NumericQc glucose && glucose.testCode().equals("glucose")
                                ? withLevel1Sd(glucose, new BigDecimal("0.44"))
                                : test)
                .toList();
        NumericQc glucose = (NumericQc) config.stream()
                .filter(test -> test.testCode().equals("glucose"))
                .findFirst()
                .orElseThrow();
        ControlLevel level1 = glucose.levels().getFirst();
        assertThat(gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.targetsFit(
                        glucose.plausibleRange(), level1.mean(), level1.sd()))
                .as("the configured lot itself fits")
                .isTrue();

        assertThatThrownBy(() -> new QcSeedGenerator().generate(config, SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(QcSeedGenerator.LOT_OUTSIDE_PLAUSIBLE_RANGE);
        // With an SD of 0.4 the previous lot fits too (4.68 - 4.0 = 0.68) and the seed generates.
        List<QcTest> fitting = CONFIG.stream()
                .map(test -> test instanceof NumericQc g && g.testCode().equals("glucose")
                        ? withLevel1Sd(g, new BigDecimal("0.4"))
                        : test)
                .toList();
        assertThat(new QcSeedGenerator()
                        .generate(fitting, SeedContext.of(ANCHOR))
                        .lots())
                .isNotEmpty();
    }

    @Test
    void refusesALotWhoseConfiguredTargetsLeaveThePlausibleRange() {
        List<QcTest> config = CONFIG.stream()
                .map(test ->
                        test instanceof NumericQc glucose && glucose.testCode().equals("glucose")
                                ? withLevel1Sd(glucose, new BigDecimal("0.5"))
                                : test)
                .toList();

        assertThatThrownBy(() -> new QcSeedGenerator().generate(config, SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(QcSeedGenerator.LOT_OUTSIDE_PLAUSIBLE_RANGE);
    }

    private static NumericQc withLevel1Sd(NumericQc test, BigDecimal sd) {
        List<ControlLevel> levels = new ArrayList<>(test.levels());
        ControlLevel first = levels.getFirst();
        levels.set(0, new ControlLevel(first.level(), first.lot(), first.mean(), sd));
        return new NumericQc(
                test.departmentId(),
                test.departmentCode(),
                test.testDefinitionId(),
                test.testCode(),
                test.unit(),
                test.displayDecimals(),
                test.plausibleRange(),
                levels);
    }

    // ---- HIV Ag/Ab ELISA limit controls (S3.13 U4a4b, D107) ----

    @Test
    void elisaLotsTakeTheirLimitsFromTheQcConfiguration() {
        List<Lot> limitLots = DATA.lots().stream()
                .filter(lot -> lot.controlType().equals(QcSeedData.LIMIT))
                .toList();

        assertThat(limitLots)
                .extracting(Lot::testCode, Lot::level, Lot::controlName, Lot::lotNo, Lot::limitSide)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                "hiv_elisa", 1, "Negative control mean", "HIVE-2611", "BELOW"),
                        org.assertj.core.groups.Tuple.tuple(
                                "hiv_elisa", 2, "Highest negative control", "HIVE-2611", "BELOW"),
                        org.assertj.core.groups.Tuple.tuple(
                                "hiv_elisa", 3, "Antibody positive control", "HIVE-2611", "ABOVE"),
                        org.assertj.core.groups.Tuple.tuple(
                                "hiv_elisa", 4, "Antigen positive control", "HIVE-2611", "ABOVE"));
        assertThat(limitLots)
                .extracting(Lot::limitValue)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(
                        new BigDecimal("0.150"),
                        new BigDecimal("0.170"),
                        new BigDecimal("0.900"),
                        new BigDecimal("0.900"));
        limitLots.forEach(lot -> {
            assertThat(lot.targetMean()).isNull();
            assertThat(lot.targetSd()).isNull();
            assertThat(lot.expectedValue()).isNull();
            assertThat(lot.departmentId()).isEqualTo(gy.gov.moh.nphrl.labplatform.config.SeededDepartments.SEROLOGY_ID);
            assertThat(lot.validFrom()).isEqualTo(SeedContext.of(ANCHOR).dayStart(0));
            assertThat(lot.validTo()).isNull();
        });
        // No other lot carries a limit.
        assertThat(DATA.lots())
                .filteredOn(lot -> !lot.controlType().equals(QcSeedData.LIMIT))
                .allSatisfy(lot -> {
                    assertThat(lot.limitSide()).isNull();
                    assertThat(lot.limitValue()).isNull();
                });
    }

    /**
     * At the golden anchor (Monday 2026-11-16, day 0 a Thursday) the first ELISA run is on day 0, so the plants are on
     * seed days 103 and 137: Tuesday 1 September and Monday 5 October 2026. Every other ELISA reading is at least
     * 0.030 OD inside its limit, and the highest negative control lies between the negative control mean and 0.140.
     */
    @Test
    void elisaPlantsAreTheOnlyReadingsOutsideTheirKitLimitAtTheGoldenAnchor() {
        Map<UUID, Lot> lots = lots();
        SeedContext context = SeedContext.of(ANCHOR);
        List<String> outside = new ArrayList<>();
        Map<UUID, Map<Integer, BigDecimal>> byRun = new java.util.HashMap<>();
        BigDecimal margin = new BigDecimal("0.030");
        DATA.measurements().stream()
                .filter(m -> m.controlType().equals(QcSeedData.LIMIT))
                .forEach(m -> {
                    Lot lot = lots.get(m.lotId());
                    byRun.computeIfAbsent(m.runId(), run -> new java.util.TreeMap<>())
                            .put(lot.level(), m.valueNumeric());
                    if (!inside(lot, m.valueNumeric())) {
                        outside.add("L" + lot.level() + " " + context.date(m.day()) + " day " + m.day() + " "
                                + m.valueNumeric().toPlainString());
                        return;
                    }
                    BigDecimal distance =
                            m.valueNumeric().subtract(lot.limitValue()).abs();
                    assertThat(distance)
                            .as("L%d day %d at least 0.030 OD inside its limit", lot.level(), m.day())
                            .isGreaterThanOrEqualTo(margin);
                });

        assertThat(outside)
                .containsExactlyInAnyOrder(
                        "L4 2026-09-01 day 103 0.840", "L1 2026-10-05 day 137 0.163", "L2 2026-10-05 day 137 0.188");
        assertThat(byRun).hasSize(ELISA_RUNS);
        Set<Integer> plantedDays = Set.of(103, 137);
        DATA.runs().stream()
                .filter(run -> byRun.containsKey(run.id()) && !plantedDays.contains(run.day()))
                .forEach(run -> {
                    Map<Integer, BigDecimal> values = byRun.get(run.id());
                    assertThat(values.get(2))
                            .as("highest negative control, day %d", run.day())
                            .isGreaterThanOrEqualTo(values.get(1))
                            .isLessThanOrEqualTo(new BigDecimal("0.140"));
                    assertThat(values.get(1)).isBetween(new BigDecimal("0.030"), new BigDecimal("0.120"));
                    assertThat(values.get(3)).isBetween(new BigDecimal("1.400"), new BigDecimal("2.900"));
                    assertThat(values.get(4)).isBetween(new BigDecimal("1.100"), new BigDecimal("2.600"));
                });
    }

    /**
     * Row 33 (plan review round 2): for the seven anchors Monday 2026-11-16 to Sunday 2026-11-22, the ELISA runs fall
     * Monday to Friday only; the two rejected ELISA runs are on the dates worked out here by hand from the anchor (the
     * first run day on or after the first run plus 103 and plus 137 days); and the corrective-action lookup rule
     * applied to the generated runs (the first run day on or after the first run plus 103 days) gives the day-103
     * plant's date.
     */
    @Test
    void elisaPlantsAndTheirActionDayAgreeForEveryAnchorWeekday() {
        for (int offset = 0; offset < 7; offset++) {
            LocalDate anchor = ANCHOR.plusDays(offset);
            QcSeedData data = generate(anchor);
            SeedContext context = SeedContext.of(anchor);
            Map<UUID, Lot> lots = data.lots().stream().collect(Collectors.toMap(Lot::id, Function.identity()));

            LocalDate first = weekdayOnOrAfter(anchor.minusDays(179));
            LocalDate closed = weekdayOnOrAfter(first.plusDays(103));
            LocalDate open = weekdayOnOrAfter(first.plusDays(137));

            List<LocalDate> runDays = data.runs().stream()
                    .filter(run -> run.testDefinitionId().equals(RealQcConfig.testId("hiv_elisa")))
                    .map(run -> context.date(run.day()))
                    .sorted()
                    .toList();
            assertThat(runDays)
                    .as("anchor %s (%s)", anchor, anchor.getDayOfWeek())
                    .hasSize(workingDays(anchor))
                    .allSatisfy(day -> assertThat(day.getDayOfWeek()).isNotIn(DayOfWeek.SATURDAY, DayOfWeek.SUNDAY));
            assertThat(runDays.getFirst()).isEqualTo(first);

            Map<LocalDate, Set<Integer>> outside = new java.util.TreeMap<>();
            data.measurements().stream()
                    .filter(m -> m.controlType().equals(QcSeedData.LIMIT))
                    .filter(m -> !inside(lots.get(m.lotId()), m.valueNumeric()))
                    .forEach(m -> outside.computeIfAbsent(context.date(m.day()), day -> new TreeSet<>())
                            .add(lots.get(m.lotId()).level()));
            assertThat(outside)
                    .as("anchor %s (%s)", anchor, anchor.getDayOfWeek())
                    .containsExactly(Map.entry(closed, Set.of(4)), Map.entry(open, Set.of(1, 2)));

            // The lookup of QcSyntheticCorrectiveActions, applied to the generated runs.
            LocalDate target = runDays.getFirst().plusDays(103);
            LocalDate lookup = runDays.stream()
                    .filter(day -> !day.isBefore(target))
                    .findFirst()
                    .orElseThrow();
            assertThat(lookup).as("anchor %s", anchor).isEqualTo(closed);
            // Both plants lie outside the last 30 days and inside the last 90.
            assertThat(closed).isBefore(anchor.minusDays(29)).isAfter(anchor.minusDays(90));
            assertThat(open).isBefore(anchor.minusDays(29)).isAfter(anchor.minusDays(90));
        }
    }

    /**
     * Row 31 (D56, kept by D109): a working-day seed loaded at 11:30 Guyana time (Monday 2026-11-16, 15:30 UTC) holds no
     * QC run or reading later than the seed time, the ELISA included, and the anchor day has an ELISA run.
     */
    @Test
    void aWorkingDaySeedAtHalfPastElevenHoldsNoLaterQcRun() {
        Instant seedTime = Instant.parse("2026-11-16T15:30:00Z");
        QcSeedData data = new QcSeedGenerator().generate(CONFIG, SeedContext.of(ANCHOR, seedTime));

        assertThat(data.runs()).allSatisfy(run -> assertThat(run.runAt()).isBefore(seedTime));
        assertThat(data.measurements())
                .allSatisfy(m -> assertThat(m.measuredAt()).isBefore(seedTime));
        assertThat(data.runs())
                .filteredOn(run -> run.testDefinitionId().equals(RealQcConfig.testId("hiv_elisa")) && run.day() == 179)
                .as("the anchor day has an ELISA run")
                .hasSize(1);
    }

    @Test
    void refusesAPlantedLimitReadingThatDoesNotBreachItsLimit() {
        // An antigen positive control limit of above 0.800 would make the planted 0.840 a valid reading.
        List<QcTest> config = withElisaControl(4, Side.ABOVE, new BigDecimal("0.800"));

        assertThatThrownBy(() -> new QcSeedGenerator().generate(config, SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(QcSeedGenerator.PLANT_DOES_NOT_BREACH);
    }

    @Test
    void refusesAPlantedLimitReadingOfATestOrControlThatIsNotConfigured() {
        List<QcTest> withoutElisa = CONFIG.stream()
                .filter(test -> !test.testCode().equals("hiv_elisa"))
                .toList();

        assertThatThrownBy(() -> new QcSeedGenerator().generate(withoutElisa, SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(QcSeedGenerator.PLANT_NOT_CONFIGURED);
    }

    @Test
    void refusesALimitControlWhoseDrawnReadingsCouldBreachItsLimit() {
        // A negative control mean limit of below 0.100: the drawn readings reach 0.120.
        List<QcTest> lowLimit = withElisaControl(1, Side.BELOW, new BigDecimal("0.100"));
        // The antibody positive control configured as a BELOW control.
        List<QcTest> otherSide = withElisaControl(3, Side.BELOW, new BigDecimal("3.000"));

        assertThatThrownBy(() -> new QcSeedGenerator().generate(lowLimit, SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(QcSeedGenerator.LIMIT_WITHOUT_MODEL);
        assertThatThrownBy(() -> new QcSeedGenerator().generate(otherSide, SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(QcSeedGenerator.LIMIT_WITHOUT_MODEL);
    }

    /** The real configuration with one HIV ELISA control's side and limit replaced. */
    private static List<QcTest> withElisaControl(int level, Side side, BigDecimal limit) {
        return CONFIG.stream()
                .map(test -> {
                    if (!(test instanceof LimitQc elisa)) {
                        return test;
                    }
                    List<LimitControl> controls = elisa.controls().stream()
                            .map(c -> c.level() == level
                                    ? new LimitControl(c.level(), c.name(), c.lot(), side, limit)
                                    : c)
                            .toList();
                    return (QcTest) new LimitQc(
                            elisa.departmentId(),
                            elisa.departmentCode(),
                            elisa.testDefinitionId(),
                            elisa.testCode(),
                            elisa.unit(),
                            elisa.displayDecimals(),
                            elisa.plausibleRange(),
                            controls);
                })
                .toList();
    }

    /** True if {@code value} meets the lot's kit limit, judged here on its own: strictly below or strictly above. */
    private static boolean inside(Lot lot, BigDecimal value) {
        return switch (lot.limitSide()) {
            case "BELOW" -> value.compareTo(lot.limitValue()) < 0;
            case "ABOVE" -> value.compareTo(lot.limitValue()) > 0;
            default -> throw new AssertionError("unknown limit side " + lot.limitSide());
        };
    }

    /** The first Monday-to-Friday date on or after {@code day}, by a plain weekday loop. */
    private static LocalDate weekdayOnOrAfter(LocalDate day) {
        LocalDate candidate = day;
        while (candidate.getDayOfWeek() == DayOfWeek.SATURDAY || candidate.getDayOfWeek() == DayOfWeek.SUNDAY) {
            candidate = candidate.plusDays(1);
        }
        return candidate;
    }

    // ---- helpers ----

    private static Map<UUID, Lot> lots() {
        return DATA.lots().stream().collect(Collectors.toMap(Lot::id, Function.identity()));
    }

    private static Lot lot(String test, int level, String lotNo) {
        return DATA.lots().stream()
                .filter(lot -> lot.testCode().equals(test)
                        && lot.level() != null
                        && lot.level() == level
                        && lot.lotNo().equals(lotNo))
                .findFirst()
                .orElseThrow();
    }

    private static Measurement reading(String test, int level, int day) {
        Map<UUID, Lot> lots = lots();
        return DATA.measurements().stream()
                .filter(m -> m.day() == day)
                .filter(m -> {
                    Lot lot = lots.get(m.lotId());
                    return lot.testCode().equals(test) && lot.level() != null && lot.level() == level;
                })
                .findFirst()
                .orElseThrow();
    }

    private static List<BigDecimal> zScores(String test, int level, int from, int to) {
        Map<UUID, Lot> lots = lots();
        List<BigDecimal> zs = new ArrayList<>();
        for (int day = from; day <= to; day++) {
            Measurement m = reading(test, level, day);
            zs.add(ReferenceRejectRules.z(m, lots.get(m.lotId())));
        }
        return zs;
    }

    private static int day(String finding) {
        java.util.regex.Matcher matcher =
                java.util.regex.Pattern.compile(" day (\\d+) ").matcher(finding);
        if (!matcher.find()) {
            throw new IllegalArgumentException(finding);
        }
        return Integer.parseInt(matcher.group(1));
    }
}

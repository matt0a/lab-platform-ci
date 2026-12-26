package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import gy.gov.moh.nphrl.labplatform.accessioning.AccessionNumbers;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.LimitControl;
import gy.gov.moh.nphrl.labplatform.config.QcConfigDirectory.LimitQc;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.results.ResultFlag;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Patient;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Result;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Sample;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The patient, sample and result generator (plan S1.9, synthetic-data skill) on the real form configuration, without
 * a database: determinism, volumes, demographics, turnaround times, value distributions, flags and the shape of the
 * attributes. {@code ClinicalSeedIT} checks the stored rows, the strict schema validation and the constraints.
 */
class ClinicalSeedGeneratorTest {

    private static final LocalDate ANCHOR = LocalDate.parse("2026-11-16");
    private static final Map<String, ResultForm> FORMS = RealResultForms.load();
    private static final ClinicalSeedData DATA = generate(ANCHOR);

    private static final Map<UUID, Sample> SAMPLES =
            DATA.samples().stream().collect(Collectors.toMap(Sample::id, Function.identity()));
    private static final Map<UUID, Patient> PATIENTS =
            DATA.patients().stream().collect(Collectors.toMap(Patient::id, Function.identity()));

    private static ClinicalSeedData generate(LocalDate anchor) {
        return new ClinicalSeedGenerator().generate(FORMS, SeedContext.of(anchor));
    }

    // ---- determinism ----

    @Test
    void theSameSeedAndAnchorGiveIdenticalRows() {
        ClinicalSeedData again = generate(ANCHOR);

        assertThat(again.patients()).isEqualTo(DATA.patients());
        assertThat(again.samples()).isEqualTo(DATA.samples());
        assertThat(again.results()).isEqualTo(DATA.results());
        assertThat(canonical(again)).isEqualTo(canonical(DATA));
    }

    /**
     * SHA-256 of {@link #canonical} for {@link SeedContext#SEED} and anchor 2026-11-16, pinning the generated
     * patients, samples and results across JVMs and JDK updates (random algorithm, Gaussian sampling, rounding).
     * Separate from the QC pin ({@code QcSeedGeneratorTest}), which this generator must never change. Changing it is
     * a reviewed change: the demo data changes.
     *
     * <p>S3.14 (D117) changed it (from {@link #PINNED_SHA256_WITHOUT_ELISA}): the HIV Ag/Ab ELISA results were added.
     * {@link #theOtherRowsAreUnchangedByTheElisa} shows that every other row is exactly as before.
     */
    private static final String PINNED_SHA256 = "8acc34b14b0c6303661b7a2a19a6dae8e46af64698aaa791dcf30794db90e90a";

    /** The pin before S3.14: the seven tests of S2.15 and S3.13 U1, no HIV Ag/Ab ELISA results. */
    private static final String PINNED_SHA256_WITHOUT_ELISA =
            "9930a046a2c6c9357d0529e40fdd1fb500f0f5da529b6af6817ed2ec10dda4be";

    @Test
    void theGeneratedRowsArePinned() throws Exception {
        assertThat(sha256(canonical(DATA))).isEqualTo(PINNED_SHA256);
    }

    /**
     * S3.14: the ELISA's samples, values and ids come from streams of their own, so adding it leaves every patient,
     * sample and other result byte-identical: without the ELISA results, the rows give the previous pin.
     */
    @Test
    void theOtherRowsAreUnchangedByTheElisa() throws Exception {
        ClinicalSeedData withoutElisa = withoutElisa(DATA);
        Set<UUID> kept = withoutElisa.results().stream().map(Result::id).collect(Collectors.toSet());
        List<Result> removed =
                DATA.results().stream().filter(r -> !kept.contains(r.id())).toList();

        assertThat(removed)
                .isNotEmpty()
                .hasSize(DATA.results().size() - withoutElisa.results().size())
                .allSatisfy(r -> assertThat(r.testCode()).isEqualTo(ClinicalSeedGenerator.HIV_ELISA));
        assertThat(withoutElisa.patients()).isEqualTo(DATA.patients());
        assertThat(withoutElisa.samples()).isEqualTo(DATA.samples());
        assertThat(sha256(canonical(withoutElisa))).isEqualTo(PINNED_SHA256_WITHOUT_ELISA);
    }

    /** {@code data} with every HIV Ag/Ab ELISA result removed; patients and samples whole. */
    static ClinicalSeedData withoutElisa(ClinicalSeedData data) {
        return new ClinicalSeedData(
                data.patients(),
                data.samples(),
                data.results().stream()
                        .filter(r -> !r.testCode().equals(ClinicalSeedGenerator.HIV_ELISA))
                        .toList());
    }

    /**
     * S3b.8 review: patient codes already in use are never drawn; with no collision the rows are exactly the pinned
     * ones (the seed passes the codes in the database).
     */
    @Test
    void takenPatientCodesAreNeverDrawnAndWithoutACollisionNothingChanges() {
        assertThat(canonical(new ClinicalSeedGenerator().generate(FORMS, Set.of("P-ZZZZZZ"), SeedContext.of(ANCHOR))))
                .isEqualTo(canonical(DATA));
        String first = DATA.patients().getFirst().patientCode();
        ClinicalSeedData avoiding = new ClinicalSeedGenerator().generate(FORMS, Set.of(first), SeedContext.of(ANCHOR));
        // A collision redraws from the same stream, so the later rows differ; the taken code never appears.
        assertThat(avoiding.patients())
                .isNotEmpty()
                .extracting(Patient::patientCode)
                .doesNotContain(first)
                .doesNotHaveDuplicates();
    }

    /**
     * S2.15 (D60, D61): the retired Dengue NS1 and HIV screen tests are never seeded (the S1.13b pin of Dengue NS1 on
     * form version 2 went with them); every result is on one of the eight current tests' newest form (the HIV Ag/Ab
     * ELISA since S3.14).
     */
    @Test
    void retiredTestsAreNeverSeeded() {
        assertThat(DATA.results().stream().map(Result::testCode).collect(Collectors.toSet()))
                .containsExactlyInAnyOrder(
                        "haemoglobin",
                        "wbc",
                        "glucose",
                        "creatinine",
                        "dengue_igm",
                        "hiv_elisa",
                        "hiv_rapid",
                        "syphilis_rpr");
        assertThat(FORMS.get("serology/dengue_ns1").retired()).isTrue();
        assertThat(FORMS.get("serology/hiv_screen").retired()).isTrue();
        assertThat(canonical(DATA)).doesNotContain("|dengue_ns1|").doesNotContain("|hiv_screen|");
    }

    @Test
    void refusesARetiredTestInPlaceOfASeededOne() {
        Map<String, ResultForm> retired = new LinkedHashMap<>(FORMS);
        ResultForm dengue = retired.get("serology/dengue_igm");
        retired.put(
                "serology/dengue_igm",
                new ResultForm(
                        dengue.testDefinitionId(),
                        dengue.testCode(),
                        dengue.testName(),
                        dengue.numeric(),
                        dengue.unit(),
                        dengue.displayDecimals(),
                        dengue.formSchemaId(),
                        dengue.version(),
                        dengue.valueField(),
                        dengue.interpretationField(),
                        dengue.isolatesField(),
                        dengue.ranges(),
                        dengue.plausibleRange(),
                        true));

        assertThatThrownBy(() -> new ClinicalSeedGenerator().generate(retired, SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("retired")
                .hasMessageContaining("serology/dengue_igm");
    }

    private static String sha256(String text) throws Exception {
        return java.util.HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * One line per row (patients, samples, results in generation order), fields separated by {@code |}, nulls as
     * {@code -}. Tests are named by code and form version, not by their database ids.
     */
    static String canonical(ClinicalSeedData data) {
        StringBuilder text = new StringBuilder();
        data.patients()
                .forEach(p -> line(
                        text, "patient", p.id(), p.patientCode(), p.sex(), p.ageBand(), p.region(), p.createdAt()));
        data.samples()
                .forEach(s -> line(
                        text,
                        "sample",
                        s.id(),
                        s.accessionNo(),
                        s.patientId(),
                        s.departmentId(),
                        s.collectedAt(),
                        s.receivedAt(),
                        s.priority(),
                        s.day()));
        data.results()
                .forEach(r -> line(
                        text,
                        "result",
                        r.id(),
                        r.sampleId(),
                        r.departmentId(),
                        r.testCode(),
                        r.formVersion(),
                        r.receivedAt(),
                        r.valueNumeric(),
                        r.interpretation(),
                        r.flags(),
                        r.attributes(),
                        r.enteredAt(),
                        r.releasedAt(),
                        r.day()));
        return text.toString();
    }

    private static void line(StringBuilder text, Object... fields) {
        text.append(Arrays.stream(fields)
                        .map(field -> field == null
                                ? "-"
                                : field instanceof BigDecimal number ? number.toPlainString() : field.toString())
                        .collect(Collectors.joining("|")))
                .append('\n');
    }

    @Test
    void anotherSeedGivesOtherRows() {
        ClinicalSeedData other =
                new ClinicalSeedGenerator().generate(FORMS, new SeedContext(SeedContext.SEED + 1, ANCHOR));

        assertThat(canonical(other)).isNotEqualTo(canonical(DATA));
    }

    @Test
    void anotherAnchorCoversItsOwn180Days() {
        ClinicalSeedData later = generate(ANCHOR.plusDays(30));

        assertThat(later.samples().stream().map(s -> guyanaDate(s.receivedAt())).distinct())
                .allSatisfy(date -> assertThat(date).isBetween(ANCHOR.plusDays(30 - 179), ANCHOR.plusDays(30)));
        assertThat(later.samples().stream().map(Sample::day).collect(Collectors.toSet()))
                .hasSize(180);
    }

    @Test
    void refusesAConfigurationWithoutOneOfTheEightTests() {
        Map<String, ResultForm> missing = new LinkedHashMap<>(FORMS);
        missing.remove("serology/syphilis_rpr");

        assertThatThrownBy(() -> new ClinicalSeedGenerator().generate(missing, SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("serology/syphilis_rpr");
    }

    /** S3.14: the HIV Ag/Ab ELISA is one of the seeded tests, so a configuration without its form is refused. */
    @Test
    void refusesAConfigurationWithoutTheHivElisa() {
        Map<String, ResultForm> missing = new LinkedHashMap<>(FORMS);
        missing.remove("serology/hiv_elisa");

        assertThatThrownBy(() -> new ClinicalSeedGenerator().generate(missing, SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("serology/hiv_elisa");
    }

    // ---- volumes ----

    @Test
    void everyDayOfThe180HasSamplesOfBothDepartments() {
        Map<UUID, Set<Integer>> days = DATA.samples().stream()
                .collect(Collectors.groupingBy(
                        Sample::departmentId, Collectors.mapping(Sample::day, Collectors.toSet())));

        assertThat(days.get(SeededDepartments.HAEM_CHEM_ID)).hasSize(180);
        assertThat(days.get(SeededDepartments.SEROLOGY_ID)).hasSize(180);
        assertThat(DATA.samples())
                .allSatisfy(s -> assertThat(guyanaDate(s.receivedAt()))
                        .isEqualTo(SeedContext.of(ANCHOR).date(s.day())));
    }

    @Test
    void haemChemSampleVolumesFollowTheWeekdayAndWeekendPattern() {
        // S2.15 (D61): 50-60 samples per weekday times the day factor (Mon 1.1, Tue-Thu 1.0, Fri 0.95); Saturday 25%,
        // Sunday 10% (weekend factors unchanged).
        Map<LocalDate, Long> perDay = perDay(SeededDepartments.HAEM_CHEM_ID);
        perDay.forEach((date, count) -> {
            switch (date.getDayOfWeek()) {
                case SATURDAY -> assertThat(count).as("%s", date).isBetween(12L, 15L);
                case SUNDAY -> assertThat(count).as("%s", date).isBetween(5L, 6L);
                case MONDAY -> assertThat(count).as("%s", date).isBetween(55L, 66L);
                case FRIDAY -> assertThat(count).as("%s", date).isBetween(47L, 57L);
                default -> assertThat(count).as("%s", date).isBetween(50L, 60L);
            }
        });
        assertThat(average(perDay, weekday())).isBetween(53.0, 58.0);
        // About 30 haematology and 25 biochemistry samples per weekday (the questionnaire's volumes).
        Map<LocalDate, Long> haematology = perDay(SeededDepartments.HAEM_CHEM_ID, HAEMATOLOGY::containsAll);
        Map<LocalDate, Long> biochemistry = perDay(SeededDepartments.HAEM_CHEM_ID, BIOCHEMISTRY::containsAll);
        assertThat(average(haematology, weekday())).isBetween(27.0, 33.0);
        assertThat(average(biochemistry, weekday())).isBetween(22.0, 28.0);
    }

    /** Results, counted separately from samples (S2.15): about 1.65 Haem/Chem tests per sample. */
    @Test
    void haemChemResultVolumesFollowTheSamples() {
        Map<LocalDate, Long> results = resultsPerDay(SeededDepartments.HAEM_CHEM_ID);
        assertThat(average(results, weekday())).isBetween(85.0, 100.0);
        results.forEach((date, count) -> {
            if (weekday().test(date)) {
                assertThat(count).as("%s", date).isBetween(70L, 120L);
            }
        });
    }

    @Test
    void serologySampleVolumesFollowTheWeekdayAndWeekendPattern() {
        // S2.15 (D61): 225-300 samples per weekday; Saturday 20%, Sunday 5% (weekend factors unchanged).
        Map<LocalDate, Long> perDay = perDay(SeededDepartments.SEROLOGY_ID);
        perDay.forEach((date, count) -> {
            switch (date.getDayOfWeek()) {
                case SATURDAY -> assertThat(count).as("%s", date).isBetween(45L, 60L);
                case SUNDAY -> assertThat(count).as("%s", date).isBetween(11L, 15L);
                default -> assertThat(count).as("%s", date).isBetween(225L, 300L);
            }
        });
        assertThat(average(perDay, weekday())).isBetween(250.0, 275.0);
    }

    /**
     * S2.15 (D61): the questionnaire's volume is about 300-400 Serology tests per weekday; the generator counts
     * samples, and every Serology panel mix averages 1.33 tests per sample, so the results (not the samples) are
     * asserted here: about 300-400 per weekday (each day within 5% of the band, nine in ten inside it).
     */
    @Test
    void serologyResultVolumesAreAboutThreeToFourHundredTestsPerWeekday() {
        Map<LocalDate, Long> results = resultsPerDay(SeededDepartments.SEROLOGY_ID);
        Map<LocalDate, Long> samples = perDay(SeededDepartments.SEROLOGY_ID);
        List<Long> weekdays = results.entrySet().stream()
                .filter(e -> weekday().test(e.getKey()))
                .map(Map.Entry::getValue)
                .toList();

        assertThat(weekdays)
                .hasSizeGreaterThan(120)
                .allSatisfy(count -> assertThat(count).isBetween(285L, 420L));
        assertThat(share(weekdays, count -> count >= 300 && count <= 400)).isGreaterThan(0.9);
        assertThat(average(results, weekday())).isBetween(330.0, 370.0);
        double testsPerSample =
                (double) results.values().stream().mapToLong(Long::longValue).sum()
                        / samples.values().stream().mapToLong(Long::longValue).sum();
        assertThat(testsPerSample).isCloseTo(1.33, within(0.03));
    }

    /**
     * S2.15: dengue IgM volume, not only positivity, is low outside the season and rises with it (window 2026-05-21 to
     * 2026-11-16: the mid-June peak is inside, August-September is outside the season); the department's total stays in
     * its band.
     */
    @Test
    void dengueIgmVolumeRisesWithTheSeason() {
        Map<LocalDate, Long> dengue = resultsPerDay(SeededDepartments.SEROLOGY_ID, "dengue_igm");
        double june = average(dengue, between("2026-06-01", "2026-06-30").and(weekday()));
        double lateSummer = average(dengue, between("2026-08-15", "2026-09-30").and(weekday()));

        assertThat(june).isBetween(25.0, 45.0);
        assertThat(lateSummer).isBetween(4.0, 15.0);
        assertThat(june).isGreaterThan(3 * lateSummer);
        assertThat(average(
                        resultsPerDay(SeededDepartments.SEROLOGY_ID),
                        between("2026-06-01", "2026-06-30").and(weekday())))
                .as("the department's tests stay about 300-400 a weekday in the season")
                .isBetween(320.0, 380.0);
        assertThat(ClinicalSeedGenerator.dengueShare(LocalDate.parse("2026-06-15")))
                .isCloseTo(0.15, within(0.005));
        assertThat(ClinicalSeedGenerator.dengueShare(LocalDate.parse("2026-09-15")))
                .isCloseTo(ClinicalSeedGenerator.DENGUE_SHARE_BASE, within(0.002));
    }

    @Test
    void haemChemSamplesAreHaematologyOrBiochemistryAndHaemoglobinUsuallyComesWithWbc() {
        Map<UUID, List<String>> tests = testsPerSample(SeededDepartments.HAEM_CHEM_ID);

        assertThat(tests.values()).allSatisfy(codes -> {
            assertThat(codes).hasSizeBetween(1, 2).doesNotHaveDuplicates();
            assertThat(HAEMATOLOGY.containsAll(codes) || BIOCHEMISTRY.containsAll(codes))
                    .as("%s is a haematology or a biochemistry sample", codes)
                    .isTrue();
        });
        long withHaemoglobin =
                tests.values().stream().filter(c -> c.contains("haemoglobin")).count();
        long withBoth = tests.values().stream()
                .filter(c -> c.contains("haemoglobin") && c.contains("wbc"))
                .count();
        assertThat((double) withBoth / withHaemoglobin).isGreaterThan(0.8);
        assertThat(tests.values().stream().map(List::size).collect(Collectors.toSet()))
                .containsExactlyInAnyOrder(1, 2);
    }

    @Test
    void serologySamplesOrderOneOrTwoTests() {
        Map<UUID, List<String>> tests = testsPerSample(SeededDepartments.SEROLOGY_ID);

        assertThat(tests.values())
                .allSatisfy(codes -> assertThat(codes)
                        .hasSizeBetween(1, 2)
                        .doesNotHaveDuplicates()
                        .isSubsetOf("dengue_igm", "hiv_elisa", "hiv_rapid", "syphilis_rpr"));
        assertThat(tests.values().stream().flatMap(List::stream).collect(Collectors.toSet()))
                .containsExactlyInAnyOrder("dengue_igm", "hiv_elisa", "hiv_rapid", "syphilis_rpr");
        // S3.14: no sample carries two independently drawn HIV results.
        assertThat(tests.values()).noneMatch(codes -> codes.contains("hiv_elisa") && codes.contains("hiv_rapid"));
        // Every sample has at least one result, and results only belong to samples of their own department.
        assertThat(DATA.results())
                .allSatisfy(r ->
                        assertThat(SAMPLES.get(r.sampleId()).departmentId()).isEqualTo(r.departmentId()));
        assertThat(DATA.results().stream().map(Result::sampleId).collect(Collectors.toSet()))
                .hasSize(DATA.samples().size());
    }

    // ---- patients ----

    @Test
    void patientCodesAreCodedAndUnique() {
        assertThat(DATA.patients())
                .allSatisfy(p -> assertThat(p.patientCode()).matches("P-[23456789ABCDEFGHJKMNPQRSTUVWXYZ]{6}"));
        assertThat(DATA.patients().stream().map(Patient::patientCode).collect(Collectors.toSet()))
                .hasSize(DATA.patients().size());
        // A non-synthetic code used by SyntheticSeedIT's refusal test is never generated.
        assertThat(DATA.patients()).noneMatch(p -> p.patientCode().equals("P-ZZZZ22"));
    }

    @Test
    void regionsFollowTheWeightsWithinThreePoints() {
        Map<Integer, Double> weights =
                Map.of(1, 0.03, 2, 0.06, 3, 0.12, 4, 0.45, 5, 0.07, 6, 0.12, 7, 0.04, 8, 0.02, 9, 0.04, 10, 0.05);
        Map<Integer, Long> patients =
                DATA.patients().stream().collect(Collectors.groupingBy(Patient::region, Collectors.counting()));
        Map<Integer, Long> samples = DATA.samples().stream()
                .collect(Collectors.groupingBy(s -> PATIENTS.get(s.patientId()).region(), Collectors.counting()));

        assertThat(patients.keySet()).containsExactlyInAnyOrderElementsOf(weights.keySet());
        weights.forEach((region, weight) -> {
            assertThat((double) patients.get(region) / DATA.patients().size())
                    .as("patients in region %s", region)
                    .isCloseTo(weight, within(0.03));
            assertThat((double) samples.get(region) / DATA.samples().size())
                    .as("samples in region %s", region)
                    .isCloseTo(weight, within(0.03));
        });
    }

    @Test
    void sexAndAgeBandsFollowTheWeights() {
        assertThat(share(DATA.patients(), p -> p.sex().equals("F"))).isCloseTo(0.55, within(0.02));
        assertThat(DATA.patients()).allSatisfy(p -> assertThat(p.sex()).isIn("F", "M"));
        Map<String, Double> bands = Map.of(
                "0-4", 0.08, "5-14", 0.10, "15-24", 0.16, "25-34", 0.20, "35-44", 0.16, "45-54", 0.12, "55-64", 0.10,
                "65+", 0.08);
        bands.forEach((band, weight) -> assertThat(
                        share(DATA.patients(), p -> p.ageBand().equals(band)))
                .as("age band %s", band)
                .isCloseTo(weight, within(0.02)));
    }

    @Test
    void aboutThirtyPercentOfPatientsHaveMoreThanOneSampleAndKeepTheirDetails() {
        Map<UUID, Long> samplesPerPatient =
                DATA.samples().stream().collect(Collectors.groupingBy(Sample::patientId, Collectors.counting()));

        assertThat(samplesPerPatient.keySet()).containsExactlyInAnyOrderElementsOf(PATIENTS.keySet());
        double reused =
                (double) samplesPerPatient.values().stream().filter(n -> n > 1).count() / samplesPerPatient.size();
        assertThat(reused).isBetween(0.25, 0.35);
        // Some patients are tested by both departments; a patient row exists once, so its sex, age band and region
        // are the same for every sample (the S1.8 reuse rule).
        Map<UUID, Set<UUID>> departments = DATA.samples().stream()
                .collect(Collectors.groupingBy(
                        Sample::patientId, Collectors.mapping(Sample::departmentId, Collectors.toSet())));
        assertThat(departments.values().stream().filter(d -> d.size() == 2).count())
                .isPositive();
        // A patient is created when their first sample is received.
        Map<UUID, Instant> first = new HashMap<>();
        DATA.samples().forEach(s -> first.merge(s.patientId(), s.receivedAt(), (a, b) -> a.isBefore(b) ? a : b));
        assertThat(DATA.patients()).allSatisfy(p -> assertThat(p.createdAt()).isEqualTo(first.get(p.id())));
    }

    // ---- accession numbers ----

    @Test
    void accessionNumbersAreWellFormedUniqueAndInTheSeedRangeOfTheirReceivedDay() {
        Set<String> numbers = new HashSet<>();
        DATA.samples().forEach(s -> {
            assertThat(AccessionNumbers.isWellFormed(s.accessionNo())).isTrue();
            assertThat(AccessionNumbers.dayOf(s.accessionNo())).contains(AccessionNumbers.guyanaDay(s.receivedAt()));
            assertThat(AccessionNumbers.sequenceOf(s.accessionNo()).orElseThrow())
                    .isBetween(ClinicalSeedGenerator.ACCESSION_SEQUENCE_START, AccessionNumbers.MAX_SEQUENCE);
            numbers.add(s.accessionNo());
        });
        assertThat(numbers).hasSize(DATA.samples().size());
        // Per day the seed numbers run from 5001 without gaps, lab-wide (both departments), in order of receipt.
        Map<LocalDate, List<Sample>> byDay = DATA.samples().stream()
                .collect(Collectors.groupingBy(
                        s -> guyanaDate(s.receivedAt()), LinkedHashMap::new, Collectors.toList()));
        byDay.values().forEach(samples -> {
            for (int i = 0; i < samples.size(); i++) {
                assertThat(AccessionNumbers.sequenceOf(samples.get(i).accessionNo())
                                .orElseThrow())
                        .isEqualTo(ClinicalSeedGenerator.ACCESSION_SEQUENCE_START + i);
                if (i > 0) {
                    assertThat(samples.get(i).receivedAt())
                            .isAfterOrEqualTo(samples.get(i - 1).receivedAt());
                }
            }
        });
    }

    // ---- times ----

    @Test
    void samplesAreReceivedInWorkingHoursMostlyInTheMorning() {
        DATA.samples().forEach(s -> {
            ZonedDateTime received = s.receivedAt().atZone(SeedContext.ZONE);
            boolean weekend =
                    received.getDayOfWeek() == DayOfWeek.SATURDAY || received.getDayOfWeek() == DayOfWeek.SUNDAY;
            LocalTime time = received.toLocalTime();
            if (weekend) {
                assertThat(time).isBetween(LocalTime.of(8, 0), LocalTime.of(12, 0));
            } else {
                assertThat(time).isBetween(LocalTime.of(7, 30), LocalTime.of(15, 0));
            }
            assertThat(Duration.between(s.collectedAt(), s.receivedAt())).isBetween(Duration.ZERO, Duration.ofHours(6));
            assertThat(s.receivedAt().getNano()).isZero();
        });
        List<Sample> weekdays = DATA.samples().stream()
                .filter(s ->
                        s.receivedAt().atZone(SeedContext.ZONE).getDayOfWeek().getValue() <= 5)
                .toList();
        assertThat(share(
                        weekdays,
                        s -> s.receivedAt()
                                .atZone(SeedContext.ZONE)
                                .toLocalTime()
                                .isBefore(LocalTime.of(11, 15))))
                .isGreaterThan(0.6);
        assertThat(share(DATA.samples(), s -> s.priority().equals("URGENT"))).isCloseTo(0.10, within(0.01));
        assertThat(DATA.samples()).allSatisfy(s -> assertThat(s.priority()).isIn("ROUTINE", "URGENT"));
    }

    @Test
    void turnaroundTimesFollowTheSkill() {
        // Routine: Haem/Chem median 4 h, P90 ~10 h; Serology median 24 h, P90 ~60 h. Urgent Haem/Chem median 1 h.
        assertThat(quantileHours(SeededDepartments.HAEM_CHEM_ID, "ROUTINE", 0.5))
                .isBetween(3.5, 4.6);
        assertThat(quantileHours(SeededDepartments.HAEM_CHEM_ID, "ROUTINE", 0.9))
                .isBetween(8.5, 11.5);
        assertThat(quantileHours(SeededDepartments.SEROLOGY_ID, "ROUTINE", 0.5)).isBetween(21.0, 27.0);
        assertThat(quantileHours(SeededDepartments.SEROLOGY_ID, "ROUTINE", 0.9)).isBetween(50.0, 70.0);
        assertThat(quantileHours(SeededDepartments.HAEM_CHEM_ID, "URGENT", 0.5)).isBetween(0.8, 1.4);
        // About 5% of urgent Haem/Chem results are late (more than 4 hours).
        List<Duration> urgent = turnaround(SeededDepartments.HAEM_CHEM_ID, "URGENT");
        assertThat(share(urgent, d -> d.compareTo(Duration.ofHours(4)) > 0)).isBetween(0.02, 0.09);
    }

    @Test
    void releasesAreNeverBeforeReceiptOrAfterTheLastDayAndSomeRecentResultsAreUnreleased() {
        Instant end = SeedContext.of(ANCHOR).dayStart(179).plus(Duration.ofDays(1));
        DATA.results().forEach(r -> {
            Sample sample = SAMPLES.get(r.sampleId());
            assertThat(r.receivedAt()).isEqualTo(sample.receivedAt());
            assertThat(r.day()).isEqualTo(sample.day());
            assertThat(r.enteredAt()).isAfterOrEqualTo(r.receivedAt()).isBefore(end);
            if (r.releasedAt() != null) {
                assertThat(r.releasedAt()).isAfterOrEqualTo(r.receivedAt()).isBefore(end);
                // Entry is release (D8).
                assertThat(r.enteredAt()).isEqualTo(r.releasedAt());
            }
        });
        // Unreleased: ~2% of the last three days' results, plus any result whose turnaround would end after the
        // last day (mostly Serology batches of the last days). Older days are all released.
        List<Result> unreleased =
                DATA.results().stream().filter(r -> r.releasedAt() == null).toList();
        assertThat(unreleased).isNotEmpty().allSatisfy(r -> assertThat(r.day()).isGreaterThanOrEqualTo(170));
        List<Result> lastThreeDays =
                DATA.results().stream().filter(r -> r.day() >= 177).toList();
        assertThat(share(lastThreeDays, r -> r.releasedAt() == null)).isGreaterThan(0.02);
        List<Result> haemChemBeforeTheLastDay = DATA.results().stream()
                .filter(r -> r.departmentId().equals(SeededDepartments.HAEM_CHEM_ID) && r.day() >= 177 && r.day() < 179)
                .toList();
        assertThat(share(haemChemBeforeTheLastDay, r -> r.releasedAt() == null)).isBetween(0.005, 0.05);
    }

    /**
     * Plan S2.16 (no change, pinned): entry is release (D8), so a result with a release time was entered at it; a
     * result has none only in the documented cases, a release that would fall after the anchor day or one of the ~2% of
     * the last three days' results held back. Either way it was entered 15-90 minutes after receipt and is one of the
     * last days' results: older days are all released. {@code ClinicalSeedIT} pins the stored status (ENTERED).
     *
     * <p>Exact: the generator's {@code ReleasePlan} tells the release time each result's turnaround gives and whether it
     * drew the hold-back, so every missing release time is traced to one of the two cases, and every release time to
     * its turnaround. The plan only observes: the rows are the pinned ones.
     */
    @Test
    void aResultIsUnreleasedOnlyInTheDocumentedCases() {
        Instant end = SeedContext.of(ANCHOR).dayStart(179).plus(Duration.ofDays(1));
        record Planned(Instant release, boolean heldBack) {}
        Map<UUID, Planned> plans = new HashMap<>();
        ClinicalSeedData data = new ClinicalSeedGenerator()
                .generate(FORMS, Set.of(), SeedContext.of(ANCHOR), (id, release, heldBack) -> {
                    assertThat(plans.put(id, new Planned(release, heldBack))).isNull();
                });
        assertThat(data.results()).as("observing changes nothing").isEqualTo(DATA.results());
        assertThat(plans.keySet())
                .containsExactlyInAnyOrderElementsOf(
                        DATA.results().stream().map(Result::id).toList());

        int afterTheAnchorDay = 0;
        int heldBack = 0;
        for (Result r : DATA.results()) {
            Planned plan = plans.get(r.id());
            boolean pastTheEnd = !plan.release().isBefore(end);
            boolean held = r.day() >= ClinicalSeedGenerator.UNRELEASED_FROM_DAY && plan.heldBack();
            if (r.releasedAt() != null) {
                assertThat(pastTheEnd || held)
                        .as("released despite a documented case")
                        .isFalse();
                assertThat(r.releasedAt()).isEqualTo(plan.release());
                assertThat(r.enteredAt()).as("entry is release (D8)").isEqualTo(r.releasedAt());
                continue;
            }
            assertThat(pastTheEnd || held)
                    .as("unreleased only after the anchor day or held back in the last three days")
                    .isTrue();
            assertThat(Duration.between(r.receivedAt(), r.enteredAt()))
                    .isBetween(Duration.ofMinutes(15), Duration.ofMinutes(90));
            if (pastTheEnd) {
                afterTheAnchorDay++;
            } else {
                heldBack++;
            }
        }
        assertThat(afterTheAnchorDay)
                .as("releases that would fall after the anchor day")
                .isPositive();
        assertThat(heldBack).as("results held back in the last three days").isPositive();
    }

    // ---- values, flags and attributes ----

    @Test
    void everyResultUsesItsTestsCurrentFormAndCopiesTheTypedColumnsAsResultEntryDoes() {
        DATA.results().forEach(r -> {
            ResultForm form = form(r);
            assertThat(r.testDefinitionId()).isEqualTo(form.testDefinitionId());
            assertThat(r.formSchemaId()).isEqualTo(form.formSchemaId());
            assertThat(r.formVersion()).isEqualTo(form.version());
            // S1.8: value_numeric is the value field, interpretation the interpretation field.
            BigDecimal expectedNumeric = form.valueField() == null
                    ? null
                    : Optional.ofNullable(r.attributes().get(form.valueField()))
                            .map(node -> node.decimalValue())
                            .orElse(null);
            String expectedInterpretation = form.interpretationField() == null
                    ? null
                    : r.attributes().get(form.interpretationField()).stringValue();
            assertThat(r.valueNumeric()).isEqualTo(expectedNumeric);
            assertThat(r.interpretation()).isEqualTo(expectedInterpretation);
            assertThat(r.valueNumeric() != null || r.interpretation() != null).isTrue();
        });
    }

    @Test
    void flagsAreResultEntrysFlags() {
        DATA.results().forEach(r -> {
            String sex = PATIENTS.get(SAMPLES.get(r.sampleId()).patientId()).sex();
            List<ResultFlag> expected = ResultFlag.of(r.valueNumeric(), form(r).ranges(), sex)
                    .map(List::of)
                    .orElse(List.of());
            assertThat(r.flags()).as("result %s", r.id()).isEqualTo(expected);
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"haemoglobin", "wbc", "glucose", "creatinine"})
    void numericValuesHaveTheDisplayPrecisionAndStayInTheSchemasPlausibleRange(String test) {
        BigDecimal[] plausible = RealResultForms.plausibleRange(SeededDepartments.HAEM_CHEM_CODE, test);
        ClinicalSeedGenerator.Bounds bounds = ClinicalSeedGenerator.PLAUSIBLE.get(test);
        assertThat(bounds.min()).isEqualByComparingTo(plausible[0]);
        assertThat(bounds.max()).isEqualByComparingTo(plausible[1]);
        int decimals = FORMS.get(SeededDepartments.HAEM_CHEM_CODE + "/" + test).displayDecimals();

        assertThat(results(test)).isNotEmpty().allSatisfy(r -> {
            assertThat(r.valueNumeric().scale()).isEqualTo(decimals);
            assertThat(r.valueNumeric()).isBetween(plausible[0], plausible[1]);
            assertThat(r.attributes().get("value").decimalValue()).isEqualTo(r.valueNumeric());
        });
    }

    @Test
    void haemChemValuesSitAroundTheReferenceRangesWithSomeAbnormalAndFewCriticalResults() {
        // Haemoglobin: F N(12.9, 1.4), M N(14.6, 1.5), 1% critical below 7.0.
        assertThat(mean(results("haemoglobin"), "F")).isCloseTo(12.9, within(0.2));
        assertThat(mean(results("haemoglobin"), "M")).isCloseTo(14.6, within(0.2));
        assertThat(flagShare("haemoglobin", ResultFlag.CRITICAL_LOW)).isBetween(0.006, 0.015);
        // WBC: log-normal, median 6.8; 8% above 11; 0.5% above 30.
        assertThat(median(results("wbc"))).isCloseTo(6.8, within(0.2));
        assertThat(flagShare("wbc", ResultFlag.HIGH) + flagShare("wbc", ResultFlag.CRITICAL_HIGH))
                .isBetween(0.065, 0.10);
        assertThat(flagShare("wbc", ResultFlag.CRITICAL_HIGH)).isBetween(0.002, 0.009);
        // Glucose: N(5.4, 1.1) plus 12% from N(9.5, 2.5); 0.5% below 2.5.
        assertThat(flagShare("glucose", ResultFlag.CRITICAL_LOW)).isBetween(0.002, 0.009);
        assertThat(median(results("glucose"))).isBetween(5.3, 6.0);
        // Creatinine (S3.13 U1, mg/dL, reference 0.70-1.50): log-normal by sex, about 2% low, 6% elevated, 0.5% above
        // 5.66.
        assertThat(flagShare("creatinine", ResultFlag.LOW)).isBetween(0.01, 0.04);
        assertThat(flagShare("creatinine", ResultFlag.HIGH)).isBetween(0.04, 0.08);
        assertThat(flagShare("creatinine", ResultFlag.CRITICAL_HIGH)).isBetween(0.002, 0.009);
        assertThat(median(ofSex(results("creatinine"), "F"))).isBetween(0.84, 0.92);
        assertThat(median(ofSex(results("creatinine"), "M"))).isBetween(0.98, 1.06);
        // Overall critical share of Haem/Chem results: 0.5-1%.
        List<Result> haemChem = DATA.results().stream()
                .filter(r -> r.departmentId().equals(SeededDepartments.HAEM_CHEM_ID))
                .toList();
        assertThat(share(
                        haemChem,
                        r -> r.flags().contains(ResultFlag.CRITICAL_LOW)
                                || r.flags().contains(ResultFlag.CRITICAL_HIGH)))
                .isBetween(0.005, 0.01);
    }

    @Test
    void dengueIgmPositivityRisesInTheRainySeasonPeakInsideTheWindow() {
        // Window 2026-05-21 .. 2026-11-16: the mid-June peak (~30%) is inside; August-September is near the 6% base.
        // Positivity is POSITIVE over every reported result: no exclusions (D60, nothing is equivocal).
        double june = positivity(results("dengue_igm"), LocalDate.parse("2026-06-01"), LocalDate.parse("2026-06-30"));
        double lateSummer =
                positivity(results("dengue_igm"), LocalDate.parse("2026-08-15"), LocalDate.parse("2026-09-30"));
        assertThat(june).isBetween(0.20, 0.36);
        assertThat(lateSummer).isBetween(0.03, 0.10);
        assertThat(june).isGreaterThan(2.5 * lateSummer);
        assertThat(results("dengue_igm"))
                .extracting(Result::interpretation)
                .containsOnly("POSITIVE", "NEGATIVE")
                .contains("POSITIVE", "NEGATIVE");
    }

    @Test
    void dengueIgmResultsCarryAnOdValueConsistentWithTheResult() {
        assertThat(results("dengue_igm")).isNotEmpty().allSatisfy(r -> {
            BigDecimal od = r.attributes().get("od_value").decimalValue();
            assertThat(od.scale()).isEqualTo(3);
            switch (r.interpretation()) {
                case "NEGATIVE" -> assertThat(od).isBetween(new BigDecimal("0.040"), new BigDecimal("0.290"));
                default -> assertThat(od).isBetween(new BigDecimal("0.420"), new BigDecimal("3.900"));
            }
            assertThat(r.valueNumeric()).isEqualTo(od);
            assertThat(r.attributes().get("kit_lot").stringValue()).startsWith("DIGM-");
            assertThat(r.attributes().has("comment")).isFalse();
            assertThat(r.flags()).isEmpty();
        });
    }

    @Test
    void hivAndRprReactivityIsFlatAndRprTitresAreIntegerDenominators() {
        assertThat(share(results("hiv_rapid"), r -> r.interpretation().equals("POSITIVE")))
                .isCloseTo(0.015, within(0.004));
        assertThat(results("hiv_rapid")).isNotEmpty().allSatisfy(r -> {
            assertThat(r.interpretation()).isIn("POSITIVE", "NEGATIVE");
            assertThat(r.valueNumeric()).isNull();
            assertThat(r.attributes().has("comment"))
                    .isEqualTo(r.interpretation().equals("POSITIVE"));
        });
        List<Result> rpr = results("syphilis_rpr");
        assertThat(share(rpr, r -> r.interpretation().equals("REACTIVE"))).isCloseTo(0.03, within(0.01));
        Map<BigDecimal, Long> titres = new HashMap<>();
        rpr.forEach(r -> {
            if (r.interpretation().equals("REACTIVE")) {
                assertThat(r.attributes().get("titre").isInt()).isTrue();
                int titre = r.attributes().get("titre").intValue();
                assertThat(titre).isIn(1, 2, 4, 8, 16, 32, 64);
                assertThat(r.valueNumeric()).isEqualTo(BigDecimal.valueOf(titre));
                titres.merge(r.valueNumeric(), 1L, Long::sum);
            } else {
                assertThat(r.attributes().has("titre")).isFalse();
                assertThat(r.valueNumeric()).isNull();
            }
            assertThat(r.flags()).isEmpty();
        });
        // Skewed low: 1:1-1:4 more common than 1:16-1:64.
        long low = titres.getOrDefault(BigDecimal.ONE, 0L)
                + titres.getOrDefault(BigDecimal.valueOf(2), 0L)
                + titres.getOrDefault(BigDecimal.valueOf(4), 0L);
        long high = titres.getOrDefault(BigDecimal.valueOf(16), 0L)
                + titres.getOrDefault(BigDecimal.valueOf(32), 0L)
                + titres.getOrDefault(BigDecimal.valueOf(64), 0L);
        assertThat(low).isGreaterThan(2 * high);
    }

    // ---- HIV Ag/Ab ELISA (S3.14, D117) ----

    /**
     * 1 to 3 ELISA results each working day (by the sample's Guyana day of receipt), none at weekends, so 5 to 15 in
     * every whole Monday-to-Friday week (the questionnaire's volume); each on its own Serology sample, which has one
     * panel test and no HIV rapid test.
     */
    @Test
    void hivElisaResultsAreOneToThreeEachWorkingDayAndFiveToFifteenAWeek() {
        SeedContext context = SeedContext.of(ANCHOR);
        ElisaSummary summary = ElisaSummary.of(DATA, context);

        assertElisaVolume(summary);
        long workingDays = IntStream.range(0, SeedContext.DAYS)
                .filter(context::isWorkingDay)
                .count();
        assertThat(workingDays).isEqualTo(128);
        assertThat(summary.total()).isBetween(workingDays, 3 * workingDays);
    }

    /** The seven anchor weekdays: the generator never runs out of candidates, and the per-day rule holds at each. */
    @Test
    void hivElisaResultsAreOneToThreeEachWorkingDayAtEveryAnchorWeekday() {
        assertThat(ElisaSweep.BY_ANCHOR.keySet().stream().map(LocalDate::getDayOfWeek))
                .containsExactlyInAnyOrder(DayOfWeek.values());
        ElisaSweep.BY_ANCHOR.forEach((anchor, summary) -> {
            assertThat(summary.total()).as("%s", anchor).isPositive();
            assertElisaVolume(summary);
        });
    }

    @Test
    void hivElisaValuesAgreeWithTheirResult() {
        ResultForm form = FORMS.get("serology/hiv_elisa");
        assertThat(results("hiv_elisa"))
                .isNotEmpty()
                .extracting(Result::interpretation)
                .containsOnly("POSITIVE", "NEGATIVE")
                .contains("POSITIVE", "NEGATIVE");
        assertThat(results("hiv_elisa")).allSatisfy(r -> {
            BigDecimal od = r.attributes().get("od_value").decimalValue();
            assertThat(od.scale()).isEqualTo(3);
            assertThat(r.valueNumeric()).isEqualTo(od);
            assertThat(r.interpretation())
                    .isEqualTo(r.attributes().get("result").stringValue());
            switch (r.interpretation()) {
                case "NEGATIVE" -> assertThat(od).isBetween(new BigDecimal("0.030"), new BigDecimal("0.180"));
                default -> assertThat(od).isBetween(new BigDecimal("0.600"), new BigDecimal("3.900"));
            }
            assertThat(r.attributes().get("kit_lot").stringValue()).isEqualTo("HIVE-2611");
            assertThat(r.attributes().has("comment")).isFalse();
            assertThat(r.flags()).isEmpty();
            assertThat(r.formVersion()).isEqualTo(form.version());
            assertThat(r.formSchemaId()).isEqualTo(form.formSchemaId());
        });
    }

    /**
     * The positive share is invented and illustrative (D12, D117): about 10%, flat. Over 180 days it lies between 5%
     * and 16% at each of the seven anchors of the sweep.
     */
    @Test
    void hivElisaPositiveShareIsTheIllustrativeTenPercent() {
        assertThat(ClinicalSeedGenerator.HIV_ELISA_POSITIVE_SHARE).isEqualTo(0.10);
        assertThat(ElisaSweep.BY_ANCHOR).hasSize(7);
        ElisaSweep.BY_ANCHOR.forEach((anchor, summary) -> assertThat((double) summary.positives() / summary.total())
                .as("%s: %s positive of %s", anchor, summary.positives(), summary.total())
                .isBetween(0.05, 0.16));
    }

    /** A draw just below the share is positive; a draw equal to it or just above is negative. */
    @Test
    void theHivElisaPositiveThresholdIsExactlyTheShare() {
        double share = ClinicalSeedGenerator.HIV_ELISA_POSITIVE_SHARE;

        assertThat(ClinicalSeedGenerator.hivElisa(new FixedDraws(Math.nextDown(share), 0.5))
                        .get("result")
                        .stringValue())
                .isEqualTo("POSITIVE");
        assertThat(ClinicalSeedGenerator.hivElisa(new FixedDraws(share, 0.5))
                        .get("result")
                        .stringValue())
                .isEqualTo("NEGATIVE");
        assertThat(ClinicalSeedGenerator.hivElisa(new FixedDraws(Math.nextUp(share), 0.5))
                        .get("result")
                        .stringValue())
                .isEqualTo("NEGATIVE");
        // The OD draws: a negative's lies in 0.030-0.180; a positive's Gaussian of 0 gives the median OD 2.000.
        assertThat(ClinicalSeedGenerator.hivElisa(new FixedDraws(share, 0.0))
                        .get("od_value")
                        .decimalValue())
                .isEqualTo(new BigDecimal("0.030"));
        assertThat(ClinicalSeedGenerator.hivElisa(new FixedDraws(Math.nextDown(share), 0.5))
                        .get("od_value")
                        .decimalValue())
                .isEqualTo(new BigDecimal("2.000"));
    }

    @Test
    void theHivElisaKitLotIsTheSeededQcLot() {
        List<String> lots = RealQcConfig.load().stream()
                .filter(test -> test instanceof LimitQc && test.testCode().equals("hiv_elisa"))
                .flatMap(test -> ((LimitQc) test).controls().stream())
                .map(LimitControl::lot)
                .toList();

        assertThat(lots).hasSize(4).containsOnly(ClinicalSeedGenerator.HIV_ELISA_KIT_LOT);
        assertThat(ClinicalSeedGenerator.HIV_ELISA_KIT_LOT).matches("[A-Z0-9-]{3,20}");
    }

    /** The fixed message of the too-few-candidates guard; it names no identifier. */
    private static final String TOO_FEW_ELISA_CANDIDATES =
            "Too few Serology samples without an HIV rapid test on a working day for the seeded HIV Ag/Ab ELISA results.";

    /**
     * S3.14 review: the candidate guard of the ELISA's choice of samples. A working day with fewer Serology samples
     * without an HIV rapid test than its 1 to 3 ELISAs stops the generator with the fixed message, which names no
     * identifier; samples with an HIV rapid test are never candidates; enough candidates on every day never throw.
     * The private method and the private draft record are reached by reflection (test code only; the real volumes
     * never come near the guard).
     */
    @Test
    void tooFewElisaCandidatesOnAWorkingDayStopTheGeneratorWithTheFixedMessage() throws Exception {
        SeedContext context = SeedContext.of(ANCHOR);

        // No candidate at all: the first working day needs at least one.
        assertThatThrownBy(() -> hivElisaSamples(List.of(), context))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(TOO_FEW_ELISA_CANDIDATES);
        // One candidate a day: some working day draws 2 or 3 ELISAs.
        assertThatThrownBy(() -> hivElisaSamples(serologyDrafts(context, List.of(List.of("syphilis_rpr"))), context))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(TOO_FEW_ELISA_CANDIDATES);
        // Three samples a day, all with an HIV rapid test: none is a candidate.
        List<List<String>> withHivRapid =
                List.of(List.of("hiv_rapid"), List.of("hiv_rapid", "syphilis_rpr"), List.of("dengue_igm", "hiv_rapid"));
        assertThatThrownBy(() -> hivElisaSamples(serologyDrafts(context, withHivRapid), context))
                .isExactlyInstanceOf(IllegalStateException.class)
                .hasMessage(TOO_FEW_ELISA_CANDIDATES);
        // Control: three candidates a day are always enough; 1 to 3 chosen on each of the 128 working days.
        List<List<String>> candidates =
                List.of(List.of("syphilis_rpr"), List.of("dengue_igm"), List.of("syphilis_rpr"));
        assertThat(hivElisaSamples(serologyDrafts(context, candidates), context))
                .hasSizeBetween(128, 3 * 128);
    }

    /** Calls the generator's private {@code hivElisaSamples}, unwrapping the exception it throws. */
    @SuppressWarnings("unchecked")
    private static Set<Integer> hivElisaSamples(List<Object> drafts, SeedContext context) throws Exception {
        java.lang.reflect.Method method =
                ClinicalSeedGenerator.class.getDeclaredMethod("hivElisaSamples", List.class, SeedContext.class);
        method.setAccessible(true);
        try {
            return (Set<Integer>) method.invoke(null, drafts, context);
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof Exception cause) {
                throw cause;
            }
            throw e;
        }
    }

    /**
     * Serology drafts (the generator's private record), one per entry of {@code panels} on each of the 180 days, at
     * 09:00 Guyana time, in receipt order.
     */
    private static List<Object> serologyDrafts(SeedContext context, List<List<String>> panels) throws Exception {
        java.lang.reflect.Field serology = ClinicalSeedGenerator.class.getDeclaredField("SEROLOGY");
        serology.setAccessible(true);
        Object department = serology.get(null);
        Class<?> draft = Arrays.stream(ClinicalSeedGenerator.class.getDeclaredClasses())
                .filter(type -> type.getSimpleName().equals("Draft"))
                .findFirst()
                .orElseThrow();
        java.lang.reflect.Constructor<?> constructor = draft.getDeclaredConstructor(
                department.getClass(), int.class, Instant.class, Instant.class, boolean.class, long.class, List.class);
        constructor.setAccessible(true);
        List<Object> drafts = new ArrayList<>();
        for (int day = 0; day < SeedContext.DAYS; day++) {
            Instant received = context.date(day)
                    .atTime(LocalTime.of(9, 0))
                    .atZone(SeedContext.ZONE)
                    .toInstant();
            for (List<String> panel : panels) {
                drafts.add(constructor.newInstance(department, day, received, received, false, 86_400L, panel));
            }
        }
        return drafts;
    }

    /** What the ELISA tests check of one generation, kept small so the seven-anchor sweep runs once. */
    record ElisaSummary(
            SeedContext context, Map<LocalDate, Long> perDay, List<String> sampleProblems, long positives, long total) {

        static ElisaSummary of(ClinicalSeedData data, SeedContext context) {
            Map<UUID, Sample> samples =
                    data.samples().stream().collect(Collectors.toMap(Sample::id, Function.identity()));
            Map<UUID, List<String>> testsBySample = data.results().stream()
                    .collect(Collectors.groupingBy(
                            Result::sampleId, Collectors.mapping(Result::testCode, Collectors.toList())));
            List<Result> elisa = data.results().stream()
                    .filter(r -> r.testCode().equals("hiv_elisa"))
                    .toList();
            Map<LocalDate, Long> perDay = new LinkedHashMap<>();
            for (int day = 0; day < SeedContext.DAYS; day++) {
                perDay.put(context.date(day), 0L);
            }
            List<String> problems = new ArrayList<>();
            Set<UUID> seen = new HashSet<>();
            for (Result r : elisa) {
                Sample sample = samples.get(r.sampleId());
                perDay.merge(guyanaDate(sample.receivedAt()), 1L, Long::sum);
                List<String> tests = testsBySample.get(r.sampleId());
                List<String> panel =
                        tests.stream().filter(t -> !t.equals("hiv_elisa")).toList();
                if (!seen.add(r.sampleId())) {
                    problems.add("two ELISA results on one sample on day " + sample.day());
                }
                if (!sample.departmentId().equals(SeededDepartments.SEROLOGY_ID)) {
                    problems.add("an ELISA on a sample of another department on day " + sample.day());
                }
                if (panel.size() != 1 || panel.contains("hiv_rapid")) {
                    problems.add("an ELISA with panel " + panel + " on day " + sample.day());
                }
            }
            long positives = elisa.stream()
                    .filter(r -> r.interpretation().equals("POSITIVE"))
                    .count();
            return new ElisaSummary(context, perDay, problems, positives, elisa.size());
        }
    }

    /** The seven anchors Monday 2026-11-16 to Sunday 2026-11-22, generated once for the tests that need them. */
    private static final class ElisaSweep {

        static final Map<LocalDate, ElisaSummary> BY_ANCHOR = sweep();

        private static Map<LocalDate, ElisaSummary> sweep() {
            Map<LocalDate, ElisaSummary> byAnchor = new LinkedHashMap<>();
            for (int i = 0; i < 7; i++) {
                LocalDate anchor = ANCHOR.plusDays(i);
                SeedContext context = SeedContext.of(anchor);
                byAnchor.put(anchor, ElisaSummary.of(new ClinicalSeedGenerator().generate(FORMS, context), context));
            }
            return byAnchor;
        }
    }

    private static void assertElisaVolume(ElisaSummary summary) {
        SeedContext context = summary.context();
        assertThat(summary.sampleProblems()).as("anchor %s", context.anchor()).isEmpty();
        for (int day = 0; day < SeedContext.DAYS; day++) {
            long count = summary.perDay().get(context.date(day));
            if (context.isWorkingDay(day)) {
                assertThat(count).as("%s", context.date(day)).isBetween(1L, 3L);
            } else {
                assertThat(count).as("%s", context.date(day)).isZero();
            }
        }
        int weeks = 0;
        for (int day = 0; day + 4 < SeedContext.DAYS; day++) {
            if (context.date(day).getDayOfWeek() != DayOfWeek.MONDAY) {
                continue;
            }
            long week = 0;
            for (int d = day; d <= day + 4; d++) {
                week += summary.perDay().get(context.date(d));
            }
            assertThat(week).as("the week of %s", context.date(day)).isBetween(5L, 15L);
            weeks++;
        }
        assertThat(weeks).as("whole Monday-to-Friday weeks in the window").isGreaterThanOrEqualTo(24);
    }

    /**
     * A controlled random source: {@code nextDouble()} returns the first value, then the second for every further
     * draw; {@code nextGaussian(mean, sd)} returns the mean. Nothing else is used by {@code hivElisa}.
     */
    private static final class FixedDraws implements java.util.random.RandomGenerator {

        private final double first;
        private final double rest;
        private int draws;

        FixedDraws(double first, double rest) {
            this.first = first;
            this.rest = rest;
        }

        @Override
        public double nextDouble() {
            return draws++ == 0 ? first : rest;
        }

        @Override
        public double nextGaussian(double mean, double stddev) {
            draws++;
            return mean;
        }

        @Override
        public long nextLong() {
            throw new UnsupportedOperationException("not drawn by hivElisa");
        }
    }

    @Test
    void attributesUseOnlyTheirFormsFieldsAndNoIdentifiers() {
        Map<String, Set<String>> allowed = Map.of(
                "haemoglobin", Set.of("value", "comment"),
                "wbc", Set.of("value", "comment"),
                "glucose", Set.of("value", "comment"),
                "creatinine", Set.of("value", "comment"),
                "dengue_igm", Set.of("result", "od_value", "kit_lot"),
                // S3.14: no comment on an ELISA result.
                "hiv_elisa", Set.of("result", "od_value", "kit_lot"),
                "hiv_rapid", Set.of("result", "kit_lot", "comment"),
                "syphilis_rpr", Set.of("result", "titre", "kit_lot", "comment"));
        DATA.results().forEach(r -> {
            List<String> names = new ArrayList<>(r.attributes().propertyNames());
            assertThat(names).isSubsetOf(allowed.get(r.testCode()));
            if (r.attributes().has("kit_lot")) {
                assertThat(r.attributes().get("kit_lot").stringValue()).matches("[A-Z0-9-]{3,20}");
            }
            if (r.attributes().has("comment")) {
                assertThat(r.attributes().get("comment").stringValue())
                        .isIn(ClinicalSeedGenerator.COMMENTS)
                        .hasSizeLessThanOrEqualTo(500);
            }
        });
    }

    // ---- helpers ----

    private static ResultForm form(Result r) {
        String department = r.departmentId().equals(SeededDepartments.HAEM_CHEM_ID)
                ? SeededDepartments.HAEM_CHEM_CODE
                : SeededDepartments.SEROLOGY_CODE;
        return FORMS.get(department + "/" + r.testCode());
    }

    private static List<Result> results(String test) {
        return DATA.results().stream().filter(r -> r.testCode().equals(test)).toList();
    }

    private static final Set<String> HAEMATOLOGY = Set.of("haemoglobin", "wbc");
    private static final Set<String> BIOCHEMISTRY = Set.of("glucose", "creatinine");

    /** Samples per Guyana day of receipt (anchor day included: the context has no cutoff before its end). */
    private static Map<LocalDate, Long> perDay(UUID department) {
        return DATA.samples().stream()
                .filter(s -> s.departmentId().equals(department))
                .collect(Collectors.groupingBy(s -> guyanaDate(s.receivedAt()), Collectors.counting()));
    }

    /** Samples per day whose tests satisfy {@code tests}. */
    private static Map<LocalDate, Long> perDay(UUID department, Predicate<List<String>> tests) {
        Map<UUID, List<String>> bySample = testsPerSample(department);
        return DATA.samples().stream()
                .filter(s -> s.departmentId().equals(department))
                .filter(s -> tests.test(bySample.get(s.id())))
                .collect(Collectors.groupingBy(s -> guyanaDate(s.receivedAt()), Collectors.counting()));
    }

    /** Results (tests) per Guyana day of receipt. */
    private static Map<LocalDate, Long> resultsPerDay(UUID department) {
        return DATA.results().stream()
                .filter(r -> r.departmentId().equals(department))
                .collect(Collectors.groupingBy(r -> guyanaDate(r.receivedAt()), Collectors.counting()));
    }

    /** Results of one test per Guyana day of receipt; a day without any counts 0. */
    private static Map<LocalDate, Long> resultsPerDay(UUID department, String test) {
        Map<LocalDate, Long> counts = new HashMap<>();
        SeedContext context = SeedContext.of(ANCHOR);
        for (int day = 0; day < SeedContext.DAYS; day++) {
            counts.put(context.date(day), 0L);
        }
        DATA.results().stream()
                .filter(r -> r.departmentId().equals(department) && r.testCode().equals(test))
                .forEach(r -> counts.merge(guyanaDate(r.receivedAt()), 1L, Long::sum));
        return counts;
    }

    private static Predicate<LocalDate> between(String from, String to) {
        LocalDate first = LocalDate.parse(from);
        LocalDate last = LocalDate.parse(to);
        return date -> !date.isBefore(first) && !date.isAfter(last);
    }

    private static Map<UUID, List<String>> testsPerSample(UUID department) {
        return DATA.results().stream()
                .filter(r -> r.departmentId().equals(department))
                .collect(Collectors.groupingBy(
                        Result::sampleId, Collectors.mapping(Result::testCode, Collectors.toList())));
    }

    private static Predicate<LocalDate> weekday() {
        return date -> date.getDayOfWeek().getValue() <= 5;
    }

    private static Predicate<LocalDate> day(DayOfWeek day) {
        return date -> date.getDayOfWeek() == day;
    }

    private static double average(Map<LocalDate, Long> perDay, Predicate<LocalDate> which) {
        return perDay.entrySet().stream()
                .filter(e -> which.test(e.getKey()))
                .mapToLong(Map.Entry::getValue)
                .average()
                .orElseThrow();
    }

    private static <T> double share(List<T> rows, Predicate<T> predicate) {
        return (double) rows.stream().filter(predicate).count() / rows.size();
    }

    private static List<Duration> turnaround(UUID department, String priority) {
        return DATA.results().stream()
                .filter(r -> r.departmentId().equals(department) && r.releasedAt() != null)
                .filter(r -> SAMPLES.get(r.sampleId()).priority().equals(priority))
                .map(r -> Duration.between(r.receivedAt(), r.releasedAt()))
                .sorted()
                .toList();
    }

    private static double quantileHours(UUID department, String priority, double q) {
        List<Duration> durations = turnaround(department, priority);
        return durations.get((int) Math.floor(q * (durations.size() - 1))).toSeconds() / 3600.0;
    }

    private static double flagShare(String test, ResultFlag flag) {
        return share(results(test), r -> r.flags().contains(flag));
    }

    private static double mean(List<Result> rows, String sex) {
        return rows.stream()
                .filter(r -> PATIENTS.get(SAMPLES.get(r.sampleId()).patientId())
                        .sex()
                        .equals(sex))
                .filter(r -> r.flags().isEmpty() || !r.flags().contains(ResultFlag.CRITICAL_LOW))
                .mapToDouble(r -> r.valueNumeric().doubleValue())
                .average()
                .orElseThrow();
    }

    private static List<Result> ofSex(List<Result> rows, String sex) {
        return rows.stream()
                .filter(r -> PATIENTS.get(SAMPLES.get(r.sampleId()).patientId())
                        .sex()
                        .equals(sex))
                .toList();
    }

    private static double median(List<Result> rows) {
        List<BigDecimal> values =
                rows.stream().map(Result::valueNumeric).sorted().toList();
        return values.get(values.size() / 2).doubleValue();
    }

    private static double positivity(List<Result> dengue, LocalDate from, LocalDate to) {
        List<Result> inRange = dengue.stream()
                .filter(r -> !guyanaDate(r.receivedAt()).isBefore(from)
                        && !guyanaDate(r.receivedAt()).isAfter(to))
                .toList();
        return share(inRange, r -> r.interpretation().equals("POSITIVE"));
    }

    private static LocalDate guyanaDate(Instant instant) {
        return instant.atZone(SeedContext.ZONE).toLocalDate();
    }
}

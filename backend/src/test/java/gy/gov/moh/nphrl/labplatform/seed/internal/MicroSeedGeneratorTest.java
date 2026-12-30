package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.networknt.schema.Schema;
import gy.gov.moh.nphrl.labplatform.accessioning.AccessionNumbers;
import gy.gov.moh.nphrl.labplatform.config.Facilities.Facility;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.AntibioticPanels;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Organism;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Panel;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Vocabulary;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.config.internal.FormSchemaDialect;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Patient;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Result;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.Isolate;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.MicroSample;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.Susceptibility;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.random.RandomGenerator;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The Microbiology generator (plan S3b.8) on the real culture form and facility list, without a database, at the
 * golden anchor 2026-11-16 with the clinical seed's patient codes taken (as in a real run): determinism and the pinned
 * checksum (isolates included), the invented volumes and floors (D65), the planted stories as rows, the cutoff, and
 * coded identifiers; from S3b.13 U4a also the susceptibility letters (plan rows 22 and 23, generator halves): the
 * precedence rule, the forced letters of every story, the rate table against the panel, one draw per panel antibiotic
 * from their own stream, the strict culture form validator, and a pin that changed through the letters only. The
 * stories as the screen shows them, through the AMR metrics, are {@code MicroSeedIT} (golden anchor, full seed) and
 * {@code MicroSeedSweepIT} (anchor sweep, Microbiology only).
 */
class MicroSeedGeneratorTest {

    static final LocalDate ANCHOR = LocalDate.parse("2026-11-16");

    private static final ResultForm CULTURE = RealResultForms.culture();

    /** The current culture form version's isolate vocabulary, with its antibiotic panels (S3b.13). */
    private static final Vocabulary VOCABULARY = RealResultForms.cultureVocabulary();

    private static final Map<String, Facility> FACILITIES = RealFacilities.withMadeUp();

    /** The clinical seed's patient codes at the anchor (the micro seed runs after it and must not reuse one). */
    private static final Set<String> CLINICAL_CODES = new ClinicalSeedGenerator()
            .generate(RealResultForms.load(), SeedContext.of(ANCHOR)).patients().stream()
                    .map(Patient::patientCode)
                    .collect(Collectors.toSet());

    private static final MicroSeedData DATA = generate(SeedContext.of(ANCHOR));

    private static final Map<UUID, MicroSample> SAMPLES =
            DATA.samples().stream().collect(Collectors.toMap(MicroSample::id, Function.identity()));

    private static MicroSeedData generate(SeedContext context) {
        return new MicroSeedGenerator().generate(CULTURE, VOCABULARY, FACILITIES, CLINICAL_CODES, context);
    }

    // ---- the statement the letters tests cite (stage 7, M7.3; review of unit M7-U1, code 7) ----

    @Test
    void aCultureFormWhoseBreakpointStatementIsNotTheSeedsSettingIsRefused() {
        AntibioticPanels panels = VOCABULARY.antibioticPanels();
        Vocabulary otherStatement = new Vocabulary(
                VOCABULARY.formSchemaId(),
                VOCABULARY.version(),
                VOCABULARY.organisms(),
                VOCABULARY.eligibleGroups(),
                new AntibioticPanels(
                        panels.panels(),
                        panels.exclusions(),
                        panels.urineOnly(),
                        "EUCAST Breakpoint tables v 15.0",
                        panels.illustrative()));

        assertThatThrownBy(() -> new MicroSeedGenerator()
                        .generate(CULTURE, otherStatement, FACILITIES, CLINICAL_CODES, SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(MicroSeedGenerator.FORM_STATEMENT_DIFFERS);
        assertThat(panels.breakpoints())
                .as("the real culture form's statement is the seed's (so the refusal above is not vacuous)")
                .isEqualTo(MicroSeedGenerator.FORM_STATEMENT);
    }

    // ---- determinism ----

    @Test
    void theSameSeedAnchorAndCutoffGiveIdenticalRows() {
        MicroSeedData again = generate(SeedContext.of(ANCHOR));

        assertThat(again).isEqualTo(DATA);
        assertThat(canonical(again)).isEqualTo(canonical(DATA));
    }

    /**
     * SHA-256 of {@link #canonical} (patients, samples, cultures and isolates) for {@link SeedContext#SEED} and anchor
     * 2026-11-16. Changing it is a reviewed change: the demo data changes. S3.13 U2 changed it through the culture's
     * form version only (1 to 2 on every culture line; patients, samples, isolates and every other culture field
     * unchanged; it was {@code 1435a88f…} on v1). S3b.13 U1c changed it the same way (2 to 3, the culture v3 with
     * susceptibility results; {@link #theU1cPinChangedThroughTheFormVersionOnly} proves that on version 2 the rows still
     * hash to {@link #PINNED_SHA256_ON_VERSION_2}). S3b.13 U4a changed it once more, through the susceptibility letters
     * only: the cultures' attributes now carry each isolate's {@code susceptibility}, drawn from the new
     * {@value MicroSeedGenerator#AST_STREAM} stream; {@link #theU4aPinChangedThroughTheLettersOnly} proves that with the
     * letters removed the rows hash to {@link #PINNED_SHA256_BEFORE_LETTERS}, as they did before.
     */
    private static final String PINNED_SHA256 = "8650f5ee923f9c12efd5b2f01da36e2399c652d19c0587188ecea569f73635ea";

    /** {@link #PINNED_SHA256} before S3b.13 U4a: culture v3, no susceptibility letters. */
    private static final String PINNED_SHA256_BEFORE_LETTERS =
            "28864a9f86ac462f8287554056a00648603334de11c0a96cb2c8e774cbc954d2";

    /**
     * SHA-256 of {@link #canonicalLetters} (the susceptibility rows: id, isolate, antibiotic code, letter) for
     * {@link SeedContext#SEED} and anchor 2026-11-16 (S3b.13 U4a). Changing it is a reviewed change.
     */
    private static final String PINNED_LETTERS_SHA256 =
            "0004f8afe5bfb63657ed476297106b34a57e1514bf9157191ad805b122ea1fed";

    @Test
    void theCulturesAreWrittenOnTheCurrentFormVersion() {
        assertThat(DATA.results())
                .isNotEmpty()
                .allSatisfy(result -> assertThat(result.formVersion())
                        .as("culture v3 (S3b.13 U1c)")
                        .isEqualTo(CULTURE.version())
                        .isEqualTo(3));
    }

    @Test
    void theGeneratedRowsArePinned() throws Exception {
        assertThat(sha256(canonical(DATA))).isEqualTo(PINNED_SHA256);
    }

    /** {@link #PINNED_SHA256} before S3b.13 U1c, when the culture's current form version was 2. */
    private static final String PINNED_SHA256_ON_VERSION_2 =
            "b33a101884b9dedb6157f80c86b0bc4b3122a1ebb4da807ecec2fb52c0fb2570";

    /**
     * S3b.13 U1c changed {@link #PINNED_SHA256} through the culture's form version only: the same generator on the
     * same form at version 2 gives exactly the rows pinned before (patients, samples, isolates and every other culture
     * field unchanged).
     */
    @Test
    void theU1cPinChangedThroughTheFormVersionOnly() throws Exception {
        ResultForm onVersion2 = new ResultForm(
                CULTURE.testDefinitionId(),
                CULTURE.testCode(),
                CULTURE.testName(),
                CULTURE.numeric(),
                CULTURE.unit(),
                CULTURE.displayDecimals(),
                CULTURE.formSchemaId(),
                2,
                CULTURE.valueField(),
                CULTURE.interpretationField(),
                CULTURE.isolatesField(),
                CULTURE.ranges(),
                CULTURE.plausibleRange(),
                CULTURE.retired());

        // Version 2 has no antibiotic panels (S3b.13 U4a): its own vocabulary, so the generator draws no letters.
        Vocabulary version2 = RealResultForms.vocabularyOf(onVersion2, "forms/micro/culture.v2");
        assertThat(version2.antibioticPanels()).isEqualTo(AntibioticPanels.NONE);

        MicroSeedData data = new MicroSeedGenerator()
                .generate(onVersion2, version2, FACILITIES, CLINICAL_CODES, SeedContext.of(ANCHOR));

        assertThat(data.susceptibilities()).isEmpty();
        assertThat(sha256(canonical(data))).isEqualTo(PINNED_SHA256_ON_VERSION_2);
    }

    @Test
    void theLettersArePinned() throws Exception {
        assertThat(DATA.susceptibilities()).hasSizeGreaterThan(5000);
        assertThat(sha256(canonicalLetters(DATA))).isEqualTo(PINNED_LETTERS_SHA256);
    }

    /**
     * S3b.13 U4a changed {@link #PINNED_SHA256} through the susceptibility letters only: with every isolate's
     * {@code susceptibility} removed from the cultures' attributes, the rows hash to the pin before U4a; and the same
     * generator on the same form without antibiotic panels (so the letters' stream is never drawn) gives exactly those
     * rows. So patients, samples, isolates and every other culture value are unchanged: the new stream takes no draw
     * from any other.
     */
    @Test
    void theU4aPinChangedThroughTheLettersOnly() throws Exception {
        MicroSeedData withoutLetters = new MicroSeedData(
                DATA.patients(),
                DATA.samples(),
                DATA.results().stream()
                        .map(MicroSeedGeneratorTest::withoutLetters)
                        .toList(),
                DATA.isolates(),
                List.of(),
                DATA.planted());
        assertThat(sha256(canonical(withoutLetters))).isEqualTo(PINNED_SHA256_BEFORE_LETTERS);

        Vocabulary noPanels = new Vocabulary(
                VOCABULARY.formSchemaId(),
                VOCABULARY.version(),
                VOCABULARY.organisms(),
                VOCABULARY.eligibleGroups(),
                AntibioticPanels.NONE);
        MicroSeedData drawnWithoutPanels = new MicroSeedGenerator()
                .generate(CULTURE, noPanels, FACILITIES, CLINICAL_CODES, SeedContext.of(ANCHOR));
        assertThat(drawnWithoutPanels.susceptibilities()).isEmpty();
        assertThat(sha256(canonical(drawnWithoutPanels))).isEqualTo(PINNED_SHA256_BEFORE_LETTERS);
        assertThat(drawnWithoutPanels).isEqualTo(withoutLetters);
        // The letters really are there: the pins differ.
        assertThat(sha256(canonical(DATA))).isNotEqualTo(PINNED_SHA256_BEFORE_LETTERS);
    }

    @Test
    void anotherAnchorCoversItsOwn180Days() {
        LocalDate other = LocalDate.parse("2026-12-05");
        MicroSeedData data = generate(SeedContext.of(other));

        assertThat(data.samples().getFirst().day()).isZero();
        assertThat(day(data.samples().getFirst().receivedAt())).isEqualTo(other.minusDays(179));
        assertThat(day(data.samples().getLast().receivedAt())).isEqualTo(other);
        assertThat(canonical(data)).isNotEqualTo(canonical(DATA));
    }

    // ---- volumes and floors (D65) ----

    @Test
    void everyWeekdayHasTwentyToThirtyCulturesTimesItsDayFactorAndWeekendsTheirShare() {
        Map<LocalDate, Long> perDay =
                DATA.results().stream().collect(Collectors.groupingBy(r -> day(r.receivedAt()), Collectors.counting()));

        assertThat(perDay).hasSize(180);
        perDay.forEach((date, count) -> {
            long[] band = switch (date.getDayOfWeek()) {
                case SATURDAY -> new long[] {5, 8};
                case SUNDAY -> new long[] {2, 3};
                default -> new long[] {19, 33};
            };
            assertThat(count).as("%s %s", date, date.getDayOfWeek()).isBetween(band[0], band[1]);
        });
        // The band per weekday factor: Monday 22-33, Tuesday to Thursday 20-30, Friday 19-29.
        perDay.forEach((date, count) -> {
            if (date.getDayOfWeek() == DayOfWeek.MONDAY) {
                assertThat(count).isBetween(22L, 33L);
            } else if (date.getDayOfWeek() == DayOfWeek.FRIDAY) {
                assertThat(count).isBetween(19L, 29L);
            } else if (date.getDayOfWeek().getValue() <= 4) {
                assertThat(count).isBetween(20L, 30L);
            }
        });
        // One culture per sample.
        assertThat(DATA.results()).hasSameSizeAs(DATA.samples());
        assertThat(DATA.results().stream().map(Result::sampleId).collect(Collectors.toSet()))
                .isEqualTo(SAMPLES.keySet());
    }

    @Test
    void isolateYieldEnterobacteralesShareAndScreenCompletenessMeetTheirFloors() {
        long performed = DATA.results().stream()
                .filter(r -> !r.interpretation().equals("REJECTED"))
                .count();
        long positive = DATA.results().stream()
                .filter(r -> r.interpretation().equals("ORGANISM_ISOLATED"))
                .count();
        double yield = (double) positive / performed;
        assertThat(yield).isBetween(0.28, 0.38);

        long enterobacterales = DATA.isolates().stream()
                .filter(i -> MicroSeedGenerator.ENTEROBACTERALES.contains(i.organism()))
                .count();
        assertThat((double) enterobacterales / DATA.isolates().size()).isGreaterThanOrEqualTo(0.50);
        long screened = DATA.isolates().stream().filter(Isolate::screenComplete).count();
        assertThat((double) screened / DATA.isolates().size()).isGreaterThanOrEqualTo(0.80);
    }

    @Test
    void specimensAndFacilitiesGiveTheStoriesTheirVolume() {
        long blood = DATA.results().stream()
                .filter(r -> r.attributes().path("specimen").asString().equals("BLOOD"))
                .count();
        assertThat((double) blood / DATA.results().size()).isGreaterThanOrEqualTo(0.40);

        Map<String, Long> byFacility = DATA.samples().stream()
                .collect(Collectors.groupingBy(MicroSample::facilityCode, Collectors.counting()));
        double total = DATA.samples().size();
        // D66: the story facilities have at least 25% (ESBL), 20% (CRE) and 8% (contamination) of the cultures.
        assertThat(byFacility.get(MicroSeedGenerator.ESBL_FACILITY) / total).isGreaterThanOrEqualTo(0.25);
        assertThat(byFacility.get(MicroSeedGenerator.CRE_FACILITY) / total).isGreaterThanOrEqualTo(0.20);
        assertThat(byFacility.get(MicroSeedGenerator.CONTAMINATION_FACILITY) / total)
                .isGreaterThanOrEqualTo(0.08);
        assertThat(MicroSeedGenerator.FACILITY_WEIGHTS.get(MicroSeedGenerator.ESBL_FACILITY))
                .isGreaterThanOrEqualTo(0.25);
        assertThat(MicroSeedGenerator.FACILITY_WEIGHTS.get(MicroSeedGenerator.CRE_FACILITY))
                .isGreaterThanOrEqualTo(0.20);
        assertThat(MicroSeedGenerator.FACILITY_WEIGHTS.get(MicroSeedGenerator.CONTAMINATION_FACILITY))
                .isGreaterThanOrEqualTo(0.08);
        // Two busier facilities (the made-up A and B), several small ones; every facility sends some samples.
        assertThat(byFacility.values().stream().filter(n -> n / total >= 0.15)).hasSize(2);
        assertThat(byFacility.values().stream().filter(n -> n / total < 0.10)).hasSizeGreaterThanOrEqualTo(10);
        assertThat(byFacility.keySet()).isEqualTo(MicroSeedGenerator.FACILITY_WEIGHTS.keySet());
    }

    /**
     * The plan's stated target: the chosen parameters give an expected 50 or more screened Enterobacterales first
     * isolates at the ESBL story facility per 90 days (before planting, before deduplication), and the generated data
     * has at least 50 in each 90-day half.
     */
    @Test
    void theStoryFacilityExpectsAtLeastFiftyScreenedEnterobacteralesPer90Days() {
        double culturesPer90Days = (MicroSeedGenerator.BASE_LOW + MicroSeedGenerator.BASE_HIGH)
                / 2
                * (Arrays.stream(ClinicalSeedGenerator.HAEM_CHEM_WEEKDAY_FACTORS)
                                .sum()
                        + ClinicalSeedGenerator.HAEM_CHEM_SATURDAY
                        + ClinicalSeedGenerator.HAEM_CHEM_SUNDAY)
                / 7
                * 90
                * MicroSeedGenerator.FACILITY_WEIGHTS.get(MicroSeedGenerator.ESBL_FACILITY);
        // Per culture: specimen share x isolated share x isolates per positive culture x Enterobacterales share.
        double blood = 0.45 * 0.14 * 1.08 * entShare(MicroSeedGenerator.BLOOD_ORGANISMS);
        double urine = 0.35 * 0.45 * 1.18 * entShare(MicroSeedGenerator.URINE_ORGANISMS);
        double other = 0.20 * 0.50 * 1.18 * entShare(MicroSeedGenerator.OTHER_ORGANISMS);
        double expected = culturesPer90Days
                * (1 - MicroSeedGenerator.REJECTED_SHARE)
                * (blood + urine + other)
                * MicroSeedGenerator.SCREEN_COMPLETE;
        assertThat(expected).isGreaterThanOrEqualTo(50);

        for (int[] half : new int[][] {{0, 89}, {90, 179}}) {
            long screened = DATA.isolates().stream()
                    .filter(i -> i.screenComplete() && MicroSeedGenerator.ENTEROBACTERALES.contains(i.organism()))
                    .map(i -> sampleOf(i))
                    .filter(s -> s.facilityCode().equals(MicroSeedGenerator.ESBL_FACILITY))
                    .filter(s -> s.day() >= half[0] && s.day() <= half[1])
                    .count();
            assertThat(screened).as("days %s-%s", half[0], half[1]).isGreaterThanOrEqualTo(50);
        }
    }

    // ---- the planted stories, as rows ----

    @Test
    void theEsblRiseIsPlantedAsEsblKlebsiellaAtTheStoryFacilityOverTheLast60DaysOnARamp() {
        List<MicroSample> planted = plantedWith("ESBL", "KLEBSIELLA_PNEUMONIAE");

        assertThat(planted).hasSize(MicroSeedGenerator.ESBL_PLANTS);
        assertThat(planted).allSatisfy(s -> {
            assertThat(s.facilityCode()).isEqualTo(MicroSeedGenerator.ESBL_FACILITY);
            assertThat(s.day()).isBetween(MicroSeedGenerator.ESBL_FROM_DAY, 179);
        });
        long firstHalf = planted.stream().filter(s -> s.day() < 150).count();
        assertThat(firstHalf).as("a rising ramp").isLessThan(MicroSeedGenerator.ESBL_PLANTS - firstHalf);
        List<Integer> targets = MicroSeedGenerator.esblDays();
        assertThat(targets)
                .hasSize(MicroSeedGenerator.ESBL_PLANTS)
                .isSorted()
                .allSatisfy(day -> assertThat(day).isBetween(MicroSeedGenerator.ESBL_FROM_DAY, 179));
        // The ramp: the last 30 days get more target days than the 30 before them.
        assertThat(targets.stream().filter(day -> day >= 150).count())
                .isGreaterThan(targets.stream().filter(day -> day < 150).count());
    }

    @Test
    void theCreClusterAndTheSporadicCreAreTheOnlyCre() {
        List<MicroSample> cre = DATA.isolates().stream()
                .filter(i -> i.phenotypes().contains("CRE"))
                .map(this::sampleOf)
                .toList();
        List<MicroSample> cluster = cre.stream()
                .filter(s -> s.facilityCode().equals(MicroSeedGenerator.CRE_FACILITY))
                .toList();

        assertThat(cluster).hasSize(MicroSeedGenerator.CRE_CLUSTER_DAYS.size());
        assertThat(cluster)
                .allSatisfy(s -> assertThat(s.day())
                        .isBetween(MicroSeedGenerator.CRE_FIRST_DAY, MicroSeedGenerator.CRE_LAST_DAY));
        assertThat(MicroSeedGenerator.CRE_LAST_DAY - MicroSeedGenerator.CRE_FIRST_DAY + 1)
                .isEqualTo(21);
        Map<String, Long> elsewhere = cre.stream()
                .filter(s -> !s.facilityCode().equals(MicroSeedGenerator.CRE_FACILITY))
                .collect(Collectors.groupingBy(MicroSample::facilityCode, Collectors.counting()));
        assertThat(elsewhere).isEqualTo(Map.of("DEMO-A", 1L, "DEMO-C", 1L));
    }

    /**
     * Planted cultures replace drawn ones (blood or urine, isolated, one isolate, screened) and each sits on a patient
     * with no other sample, so the first-isolate rule never removes it.
     */
    @Test
    void plantedCulturesSitOnPatientsWithNoOtherSample() {
        Map<UUID, Long> samplesPerPatient =
                DATA.samples().stream().collect(Collectors.groupingBy(MicroSample::patientId, Collectors.counting()));
        Set<UUID> plantedResults = plantedResults();
        List<Isolate> planted = DATA.isolates().stream()
                .filter(i -> plantedResults.contains(i.resultId()))
                .toList();

        assertThat(DATA.planted())
                .doesNotHaveDuplicates()
                .hasSize(MicroSeedGenerator.ESBL_PLANTS + MicroSeedGenerator.CRE_CLUSTER_DAYS.size() + 2);
        assertThat(planted).hasSameSizeAs(DATA.planted());
        // Every CRE isolate is planted.
        assertThat(DATA.isolates().stream().filter(i -> i.phenotypes().contains("CRE")))
                .allSatisfy(i -> assertThat(plantedResults).contains(i.resultId()));
        for (Isolate isolate : planted) {
            MicroSample sample = sampleOf(isolate);
            assertThat(samplesPerPatient.get(sample.patientId())).isEqualTo(1L);
            Result result = resultOf(isolate);
            assertThat(result.interpretation()).isEqualTo("ORGANISM_ISOLATED");
            assertThat(result.attributes().path("specimen").asString()).isIn("BLOOD", "URINE");
            assertThat(result.attributes().path("isolates")).hasSize(1);
        }
    }

    @Test
    void contaminationIsHigherAtTheStoryFacility() {
        Map<Boolean, long[]> rates = new HashMap<>();
        for (Result result : DATA.results()) {
            if (!result.attributes().path("specimen").asString().equals("BLOOD")
                    || result.interpretation().equals("REJECTED")) {
                continue;
            }
            boolean story =
                    SAMPLES.get(result.sampleId()).facilityCode().equals(MicroSeedGenerator.CONTAMINATION_FACILITY);
            long[] counts = rates.computeIfAbsent(story, key -> new long[2]);
            counts[1]++;
            if (result.interpretation().equals("CONTAMINATED")) {
                counts[0]++;
            }
        }
        long[] story = rates.get(true);
        long[] others = rates.get(false);
        double national = (double) (story[0] + others[0]) / (story[1] + others[1]);
        assertThat(story[1]).isGreaterThanOrEqualTo(60);
        assertThat((double) story[0] / story[1]).isGreaterThanOrEqualTo(2 * national);
    }

    // ---- rows ----

    @Test
    void phenotypesAreRecordedOnlyOnCompleteScreensAndEligibleOrganisms() throws IOException {
        JsonNode isolateSchema = JsonMapper.builder()
                .build()
                .readTree(Files.readString(Path.of("src/main/resources/config/forms/micro/culture.v3.schema.json")))
                .path("properties")
                .path("isolates")
                .path("items")
                .path("properties");
        Map<String, String> groups = new HashMap<>();
        isolateSchema
                .path("organism")
                .path("x-enum-groups")
                .properties()
                .forEach(entry -> groups.put(entry.getKey(), entry.getValue().asString()));
        Map<String, Set<String>> eligible = new HashMap<>();
        isolateSchema.path("phenotypes").path("x-eligible-groups").properties().forEach(entry -> {
            Set<String> allowed = new HashSet<>();
            entry.getValue().forEach(group -> allowed.add(group.asString()));
            eligible.put(entry.getKey(), allowed);
        });
        // The generator's Enterobacterales are the form's.
        assertThat(MicroSeedGenerator.ENTEROBACTERALES)
                .isEqualTo(groups.entrySet().stream()
                        .filter(e -> e.getValue().equals("ENTEROBACTERALES"))
                        .map(Map.Entry::getKey)
                        .collect(Collectors.toSet()));
        // Every organism the generator draws is on the form's list.
        List.of(
                        MicroSeedGenerator.BLOOD_ORGANISMS,
                        MicroSeedGenerator.URINE_ORGANISMS,
                        MicroSeedGenerator.OTHER_ORGANISMS)
                .forEach(weights ->
                        assertThat(groups).containsKeys(weights.keySet().toArray(String[]::new)));

        for (Isolate isolate : DATA.isolates()) {
            if (!isolate.screenComplete()) {
                assertThat(isolate.phenotypes()).isEmpty();
            }
            for (String phenotype : isolate.phenotypes()) {
                assertThat(eligible.get(phenotype)).contains(groups.get(isolate.organism()));
            }
        }
        // Isolates only on ORGANISM_ISOLATED cultures, one to three, numbered 1..n, distinct organisms, and the same
        // as the culture's attributes (as result entry copies them).
        Map<UUID, List<Isolate>> byResult = DATA.isolates().stream().collect(Collectors.groupingBy(Isolate::resultId));
        for (Result result : DATA.results()) {
            List<Isolate> isolates = byResult.getOrDefault(result.id(), List.of());
            JsonNode entries = result.attributes().path("isolates");
            if (result.interpretation().equals("ORGANISM_ISOLATED")) {
                assertThat(isolates).hasSizeBetween(1, 3).hasSize(entries.size());
                for (int i = 0; i < isolates.size(); i++) {
                    Isolate isolate = isolates.get(i);
                    JsonNode entry = entries.get(i);
                    assertThat(isolate.position()).isEqualTo(i + 1);
                    assertThat(isolate.organism())
                            .isEqualTo(entry.path("organism").asString());
                    assertThat(isolate.screenComplete())
                            .isEqualTo(entry.path("screen_complete").booleanValue());
                    List<String> phenotypes = new ArrayList<>();
                    entry.path("phenotypes").forEach(p -> phenotypes.add(p.asString()));
                    assertThat(isolate.phenotypes()).isEqualTo(phenotypes);
                    assertThat(entry.has("phenotypes")).isEqualTo(isolate.screenComplete());
                }
                assertThat(isolates.stream().map(Isolate::organism).distinct()).hasSize(isolates.size());
            } else {
                assertThat(isolates).isEmpty();
                assertThat(entries.isMissingNode()).isTrue();
            }
        }
    }

    @Test
    void everyCultureIsOnTheCurrentCultureFormWithItsTypedColumns() {
        assertThat(DATA.results()).allSatisfy(r -> {
            assertThat(r.departmentId()).isEqualTo(SeededDepartments.MICRO_ID);
            assertThat(r.testDefinitionId()).isEqualTo(CULTURE.testDefinitionId());
            assertThat(r.formSchemaId()).isEqualTo(CULTURE.formSchemaId());
            assertThat(r.valueNumeric()).isNull();
            assertThat(r.flags()).isEmpty();
            assertThat(r.interpretation())
                    .isEqualTo(r.attributes().path("category").asString());
            assertThat(r.receivedAt()).isEqualTo(SAMPLES.get(r.sampleId()).receivedAt());
            assertThat(r.enteredAt()).isAfterOrEqualTo(r.receivedAt());
            if (r.releasedAt() != null) {
                assertThat(r.releasedAt())
                        .isEqualTo(r.enteredAt())
                        .isBefore(SeedContext.of(ANCHOR).dayStart(179));
            }
            String specimen = r.attributes().path("specimen").asString();
            assertThat(r.attributes().has("specimen_other")).isEqualTo(specimen.equals("OTHER"));
        });
        // Negative blood cultures take five days: some recent ones are still unreleased.
        assertThat(DATA.results().stream().filter(r -> r.releasedAt() == null)).isNotEmpty();
        assertThat(DATA.results().stream().filter(r -> r.releasedAt() == null && r.day() < 170))
                .isEmpty();
    }

    @Test
    void patientsAreCodedUniqueNeverAClinicalCodeAndMostlyFromTheirFacilitysRegion() {
        Set<String> codes = new HashSet<>();
        for (Patient patient : DATA.patients()) {
            assertThat(patient.patientCode()).matches("^P-[2-9A-HJKMNP-Z]{6}$");
            assertThat(codes.add(patient.patientCode())).isTrue();
            assertThat(CLINICAL_CODES).doesNotContain(patient.patientCode());
        }
        Map<UUID, Patient> patients =
                DATA.patients().stream().collect(Collectors.toMap(Patient::id, Function.identity()));
        assertThat(DATA.samples().stream().map(MicroSample::patientId).collect(Collectors.toSet()))
                .isEqualTo(patients.keySet());
        long home = DATA.samples().stream()
                .filter(s -> patients.get(s.patientId()).region()
                        == FACILITIES.get(s.facilityCode()).region())
                .count();
        assertThat((double) home / DATA.samples().size()).isGreaterThan(0.85);
        // Some repeat cultures.
        assertThat(DATA.patients().size()).isLessThan(DATA.samples().size());
    }

    @Test
    void accessionNumbersAreUniqueAndInTheMicrobiologyBlockOfTheirReceivedDay() {
        Set<String> numbers = new HashSet<>();
        for (MicroSample sample : DATA.samples()) {
            assertThat(numbers.add(sample.accessionNo())).isTrue();
            assertThat(AccessionNumbers.dayOf(sample.accessionNo())).contains(day(sample.receivedAt()));
            assertThat(AccessionNumbers.sequenceOf(sample.accessionNo()).getAsInt())
                    .isBetween(MicroSeedGenerator.ACCESSION_SEQUENCE_START, 7099);
            assertThat(sample.facilityId())
                    .isEqualTo(FACILITIES.get(sample.facilityCode()).id());
            assertThat(sample.collectedAt()).isBeforeOrEqualTo(sample.receivedAt());
        }
    }

    // ---- cutoff and refusals ----

    @Test
    void aCutoffOnTheAnchorDayOnlyLeavesOutAnchorDayRowsAndMovesPendingEntriesBeforeIt() {
        Instant noon = ANCHOR.atTime(12, 0).atZone(SeedContext.ZONE).toInstant();
        MicroSeedData cut = generate(SeedContext.of(ANCHOR, noon));

        // The anchor day's pending cultures: entered at least 15 minutes after receipt, and no later than a minute
        // before the cutoff unless received within the last 90 minutes before it, where the minimum wins (but never
        // after the cutoff: a culture whose minimum falls after it is not written yet).
        List<Result> anchorDayPending = cut.results().stream()
                .filter(r -> r.day() == 179 && r.releasedAt() == null)
                .toList();
        assertThat(anchorDayPending).isNotEmpty();
        for (Result result : anchorDayPending) {
            assertThat(result.enteredAt()).isAfterOrEqualTo(result.receivedAt().plusSeconds(15 * 60));
            assertThat(result.enteredAt()).isBeforeOrEqualTo(noon);
            if (result.receivedAt().isBefore(noon.minusSeconds(90 * 60))) {
                assertThat(result.enteredAt()).isBeforeOrEqualTo(noon.minusSeconds(60));
            }
        }

        assertThat(cut.samples()).isNotEmpty().isSubsetOf(DATA.samples());
        assertThat(cut.isolates()).isSubsetOf(DATA.isolates());
        assertThat(cut.patients()).isSubsetOf(DATA.patients());
        assertThat(cut.samples()).allSatisfy(s -> assertThat(s.receivedAt()).isBeforeOrEqualTo(noon));
        assertThat(cut.results()).allSatisfy(r -> assertThat(r.enteredAt()).isBeforeOrEqualTo(noon));
        assertThat(cut.results().size()).isLessThan(DATA.results().size());
        Set<UUID> keptResults = cut.results().stream().map(Result::id).collect(Collectors.toSet());
        assertThat(cut.isolates()).allSatisfy(i -> assertThat(keptResults).contains(i.resultId()));
        // Only anchor-day rows are left out: every earlier day keeps all its samples and cultures, so no earlier day
        // looks short. Released cultures are identical; a pending one differs only in its entry time (no later than
        // a minute before the cutoff), and its id never depends on the cutoff.
        assertThat(cut.samples().stream().filter(s -> s.day() < 179).toList())
                .isEqualTo(DATA.samples().stream().filter(s -> s.day() < 179).toList());
        Map<UUID, Result> whole = DATA.results().stream().collect(Collectors.toMap(Result::id, Function.identity()));
        List<Result> earlier = cut.results().stream().filter(r -> r.day() < 179).toList();
        assertThat(earlier)
                .hasSameSizeAs(
                        DATA.results().stream().filter(r -> r.day() < 179).toList());
        for (Result result : earlier) {
            Result full = whole.get(result.id());
            assertThat(full).as("same id with or without the cutoff").isNotNull();
            if (full.releasedAt() != null) {
                assertThat(result).isEqualTo(full);
            } else {
                assertThat(result.releasedAt()).isNull();
                // Received before the anchor day: entered at its release, capped a minute before the cutoff.
                assertThat(result.enteredAt())
                        .isEqualTo(
                                full.enteredAt().isBefore(noon.minusSeconds(60))
                                        ? full.enteredAt()
                                        : noon.minusSeconds(60));
                assertThat(result.attributes()).isEqualTo(full.attributes());
            }
        }
    }

    /**
     * S3b.8 review: a pending culture (release on the anchor day or later) was entered at its release time, no later
     * than a minute before the cutoff, unless received within the last 90 minutes, where the 15-minute minimum wins;
     * so a final organism does not show half an hour after receipt unless the sample came in on the anchor day itself.
     */
    @Test
    void pendingCulturesHaveABelievableEntryTime() {
        Instant cutoff = SeedContext.of(ANCHOR).cutoff();
        Instant anchorDay = SeedContext.of(ANCHOR).dayStart(179);
        List<Result> pending =
                DATA.results().stream().filter(r -> r.releasedAt() == null).toList();
        assertThat(pending).isNotEmpty();
        for (Result result : pending) {
            assertThat(result.enteredAt()).isBeforeOrEqualTo(cutoff.minusSeconds(60));
            assertThat(result.enteredAt()).isAfterOrEqualTo(result.receivedAt().plusSeconds(15 * 60));
            if (result.day() < 179) {
                // Received before the anchor day: entered on the anchor day (its release, capped), never soon after
                // receipt.
                assertThat(result.enteredAt()).isAfterOrEqualTo(anchorDay);
            }
        }
    }

    // ---- D66: the stories sit at made-up facilities ----

    @Test
    void theStoryFacilitiesAreTheMadeUpOnesAndRealFacilitiesShareOneParameterSet() {
        Set<String> madeUp = MicroSeedGenerator.MADE_UP.stream()
                .map(SeedJdbc.SyntheticFacility::code)
                .collect(Collectors.toSet());
        assertThat(madeUp).containsExactlyInAnyOrder("DEMO-A", "DEMO-B", "DEMO-C");
        assertThat(MicroSeedGenerator.MADE_UP)
                .extracting(SeedJdbc.SyntheticFacility::name)
                .containsExactly(
                        "Demo Hospital A (made-up)", "Demo Hospital B (made-up)", "Demo Health Centre C (made-up)");
        assertThat(List.of(
                        MicroSeedGenerator.ESBL_FACILITY,
                        MicroSeedGenerator.CRE_FACILITY,
                        MicroSeedGenerator.CONTAMINATION_FACILITY))
                .containsExactlyInAnyOrderElementsOf(madeUp);
        assertThat(MicroSeedGenerator.SPORADIC_CRE)
                .allSatisfy(sporadic -> assertThat(madeUp).contains(sporadic.facility()));
        // Every real facility of facilities.json is seeded, with no contamination quota (privacy review, round 2);
        // 2 per 100 at DEMO-A and DEMO-B, 12 at DEMO-C.
        Set<String> real = RealFacilities.load().keySet();
        assertThat(MicroSeedGenerator.FACILITY_WEIGHTS.keySet()).containsAll(real);
        assertThat(real)
                .allSatisfy(code -> assertThat(MicroSeedGenerator.contaminationPer100(code))
                        .isZero()
                        .isEqualTo(MicroSeedGenerator.CONTAMINATION_REAL_PER_100));
        assertThat(MicroSeedGenerator.contaminationPer100(MicroSeedGenerator.ESBL_FACILITY))
                .isEqualTo(2);
        assertThat(MicroSeedGenerator.contaminationPer100(MicroSeedGenerator.CRE_FACILITY))
                .isEqualTo(2);
        assertThat(MicroSeedGenerator.contaminationPer100(MicroSeedGenerator.CONTAMINATION_FACILITY))
                .isEqualTo(12);
        // No planted culture at a real facility.
        Set<UUID> planted = plantedResults();
        assertThat(DATA.results().stream().filter(r -> planted.contains(r.id())))
                .allSatisfy(r ->
                        assertThat(madeUp).contains(SAMPLES.get(r.sampleId()).facilityCode()));
    }

    @Test
    void noRealFacilityHasAContaminatedBloodCulture() {
        assertThat(DATA.results().stream()
                        .filter(r -> r.interpretation().equals("CONTAMINATED"))
                        .map(r -> SAMPLES.get(r.sampleId()).facilityCode()))
                .isNotEmpty()
                .allSatisfy(code -> assertThat(code).startsWith("DEMO-"));
    }

    @Test
    void noRealFacilityHasACre() {
        assertThat(DATA.isolates().stream()
                        .filter(i -> i.phenotypes().contains("CRE"))
                        .map(this::sampleOf)
                        .map(MicroSample::facilityCode))
                .allSatisfy(code -> assertThat(code).startsWith("DEMO-"));
    }

    /**
     * D66: contamination is a quota: at every facility the contaminated performed blood cultures are exactly the
     * whole part of n x rate / 100 for its n performed blood cultures, a contaminated culture carries no isolate, and
     * the quota is applied in order of receipt.
     */
    @Test
    void contaminationIsAQuotaInOrderOfReceipt() {
        Map<String, List<Result>> bloodByFacility = new HashMap<>();
        DATA.results().stream()
                .filter(r -> r.attributes().path("specimen").asString().equals("BLOOD")
                        && !r.interpretation().equals("REJECTED"))
                .sorted(java.util.Comparator.comparing(Result::receivedAt))
                .forEach(r -> bloodByFacility
                        .computeIfAbsent(SAMPLES.get(r.sampleId()).facilityCode(), code -> new ArrayList<>())
                        .add(r));
        bloodByFacility.forEach((facility, blood) -> {
            int per100 = MicroSeedGenerator.contaminationPer100(facility);
            for (int n = 1; n <= blood.size(); n++) {
                boolean expected = (n * per100) / 100 > ((n - 1) * per100) / 100;
                assertThat(blood.get(n - 1).interpretation().equals("CONTAMINATED"))
                        .as("%s blood culture %s", facility, n)
                        .isEqualTo(expected);
            }
        });
        assertThat(DATA.results().stream().filter(r -> r.interpretation().equals("CONTAMINATED")))
                .isNotEmpty()
                .allSatisfy(r -> {
                    assertThat(r.attributes().has("isolates")).isFalse();
                    assertThat(r.attributes().path("specimen").asString()).isEqualTo("BLOOD");
                    assertThat(plantedResults()).doesNotContain(r.id());
                });
    }

    @Test
    void refusesAMissingOrInactiveFacilityAndAFormWithoutTheFields() {
        Map<String, Facility> inactive = new LinkedHashMap<>(FACILITIES);
        Facility gph = inactive.get("GPH");
        inactive.put("GPH", new Facility(gph.id(), gph.code(), gph.name(), gph.region(), false));
        assertThatThrownBy(() -> new MicroSeedGenerator()
                        .generate(CULTURE, VOCABULARY, inactive, Set.of(), SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("active facility GPH");
        Map<String, Facility> missing = new LinkedHashMap<>(FACILITIES);
        missing.remove("WDRH");
        assertThatThrownBy(() -> new MicroSeedGenerator()
                        .generate(CULTURE, VOCABULARY, missing, Set.of(), SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class);

        ResultForm noIsolates = new ResultForm(
                CULTURE.testDefinitionId(),
                CULTURE.testCode(),
                CULTURE.testName(),
                false,
                null,
                null,
                CULTURE.formSchemaId(),
                CULTURE.version(),
                null,
                "category",
                null,
                CULTURE.ranges(),
                null,
                false);
        assertThatThrownBy(() -> new MicroSeedGenerator()
                        .generate(noIsolates, VOCABULARY, FACILITIES, Set.of(), SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("micro/culture");
        assertThatThrownBy(() -> new MicroSeedGenerator()
                        .generate(null, VOCABULARY, FACILITIES, Set.of(), SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class);
    }

    /**
     * S3b.13 U4a: the generator refuses a missing vocabulary or another version's, and a panel its rate table does not
     * cover (here an antibiotic added to the Enterobacterales panel), before drawing anything.
     */
    @Test
    void refusesAVocabularyThatIsNotTheFormsOrAPanelTheRatesDoNotCover() {
        assertThatThrownBy(() ->
                        new MicroSeedGenerator().generate(CULTURE, null, FACILITIES, Set.of(), SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("isolate vocabulary");
        Vocabulary otherVersion = new Vocabulary(
                VOCABULARY.formSchemaId(),
                VOCABULARY.version() - 1,
                VOCABULARY.organisms(),
                VOCABULARY.eligibleGroups(),
                VOCABULARY.antibioticPanels());
        assertThatThrownBy(() -> new MicroSeedGenerator()
                        .generate(CULTURE, otherVersion, FACILITIES, Set.of(), SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("isolate vocabulary");
        Vocabulary otherForm = new Vocabulary(
                UUID.randomUUID(),
                VOCABULARY.version(),
                VOCABULARY.organisms(),
                VOCABULARY.eligibleGroups(),
                VOCABULARY.antibioticPanels());
        assertThatThrownBy(() -> new MicroSeedGenerator()
                        .generate(CULTURE, otherForm, FACILITIES, Set.of(), SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("isolate vocabulary");

        AntibioticPanels panels = VOCABULARY.antibioticPanels();
        List<Panel> widened = panels.panels().stream()
                .map(panel -> panel.group().equals("ENTEROBACTERALES")
                        ? new Panel(panel.group(), panel.label(), concat(panel.antibiotics(), "TZP"))
                        : panel)
                .toList();
        Vocabulary uncovered = new Vocabulary(
                VOCABULARY.formSchemaId(),
                VOCABULARY.version(),
                VOCABULARY.organisms(),
                VOCABULARY.eligibleGroups(),
                new AntibioticPanels(
                        widened, panels.exclusions(), panels.urineOnly(), panels.breakpoints(), panels.illustrative()));
        assertThatThrownBy(() -> new MicroSeedGenerator()
                        .generate(CULTURE, uncovered, FACILITIES, Set.of(), SeedContext.of(ANCHOR)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("rate table");
    }

    // ---- susceptibility results (S3b.13 U4a) ----

    /**
     * Plan S3b.13 row 22: every seeded culture, letters included, passes the strict validator of result entry compiled
     * from the current culture form ({@code culture.v3}), so the precedence rule never lets a letter through that the
     * form would refuse. This check reads the schema itself, not the vocabulary the generator used.
     */
    @Test
    void everyGeneratedCulturePassesTheStrictCultureFormValidator() {
        assertThat(CULTURE.version()).isEqualTo(3);
        Schema strict = FormSchemaDialect.compile(RealResultForms.cultureSchema());

        assertThat(DATA.results()).hasSizeGreaterThan(3000);
        List<String> problems = new ArrayList<>();
        for (Result result : DATA.results()) {
            List<?> errors = strict.validate(result.attributes());
            if (!errors.isEmpty()) {
                problems.add(errors.toString());
            }
        }
        assertThat(problems).isEmpty();
        // The check is not vacuous: letters are there.
        assertThat(DATA.results().stream().filter(r -> {
                    for (JsonNode entry : r.attributes().path("isolates")) {
                        if (entry.has("susceptibility")) {
                            return true;
                        }
                    }
                    return false;
                }))
                .hasSizeGreaterThan(500);
    }

    /**
     * Row 22: letters only on screened isolates of organisms with a panel; exactly the codes the form reports for the
     * organism (on its group panel, not excluded, and NIT, NOR and FOS only on urine), in panel order; the rows equal
     * the attributes, isolate by isolate; NOR equals CIP; OXA, VAN and LNZ never I.
     */
    @Test
    void lettersSitExactlyOnTheCodesTheFormReportsForTheIsolate() {
        Map<UUID, List<Susceptibility>> rows =
                DATA.susceptibilities().stream().collect(Collectors.groupingBy(Susceptibility::isolateId));
        long withLetters = 0;
        for (Isolate isolate : DATA.isolates()) {
            Result result = resultOf(isolate);
            String specimen = result.attributes().path("specimen").asString();
            Map<String, String> letters = attributeLetters(result, isolate);
            Map<String, String> rowLetters = new LinkedHashMap<>();
            rows.getOrDefault(isolate.id(), List.of())
                    .forEach(row -> rowLetters.put(row.antibioticCode(), row.interpretation()));
            assertThat(rowLetters).as("rows equal attributes").isEqualTo(letters);
            assertThat(List.copyOf(rowLetters.keySet())).isEqualTo(List.copyOf(letters.keySet()));

            if (!isolate.screenComplete()
                    || VOCABULARY.panelFor(isolate.organism()).isEmpty()) {
                assertThat(letters)
                        .as("%s unscreened or without a panel", isolate.organism())
                        .isEmpty();
                assertThat(entryOf(result, isolate).has("susceptibility")).isFalse();
                continue;
            }
            withLetters++;
            List<String> expected = VOCABULARY.panelFor(isolate.organism()).orElseThrow().antibiotics().stream()
                    .filter(code -> VOCABULARY.onPanel(isolate.organism(), code))
                    .filter(code -> !URINE_ONLY.contains(code) || specimen.equals("URINE"))
                    .toList();
            assertThat(List.copyOf(letters.keySet()))
                    .as("%s on %s", isolate.organism(), specimen)
                    .isEqualTo(expected);
            assertThat(letters.values()).allSatisfy(letter -> assertThat(letter).isIn("S", "I", "R"));
            if (letters.containsKey("NOR")) {
                assertThat(letters.get("NOR")).isEqualTo(letters.get("CIP"));
            }
            for (String code : List.of("OXA", "VAN", "LNZ")) {
                if (letters.containsKey(code)) {
                    assertThat(letters.get(code)).isNotEqualTo("I");
                }
            }
            for (String code : URINE_ONLY) {
                if (letters.containsKey(code)) {
                    assertThat(specimen).isEqualTo("URINE");
                }
            }
        }
        assertThat(withLetters).isGreaterThan(500);
        assertThat(DATA.susceptibilities().stream().map(Susceptibility::id).distinct())
                .hasSameSizeAs(DATA.susceptibilities());
        assertThat(URINE_ONLY).containsExactly("NIT", "NOR", "FOS");
    }

    /**
     * Row 22 (a) and (b), under the precedence rule: every phenotype gives its forced letters wherever the code has a
     * letter (on the organism's panel, not excluded, urine-only codes on urine only), and no excluded pair has a letter,
     * forced or drawn. Also: no MRSA gives OXA S, no VRE gives VAN S, LNZ always S, and Enterobacterales without CRE
     * have IPM S wherever IPM is on their panel; none of the real facilities has an Enterobacterales with IPM I or R.
     */
    @Test
    void phenotypesForceTheirLettersWhereTheCodeIsReportedAndNeverOnAnExcludedCode() {
        Map<String, List<String>> forced = Map.of(
                "ESBL", List.of("AMP", "CXM"),
                "CRE", List.of("AMP", "CXM", "CAZ", "IPM"),
                "MBL", List.of("TZP", "CAZ", "IPM"),
                "MRSA", List.of("OXA"),
                "ICR", List.of("ERY", "CLI"),
                "VRE", List.of("VAN"));
        assertThat(MicroSeedGenerator.FORCED).isEqualTo(forced);
        Map<String, Long> forcedSeen = new HashMap<>();
        for (Isolate isolate : DATA.isolates()) {
            Result result = resultOf(isolate);
            String specimen = result.attributes().path("specimen").asString();
            Map<String, String> letters = attributeLetters(result, isolate);
            for (String excluded :
                    VOCABULARY.antibioticPanels().exclusions().getOrDefault(isolate.organism(), List.of())) {
                assertThat(letters).as("%s %s", isolate.organism(), excluded).doesNotContainKey(excluded);
            }
            if (letters.isEmpty()) {
                continue;
            }
            for (String phenotype : isolate.phenotypes()) {
                for (String code : forced.getOrDefault(phenotype, List.of())) {
                    boolean reported = VOCABULARY.onPanel(isolate.organism(), code)
                            && (!URINE_ONLY.contains(code) || specimen.equals("URINE"));
                    if (reported) {
                        assertThat(letters.get(code))
                                .as("%s %s %s", isolate.organism(), phenotype, code)
                                .isEqualTo("R");
                        forcedSeen.merge(phenotype, 1L, Long::sum);
                    }
                }
            }
            if (isolate.organism().equals("STAPHYLOCOCCUS_AUREUS")) {
                assertThat(letters.get("OXA")).isEqualTo(isolate.phenotypes().contains("MRSA") ? "R" : "S");
                assertThat(letters.get("VAN")).isEqualTo("S");
            }
            if (isolate.organism().startsWith("ENTEROCOCCUS_")) {
                assertThat(letters.get("VAN")).isEqualTo(isolate.phenotypes().contains("VRE") ? "R" : "S");
            }
            if (letters.containsKey("LNZ")) {
                assertThat(letters.get("LNZ")).isEqualTo("S");
            }
            if (MicroSeedGenerator.ENTEROBACTERALES.contains(isolate.organism())) {
                if (VOCABULARY.onPanel(isolate.organism(), "IPM")) {
                    assertThat(letters.get("IPM"))
                            .as("%s IPM", isolate.organism())
                            .isEqualTo(isolate.phenotypes().contains("CRE") ? "R" : "S");
                } else {
                    assertThat(isolate.organism()).isIn("SALMONELLA_SPP", "SHIGELLA_SPP");
                }
                if (!sampleOf(isolate).facilityCode().startsWith("DEMO-")) {
                    assertThat(letters.get("IPM")).as("D66, D88: real facility").isIn("S", null);
                }
            }
        }
        // Every phenotype the seed draws forced some letter (not vacuous).
        assertThat(forcedSeen).containsKeys("ESBL", "CRE", "MBL", "MRSA", "ICR");
    }

    /**
     * The planted stories as letters (the plan's per-story table): the 28 ESBL K. pneumoniae at DEMO-A have CXM R and
     * no AMP or FOS; the CRE cluster's K. pneumoniae have CXM, CAZ and IPM R and no AMP; the sporadic CRE E. coli has
     * AMP, CXM, CAZ and IPM R; the sporadic CRE E. cloacae has CAZ and IPM R and no AMP or CXM. NIT and NOR only on
     * urine, FOS never on K. pneumoniae.
     */
    @Test
    void thePlantedStoriesCarryTheirForcedLetters() {
        Set<UUID> planted = plantedResults();
        Map<String, Integer> stories = new HashMap<>();
        for (Isolate isolate : DATA.isolates()) {
            if (!planted.contains(isolate.resultId())) {
                continue;
            }
            Result result = resultOf(isolate);
            String specimen = result.attributes().path("specimen").asString();
            Map<String, String> letters = attributeLetters(result, isolate);
            String facility = sampleOf(isolate).facilityCode();
            String story = isolate.organism() + " " + isolate.phenotypes() + " " + facility;
            stories.merge(story, 1, Integer::sum);
            switch (story) {
                case "KLEBSIELLA_PNEUMONIAE [ESBL] DEMO-A" -> {
                    assertThat(letters).containsEntry("CXM", "R").doesNotContainKeys("AMP", "FOS");
                }
                case "KLEBSIELLA_PNEUMONIAE [CRE] DEMO-B" -> {
                    assertThat(letters)
                            .containsEntry("CXM", "R")
                            .containsEntry("CAZ", "R")
                            .containsEntry("IPM", "R")
                            .doesNotContainKeys("AMP", "FOS");
                }
                case "ESCHERICHIA_COLI [CRE] DEMO-A" -> {
                    assertThat(letters)
                            .containsEntry("AMP", "R")
                            .containsEntry("CXM", "R")
                            .containsEntry("CAZ", "R")
                            .containsEntry("IPM", "R");
                }
                case "ENTEROBACTER_CLOACAE [CRE] DEMO-C" -> {
                    assertThat(letters)
                            .containsEntry("CAZ", "R")
                            .containsEntry("IPM", "R")
                            .doesNotContainKeys("AMP", "CXM", "FOS");
                }
                default -> throw new AssertionError("unexpected planted story " + story);
            }
            if (isolate.organism().equals("KLEBSIELLA_PNEUMONIAE")) {
                assertThat(letters.containsKey("NIT")).isEqualTo(specimen.equals("URINE"));
                assertThat(letters.containsKey("NOR")).isEqualTo(specimen.equals("URINE"));
            }
        }
        assertThat(stories)
                .isEqualTo(Map.of(
                        "KLEBSIELLA_PNEUMONIAE [ESBL] DEMO-A",
                        MicroSeedGenerator.ESBL_PLANTS,
                        "KLEBSIELLA_PNEUMONIAE [CRE] DEMO-B",
                        MicroSeedGenerator.CRE_CLUSTER_DAYS.size(),
                        "ESCHERICHIA_COLI [CRE] DEMO-A",
                        1,
                        "ENTEROBACTER_CLOACAE [CRE] DEMO-C",
                        1));
    }

    /** One row of the plan's per-story table: the letters that apply and those dropped by the panel. */
    private record Story(
            String organism,
            List<String> phenotypes,
            List<String> specimens,
            List<String> forcedR,
            List<String> absent) {}

    /**
     * Every row of the plan's per-story table, rule by rule, whatever the draws (each story drawn 200 times on every
     * specimen it may have): the forced letters that apply are R, the dropped ones have no letter.
     */
    @Test
    void everyRowOfThePerStoryTableHolds() {
        List<String> bloodOrUrine = List.of("BLOOD", "URINE");
        List<String> any = List.of("BLOOD", "URINE", "OTHER");
        List<Story> table = List.of(
                new Story(
                        "KLEBSIELLA_PNEUMONIAE", List.of("ESBL"), bloodOrUrine, List.of("CXM"), List.of("AMP", "FOS")),
                new Story(
                        "KLEBSIELLA_PNEUMONIAE",
                        List.of("CRE"),
                        bloodOrUrine,
                        List.of("CXM", "CAZ", "IPM"),
                        List.of("AMP", "FOS")),
                new Story(
                        "ESCHERICHIA_COLI",
                        List.of("CRE"),
                        bloodOrUrine,
                        List.of("AMP", "CXM", "CAZ", "IPM"),
                        List.of()),
                new Story(
                        "ENTEROBACTER_CLOACAE",
                        List.of("CRE"),
                        bloodOrUrine,
                        List.of("CAZ", "IPM"),
                        List.of("AMP", "CXM")),
                new Story("ESCHERICHIA_COLI", List.of("ESBL"), any, List.of("AMP", "CXM"), List.of()),
                new Story("PROTEUS_MIRABILIS", List.of("ESBL"), any, List.of("AMP", "CXM"), List.of()),
                new Story("KLEBSIELLA_PNEUMONIAE", List.of("ESBL"), any, List.of("CXM"), List.of("AMP")),
                new Story("KLEBSIELLA_OXYTOCA", List.of("ESBL"), any, List.of("CXM"), List.of("AMP")),
                new Story("ENTEROBACTER_CLOACAE", List.of("ESBL"), any, List.of(), List.of("AMP", "CXM")),
                new Story("CITROBACTER_FREUNDII", List.of("ESBL"), any, List.of(), List.of("AMP", "CXM")),
                new Story("SERRATIA_MARCESCENS", List.of("ESBL"), any, List.of(), List.of("AMP", "CXM")),
                new Story("MORGANELLA_MORGANII", List.of("ESBL"), any, List.of(), List.of("AMP", "CXM")),
                new Story("SALMONELLA_SPP", List.of("ESBL"), List.of("BLOOD"), List.of("AMP"), List.of("CXM")),
                new Story("PSEUDOMONAS_AERUGINOSA", List.of("MBL"), any, List.of("TZP", "CAZ", "IPM"), List.of()),
                new Story("ACINETOBACTER_BAUMANNII", List.of("MBL"), any, List.of("CAZ", "IPM"), List.of("TZP")),
                new Story(
                        "STAPHYLOCOCCUS_AUREUS", List.of("MRSA", "ICR"), any, List.of("OXA", "ERY", "CLI"), List.of()),
                new Story("STAPHYLOCOCCUS_AUREUS", List.of("MRSA"), any, List.of("OXA"), List.of()),
                new Story("STAPHYLOCOCCUS_AUREUS", List.of("ICR"), any, List.of("ERY", "CLI"), List.of()),
                new Story("ENTEROCOCCUS_FAECALIS", List.of("VRE"), any, List.of("VAN"), List.of()),
                new Story("ENTEROCOCCUS_FAECIUM", List.of("VRE"), any, List.of("VAN"), List.of()));
        RandomGenerator random = SeedContext.of(ANCHOR).random("test/per-story");
        for (Story story : table) {
            for (String specimen : story.specimens()) {
                for (int i = 0; i < 200; i++) {
                    Map<String, String> letters = MicroSeedGenerator.letters(
                            story.organism(), story.phenotypes(), specimen, VOCABULARY, random);
                    String label = story + " on " + specimen;
                    story.forcedR()
                            .forEach(code -> assertThat(letters).as(label).containsEntry(code, "R"));
                    assertThat(letters)
                            .as(label)
                            .doesNotContainKeys(story.absent().toArray(String[]::new));
                    if (!specimen.equals("URINE")) {
                        assertThat(letters).as(label).doesNotContainKeys("NIT", "NOR", "FOS");
                    }
                }
            }
        }
        // IPM S without CRE for every Enterobacterales organism whose panel has IPM; none for Salmonella and Shigella.
        for (String organism : MicroSeedGenerator.ENTEROBACTERALES) {
            for (List<String> phenotypes : List.of(List.<String>of(), List.of("ESBL"))) {
                for (int i = 0; i < 200; i++) {
                    Map<String, String> letters =
                            MicroSeedGenerator.letters(organism, phenotypes, "URINE", VOCABULARY, random);
                    if (organism.equals("SALMONELLA_SPP") || organism.equals("SHIGELLA_SPP")) {
                        assertThat(letters).doesNotContainKey("IPM");
                    } else {
                        assertThat(letters).as(organism + " " + phenotypes).containsEntry("IPM", "S");
                    }
                }
            }
        }
        // Without a phenotype: OXA S for S. aureus, VAN S for S. aureus and enterococci, LNZ S.
        for (String organism : List.of("STAPHYLOCOCCUS_AUREUS", "ENTEROCOCCUS_FAECALIS", "ENTEROCOCCUS_FAECIUM")) {
            for (int i = 0; i < 200; i++) {
                Map<String, String> letters =
                        MicroSeedGenerator.letters(organism, List.of(), "BLOOD", VOCABULARY, random);
                assertThat(letters).containsEntry("VAN", "S").containsEntry("LNZ", "S");
                if (organism.equals("STAPHYLOCOCCUS_AUREUS")) {
                    assertThat(letters).containsEntry("OXA", "S");
                }
            }
        }
        // An organism without a panel draws nothing and gets nothing.
        RandomGenerator counted = SeedContext.of(ANCHOR).random("test/no-panel");
        CountingRandom counting = new CountingRandom(counted);
        assertThat(MicroSeedGenerator.letters("CANDIDA_ALBICANS", List.of(), "URINE", VOCABULARY, counting))
                .isEmpty();
        assertThat(counting.doubles).isZero();
    }

    /**
     * Determinism (rows 22 and 23): the letters come from {@value MicroSeedGenerator#AST_STREAM} alone, one draw per
     * antibiotic of the group panel for every screened isolate of an organism with a panel, in culture order, whatever
     * the code's fate (excluded, urine-only on another specimen, fixed or copied). Replaying that stream over the
     * generated isolates gives exactly their letters and uses exactly that many draws.
     */
    @Test
    void theLettersAreOneDrawPerPanelAntibioticFromTheirOwnStream() {
        CountingRandom ast = new CountingRandom(SeedContext.of(ANCHOR).random(MicroSeedGenerator.AST_STREAM));
        Map<UUID, List<Isolate>> byResult = DATA.isolates().stream().collect(Collectors.groupingBy(Isolate::resultId));
        long expectedDraws = 0;
        for (Result result : DATA.results()) {
            String specimen = result.attributes().path("specimen").asString();
            for (Isolate isolate : byResult.getOrDefault(result.id(), List.of())) {
                if (!isolate.screenComplete()) {
                    continue;
                }
                var panel = VOCABULARY.panelFor(isolate.organism());
                expectedDraws += panel.map(p -> p.antibiotics().size()).orElse(0);
                Map<String, String> replayed =
                        MicroSeedGenerator.letters(isolate.organism(), isolate.phenotypes(), specimen, VOCABULARY, ast);
                assertThat(replayed).isEqualTo(attributeLetters(result, isolate));
            }
        }
        assertThat(ast.doubles).isEqualTo(expectedDraws).isGreaterThan(5000);
        assertThat(ast.longs).isZero();
    }

    /** The letters do not depend on the cutoff: a cut run keeps exactly the kept isolates' letters, unchanged. */
    @Test
    void aCutoffKeepsTheKeptIsolatesLettersUnchanged() {
        Instant noon = ANCHOR.atTime(12, 0).atZone(SeedContext.ZONE).toInstant();
        MicroSeedData cut = generate(SeedContext.of(ANCHOR, noon));
        Set<UUID> keptIsolates = cut.isolates().stream().map(Isolate::id).collect(Collectors.toSet());

        assertThat(cut.susceptibilities())
                .isEqualTo(DATA.susceptibilities().stream()
                        .filter(s -> keptIsolates.contains(s.isolateId()))
                        .toList());
        assertThat(cut.susceptibilities().size())
                .isLessThan(DATA.susceptibilities().size());
    }

    /**
     * The plan: "the seed's rate table is keyed by code; a test proves it covers exactly the current panel". Every
     * organism with a panel has a base profile; every profile's codes are exactly the codes the form reports for the
     * organisms that use it (with or without one of their eligible phenotypes), apart from NOR, which copies CIP; and
     * every such organism's reported codes have a rule or a copy.
     */
    @Test
    void theRateTableCoversExactlyTheCurrentPanel() {
        Set<String> withPanel = VOCABULARY.organisms().stream()
                .map(Organism::code)
                .filter(code -> VOCABULARY.panelFor(code).isPresent())
                .collect(Collectors.toSet());
        assertThat(MicroSeedGenerator.BASE_PROFILES.keySet()).isEqualTo(withPanel);

        Map<String, Set<String>> reportedByProfile = new LinkedHashMap<>();
        for (String organism : withPanel) {
            List<List<String>> phenotypeSets = new ArrayList<>();
            phenotypeSets.add(List.of());
            MicroSeedGenerator.PHENOTYPE_ORDER.stream()
                    .filter(phenotype -> VOCABULARY.eligible(organism, phenotype))
                    .forEach(phenotype -> phenotypeSets.add(List.of(phenotype)));
            List<String> reported = VOCABULARY.panelFor(organism).orElseThrow().antibiotics().stream()
                    .filter(code -> VOCABULARY.onPanel(organism, code))
                    .toList();
            for (List<String> phenotypes : phenotypeSets) {
                String profile = MicroSeedGenerator.profile(organism, phenotypes);
                Map<String, MicroSeedGenerator.Rule> rules = MicroSeedGenerator.RATES.get(profile);
                assertThat(rules).as("%s %s", organism, phenotypes).isNotNull();
                for (String code : reported) {
                    String source = MicroSeedGenerator.SAME_AS.get(code);
                    assertThat(rules.containsKey(code) || (source != null && rules.containsKey(source)))
                            .as("%s %s %s", organism, phenotypes, code)
                            .isTrue();
                }
                reportedByProfile
                        .computeIfAbsent(profile, key -> new java.util.TreeSet<>())
                        .addAll(reported.stream()
                                .filter(code -> !MicroSeedGenerator.SAME_AS.containsKey(code))
                                .toList());
            }
        }
        assertThat(reportedByProfile.keySet()).isEqualTo(MicroSeedGenerator.RATES.keySet());
        MicroSeedGenerator.RATES.forEach((profile, rules) -> assertThat(new java.util.TreeSet<>(rules.keySet()))
                .as(profile)
                .isEqualTo(reportedByProfile.get(profile)));
        assertThat(MicroSeedGenerator.SAME_AS).isEqualTo(Map.of("NOR", "CIP"));
        assertThat(MicroSeedGenerator.NEVER_INTERMEDIATE).containsExactlyInAnyOrder("OXA", "VAN", "LNZ");
    }

    /** The draw: S below the rate, then I with a quarter of the rest, then R; never I for OXA, VAN and LNZ. */
    @Test
    void aDrawGivesSThenIForAQuarterOfTheRestThenR() {
        MicroSeedGenerator.Rule rule = MicroSeedGenerator.rate(0.60);
        assertThat(rule.letter("CIP", 0.0)).isEqualTo("S");
        assertThat(rule.letter("CIP", 0.5999)).isEqualTo("S");
        assertThat(rule.letter("CIP", 0.60)).isEqualTo("I");
        assertThat(rule.letter("CIP", 0.6999)).isEqualTo("I");
        assertThat(rule.letter("CIP", 0.70)).isEqualTo("R");
        assertThat(rule.letter("CIP", 0.9999)).isEqualTo("R");
        assertThat(rule.letter("OXA", 0.65)).isEqualTo("R");
        assertThat(rule.letter("VAN", 0.65)).isEqualTo("R");
        assertThat(rule.letter("LNZ", 0.65)).isEqualTo("R");
        assertThat(MicroSeedGenerator.S.letter("CIP", 0.9999)).isEqualTo("S");
        assertThat(MicroSeedGenerator.R.letter("CIP", 0.0)).isEqualTo("R");
    }

    // ---- helpers ----

    /** The urine-only codes of the current culture form ({@code x-urine-only}). */
    private static final List<String> URINE_ONLY = VOCABULARY.antibioticPanels().urineOnly();

    /** A random generator that counts its draws. */
    private static final class CountingRandom implements RandomGenerator {

        private final RandomGenerator delegate;
        private long doubles;
        private long longs;

        CountingRandom(RandomGenerator delegate) {
            this.delegate = delegate;
        }

        @Override
        public double nextDouble() {
            doubles++;
            return delegate.nextDouble();
        }

        @Override
        public long nextLong() {
            longs++;
            return delegate.nextLong();
        }
    }

    private static JsonNode entryOf(Result result, Isolate isolate) {
        return result.attributes().path("isolates").path(isolate.position() - 1);
    }

    /** The isolate's letters as the culture's attributes hold them, in their order. */
    private static Map<String, String> attributeLetters(Result result, Isolate isolate) {
        Map<String, String> letters = new LinkedHashMap<>();
        entryOf(result, isolate)
                .path("susceptibility")
                .properties()
                .forEach(entry -> letters.put(entry.getKey(), entry.getValue().asString()));
        return letters;
    }

    /** The culture with every isolate's {@code susceptibility} removed from its attributes. */
    private static Result withoutLetters(Result result) {
        JsonNode attributes = result.attributes().deepCopy();
        for (JsonNode entry : attributes.path("isolates")) {
            ((ObjectNode) entry).remove("susceptibility");
        }
        return new Result(
                result.id(),
                result.sampleId(),
                result.departmentId(),
                result.testDefinitionId(),
                result.formSchemaId(),
                result.testCode(),
                result.formVersion(),
                result.receivedAt(),
                result.valueNumeric(),
                result.interpretation(),
                result.flags(),
                attributes,
                result.enteredAt(),
                result.releasedAt(),
                result.day());
    }

    private static List<String> concat(List<String> list, String value) {
        List<String> copy = new ArrayList<>(list);
        copy.add(value);
        return copy;
    }

    private MicroSample sampleOf(Isolate isolate) {
        return SAMPLES.get(resultOf(isolate).sampleId());
    }

    private static Result resultOf(Isolate isolate) {
        return Objects.requireNonNull(RESULTS.get(isolate.resultId()));
    }

    private static final Map<UUID, Result> RESULTS =
            DATA.results().stream().collect(Collectors.toMap(Result::id, Function.identity()));

    /** The ESBL K. pneumoniae plants: single-isolate cultures on single-sample patients in the last 60 days at GPH. */
    private List<MicroSample> plantedWith(String phenotype, String organism) {
        Set<UUID> planted = plantedResults();
        return DATA.isolates().stream()
                .filter(i -> planted.contains(i.resultId()))
                .filter(i -> i.organism().equals(organism) && i.phenotypes().equals(List.of(phenotype)))
                .map(this::sampleOf)
                .toList();
    }

    /** The cultures of the planted stories, as the generator reports them. */
    private static Set<UUID> plantedResults() {
        return Set.copyOf(DATA.planted());
    }

    private static double entShare(Map<String, Double> organisms) {
        return organisms.entrySet().stream()
                .filter(e -> MicroSeedGenerator.ENTEROBACTERALES.contains(e.getKey()))
                .mapToDouble(Map.Entry::getValue)
                .sum();
    }

    private static LocalDate day(Instant instant) {
        return LocalDate.ofInstant(instant, SeedContext.ZONE);
    }

    private static String sha256(String text) throws Exception {
        return java.util.HexFormat.of()
                .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * One line per row (patients, samples, cultures, isolates in generation order), fields separated by {@code |},
     * nulls as {@code -}. Facilities by code, the test by code and form version (not their database ids).
     */
    static String canonical(MicroSeedData data) {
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
                        s.facilityCode(),
                        s.collectedAt(),
                        s.receivedAt(),
                        s.priority(),
                        s.day()));
        data.results()
                .forEach(r -> line(
                        text,
                        "culture",
                        r.id(),
                        r.sampleId(),
                        r.testCode(),
                        r.formVersion(),
                        r.receivedAt(),
                        r.interpretation(),
                        r.attributes(),
                        r.enteredAt(),
                        r.releasedAt(),
                        r.day()));
        data.isolates()
                .forEach(i -> line(
                        text,
                        "isolate",
                        i.id(),
                        i.resultId(),
                        i.position(),
                        i.organism(),
                        i.screenComplete(),
                        i.phenotypes()));
        return text.toString();
    }

    /** One line per susceptibility row, in generation order: id, isolate, antibiotic code, letter (S3b.13 U4a). */
    static String canonicalLetters(MicroSeedData data) {
        StringBuilder text = new StringBuilder();
        data.susceptibilities()
                .forEach(s -> line(text, "letter", s.id(), s.isolateId(), s.antibioticCode(), s.interpretation()));
        return text.toString();
    }

    private static void line(StringBuilder text, Object... fields) {
        text.append(Arrays.stream(fields)
                        .map(field -> field == null ? "-" : field.toString())
                        .collect(Collectors.joining("|")))
                .append('\n');
    }
}

package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.accessioning.AccessionNumbers;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.results.ResultFlag;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Patient;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Result;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Sample;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.random.RandomGenerator;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Generates coded patients, samples and results for the 180 days ending on the anchor (plan S1.9, synthetic-data
 * skill), in memory and without a database, so it can be tested directly. Deterministic: separate random streams per
 * department ({@code clinical/samples/<department>}), for the patients ({@code clinical/patients}), per test
 * ({@code clinical/results/<test>}) and for each table's ids ({@code clinical/ids/...}); the HIV Ag/Ab ELISA (S3.14,
 * D117) has its own streams for the choice of its samples ({@code clinical/samples/serology/hiv_elisa}) and for its
 * result ids ({@code clinical/ids/results/hiv_elisa}), so every other row is exactly as without it. The QC streams are
 * never touched, so the QC seed is unchanged.
 *
 * <ul>
 *   <li><b>Volumes</b> (S2.15, close to the volumes in the questionnaire answers, D61): Haem/Chem 50-60 samples per
 *       weekday times a day factor (Mon 1.1, Tue-Thu 1.0, Fri 0.95), Saturday 25% and Sunday 10% of the day's base;
 *       about 30 of them haematology (haemoglobin and WBC, usually together) and 25 biochemistry (glucose and/or
 *       creatinine), never both on one sample. Serology 225-300 samples per weekday, Saturday 20%, Sunday 5%; every
 *       Serology panel averages {@value #SEROLOGY_TESTS_PER_SAMPLE} tests per sample, which gives about 300-400 tests
 *       per weekday. The share of Serology samples with a dengue IgM test follows the dengue season
 *       ({@link #dengueShare}: about 3% outside it, rising to about 15% at the June peak), so dengue IgM volume rises
 *       with the season while the department's totals stay in their bands. HIV Ag/Ab ELISA (S3.14, D117): 1 to 3
 *       results each working day (Monday to Friday, so 5 to 15 a week, the questionnaire's volume), none at weekends,
 *       each on a different Serology sample of that day whose panel has no HIV rapid test (so no sample carries two
 *       independently drawn HIV results); the sample keeps its one panel test. Public holidays are ignored (known
 *       simplification).
 *   <li><b>Times</b> (Guyana): received weekdays 07:30-15:00, weekends 08:00-12:00, more in the morning; collected
 *       0-6 h before. 10% urgent. Turnaround log-normal per sample (Haem/Chem routine median 4 h, P90 ~10 h, urgent
 *       median 1 h with ~5% over 4 h; Serology routine median 24 h, P90 ~60 h, urgent median 6 h, an assumption),
 *       plus 0-15 minutes per result. Entry is release (D8). A result is unreleased if its release would fall after
 *       the anchor day, and ~2% of the last three days' results are unreleased anyway; an unreleased result was
 *       entered 15-90 minutes after receipt.
 *   <li><b>Cutoff</b> ({@link SeedContext#cutoff()}, plan S2.14): after everything above is generated, only the rows
 *       at or before the cutoff are kept, whole and unchanged (see {@link #keptAt}), so a run on the anchor day itself
 *       writes nothing later than the time it runs.
 *   <li><b>Patients</b>: coded {@code P-XXXXXX}, sex, age band and region by the skill's weights; about 30% have more
 *       than one sample (a sample reuses an earlier patient with probability {@value #REUSE}), across departments too,
 *       always with the same sex, age band and region (one patient row).
 *   <li><b>Accession numbers</b> ({@link AccessionNumbers}): per Guyana day of receipt, lab-wide, in order of receipt,
 *       from {@value #ACCESSION_SEQUENCE_START}. {@link ClinicalSeed} then raises each seeded day's
 *       {@code accession_counter} to at least that day's highest seeded number (S2.14), so a live registration on a
 *       seeded day continues after the seeded numbers (generation still skips any taken number).
 *   <li><b>Results</b>: the attributes of each test's current form (department-config skill), the typed columns
 *       copied from the form's value and interpretation fields as result entry does, and the flags from
 *       {@link ResultFlag#of} (S1.8's computation) with the form's ranges and the patient's sex. Numeric values follow
 *       the skill's distributions, rounded to the display decimals and clamped to the schema's plausible range
 *       ({@link #PLAUSIBLE}). Dengue IgM positivity follows a seasonal curve (peaks mid-June ~30% and mid-December
 *       ~18%, base 6%; positive or negative with its OD, never equivocal: an equivocal reading is repeated and not
 *       reported, D60); HIV rapid ~1.5% positive; RPR ~3% reactive with a titre (integer denominator). HIV Ag/Ab
 *       ELISA ({@link #hivElisa}): about 10% positive ({@link #HIV_ELISA_POSITIVE_SHARE}), flat; OD negatives 0.030-0.180,
 *       positives log-normal around 2.0 (0.600-3.900), never equivocal on any seeded plate; kit lot
 *       {@value #HIV_ELISA_KIT_LOT}, the seeded QC lot; no comment. Illustrative (D12, D117): the volume follows the
 *       questionnaire's 5 to 15 a week; the 10% positive share, the OD distributions and the choice of samples are
 *       invented. Its results are not linked to a plate run: release follows the sample's turnaround as for every
 *       test, so some are released at a weekend or near the planted invalid ELISA runs (illustrative simplification).
 *   <li><b>Retired tests</b> (S2.15: Dengue NS1, HIV screen) are never seeded: a retired form here stops the seed.
 * </ul>
 */
final class ClinicalSeedGenerator {

    /** First sequence number of the seed's accession numbers each day ({@code NPHRL-YYMMDD-5001}). */
    static final int ACCESSION_SEQUENCE_START = 5001;

    /** Probability that a sample belongs to an earlier patient (gives ~30% of patients with several samples). */
    static final double REUSE = 0.27;

    static final double URGENT_SHARE = 0.10;

    /**
     * Haem/Chem's day factors, Monday to Friday, and its weekend shares of the day's base; the Microbiology seed uses
     * the same ones (S3b.8). Never modified.
     */
    static final double[] HAEM_CHEM_WEEKDAY_FACTORS = {1.1, 1.0, 1.0, 1.0, 0.95};

    static final double HAEM_CHEM_SATURDAY = 0.25;
    static final double HAEM_CHEM_SUNDAY = 0.10;

    /** Mean tests per Serology sample, the same for every panel mix (S2.15: 225-300 samples give 300-400 tests). */
    static final String SEROLOGY_TESTS_PER_SAMPLE = "1.33";

    /** Share of Serology samples with a dengue IgM test outside the dengue season (S2.15). */
    static final double DENGUE_SHARE_BASE = 0.03;

    /** Extra share at the height of the June season (half of it at the December one). */
    static final double DENGUE_SHARE_SEASON = 0.12;

    /** Share of the last three days' results that are still unreleased regardless of turnaround. */
    static final double UNRELEASED_SHARE = 0.02;

    static final int UNRELEASED_FROM_DAY = SeedContext.DAYS - 3;

    static final String CRITICAL_COMMENT = "Critical value confirmed by repeat analysis.";
    static final String REACTIVE_COMMENT = "Referred for confirmatory testing.";

    /** Every comment the generator writes (fixed technical text, never identifiers). */
    static final List<String> COMMENTS = List.of(CRITICAL_COMMENT, REACTIVE_COMMENT);

    /** The HIV Ag/Ab ELISA's test code (S3.14, D117). */
    static final String HIV_ELISA = "hiv_elisa";

    /** HIV Ag/Ab ELISA results per working day: 1 to this many (S3.14: 5 to 15 a Monday-to-Friday week). */
    static final int HIV_ELISA_MAX_PER_WORKING_DAY = 3;

    /** Share of HIV Ag/Ab ELISA results that are positive, flat. Invented and illustrative (D12, D117). */
    static final double HIV_ELISA_POSITIVE_SHARE = 0.10;

    /**
     * The kit lot of every seeded HIV Ag/Ab ELISA result: the lot of the seeded QC's four limit controls
     * ({@code serology.json}, S3.13 U4a4b), so a result's kit lot is its plate's control lot.
     */
    static final String HIV_ELISA_KIT_LOT = "HIVE-2611";

    /** A schema's plausible measurement range ({@code minimum}, {@code maximum}). */
    record Bounds(BigDecimal min, BigDecimal max) {}

    /**
     * The value field's plausible range of each numeric form ({@code minimum}/{@code maximum} of the current schema);
     * {@code ClinicalSeedGeneratorTest} checks it against the schema files and every value is validated against the
     * schema before it is written.
     */
    static final Map<String, Bounds> PLAUSIBLE = Map.of(
            "haemoglobin", bounds("1.0", "25.0"),
            "wbc", bounds("0.0", "500.0"),
            "glucose", bounds("0.5", "60.0"),
            "creatinine", bounds("0.10", "35.00"));

    static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";

    static final String[] AGE_BANDS = {"0-4", "5-14", "15-24", "25-34", "35-44", "45-54", "55-64", "65+"};
    static final double[] AGE_WEIGHTS = {0.08, 0.10, 0.16, 0.20, 0.16, 0.12, 0.10, 0.08};
    static final double[] REGION_WEIGHTS = {0.03, 0.06, 0.12, 0.45, 0.07, 0.12, 0.04, 0.02, 0.04, 0.05};
    static final double FEMALE_SHARE = 0.55;

    private static final LocalTime WEEKDAY_FROM = LocalTime.of(7, 30);
    private static final long WEEKDAY_WINDOW_SECONDS = Duration.ofMinutes(450).toSeconds();
    private static final LocalTime WEEKEND_FROM = LocalTime.of(8, 0);
    private static final long WEEKEND_WINDOW_SECONDS = Duration.ofHours(4).toSeconds();
    /** Receipt offsets are window × u^this: more samples early in the day. */
    private static final double MORNING_SKEW = 1.8;

    private static final long MAX_COLLECTION_DELAY_SECONDS = Duration.ofHours(6).toSeconds();
    private static final long MIN_TURNAROUND_SECONDS = Duration.ofMinutes(10).toSeconds();
    private static final int RESULT_JITTER_SECONDS =
            (int) Duration.ofMinutes(15).toSeconds();

    private static final JsonMapper WRITER = JsonMapper.builder().build();
    private static final JsonMapper EXACT = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private record Volume(double low, double high, double[] weekdayFactors, double saturday, double sunday) {}

    private record Panel(double weight, List<String> tests) {}

    private record Turnaround(double medianHours, double sigma) {}

    /**
     * @param panels the panels of a sample, by weight
     * @param seasonalPanels the dengue panels (Serology only, else empty): a sample uses them with probability
     *     {@link #dengueShare} of its day, otherwise {@code panels}
     */
    private record Department(
            UUID id,
            String code,
            List<String> tests,
            Volume volume,
            List<Panel> panels,
            List<Panel> seasonalPanels,
            Turnaround routine,
            Turnaround urgent) {}

    private static final Department HAEM_CHEM = new Department(
            SeededDepartments.HAEM_CHEM_ID,
            SeededDepartments.HAEM_CHEM_CODE,
            List.of("haemoglobin", "wbc", "glucose", "creatinine"),
            new Volume(50, 60, HAEM_CHEM_WEEKDAY_FACTORS, HAEM_CHEM_SATURDAY, HAEM_CHEM_SUNDAY),
            // Haematology 54.5% (about 30 of 55 samples), biochemistry 45.5% (about 25): separate samples.
            List.of(
                    new Panel(0.480, List.of("haemoglobin", "wbc")),
                    new Panel(0.040, List.of("haemoglobin")),
                    new Panel(0.025, List.of("wbc")),
                    new Panel(0.180, List.of("glucose")),
                    new Panel(0.100, List.of("creatinine")),
                    new Panel(0.175, List.of("glucose", "creatinine"))),
            List.of(),
            // P90/median = 2.5 → sigma = ln 2.5 / 1.2816; urgent: P95 = 4 h → sigma = ln 4 / 1.645.
            new Turnaround(4, 0.715),
            new Turnaround(1, 0.843));

    private static final Department SEROLOGY = new Department(
            SeededDepartments.SEROLOGY_ID,
            SeededDepartments.SEROLOGY_CODE,
            // The HIV Ag/Ab ELISA is in no panel: it is added to chosen samples from its own stream (S3.14).
            List.of("dengue_igm", HIV_ELISA, "hiv_rapid", "syphilis_rpr"),
            new Volume(225, 300, new double[] {1, 1, 1, 1, 1}, 0.20, 0.05),
            // 0.50 × 1 + 0.17 × 1 + 0.33 × 2 = 1.33 tests per sample.
            List.of(
                    new Panel(0.50, List.of("hiv_rapid")),
                    new Panel(0.17, List.of("syphilis_rpr")),
                    new Panel(0.33, List.of("hiv_rapid", "syphilis_rpr"))),
            // 0.67 × 1 + 0.33 × 2 = 1.33 tests per sample.
            List.of(new Panel(0.67, List.of("dengue_igm")), new Panel(0.33, List.of("dengue_igm", "hiv_rapid"))),
            new Turnaround(24, 0.715),
            new Turnaround(6, 0.715));

    private static final List<Department> DEPARTMENTS = List.of(HAEM_CHEM, SEROLOGY);

    /** A sample before patients and accession numbers are assigned. */
    private record Draft(
            Department department,
            int day,
            Instant receivedAt,
            Instant collectedAt,
            boolean urgent,
            long turnaroundSeconds,
            List<String> tests) {}

    /**
     * @param forms {@code <department code>/<test code>} → the test's current form ({@code ResultForms.currentForm});
     *     all eight demo tests are required (others, such as retired tests, are ignored)
     * @throws IllegalStateException if a test is missing or retired, or its form does not have the fields the
     *     generator writes
     */
    ClinicalSeedData generate(Map<String, ResultForm> forms, SeedContext context) {
        return generate(forms, Set.of(), context);
    }

    /**
     * As {@link #generate(Map, SeedContext)}, never drawing one of {@code takenCodes} for a new patient (S3b.8
     * review: the patient codes already in the database). A taken code is drawn again from the same stream, so with
     * no collision the rows are exactly those without taken codes.
     */
    ClinicalSeedData generate(Map<String, ResultForm> forms, Set<String> takenCodes, SeedContext context) {
        return generate(forms, takenCodes, context, ReleasePlan.NONE);
    }

    /**
     * Where each result's release time comes from (plan S2.16, for tests): the release its turnaround gives and whether
     * it was among the ~2% held back. Told about every generated result after its random draws, so it never changes a
     * row; nothing of it is stored.
     */
    @FunctionalInterface
    interface ReleasePlan {

        ReleasePlan NONE = (resultId, release, heldBack) -> {};

        /**
         * @param release the release time the result's turnaround gives (kept only if it falls on or before the anchor
         *     day and the result is not held back)
         * @param heldBack whether the result drew the ~{@value #UNRELEASED_SHARE} hold-back (which applies only in the
         *     last three days)
         */
        void record(UUID resultId, Instant release, boolean heldBack);
    }

    /** As {@link #generate(Map, Set, SeedContext)}, telling {@code plan} where each release time comes from. */
    ClinicalSeedData generate(
            Map<String, ResultForm> forms, Set<String> takenCodes, SeedContext context, ReleasePlan plan) {
        Map<String, ResultForm> byTest = checkedForms(forms);
        List<Draft> drafts = new ArrayList<>();
        for (Department department : DEPARTMENTS) {
            RandomGenerator random = context.random("clinical/samples/" + department.code());
            for (int day = 0; day < SeedContext.DAYS; day++) {
                long count = dailyCount(department.volume(), context.date(day).getDayOfWeek(), random);
                for (long i = 0; i < count; i++) {
                    drafts.add(draft(department, day, context, random));
                }
            }
        }
        // Stable: equal times keep department order.
        drafts.sort(Comparator.comparing(Draft::receivedAt));
        Set<Integer> withElisa = hivElisaSamples(drafts, context);

        RandomGenerator patientRandom = context.random("clinical/patients");
        SeedIds patientIds = new SeedIds(context.random("clinical/ids/patients"));
        SeedIds sampleIds = new SeedIds(context.random("clinical/ids/samples"));
        SeedIds resultIds = new SeedIds(context.random("clinical/ids/results"));
        SeedIds elisaIds = new SeedIds(context.random("clinical/ids/results/" + HIV_ELISA));
        ResultForm elisaForm = byTest.get(SEROLOGY.code() + "/" + HIV_ELISA);
        Map<String, RandomGenerator> resultRandom = new HashMap<>();
        Instant end = context.end();

        List<Patient> patients = new ArrayList<>();
        Set<String> codes = new HashSet<>(takenCodes);
        List<Sample> samples = new ArrayList<>();
        List<Result> results = new ArrayList<>();
        Map<LocalDate, Integer> nextSequence = new HashMap<>();
        for (int position = 0; position < drafts.size(); position++) {
            Draft draft = drafts.get(position);
            Patient patient;
            if (!patients.isEmpty() && patientRandom.nextDouble() < REUSE) {
                patient = patients.get(patientRandom.nextInt(patients.size()));
            } else {
                patient = newPatient(patientRandom, codes, patientIds, draft.receivedAt());
                patients.add(patient);
            }
            LocalDate receivedDay = AccessionNumbers.guyanaDay(draft.receivedAt());
            int sequence = nextSequence.merge(receivedDay, ACCESSION_SEQUENCE_START, (old, ignored) -> old + 1);
            if (sequence > AccessionNumbers.MAX_SEQUENCE) {
                throw new IllegalStateException("Too many seeded samples on one day for the seed's accession range.");
            }
            Sample sample = new Sample(
                    sampleIds.next(draft.receivedAt()),
                    AccessionNumbers.format(receivedDay, sequence),
                    patient.id(),
                    draft.department().id(),
                    draft.collectedAt(),
                    draft.receivedAt(),
                    draft.urgent() ? "URGENT" : "ROUTINE",
                    draft.day());
            samples.add(sample);
            for (String test : draft.tests()) {
                RandomGenerator random =
                        resultRandom.computeIfAbsent(test, code -> context.random("clinical/results/" + code));
                ResultForm form = byTest.get(draft.department().code() + "/" + test);
                results.add(result(draft, sample, patient, form, context, random, resultIds, end, plan));
            }
            if (withElisa.contains(position)) {
                // After the sample's panel results, from the ELISA's own value and id streams (S3.14).
                RandomGenerator random =
                        resultRandom.computeIfAbsent(HIV_ELISA, code -> context.random("clinical/results/" + code));
                results.add(result(draft, sample, patient, elisaForm, context, random, elisaIds, end, plan));
            }
        }
        return keptAt(context.cutoff(), patients, samples, results);
    }

    /**
     * The positions in {@code drafts} (sorted by receipt) of the Serology samples that get an HIV Ag/Ab ELISA (S3.14,
     * D117), drawn from the stream {@code clinical/samples/serology/hiv_elisa} only: on each working day, in day order,
     * {@code k} = 1 to {@value #HIV_ELISA_MAX_PER_WORKING_DAY} distinct samples among that day's Serology drafts whose
     * panel has no HIV rapid test, by a partial Fisher-Yates shuffle of their positions. No ELISA at weekends.
     *
     * @throws IllegalStateException if a working day has fewer than {@code k} such samples (more than six standard
     *     deviations from the expected number of about 40)
     */
    private static Set<Integer> hivElisaSamples(List<Draft> drafts, SeedContext context) {
        Map<Integer, List<Integer>> candidates = new HashMap<>();
        for (int position = 0; position < drafts.size(); position++) {
            Draft draft = drafts.get(position);
            if (draft.department() == SEROLOGY && !draft.tests().contains("hiv_rapid")) {
                candidates
                        .computeIfAbsent(draft.day(), day -> new ArrayList<>())
                        .add(position);
            }
        }
        RandomGenerator random = context.random("clinical/samples/" + SEROLOGY.code() + "/" + HIV_ELISA);
        Set<Integer> chosen = new HashSet<>();
        for (int day = 0; day < SeedContext.DAYS; day++) {
            if (!context.isWorkingDay(day)) {
                continue;
            }
            int k = 1 + random.nextInt(HIV_ELISA_MAX_PER_WORKING_DAY);
            List<Integer> positions = new ArrayList<>(candidates.getOrDefault(day, List.of()));
            if (positions.size() < k) {
                throw new IllegalStateException(
                        "Too few Serology samples without an HIV rapid test on a working day for the seeded HIV"
                                + " Ag/Ab ELISA results.");
            }
            for (int i = 0; i < k; i++) {
                int j = i + random.nextInt(positions.size() - i);
                Integer picked = positions.get(j);
                positions.set(j, positions.get(i));
                positions.set(i, picked);
                chosen.add(picked);
            }
        }
        return chosen;
    }

    /**
     * The rows of a run whose "now" is {@code cutoff} (plan S2.14), selected after every row was generated, so the
     * values, ids and random draws are those of the whole 180 days and no row is ever changed: a sample collected and
     * received at or before the cutoff; a result of a kept sample entered at or before it (a released result was
     * entered on release, so its release is too); a patient with a kept sample (its {@code created_at} is its first
     * sample's receipt). Order is kept.
     */
    private static ClinicalSeedData keptAt(
            Instant cutoff, List<Patient> patients, List<Sample> samples, List<Result> results) {
        List<Sample> keptSamples = samples.stream()
                .filter(s -> !s.collectedAt().isAfter(cutoff) && !s.receivedAt().isAfter(cutoff))
                .toList();
        Set<UUID> sampleIds = new HashSet<>();
        Set<UUID> patientIds = new HashSet<>();
        keptSamples.forEach(s -> {
            sampleIds.add(s.id());
            patientIds.add(s.patientId());
        });
        List<Result> keptResults = results.stream()
                .filter(r -> sampleIds.contains(r.sampleId()) && !r.enteredAt().isAfter(cutoff))
                .toList();
        List<Patient> keptPatients =
                patients.stream().filter(p -> patientIds.contains(p.id())).toList();
        return new ClinicalSeedData(keptPatients, keptSamples, keptResults);
    }

    // ---- forms ----

    private static Map<String, ResultForm> checkedForms(Map<String, ResultForm> forms) {
        Map<String, ResultForm> checked = new LinkedHashMap<>();
        for (Department department : DEPARTMENTS) {
            for (String test : department.tests()) {
                String key = department.code() + "/" + test;
                ResultForm form = forms.get(key);
                if (form == null) {
                    throw new IllegalStateException("The configuration has no current result form for " + key + ".");
                }
                if (form.retired()) {
                    throw new IllegalStateException(
                            "The seed names a retired test, which takes no new results: " + key + ".");
                }
                boolean numeric = department == HAEM_CHEM;
                boolean matches = numeric
                        ? form.numeric() && "value".equals(form.valueField()) && form.displayDecimals() != null
                        : !form.numeric() && "result".equals(form.interpretationField());
                if (!matches || !form.testCode().equals(test)) {
                    throw new IllegalStateException(
                            "The current result form of " + key + " does not have the fields the seed writes.");
                }
                checked.put(key, form);
            }
        }
        return checked;
    }

    // ---- samples ----

    private static long dailyCount(Volume volume, DayOfWeek dayOfWeek, RandomGenerator random) {
        double base = random.nextDouble(volume.low(), volume.high());
        double factor = switch (dayOfWeek) {
            case SATURDAY -> volume.saturday();
            case SUNDAY -> volume.sunday();
            default -> volume.weekdayFactors()[dayOfWeek.getValue() - 1];
        };
        return Math.round(base * factor);
    }

    private static Draft draft(Department department, int day, SeedContext context, RandomGenerator random) {
        LocalDate date = context.date(day);
        boolean weekend = date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
        LocalTime from = weekend ? WEEKEND_FROM : WEEKDAY_FROM;
        long window = weekend ? WEEKEND_WINDOW_SECONDS : WEEKDAY_WINDOW_SECONDS;
        long offset = (long) (window * Math.pow(random.nextDouble(), MORNING_SKEW));
        Instant received =
                date.atTime(from).atZone(SeedContext.ZONE).toInstant().plusSeconds(offset);
        Instant collected = received.minusSeconds(random.nextLong(MAX_COLLECTION_DELAY_SECONDS + 1));
        boolean urgent = random.nextDouble() < URGENT_SHARE;
        Turnaround turnaround = urgent ? department.urgent() : department.routine();
        long seconds = Math.max(
                MIN_TURNAROUND_SECONDS,
                Math.round(
                        Math.exp(random.nextGaussian(Math.log(turnaround.medianHours() * 3600), turnaround.sigma()))));
        List<Panel> panels = !department.seasonalPanels().isEmpty() && random.nextDouble() < dengueShare(date)
                ? department.seasonalPanels()
                : department.panels();
        List<String> tests = pickPanel(panels, random).tests();
        return new Draft(department, day, received, collected, urgent, seconds, tests);
    }

    private static Panel pickPanel(List<Panel> panels, RandomGenerator random) {
        double u = random.nextDouble();
        double cumulative = 0;
        for (Panel panel : panels) {
            cumulative += panel.weight();
            if (u < cumulative) {
                return panel;
            }
        }
        return panels.getLast();
    }

    // ---- patients ----

    private static Patient newPatient(RandomGenerator random, Set<String> codes, SeedIds ids, Instant createdAt) {
        String code;
        do {
            StringBuilder text = new StringBuilder("P-");
            for (int i = 0; i < 6; i++) {
                text.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
            }
            code = text.toString();
        } while (!codes.add(code));
        String sex = random.nextDouble() < FEMALE_SHARE ? "F" : "M";
        String ageBand = AGE_BANDS[weighted(AGE_WEIGHTS, random)];
        int region = weighted(REGION_WEIGHTS, random) + 1;
        return new Patient(ids.next(createdAt), code, sex, ageBand, region, createdAt);
    }

    static int weighted(double[] weights, RandomGenerator random) {
        double u = random.nextDouble();
        double cumulative = 0;
        for (int i = 0; i < weights.length; i++) {
            cumulative += weights[i];
            if (u < cumulative) {
                return i;
            }
        }
        return weights.length - 1;
    }

    // ---- results ----

    private static Result result(
            Draft draft,
            Sample sample,
            Patient patient,
            ResultForm form,
            SeedContext context,
            RandomGenerator random,
            SeedIds ids,
            Instant end,
            ReleasePlan plan) {
        ObjectNode attributes = switch (form.testCode()) {
            case "dengue_igm" -> dengueIgm(random, context, draft.day());
            case HIV_ELISA -> hivElisa(random);
            case "hiv_rapid" -> hivRapid(random, context, draft.day());
            case "syphilis_rpr" -> syphilisRpr(random, context, draft.day());
            default -> numeric(form, patient.sex(), random);
        };
        // Read back with exact decimals, exactly as the jsonb column returns it.
        JsonNode stored = EXACT.readTree(WRITER.writeValueAsString(attributes));
        BigDecimal numeric = form.valueField() == null
                ? null
                : stored.optional(form.valueField())
                        .filter(JsonNode::isNumber)
                        .map(JsonNode::decimalValue)
                        .orElse(null);
        String interpretation = form.interpretationField() == null
                ? null
                : stored.optional(form.interpretationField())
                        .filter(JsonNode::isString)
                        .map(JsonNode::stringValue)
                        .orElse(null);
        List<ResultFlag> flags = ResultFlag.of(numeric, form.ranges(), patient.sex())
                .map(List::of)
                .orElse(List.of());

        Instant release =
                draft.receivedAt().plusSeconds(draft.turnaroundSeconds() + random.nextInt(RESULT_JITTER_SECONDS + 1));
        boolean heldBack = random.nextDouble() < UNRELEASED_SHARE;
        Instant earlyEntry = draft.receivedAt().plus(15 + random.nextInt(76), ChronoUnit.MINUTES);
        boolean unreleased = !release.isBefore(end) || (draft.day() >= UNRELEASED_FROM_DAY && heldBack);
        Instant entered = unreleased ? earlyEntry : release;
        Result result = new Result(
                ids.next(entered),
                sample.id(),
                sample.departmentId(),
                form.testDefinitionId(),
                form.formSchemaId(),
                form.testCode(),
                form.version(),
                sample.receivedAt(),
                numeric,
                interpretation,
                flags,
                stored,
                entered,
                unreleased ? null : release,
                draft.day());
        plan.record(result.id(), release, heldBack);
        return result;
    }

    private static ObjectNode numeric(ResultForm form, String sex, RandomGenerator random) {
        double value = switch (form.testCode()) {
            case "haemoglobin" ->
                random.nextDouble() < 0.01
                        ? random.nextDouble(4.0, 6.9)
                        : "F".equals(sex) ? random.nextGaussian(12.9, 1.4) : random.nextGaussian(14.6, 1.5);
            case "wbc" ->
                random.nextDouble() < 0.005
                        ? random.nextDouble(30.5, 80.0)
                        : Math.exp(random.nextGaussian(Math.log(6.8), 0.342));
            case "glucose" -> glucose(random);
            case "creatinine" -> creatinine(sex, random);
            default -> throw new IllegalStateException("No value generator for " + form.testCode() + ".");
        };
        Bounds bounds = PLAUSIBLE.get(form.testCode());
        BigDecimal rounded = BigDecimal.valueOf(value).setScale(form.displayDecimals(), RoundingMode.HALF_UP);
        BigDecimal clamped =
                rounded.max(bounds.min()).min(bounds.max()).setScale(form.displayDecimals(), RoundingMode.HALF_UP);
        ObjectNode attributes = JsonNodeFactory.instance.objectNode();
        attributes.put("value", clamped);
        boolean critical = ResultFlag.of(clamped, form.ranges(), sex)
                .filter(flag -> flag == ResultFlag.CRITICAL_LOW || flag == ResultFlag.CRITICAL_HIGH)
                .isPresent();
        if (critical) {
            attributes.put("comment", CRITICAL_COMMENT);
        }
        return attributes;
    }

    /**
     * Creatinine in mg/dL (S3.13 U1; reference 0.70-1.50 as printed on NPHRL's chemistry report, critical above 5.66):
     * 0.5% critical, 6% elevated, otherwise log-normal by sex (about 2% low in all). Exactly one {@code nextDouble}
     * and one {@code nextGaussian} per value, as before the unit changed, so every other draw stays aligned.
     */
    private static double creatinine(String sex, RandomGenerator random) {
        double u = random.nextDouble();
        if (u < 0.005) {
            return Math.max(5.70, Math.exp(random.nextGaussian(Math.log(7.9), 0.3)));
        }
        if (u < 0.065) {
            return Math.min(5.60, Math.exp(random.nextGaussian(Math.log(2.2), 0.2)));
        }
        return "F".equals(sex)
                ? Math.exp(random.nextGaussian(Math.log(0.88), 0.13))
                : Math.exp(random.nextGaussian(Math.log(1.02), 0.14));
    }

    /** N(5.4, 1.1), 12% from N(9.5, 2.5), and a few critical lows (0.5% below 2.5 in all). */
    private static double glucose(RandomGenerator random) {
        double u = random.nextDouble();
        if (u < 0.0015) {
            return Math.min(2.4, random.nextGaussian(2.0, 0.25));
        }
        return u < 0.1215 ? random.nextGaussian(9.5, 2.5) : random.nextGaussian(5.4, 1.1);
    }

    /**
     * A dengue IgM ELISA (D60): positive or negative with the seasonal positivity, and the OD the reader gave
     * (negatives 0.040-0.290, positives log-normal around 1.2, at most 3.900; the illustrative cut-off lies between,
     * where an equivocal reading would be repeated and is never reported).
     */
    private static ObjectNode dengueIgm(RandomGenerator random, SeedContext context, int day) {
        boolean positive = random.nextDouble() < denguePositivity(context.date(day));
        double od = positive
                ? Math.min(3.9, Math.max(0.42, Math.exp(random.nextGaussian(Math.log(1.2), 0.45))))
                : random.nextDouble(0.04, 0.29);
        ObjectNode attributes = JsonNodeFactory.instance.objectNode();
        attributes.put("result", positive ? "POSITIVE" : "NEGATIVE");
        attributes.put("od_value", BigDecimal.valueOf(od).setScale(3, RoundingMode.HALF_UP));
        attributes.put("kit_lot", "DIGM-" + lot(context, day));
        return attributes;
    }

    /**
     * Seasonal dengue IgM positivity on {@code date}: base 6%, a rainy-season peak of ~30% around 15 June and a second
     * peak of ~18% around 15 December, each with a standard deviation of three weeks.
     */
    static double denguePositivity(LocalDate date) {
        return 0.06 + 0.24 * peak(date, 6) + 0.12 * peak(date, 12);
    }

    /**
     * The share of Serology samples with a dengue IgM test on {@code date} (S2.15): {@value #DENGUE_SHARE_BASE} outside
     * the season, rising with the same two peaks as positivity (+{@value #DENGUE_SHARE_SEASON} at the June peak, half
     * that at the December one), so dengue IgM volume rises with the season.
     */
    static double dengueShare(LocalDate date) {
        return DENGUE_SHARE_BASE + DENGUE_SHARE_SEASON * (peak(date, 6) + 0.5 * peak(date, 12));
    }

    private static double peak(LocalDate date, int month) {
        long distance = Long.MAX_VALUE;
        for (int year = date.getYear() - 1; year <= date.getYear() + 1; year++) {
            distance = Math.min(distance, Math.abs(ChronoUnit.DAYS.between(LocalDate.of(year, month, 15), date)));
        }
        double sd = 21;
        return Math.exp(-(distance * distance) / (2 * sd * sd));
    }

    /**
     * An HIV Ag/Ab ELISA (S3.14, D117; illustrative): positive with the invented flat share
     * {@link #HIV_ELISA_POSITIVE_SHARE}, else negative, and the OD the reader gave, rounded to 3 decimals: negatives
     * U(0.030, 0.180), positives log-normal around 2.0 kept within 0.600-3.900. Two value draws per result. Never
     * equivocal on any seeded plate: the kit's cut-off (negative-control mean plus 0.200, D107) lies between 0.230 and
     * 0.363 on the seeded plates, so a negative's OD/CO is at most 0.78 and a positive's at least 1.65 (D60: an
     * equivocal reading is repeated and never reported). Kit lot {@value #HIV_ELISA_KIT_LOT}; no comment.
     */
    static ObjectNode hivElisa(RandomGenerator random) {
        boolean positive = random.nextDouble() < HIV_ELISA_POSITIVE_SHARE;
        double od = positive
                ? Math.min(3.900, Math.max(0.600, Math.exp(random.nextGaussian(Math.log(2.0), 0.35))))
                : random.nextDouble(0.030, 0.180);
        ObjectNode attributes = JsonNodeFactory.instance.objectNode();
        attributes.put("result", positive ? "POSITIVE" : "NEGATIVE");
        attributes.put("od_value", BigDecimal.valueOf(od).setScale(3, RoundingMode.HALF_UP));
        attributes.put("kit_lot", HIV_ELISA_KIT_LOT);
        return attributes;
    }

    /** An HIV rapid test (D61): ~1.5% positive, flat; a positive one is referred for confirmation. */
    private static ObjectNode hivRapid(RandomGenerator random, SeedContext context, int day) {
        boolean positive = random.nextDouble() < 0.015;
        ObjectNode attributes = JsonNodeFactory.instance.objectNode();
        attributes.put("result", positive ? "POSITIVE" : "NEGATIVE");
        attributes.put("kit_lot", "HIVR-" + lot(context, day));
        if (positive) {
            attributes.put("comment", REACTIVE_COMMENT);
        }
        return attributes;
    }

    private static final int[] TITRES = {1, 2, 4, 8, 16, 32, 64};
    private static final double[] TITRE_WEIGHTS = {0.30, 0.25, 0.20, 0.12, 0.07, 0.04, 0.02};

    private static ObjectNode syphilisRpr(RandomGenerator random, SeedContext context, int day) {
        boolean reactive = random.nextDouble() < 0.03;
        ObjectNode attributes = JsonNodeFactory.instance.objectNode();
        attributes.put("result", reactive ? "REACTIVE" : "NON_REACTIVE");
        if (reactive) {
            attributes.put("titre", TITRES[weighted(TITRE_WEIGHTS, random)]);
        }
        attributes.put("kit_lot", "RPR-" + lot(context, day));
        if (reactive) {
            attributes.put("comment", REACTIVE_COMMENT);
        }
        return attributes;
    }

    /** Kit lots change every 60 days; named after the month the lot came into use, e.g. {@code 2605}. */
    private static String lot(SeedContext context, int day) {
        LocalDate first = context.date((day / 60) * 60);
        return "%02d%02d".formatted(first.getYear() % 100, first.getMonthValue());
    }

    private static Bounds bounds(String min, String max) {
        return new Bounds(new BigDecimal(min), new BigDecimal(max));
    }
}

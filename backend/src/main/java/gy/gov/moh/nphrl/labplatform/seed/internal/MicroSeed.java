package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.accessioning.AccessionNumbers;
import gy.gov.moh.nphrl.labplatform.config.Facilities;
import gy.gov.moh.nphrl.labplatform.config.Facilities.Facility;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies.Vocabulary;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Result;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.MicroSample;
import gy.gov.moh.nphrl.labplatform.seed.internal.SeedJdbc.SeedTable;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Seeds the Microbiology registrations and cultures (plan S3b.8) with {@link MicroSeedGenerator}: coded patients,
 * samples with their facility, culture results and their isolates; from S3b.13 the isolates' susceptibility letters,
 * drawn on the panels of the current culture form version's vocabulary ({@link IsolateVocabularies}), in the cultures'
 * attributes and as {@code result_isolate_susceptibility} rows after the isolates, as result entry writes both. Seeded
 * already as soon as any synthetic Microbiology sample, result, isolate or susceptibility result exists.
 *
 * <p>Runs after the clinical seed ({@link ClinicalSeed#ORDER}), so the patient codes it must not reuse are in the
 * database, and before QC; reset after QC (which deletes the alerts that may point at results) and before the clinical
 * reset. Before writing, every culture's attributes are validated against the culture form with the strict validator
 * of result entry; if any fails, nothing is written. Each seeded day's accession counter is raised to at least the
 * day's highest seeded Microbiology number (S2.14). Its planted stories sit at the made-up facilities (D66), which
 * {@link MadeUpFacilitiesSeed} creates before it and deletes after every component's reset. The reset deletes only
 * Microbiology rows (susceptibility results, isolates, result components, results, samples), then those of its patients
 * left without a sample.
 */
@Component
@SeedEnabled
@Order(MicroSeed.ORDER)
class MicroSeed implements SeedComponent {

    /** After the clinical data ({@link ClinicalSeed#ORDER}), before QC ({@link QcSeed#ORDER}). */
    static final int ORDER = 150;

    static final String INVALID_ATTRIBUTES =
            "A generated culture does not match its result form, so the synthetic seed writes nothing.";

    private static final List<UUID> MICRO = List.of(SeededDepartments.MICRO_ID);

    /** The report's (and log line's) name for the isolates' susceptibility results (S3b.13). */
    static final String LETTERS = "susceptibility results";

    private final ResultForms forms;
    private final IsolateVocabularies vocabularies;
    private final Facilities facilities;
    private final SeedJdbc jdbc;
    private final MicroSeedGenerator generator = new MicroSeedGenerator();

    MicroSeed(ResultForms forms, IsolateVocabularies vocabularies, Facilities facilities, SeedJdbc jdbc) {
        this.forms = forms;
        this.vocabularies = vocabularies;
        this.facilities = facilities;
        this.jdbc = jdbc;
    }

    @Override
    public String name() {
        return "micro";
    }

    @Override
    public Map<String, Long> counts() {
        Map<String, Long> counts = counts(
                jdbc.countPatientsWithSamplesIn(MICRO),
                jdbc.countIn(SeedTable.SAMPLE, MICRO),
                jdbc.countIn(SeedTable.RESULT, MICRO),
                jdbc.countIn(SeedTable.RESULT_ISOLATE, MICRO));
        counts.put(LETTERS, jdbc.countIn(SeedTable.RESULT_ISOLATE_SUSCEPTIBILITY, MICRO));
        return counts;
    }

    @Override
    public Map<String, Long> seed(SeedContext context) {
        ResultForm culture = cultureForm(forms);
        MicroSeedData data = generator.generate(
                culture,
                cultureVocabulary(vocabularies, culture),
                facilitiesByCode(facilities),
                jdbc.patientCodes(),
                context);
        checkValid(data.results(), culture);
        jdbc.insertPatients(data.patients());
        jdbc.insertMicroSamples(data.samples());
        jdbc.insertResults(data.results(), SeedUsers.dataEntryUsers(jdbc));
        jdbc.insertIsolates(data.isolates());
        // S3b.13: the letters after their isolates (composite foreign key), as result entry writes them.
        jdbc.insertSusceptibilities(data.susceptibilities());
        // Stage 7, M7.3: and in the new tables, with the same ids (each isolate's letters test, then its results).
        jdbc.insertLetterTests(data.letterTests(), data.susceptibilities());
        jdbc.advanceAccessionCounters(highestSequenceByDay(data));
        Map<String, Long> written = counts(
                data.patients().size(),
                data.samples().size(),
                data.results().size(),
                data.isolates().size());
        written.put(LETTERS, (long) data.susceptibilities().size());
        return written;
    }

    @Override
    public Map<String, Long> deleteSynthetic() {
        // Only the patients that had a Microbiology sample, and only once they have none left (S3b.8 review).
        List<UUID> patientsOfMicro = jdbc.syntheticPatientsWithSamplesIn(MICRO);
        // Stage 7 (M7.2): the susceptibility tests' results, then the tests, go first (the tests' composite FK
        // restricts the isolates' delete); not reported, so the report's keys stay as they are until step M7.7.
        jdbc.deleteSyntheticIn(SeedTable.AST_RESULT, MICRO);
        jdbc.deleteSyntheticIn(SeedTable.AST_TEST, MICRO);
        // S3b.13: the isolates' susceptibility results go first (their composite FK restricts the isolates' delete).
        long letters = jdbc.deleteSyntheticIn(SeedTable.RESULT_ISOLATE_SUSCEPTIBILITY, MICRO);
        long isolates = jdbc.deleteSyntheticIn(SeedTable.RESULT_ISOLATE, MICRO);
        long components = jdbc.deleteSyntheticIn(SeedTable.RESULT_COMPONENT, MICRO);
        long results = jdbc.deleteSyntheticIn(SeedTable.RESULT, MICRO);
        long samples = jdbc.deleteSyntheticIn(SeedTable.SAMPLE, MICRO);
        long patients = jdbc.deleteSyntheticPatientsWithoutSamples(patientsOfMicro);
        Map<String, Long> deleted = counts(patients, samples, results, isolates);
        deleted.put("result components", components);
        deleted.put(LETTERS, letters);
        return deleted;
    }

    /** The culture test's current form (call in the seed's scope and transaction). */
    static ResultForm cultureForm(ResultForms forms) {
        return forms.currentForm(SeededDepartments.MICRO_ID, MicroSeedGenerator.TEST_CODE)
                .orElse(null);
    }

    /**
     * The isolate vocabulary of the culture's current form version (S3b.13: its antibiotic panels decide the seeded
     * letters), or null when there is none (the generator refuses it). Call in the seed's scope and transaction.
     */
    static Vocabulary cultureVocabulary(IsolateVocabularies vocabularies, ResultForm culture) {
        if (culture == null) {
            return null;
        }
        return vocabularies.forDepartment(SeededDepartments.MICRO_ID).stream()
                .filter(test -> test.testCode().equals(MicroSeedGenerator.TEST_CODE))
                .map(test -> test.versions().get(culture.formSchemaId()))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    /** Every facility by code, active or not (the generator refuses a missing or inactive one). */
    static Map<String, Facility> facilitiesByCode(Facilities facilities) {
        Map<String, Facility> byCode = new LinkedHashMap<>();
        facilities.list(true).forEach(facility -> byCode.put(facility.code(), facility));
        return byCode;
    }

    /** Each seeded day's highest Microbiology accession sequence number (S2.14). */
    static Map<LocalDate, Integer> highestSequenceByDay(MicroSeedData data) {
        Map<LocalDate, Integer> highest = new TreeMap<>();
        for (MicroSample sample : data.samples()) {
            LocalDate day = AccessionNumbers.dayOf(sample.accessionNo()).orElseThrow(MicroSeed::malformed);
            int sequence = AccessionNumbers.sequenceOf(sample.accessionNo()).orElseThrow(MicroSeed::malformed);
            highest.merge(day, sequence, Math::max);
        }
        return highest;
    }

    /** Never names the number (an accession number is an identifier). */
    private static IllegalStateException malformed() {
        return new IllegalStateException("A seeded accession number is not well formed.");
    }

    /** Every attributes document passes the strict validator of result entry (S1.8), or nothing is written. */
    private void checkValid(List<Result> results, ResultForm culture) {
        for (Result result : results) {
            if (!forms.validate(culture, result.attributes()).isEmpty()) {
                throw new IllegalStateException(INVALID_ATTRIBUTES);
            }
        }
    }

    private static Map<String, Long> counts(long patients, long samples, long cultures, long isolates) {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("patients", patients);
        counts.put("samples", samples);
        counts.put("cultures", cultures);
        counts.put("isolates", isolates);
        return counts;
    }
}

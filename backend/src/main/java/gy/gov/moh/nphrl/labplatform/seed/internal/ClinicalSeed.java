package gy.gov.moh.nphrl.labplatform.seed.internal;

import gy.gov.moh.nphrl.labplatform.accessioning.AccessionNumbers;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Result;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Sample;
import gy.gov.moh.nphrl.labplatform.seed.internal.SeedJdbc.SeedTable;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Seeds coded patients, samples and their results (plan S1.9) with {@link ClinicalSeedGenerator}, from each demo
 * test's current result form ({@link ResultForms}).
 *
 * <p>Before writing, every result's attributes are validated against its form with the strict validator of result
 * entry; if any fails, the seed fails (nothing is written, the transaction rolls back). After the inserts, in the same
 * transaction, each seeded day's server accession counter is raised to at least the day's highest seeded number
 * (plan S2.14; never lowered, and a run that finds the data present writes nothing, counter included). The reset
 * deletes in foreign-key order: result components, results, samples, patients (synthetic rows only); it leaves the
 * counters, which only ever go up. It runs after the Microbiology seed's reset ({@link MicroSeed}, S3b.8), which
 * deletes the Microbiology rows first. Seeded already as soon as a Haem/Chem or Serology sample or result exists.
 */
@Component
@SeedEnabled
@Order(ClinicalSeed.ORDER)
class ClinicalSeed implements SeedComponent {

    /** Before the QC data ({@link QcSeed#ORDER}); reset after it. */
    static final int ORDER = 100;

    /** The departments this component seeds (Microbiology has its own, {@link MicroSeed}). */
    static final List<UUID> DEPARTMENTS = List.of(SeededDepartments.HAEM_CHEM_ID, SeededDepartments.SEROLOGY_ID);

    static final String INVALID_ATTRIBUTES =
            "A generated result does not match its result form, so the synthetic seed writes nothing.";

    private final ResultForms forms;
    private final SeedJdbc jdbc;
    private final ClinicalSeedGenerator generator = new ClinicalSeedGenerator();

    ClinicalSeed(ResultForms forms, SeedJdbc jdbc) {
        this.forms = forms;
        this.jdbc = jdbc;
    }

    @Override
    public String name() {
        return "clinical";
    }

    /**
     * The clinical departments' synthetic rows: patients with a Haem/Chem or Serology sample, and those departments'
     * samples and results (the Microbiology seed, S3b.8, counts its own).
     */
    @Override
    public Map<String, Long> counts() {
        return counts(
                jdbc.countPatientsWithSamplesIn(DEPARTMENTS),
                jdbc.countIn(SeedTable.SAMPLE, DEPARTMENTS),
                jdbc.countIn(SeedTable.RESULT, DEPARTMENTS));
    }

    @Override
    public Map<String, Long> seed(SeedContext context) {
        Map<String, ResultForm> current = currentForms(forms);
        // Never a patient code already in use (S3b.8 review: e.g. the Microbiology seed's, or one entered in dev).
        ClinicalSeedData data = generator.generate(current, jdbc.patientCodes(), context);
        checkValid(data.results(), current);
        jdbc.insertPatients(data.patients());
        jdbc.insertSamples(data.samples());
        jdbc.insertResults(data.results(), SeedUsers.dataEntryUsers(jdbc));
        jdbc.advanceAccessionCounters(highestSequenceByDay(data.samples()));
        return counts(
                data.patients().size(), data.samples().size(), data.results().size());
    }

    /**
     * Each seeded day's highest accession sequence number (plan S2.14), from the samples written: the day's server
     * counter is raised to it, so the next generated number of that day follows the seeded ones.
     */
    static Map<LocalDate, Integer> highestSequenceByDay(List<Sample> samples) {
        Map<LocalDate, Integer> highest = new TreeMap<>();
        for (Sample sample : samples) {
            LocalDate day = AccessionNumbers.dayOf(sample.accessionNo()).orElseThrow(ClinicalSeed::malformed);
            int sequence = AccessionNumbers.sequenceOf(sample.accessionNo()).orElseThrow(ClinicalSeed::malformed);
            highest.merge(day, sequence, Math::max);
        }
        return highest;
    }

    /** Never names the number (an accession number is an identifier). */
    private static IllegalStateException malformed() {
        return new IllegalStateException("A seeded accession number is not well formed.");
    }

    @Override
    public Map<String, Long> deleteSynthetic() {
        long components = jdbc.deleteSynthetic(SeedTable.RESULT_COMPONENT);
        // Culture isolates (S3b.4): the Microbiology seed (S3b.8) resets its own first; this deletes any other
        // synthetic ones (e.g. entered through the API in dev) before their results, and their susceptibility results
        // (S3b.13) before them.
        // Stage 7: the susceptibility tests' results (reported), then the tests, before their isolates; then what an
        // earlier version left in the earlier letters table (each of those letters is one of the results).
        long letters = jdbc.deleteSynthetic(SeedTable.AST_RESULT);
        jdbc.deleteSynthetic(SeedTable.AST_TEST);
        jdbc.deleteSynthetic(SeedTable.RESULT_ISOLATE_SUSCEPTIBILITY);
        long isolates = jdbc.deleteSynthetic(SeedTable.RESULT_ISOLATE);
        long results = jdbc.deleteSynthetic(SeedTable.RESULT);
        long samples = jdbc.deleteSynthetic(SeedTable.SAMPLE);
        long patients = jdbc.deleteSynthetic(SeedTable.PATIENT);
        Map<String, Long> deleted = counts(patients, samples, results);
        deleted.put("result components", components);
        deleted.put("result isolates", isolates);
        deleted.put("susceptibility results", letters);
        return deleted;
    }

    /**
     * The current form of every test of the seeded departments, keyed {@code <department code>/<test code>} (call in
     * the seed's scope and transaction).
     */
    static Map<String, ResultForm> currentForms(ResultForms forms) {
        Map<String, ResultForm> current = new LinkedHashMap<>();
        Map<UUID, String> departments = new LinkedHashMap<>();
        departments.put(SeededDepartments.HAEM_CHEM_ID, SeededDepartments.HAEM_CHEM_CODE);
        departments.put(SeededDepartments.SEROLOGY_ID, SeededDepartments.SEROLOGY_CODE);
        departments.forEach((id, code) -> forms.labels(id).tests().values().stream()
                .map(label -> forms.currentForm(id, label.code()))
                .flatMap(Optional::stream)
                .sorted(Comparator.comparing(ResultForm::testCode))
                .forEach(form -> current.put(code + "/" + form.testCode(), form)));
        return current;
    }

    /** Every attributes document passes the strict validator of result entry (S1.8), or nothing is written. */
    private void checkValid(List<Result> results, Map<String, ResultForm> current) {
        Map<UUID, ResultForm> byTest = new HashMap<>();
        current.values().forEach(form -> byTest.put(form.testDefinitionId(), form));
        for (Result result : results) {
            if (!forms.validate(byTest.get(result.testDefinitionId()), result.attributes())
                    .isEmpty()) {
                throw new IllegalStateException(INVALID_ATTRIBUTES);
            }
        }
    }

    private static Map<String, Long> counts(long patients, long samples, long results) {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("patients", patients);
        counts.put("samples", samples);
        counts.put("results", results);
        return counts;
    }
}

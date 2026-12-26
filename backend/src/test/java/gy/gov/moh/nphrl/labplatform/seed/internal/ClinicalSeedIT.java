package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.AttributeError;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.results.ResultFlag;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Patient;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Result;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Sample;
import gy.gov.moh.nphrl.labplatform.seed.internal.SyntheticSeeder.ComponentReport;
import gy.gov.moh.nphrl.labplatform.seed.internal.SyntheticSeeder.SeedReport;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The synthetic patients, samples and results end to end on PostgreSQL 17 (plan S1.9), started exactly as CI starts
 * the seed: a fresh database, profile {@code ci}, fake test-only secrets, {@code labplatform.seed.enabled=true} and
 * the fixed anchor. Shares the application context (and database) with {@code SyntheticSeedIT}; every test leaves the
 * database seeded with the default anchor.
 */
@SpringBootTest(
        properties = {
            "labplatform.security.jwt-secret=fake-test-only-seed-jwt-secret-000000000000000000000",
            "labplatform.seed.user-password=fake-test-only-seed-password",
            "labplatform.seed.enabled=true",
            "labplatform.seed.anchor=" + SyntheticSeedIT.ANCHOR,
            // As SyntheticSeedIT (same context): these tests compare the raw rows the seed writes.
            "labplatform.qc.backfill.enabled=false",
            "labplatform.jobs.worker.enabled=false"
        })
@ActiveProfiles("ci")
@Import({TestcontainersConfiguration.class, SyntheticSeedIT.HookConfiguration.class})
@ExtendWith(OutputCaptureExtension.class)
class ClinicalSeedIT {

    private static final LocalDate ANCHOR = LocalDate.parse(SyntheticSeedIT.ANCHOR);

    private static final JsonMapper EXACT = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    /** Patients, samples and results as text, in id order; equal checksums mean identical rows. */
    private static final String CLINICAL_CHECKSUM_SQL = """
            SELECT md5(
                (SELECT string_agg(concat_ws('|', id, patient_code, sex, age_band, region, is_synthetic, created_at),
                        ';' ORDER BY id) FROM patient)
                || (SELECT string_agg(concat_ws('|', id, accession_no, patient_id, department_id, collected_at,
                        received_at, priority, is_synthetic, created_at, version), ';' ORDER BY id) FROM sample)
                || (SELECT string_agg(concat_ws('|', id, sample_id, department_id, test_definition_id, form_schema_id,
                        received_at, value_numeric, value_text, interpretation, flags, attributes, status, entered_by,
                        entered_at, released_at, is_synthetic, version), ';' ORDER BY id) FROM result))
            """;

    private static final String QC_CHECKSUM_SQL = """
            SELECT md5(
                (SELECT string_agg(l::text, ';' ORDER BY l.id) FROM qc_lot l)
                || (SELECT string_agg(r::text, ';' ORDER BY r.id) FROM qc_run r)
                || (SELECT string_agg(m::text, ';' ORDER BY m.id) FROM qc_measurement m))
            """;

    /**
     * The Haem/Chem and Serology rows this class checks; the Microbiology seed's rows (S3b.8) are {@code MicroSeedIT}'s.
     */
    private static final String CLINICAL = "department_id <> '" + SeededDepartments.MICRO_ID + "'";

    /** Patients with a Haem/Chem or Serology sample (the Microbiology seed's patients have none). */
    private static final String CLINICAL_PATIENT = "EXISTS (SELECT 1 FROM sample cs WHERE cs.patient_id = patient.id"
            + " AND cs.department_id <> '" + SeededDepartments.MICRO_ID + "')";

    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE = Pattern.compile("(\\+\\d{1,3}[\\s-]?)?\\b\\d{3}[\\s-]?\\d{4}\\b");
    private static final Pattern NAME = Pattern.compile("\\b[A-Z][a-z]+\\s+[A-Z][a-z]+\\b");
    private static final Pattern HONORIFIC = Pattern.compile("\\b(?:Mr|Mrs|Ms|Miss|Dr)\\.?\\s+[A-Z]");

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private SyntheticSeeder seeder;

    @Autowired
    private ResultForms resultForms;

    @Autowired
    private PlatformTransactionManager transactionManager;

    // ---- the startup run on a fresh database ----

    @Test
    void theStartupRunOnAFreshDatabaseWroteEveryGeneratedRowAsSynthetic() {
        ClinicalSeedData expected = generated();

        assertThat(count("SELECT count(*) FROM patient WHERE " + CLINICAL_PATIENT))
                .isEqualTo(expected.patients().size());
        assertThat(count("SELECT count(*) FROM sample WHERE " + CLINICAL))
                .isEqualTo(expected.samples().size());
        assertThat(count("SELECT count(*) FROM result WHERE " + CLINICAL))
                .isEqualTo(expected.results().size());
        assertThat(expected.samples().size()).isGreaterThan(15_000);
        assertThat(expected.results().size()).isGreaterThan(40_000);
        assertThat(count("SELECT count(*) FROM patient WHERE NOT is_synthetic")).isZero();
        assertThat(count("SELECT count(*) FROM sample WHERE NOT is_synthetic")).isZero();
        assertThat(count("SELECT count(*) FROM result WHERE NOT is_synthetic")).isZero();
        assertThat(count("SELECT count(*) FROM result_component")).isZero();
        // Eight tests over 180 days in both departments, the HIV Ag/Ab ELISA since S3.14 (the culture is the
        // Microbiology seed's, MicroSeedIT).
        assertThat(count("SELECT count(DISTINCT test_definition_id) FROM result WHERE " + CLINICAL))
                .isEqualTo(8);
        assertThat(count("""
                        SELECT count(DISTINCT (received_at AT TIME ZONE 'America/Guyana')::date) FROM sample
                        WHERE (received_at AT TIME ZONE 'America/Guyana')::date BETWEEN DATE '2026-05-21' AND DATE '2026-11-16'
                        """)).isEqualTo(180);
        assertThat(count("SELECT count(*) FROM sample WHERE received_at < '2026-05-21T04:00:00Z'"
                        + " OR received_at >= '2026-11-17T04:00:00Z'"))
                .isZero();
        // S2.14: each seeded day's server accession counter is at least the day's highest seeded number. (Exactly it
        // on a fresh database, SeedCutoffAndCounterIT; a reseed with another anchor in this shared context may have
        // raised an overlapping day further, and counters are never lowered.)
        Map<LocalDate, Integer> counters = new HashMap<>();
        jdbc.sql("SELECT day, last_number FROM accession_counter")
                .query((rs, n) -> Map.entry(rs.getObject("day", LocalDate.class), rs.getInt("last_number")))
                .list()
                .forEach(row -> counters.put(row.getKey(), row.getValue()));
        Map<LocalDate, Integer> highest = ClinicalSeed.highestSequenceByDay(expected.samples());
        assertThat(highest).hasSize(180);
        highest.forEach((day, sequence) -> assertThat(counters.get(day))
                .as("the counter of a seeded day")
                .isNotNull()
                .isGreaterThanOrEqualTo(sequence));
    }

    @Test
    void theStoredRowsAreExactlyTheGeneratedRows() {
        ClinicalSeedData expected = generated();

        assertThat(storedPatients())
                .isEqualTo(expected.patients().stream()
                        .sorted(Comparator.comparing(Patient::id))
                        .toList());
        assertThat(storedSamples())
                .isEqualTo(expected.samples().stream()
                        .sorted(Comparator.comparing(Sample::id))
                        .toList());
        assertThat(storedResults())
                .isEqualTo(expected.results().stream()
                        .sorted(Comparator.comparing(Result::id))
                        .toList());
    }

    /**
     * Plan S2.16 (no change, pinned): there is no RELEASED status. Every seeded result, Microbiology's included, is
     * ENTERED, as a live save is (D8: entry is release in the MVP), and a Haem/Chem or Serology result has no release
     * time exactly where the generator leaves it unreleased (the documented cases, {@code ClinicalSeedGeneratorTest}).
     */
    @Test
    void everySeededResultIsEnteredAndUnreleasedOnlyWhereTheGeneratorSaysSo() {
        assertThat(jdbc.sql("SELECT DISTINCT status FROM result WHERE is_synthetic")
                        .query(String.class)
                        .list())
                .containsExactly("ENTERED");
        assertThat(count("SELECT count(*) FROM result WHERE status <> 'ENTERED'"))
                .isZero();
        assertThat(count("SELECT count(*) FROM result WHERE released_at IS NOT NULL AND released_at <> entered_at AND "
                        + CLINICAL))
                .as("a released result was released when it was entered")
                .isZero();

        List<UUID> unreleased = jdbc.sql("SELECT id FROM result WHERE released_at IS NULL AND " + CLINICAL)
                .query(UUID.class)
                .list();
        assertThat(unreleased)
                .isNotEmpty()
                .containsExactlyInAnyOrderElementsOf(generated().results().stream()
                        .filter(result -> result.releasedAt() == null)
                        .map(Result::id)
                        .toList());
    }

    /** So the pinned checksum of {@code ClinicalSeedGeneratorTest} is the checksum of the real configuration. */
    @Test
    void theUnitTestFormsAreTheLoadedFormsApartFromTheirIds() {
        Map<String, ResultForm> loaded = inSeedTransaction(() -> ClinicalSeed.currentForms(resultForms));
        Map<String, ResultForm> fromFiles = RealResultForms.load();

        assertThat(loaded.keySet()).containsExactlyInAnyOrderElementsOf(fromFiles.keySet());
        loaded.forEach((key, form) -> {
            ResultForm file = fromFiles.get(key);
            ResultForm withFileIds = new ResultForm(
                    file.testDefinitionId(),
                    form.testCode(),
                    form.testName(),
                    form.numeric(),
                    form.unit(),
                    form.displayDecimals(),
                    file.formSchemaId(),
                    form.version(),
                    form.valueField(),
                    form.interpretationField(),
                    form.isolatesField(),
                    form.ranges(),
                    form.plausibleRange(),
                    form.retired());
            assertThat(withFileIds).as(key).isEqualTo(file);
        });
    }

    // ---- schema validation and flags ----

    @Test
    void everyStoredAttributesDocumentPassesTheStrictResultFormValidator() {
        List<Result> stored = storedResults();
        Map<UUID, ResultForm> forms = formsByTestId();

        List<String> invalid = inSeedTransaction(() -> {
            List<String> problems = new ArrayList<>();
            for (Result result : stored) {
                ResultForm form = forms.get(result.testDefinitionId());
                // The current version, as result entry requires (formSchemaVersion).
                assertThat(result.formSchemaId()).isEqualTo(form.formSchemaId());
                List<AttributeError> errors = resultForms.validate(form, result.attributes());
                if (!errors.isEmpty()) {
                    problems.add(InvalidStoredAttributes.describe(form.testCode(), errors));
                }
            }
            return problems;
        });

        // Plan M1.8: a failure prints counts, rules and schema paths only, never a stored value or member name.
        assertThat(stored.size()).as("stored results checked").isGreaterThan(40_000);
        InvalidStoredAttributes.assertNoneInvalid(stored.size(), invalid);
    }

    /**
     * Privacy note N6 (review unit M1-U3): a real error of the result form validator for an unknown member carries the
     * member's name, and the seed tests' description of it does not. The member name is artificial.
     */
    @Test
    void aRealValidatorErrorForAnUnknownMemberIsDescribedWithoutItsName() {
        ResultForm form = formsByTestId().values().stream()
                .min(Comparator.comparing(ResultForm::testCode))
                .orElseThrow();
        JsonNode planted = EXACT.readTree("{\"zzplanted\": 1}");

        List<AttributeError> errors = inSeedTransaction(() -> resultForms.validate(form, planted));

        // Not vacuous: the validator's own error names the member.
        assertThat(errors)
                .anySatisfy(error -> assertThat(error.keyword()).isEqualTo("additionalProperties"))
                .anySatisfy(error -> assertThat(error.pointer()).contains("zzplanted"));
        String described = InvalidStoredAttributes.describe(form.testCode(), errors);
        assertThat(described)
                .contains("additionalProperties at (the attributes object)")
                .doesNotContain("zzplanted");
    }

    @Test
    void storedFlagsAndTypedColumnsAgreeWithResultEntryForEveryRow() {
        Map<UUID, ResultForm> forms = formsByTestId();
        record Row(
                UUID testId, BigDecimal value, String interpretation, String[] flags, String attributes, String sex) {}
        List<Row> rows = jdbc.sql("""
                        SELECT r.test_definition_id, r.value_numeric, r.interpretation, r.flags, r.attributes::text,
                               p.sex
                        FROM result r JOIN sample s ON s.id = r.sample_id JOIN patient p ON p.id = s.patient_id
                        WHERE r.""" + CLINICAL)
                .query((rs, n) -> new Row(
                        rs.getObject(1, UUID.class),
                        rs.getBigDecimal(2),
                        rs.getString(3),
                        (String[]) rs.getArray(4).getArray(),
                        rs.getString(5),
                        rs.getString(6)))
                .list();

        Map<ResultFlag, Long> flagged = new HashMap<>();
        rows.forEach(row -> {
            ResultForm form = forms.get(row.testId());
            List<String> expected = ResultFlag.of(row.value(), form.ranges(), row.sex())
                    .map(flag -> List.of(flag.name()))
                    .orElse(List.of());
            assertThat(Arrays.asList(row.flags())).isEqualTo(expected);
            JsonNode attributes = EXACT.readTree(row.attributes());
            if (form.valueField() != null && attributes.has(form.valueField())) {
                assertThat(row.value())
                        .isEqualByComparingTo(attributes.get(form.valueField()).decimalValue());
            } else {
                assertThat(row.value()).isNull();
            }
            if (form.interpretationField() != null) {
                assertThat(row.interpretation())
                        .isEqualTo(attributes.get(form.interpretationField()).stringValue());
            } else {
                assertThat(row.interpretation()).isNull();
            }
            Arrays.stream(row.flags()).forEach(flag -> flagged.merge(ResultFlag.valueOf(flag), 1L, Long::sum));
        });
        // Every kind of flag occurs, so the comparison covers all four.
        assertThat(flagged.keySet()).containsExactlyInAnyOrder(ResultFlag.values());
        // RPR titres are integer denominators in value_numeric.
        assertThat(count("""
                        SELECT count(*) FROM result r JOIN test_definition t ON t.id = r.test_definition_id
                        WHERE t.code = 'syphilis_rpr' AND r.value_numeric IS NOT NULL
                          AND (r.value_numeric <> trunc(r.value_numeric)
                               OR r.value_numeric NOT IN (1, 2, 4, 8, 16, 32, 64))
                        """)).isZero();
    }

    // ---- ownership (S1.4 constraints) ----

    @Test
    void everyRowIsConsistentWithItsDepartmentSampleTestAndForm() {
        assertThat(count("""
                        SELECT count(*) FROM result r
                        JOIN sample s ON s.id = r.sample_id
                        JOIN test_definition t ON t.id = r.test_definition_id
                        JOIN form_schema f ON f.id = r.form_schema_id
                        WHERE r.department_id <> s.department_id OR r.department_id <> t.department_id
                           OR f.test_definition_id <> r.test_definition_id
                           OR t.current_form_schema_id <> r.form_schema_id
                           OR r.received_at <> s.received_at
                           OR r.status <> 'ENTERED'
                           OR (r.released_at IS NOT NULL AND (r.released_at < r.received_at
                               OR r.entered_at <> r.released_at))
                           OR r.entered_at < r.received_at
                           OR s.collected_at > s.received_at
                           OR s.created_at <> s.received_at
                        """)).isZero();
        // Haem/Chem tests on Haem/Chem samples, Serology tests on Serology samples.
        Map<String, UUID> departmentOfTest = jdbc
                .sql("""
                        SELECT DISTINCT t.code, r.department_id FROM result r
                        JOIN test_definition t ON t.id = r.test_definition_id
                        WHERE r.""" + CLINICAL)
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getObject(2, UUID.class)))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        assertThat(departmentOfTest)
                .containsOnlyKeys(
                        "haemoglobin",
                        "wbc",
                        "glucose",
                        "creatinine",
                        "dengue_igm",
                        "hiv_elisa",
                        "hiv_rapid",
                        "syphilis_rpr");
        departmentOfTest.forEach((test, department) -> assertThat(department)
                .as(test)
                .isEqualTo(
                        List.of("dengue_igm", "hiv_elisa", "hiv_rapid", "syphilis_rpr")
                                        .contains(test)
                                ? SeededDepartments.SEROLOGY_ID
                                : SeededDepartments.HAEM_CHEM_ID));
        // Results were entered by the department's data-entry login.
        Map<UUID, String> enteredBy =
                jdbc.sql("""
                        SELECT DISTINCT r.department_id, u.username FROM result r JOIN app_user u ON u.id = r.entered_by
                        """).query((rs, n) -> Map.entry(rs.getObject(1, UUID.class), rs.getString(2))).list().stream()
                        .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        assertThat(enteredBy)
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        SeededDepartments.HAEM_CHEM_ID, "haemchem.entry",
                        SeededDepartments.SEROLOGY_ID, "serology.entry",
                        SeededDepartments.MICRO_ID, "micro.entry"));
        // Seeded accession numbers use the seed range, so they never meet server-generated ones.
        assertThat(count("SELECT count(*) FROM sample WHERE substring(accession_no from 14 for 4)::int < 5001"))
                .isZero();
    }

    // ---- volumes and regions, from the stored rows ----

    @Test
    void storedVolumesFollowTheWeekdayAndWeekendPattern() {
        record Day(UUID department, LocalDate date, long samples) {}
        List<Day> days = jdbc.sql("""
                        SELECT department_id, (received_at AT TIME ZONE 'America/Guyana')::date AS day, count(*)
                        FROM sample
                        """ + " WHERE " + CLINICAL + " GROUP BY 1, 2")
                .query((rs, n) -> new Day(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getLong(3)))
                .list();

        assertThat(days).hasSize(2 * 180);
        // S2.15 (D61): Haem/Chem 50-60 samples a weekday (day factors Mon 1.1, Fri 0.95), Serology 225-300; weekend
        // factors unchanged (Haem/Chem 25% and 10%, Serology 20% and 5%).
        days.forEach(day -> {
            boolean haemChem = day.department().equals(SeededDepartments.HAEM_CHEM_ID);
            long[] range = switch (day.date().getDayOfWeek()) {
                case SATURDAY -> haemChem ? new long[] {12, 15} : new long[] {45, 60};
                case SUNDAY -> haemChem ? new long[] {5, 6} : new long[] {11, 15};
                case MONDAY -> haemChem ? new long[] {55, 66} : new long[] {225, 300};
                case FRIDAY -> haemChem ? new long[] {47, 57} : new long[] {225, 300};
                default -> haemChem ? new long[] {50, 60} : new long[] {225, 300};
            };
            assertThat(day.samples()).as("%s", day).isBetween(range[0], range[1]);
        });
    }

    /**
     * S2.15 (D61): the stored Serology results (tests, not samples) are about 300-400 a weekday: every weekday within 5%
     * of that band, nine in ten inside it.
     */
    @Test
    void storedSerologyTestsAreAboutThreeToFourHundredAWeekday() {
        List<Long> weekdays = jdbc.sql("""
                        SELECT count(*) FROM result
                         WHERE department_id = :department
                           AND extract(isodow FROM (received_at AT TIME ZONE 'America/Guyana')) <= 5
                         GROUP BY (received_at AT TIME ZONE 'America/Guyana')::date
                        """)
                .param("department", SeededDepartments.SEROLOGY_ID)
                .query(Long.class)
                .list();

        assertThat(weekdays)
                .hasSizeGreaterThan(120)
                .allSatisfy(count -> assertThat(count).isBetween(285L, 420L));
        assertThat(weekdays.stream()
                        .filter(count -> count >= 300 && count <= 400)
                        .count())
                .isGreaterThan(weekdays.size() * 9L / 10);
    }

    @Test
    void storedRegionsFollowTheWeightsWithinThreePoints() {
        Map<Integer, Double> weights =
                Map.of(1, 0.03, 2, 0.06, 3, 0.12, 4, 0.45, 5, 0.07, 6, 0.12, 7, 0.04, 8, 0.02, 9, 0.04, 10, 0.05);
        // The clinical patients (the Microbiology seed's live mostly in their facility's region, S3b.8).
        long patients = count("SELECT count(*) FROM patient WHERE " + CLINICAL_PATIENT);
        Map<Integer, Long> byRegion = jdbc
                .sql("SELECT region, count(*) FROM patient WHERE " + CLINICAL_PATIENT + " GROUP BY region")
                .query((rs, n) -> Map.entry(rs.getInt(1), rs.getLong(2)))
                .list()
                .stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        assertThat(byRegion.keySet()).containsExactlyInAnyOrderElementsOf(weights.keySet());
        weights.forEach((region, weight) -> assertThat((double) byRegion.get(region) / patients)
                .as("region %s", region)
                .isCloseTo(weight, within(0.03)));
    }

    // ---- no identifiers ----

    @Test
    void noStoredTextLooksLikeANamePhoneNumberOrEmailAddress() {
        // The patterns do catch what they are for.
        assertThat(EMAIL.matcher("someone@example.org").find()).isTrue();
        assertThat(PHONE.matcher("call 000-0000").find()).isTrue();
        assertThat(NAME.matcher("Test Person").find()).isTrue();
        assertThat(HONORIFIC.matcher("Dr. X").find()).isTrue();

        List<String> texts = new ArrayList<>();
        texts.addAll(jdbc.sql("SELECT concat_ws(' ', patient_code, sex, age_band, region) FROM patient")
                .query(String.class)
                .list());
        texts.addAll(jdbc.sql("SELECT concat_ws(' ', accession_no, priority) FROM sample")
                .query(String.class)
                .list());
        texts.addAll(jdbc.sql("""
                        SELECT concat_ws(' ', value_text, interpretation, array_to_string(flags, ' '), attributes::text)
                        FROM result
                        """).query(String.class).list());

        // Plan M1.8 (C30): a failure prints counts and categories only, never a stored text (it may hold an accession
        // number or a patient code). The patterns and the texts scanned are unchanged.
        assertThat(texts.size()).as("stored texts scanned").isGreaterThan(70_000);
        LooksLikePersonalData.scan(
                        texts,
                        List.of(
                                new LooksLikePersonalData.Check(LooksLikePersonalData.EMAIL_ADDRESS, EMAIL),
                                new LooksLikePersonalData.Check(LooksLikePersonalData.PHONE_NUMBER, PHONE),
                                new LooksLikePersonalData.Check(LooksLikePersonalData.NAME, NAME),
                                new LooksLikePersonalData.Check(LooksLikePersonalData.HONORIFIC, HONORIFIC)))
                .assertNoneMatch();
        // Structured identifiers have exactly their coded formats.
        assertThat(count("SELECT count(*) FROM patient WHERE patient_code !~ '^P-[2-9A-HJKMNP-Z]{6}$'"))
                .isZero();
        assertThat(count("SELECT count(*) FROM sample WHERE accession_no !~ '^NPHRL-[0-9]{6}-[0-9]{4}$'"))
                .isZero();
    }

    // ---- determinism, reset and timing ----

    @Test
    void aResetWithTheSameAnchorGivesIdenticalRowsInUnderAMinuteAndLeavesQcUnchanged(CapturedOutput output) {
        String clinical = checksum(CLINICAL_CHECKSUM_SQL);
        String qc = checksum(QC_CHECKSUM_SQL);
        long patients = count("SELECT count(*) FROM patient WHERE " + CLINICAL_PATIENT);
        long samples = count("SELECT count(*) FROM sample WHERE " + CLINICAL);
        long results = count("SELECT count(*) FROM result WHERE " + CLINICAL);

        SeedReport report = seeder.run(ANCHOR, true);

        ComponentReport component = report.component("clinical");
        assertThat(component.written()).isTrue();
        assertThat(component.counts())
                .containsExactly(
                        Map.entry("patients", patients), Map.entry("samples", samples), Map.entry("results", results));
        assertThat(component.deleted())
                .containsExactly(
                        Map.entry("patients", patients),
                        Map.entry("samples", samples),
                        Map.entry("results", results),
                        Map.entry("result components", 0L),
                        Map.entry("result isolates", 0L),
                        // S3b.13 U1d follow-up: the isolates' susceptibility results are reset before them.
                        Map.entry("susceptibility results", 0L));
        assertThat(checksum(CLINICAL_CHECKSUM_SQL)).isEqualTo(clinical);
        assertThat(checksum(QC_CHECKSUM_SQL)).isEqualTo(qc);
        // The full seed (every component, after deleting everything) takes under 60 s.
        assertThat(report.elapsedMillis()).isLessThan(60_000);
        assertThat(output.getOut())
                .containsPattern(
                        "Synthetic seed complete in \\d+ ms \\(anchor 2026-11-16, seed 20261116, cutoff 2026-11-17T04:00:00Z\\):"
                                + " facilities: deleted 3 made-up facilities, then wrote 3 made-up facilities;"
                                + " clinical: deleted " + patients + " patients, " + samples + " samples, " + results
                                + " results, 0 result components, 0 result isolates, 0 susceptibility results, then"
                                + " wrote " + patients
                                + " patients, " + samples
                                + " samples, " + results + " results;"
                                // Stage 5, S5.3: the imports component's reset (no load here) comes between them.
                                + " imports: deleted 0 staged rows, 0 loads, then wrote 0 loads;"
                                + " micro: deleted \\d+ patients, \\d+ samples, \\d+"
                                // S3b.13 U4b: the seed writes susceptibility results, so the reset deletes the
                                // previous run's (a positive number) and the seed reports those it wrote.
                                + " cultures, \\d+ isolates, 0 result components, [1-9]\\d* susceptibility results,"
                                + " then wrote \\d+ patients, \\d+"
                                + " samples, \\d+ cultures, \\d+ isolates, [1-9]\\d* susceptibility results; qc:"
                                + " deleted 30 lots");
    }

    @Test
    void anotherAnchorGivesOtherRowsAndTheDefaultAnchorRestoresThem() {
        String original = checksum(CLINICAL_CHECKSUM_SQL);
        try {
            // A run after that anchor day (a fixed "now"; S2.14 refuses an anchor after today).
            seeder.run(ANCHOR.plusDays(10), SeedContext.of(ANCHOR.plusDays(10)).end(), true);

            assertThat(checksum(CLINICAL_CHECKSUM_SQL)).isNotEqualTo(original);
            assertThat(jdbc.sql("SELECT max((received_at AT TIME ZONE 'America/Guyana')::date) FROM sample")
                            .query(LocalDate.class)
                            .single())
                    .isEqualTo(ANCHOR.plusDays(10));
        } finally {
            seeder.run(ANCHOR, true);
        }
        assertThat(checksum(CLINICAL_CHECKSUM_SQL)).isEqualTo(original);
    }

    // ---- helpers ----

    private ClinicalSeedData generated() {
        return inSeedTransaction(() ->
                new ClinicalSeedGenerator().generate(ClinicalSeed.currentForms(resultForms), SeedContext.of(ANCHOR)));
    }

    private Map<UUID, ResultForm> formsByTestId() {
        Map<UUID, ResultForm> forms = new HashMap<>();
        inSeedTransaction(() -> ClinicalSeed.currentForms(resultForms))
                .values()
                .forEach(form -> forms.put(form.testDefinitionId(), form));
        return forms;
    }

    /** Runs {@code work} as the seed does: in a system scope and a transaction. */
    private <T> T inSeedTransaction(Supplier<T> work) {
        return AccessContextHolder.callInSystemScope(
                "seed-test", () -> new TransactionTemplate(transactionManager).execute(status -> work.get()));
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private String checksum(String sql) {
        return jdbc.sql(sql).query(String.class).single();
    }

    private List<Patient> storedPatients() {
        return jdbc.sql("SELECT * FROM patient WHERE " + CLINICAL_PATIENT + " ORDER BY id")
                .query((rs, n) -> new Patient(
                        rs.getObject("id", UUID.class),
                        rs.getString("patient_code"),
                        rs.getString("sex"),
                        rs.getString("age_band"),
                        rs.getInt("region"),
                        instant(rs.getObject("created_at", OffsetDateTime.class))))
                .list();
    }

    private List<Sample> storedSamples() {
        return jdbc.sql("SELECT * FROM sample WHERE " + CLINICAL + " ORDER BY id")
                .query((rs, n) -> {
                    OffsetDateTime received = rs.getObject("received_at", OffsetDateTime.class);
                    return new Sample(
                            rs.getObject("id", UUID.class),
                            rs.getString("accession_no"),
                            rs.getObject("patient_id", UUID.class),
                            rs.getObject("department_id", UUID.class),
                            instant(rs.getObject("collected_at", OffsetDateTime.class)),
                            received.toInstant(),
                            rs.getString("priority"),
                            dayNumber(received));
                })
                .list();
    }

    private List<Result> storedResults() {
        Map<UUID, ResultForm> forms = formsByTestId();
        return jdbc.sql("SELECT r.*, r.attributes::text AS attributes_text FROM result r WHERE r." + CLINICAL
                        + " ORDER BY r.id")
                .query((rs, n) -> {
                    UUID test = rs.getObject("test_definition_id", UUID.class);
                    OffsetDateTime received = rs.getObject("received_at", OffsetDateTime.class);
                    return new Result(
                            rs.getObject("id", UUID.class),
                            rs.getObject("sample_id", UUID.class),
                            rs.getObject("department_id", UUID.class),
                            test,
                            rs.getObject("form_schema_id", UUID.class),
                            forms.get(test).testCode(),
                            forms.get(test).version(),
                            received.toInstant(),
                            rs.getBigDecimal("value_numeric"),
                            rs.getString("interpretation"),
                            Arrays.stream((String[]) rs.getArray("flags").getArray())
                                    .map(ResultFlag::valueOf)
                                    .toList(),
                            EXACT.readTree(rs.getString("attributes_text")),
                            instant(rs.getObject("entered_at", OffsetDateTime.class)),
                            instant(rs.getObject("released_at", OffsetDateTime.class)),
                            dayNumber(received));
                })
                .list();
    }

    private static int dayNumber(OffsetDateTime time) {
        return (int) ChronoUnit.DAYS.between(
                ANCHOR.minusDays(SeedContext.DAYS - 1),
                time.atZoneSameInstant(SeedContext.ZONE).toLocalDate());
    }

    private static Instant instant(OffsetDateTime time) {
        return time == null ? null : time.toInstant();
    }
}

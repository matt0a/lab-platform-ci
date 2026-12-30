package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.analytics.internal.AmrMetricsProbe;
import gy.gov.moh.nphrl.labplatform.config.Facilities;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.AttributeError;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.internal.AccessContextBuilder;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Patient;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Result;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.Isolate;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.LetterTest;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.MicroSample;
import gy.gov.moh.nphrl.labplatform.seed.internal.MicroSeedData.Susceptibility;
import gy.gov.moh.nphrl.labplatform.seed.internal.SyntheticSeeder.ComponentReport;
import gy.gov.moh.nphrl.labplatform.seed.internal.SyntheticSeeder.SeedReport;
import gy.gov.moh.nphrl.labplatform.testsupport.LetterRows;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The synthetic Microbiology seed (plan S3b.8) at the golden anchor 2026-11-16, with the full multi-department seed,
 * started exactly as CI starts it (shares the application context and database with {@code SyntheticSeedIT} and
 * {@code ClinicalSeedIT}; every test leaves the database seeded with the default anchor): the stored rows are exactly
 * the generator's rows (isolates included), every culture passes the culture form's strict validator, every sample
 * has an active facility, no alert was raised, a reset gives identical rows, and the planted stories, the 30 rule and
 * the volumes hold through the S3b.7 AMR metrics as the Microbiology lab head sees them. From S3b.13 U4b also the
 * susceptibility results: stored equal to generated, in agreement with the attributes, their invariants, pinned letter
 * and isolate checksums, a reset giving the same letters, and the antibiogram's seeded story (row 24).
 */
@SpringBootTest(
        properties = {
            "labplatform.security.jwt-secret=fake-test-only-seed-jwt-secret-000000000000000000000",
            "labplatform.seed.user-password=fake-test-only-seed-password",
            "labplatform.seed.enabled=true",
            "labplatform.seed.anchor=" + SyntheticSeedIT.ANCHOR,
            // As SyntheticSeedIT (same context).
            "labplatform.qc.backfill.enabled=false",
            "labplatform.jobs.worker.enabled=false"
        })
@ActiveProfiles("ci")
@Import({TestcontainersConfiguration.class, SyntheticSeedIT.HookConfiguration.class})
@ExtendWith(OutputCaptureExtension.class)
class MicroSeedIT {

    private static final LocalDate ANCHOR = LocalDate.parse(SyntheticSeedIT.ANCHOR);

    /** Plan S3b.15, row 15: national blood first isolates in each complete month, at least (per-month keys). */
    private static final long MONTHLY_BLOOD_FIRST_ISOLATES = 20;

    /** Plan S3b.15, row 15: national urine first isolates in each complete month, at least (per-month keys). */
    private static final long MONTHLY_URINE_FIRST_ISOLATES = 60;

    private static final JsonMapper EXACT = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    /** Microbiology patients, samples, cultures and isolates as text, in id order (facilities by code). */
    static final String MICRO_CHECKSUM_SQL = """
            SELECT md5(
                (SELECT string_agg(concat_ws('|', p.id, p.patient_code, p.sex, p.age_band, p.region, p.is_synthetic,
                        p.created_at), ';' ORDER BY p.id) FROM patient p
                  WHERE EXISTS (SELECT 1 FROM sample s WHERE s.patient_id = p.id
                                  AND s.department_id = '01900000-0000-7000-8000-000000000103'))
                || (SELECT string_agg(concat_ws('|', s.id, s.accession_no, s.patient_id, f.code, s.collected_at,
                        s.received_at, s.priority, s.is_synthetic, s.created_at, s.version), ';' ORDER BY s.id)
                      FROM sample s JOIN facility f ON f.id = s.facility_id
                     WHERE s.department_id = '01900000-0000-7000-8000-000000000103')
                || (SELECT string_agg(concat_ws('|', id, sample_id, form_schema_id, received_at, interpretation,
                        attributes, status, entered_by, entered_at, released_at, is_synthetic, version), ';'
                        ORDER BY id) FROM result WHERE department_id = '01900000-0000-7000-8000-000000000103')
                || (SELECT string_agg(concat_ws('|', id, result_id, position, organism_code, screen_complete,
                        phenotypes, is_synthetic), ';' ORDER BY id) FROM result_isolate
                     WHERE department_id = '01900000-0000-7000-8000-000000000103'))
            """;

    /**
     * The Microbiology susceptibility results as text, in id order (S3b.13 U4b); from stage 7's M7.6 read from
     * {@code ast_result}, joined to its {@code ast_test} for the isolate, with the category in the letter's place: the
     * same text as before by construction (the same ids, letters and flags), so {@link #PINNED_LETTERS_MD5} stays.
     */
    static final String LETTERS_CHECKSUM_SQL = """
            SELECT md5(string_agg(concat_ws('|', x.id, t.isolate_id, x.department_id, x.antibiotic_code, x.category,
                                            x.is_synthetic), ';' ORDER BY x.id))
              FROM ast_result x JOIN ast_test t ON t.id = x.ast_test_id
             WHERE x.department_id = '01900000-0000-7000-8000-000000000103'
            """;

    /** The Microbiology isolates alone as text, in id order: the isolate part of {@link #MICRO_CHECKSUM_SQL}. */
    static final String ISOLATES_CHECKSUM_SQL = """
            SELECT md5(string_agg(concat_ws('|', id, result_id, position, organism_code, screen_complete, phenotypes,
                                            is_synthetic), ';' ORDER BY id))
              FROM result_isolate WHERE department_id = '01900000-0000-7000-8000-000000000103'
            """;

    /**
     * {@link #LETTERS_CHECKSUM_SQL} at the golden anchor (S3b.13 U4b, new): the seeded letters. Changing it is a
     * reviewed change (the generator's own pin is {@code MicroSeedGeneratorTest.PINNED_LETTERS_SHA256}).
     */
    private static final String PINNED_LETTERS_MD5 = "72024ca8a857fd2c2347dc7eff06a026";

    /**
     * {@link #ISOLATES_CHECKSUM_SQL} at the golden anchor (S3b.13 U4b): the isolates, which the letters must not change.
     * The isolate rows are those of main at the merge base: {@code MicroSeedGeneratorTest.theU4aPinChangedThroughTheLettersOnly}
     * proves the generator's isolates unchanged by U4a, and {@link #theStoredRowsAreExactlyTheGeneratedRowsIsolatesIncluded}
     * that the stored rows are the generator's.
     */
    private static final String PINNED_ISOLATES_MD5 = "e52abf94f3bf5ad7d93f150194bdd480";

    /** A patient (as {@code patient}) without a Microbiology sample: the clinical seed's. */
    private static final String NOT_MICRO_PATIENT = "NOT EXISTS (SELECT 1 FROM sample ms WHERE ms.patient_id ="
            + " patient.id AND ms.department_id = '01900000-0000-7000-8000-000000000103')";

    /** The clinical seed's patients, samples and results as text, in id order. */
    static final String CLINICAL_CHECKSUM_SQL = """
            SELECT md5(
                (SELECT string_agg(concat_ws('|', p.id, p.patient_code, p.sex, p.age_band, p.region, p.created_at),
                        ';' ORDER BY p.id) FROM patient p
                  WHERE NOT EXISTS (SELECT 1 FROM sample s WHERE s.patient_id = p.id
                                      AND s.department_id = '01900000-0000-7000-8000-000000000103'))
                || (SELECT string_agg(concat_ws('|', id, accession_no, patient_id, department_id, collected_at,
                        received_at, priority, facility_id, version), ';' ORDER BY id) FROM sample
                     WHERE department_id <> '01900000-0000-7000-8000-000000000103')
                || (SELECT string_agg(concat_ws('|', id, sample_id, test_definition_id, form_schema_id, received_at,
                        value_numeric, interpretation, flags, attributes, entered_at, released_at, version), ';'
                        ORDER BY id) FROM result WHERE department_id <> '01900000-0000-7000-8000-000000000103'))
            """;

    private static final Pattern NAME = Pattern.compile("\\b[A-Z][a-z]+\\s+[A-Z][a-z]+\\b");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE = Pattern.compile("(\\+\\d{1,3}[\\s-]?)?\\b\\d{3}[\\s-]?\\d{4}\\b");

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private SyntheticSeeder seeder;

    @Autowired
    private ResultForms resultForms;

    @Autowired
    private IsolateVocabularies isolateVocabularies;

    @Autowired
    private Facilities facilities;

    @Autowired
    private AccessContextBuilder accessContexts;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private MicroSeed microSeed;

    @Autowired
    private MadeUpFacilitiesSeed madeUpFacilities;

    // ---- the stored rows ----

    @Test
    void theStoredRowsAreExactlyTheGeneratedRowsIsolatesIncluded() {
        MicroSeedData expected = generated();

        assertThat(expected.samples()).hasSizeGreaterThan(3000);
        assertThat(expected.isolates()).hasSizeGreaterThan(1000);
        // Register item 19 (closed by stage 7's M7.6): each comparison is the lists' equality, as before, and a failure
        // names the table, the counts, the hash codes and the first differing row's id, never a row (a row may hold a
        // patient code or an accession number).
        assertSameRows(
                "sample",
                storedSamples(),
                expected.samples().stream()
                        .sorted(Comparator.comparing(MicroSample::id))
                        .toList(),
                MicroSample::id);
        assertSameRows(
                "result",
                storedResults(),
                expected.results().stream()
                        .sorted(Comparator.comparing(Result::id))
                        .toList(),
                Result::id);
        assertSameRows(
                "result_isolate",
                storedIsolates(),
                expected.isolates().stream()
                        .sorted(Comparator.comparing(Isolate::id))
                        .toList(),
                Isolate::id);
        assertSameRows(
                "patient",
                storedPatients(),
                expected.patients().stream()
                        .sorted(Comparator.comparing(Patient::id))
                        .toList(),
                Patient::id);
        assertThat(count("SELECT count(*) FROM result_isolate WHERE NOT is_synthetic OR department_id <> :micro"))
                .isZero();
        // S3b.13 U4b: the susceptibility results too; from stage 7's M7.6 in the new tables, each compared with the
        // generator's rows: the letters with ast_result (each with its test's isolate), the letters tests with
        // ast_test.
        assertThat(expected.susceptibilities()).hasSizeGreaterThan(5000);
        assertSameRows(
                "ast_result",
                storedSusceptibilities(),
                expected.susceptibilities().stream()
                        .sorted(Comparator.comparing(Susceptibility::id))
                        .toList(),
                Susceptibility::id);
        assertThat(expected.letterTests()).isNotEmpty();
        assertSameRows(
                "ast_test",
                storedLetterTests(),
                expected.letterTests().stream()
                        .sorted(Comparator.comparing(LetterTest::id))
                        .toList(),
                LetterTest::id);
        assertThat(count("SELECT count(*) FROM ast_test WHERE department_id = :micro AND source <> 'FORM_LETTERS'"))
                .as("the seed's tests are letters tests only")
                .isZero();
        // Every seeded day's counter is at least its highest Microbiology number (S2.14).
        Map<LocalDate, Integer> counters = new HashMap<>();
        jdbc.sql("SELECT day, last_number FROM accession_counter")
                .query((rs, n) -> Map.entry(rs.getObject("day", LocalDate.class), rs.getInt("last_number")))
                .list()
                .forEach(row -> counters.put(row.getKey(), row.getValue()));
        MicroSeed.highestSequenceByDay(expected)
                .forEach((day, sequence) -> assertThat(counters.get(day)).isGreaterThanOrEqualTo(sequence));
    }

    @Test
    void everyStoredCulturePassesTheStrictCultureFormValidatorAndWasEnteredByMicroEntry() {
        List<Result> stored = storedResults();
        List<String> invalid = inSeedTransaction(() -> {
            ResultForm culture = MicroSeed.cultureForm(resultForms);
            List<String> problems = new ArrayList<>();
            for (Result result : stored) {
                List<AttributeError> errors = resultForms.validate(culture, result.attributes());
                if (!errors.isEmpty()) {
                    problems.add(InvalidStoredAttributes.describe(culture.testCode(), errors));
                }
            }
            return problems;
        });
        // Plan M1.8: a failure prints counts, rules and schema paths only, never a stored value or member name.
        assertThat(stored.size()).as("stored results checked").isGreaterThan(3000);
        InvalidStoredAttributes.assertNoneInvalid(stored.size(), invalid);
        assertThat(jdbc.sql("""
                        SELECT DISTINCT u.username FROM result r JOIN app_user u ON u.id = r.entered_by
                         WHERE r.department_id = :micro
                        """)
                        .param("micro", SeededDepartments.MICRO_ID)
                        .query(String.class)
                        .list())
                .containsExactly("micro.entry");
        // Ownership: isolates, results and samples of the same department; results on the current culture form.
        assertThat(count("""
                        SELECT count(*) FROM result_isolate i JOIN result r ON r.id = i.result_id
                          JOIN sample s ON s.id = r.sample_id JOIN test_definition t ON t.id = r.test_definition_id
                         WHERE i.department_id = :micro
                           AND (r.department_id <> :micro OR s.department_id <> :micro OR t.code <> 'culture'
                                OR t.current_form_schema_id <> r.form_schema_id OR r.interpretation <> 'ORGANISM_ISOLATED')
                        """)).isZero();
    }

    @Test
    void codedPatientsOnlyAndNoTextLooksLikeAnIdentifier() {
        List<String> texts = new ArrayList<>();
        texts.addAll(jdbc.sql("""
                        SELECT concat_ws(' ', p.patient_code, p.sex, p.age_band, p.region) FROM patient p
                         WHERE EXISTS (SELECT 1 FROM sample s WHERE s.patient_id = p.id AND s.department_id = :micro)
                        """)
                .param("micro", SeededDepartments.MICRO_ID)
                .query(String.class)
                .list());
        texts.addAll(jdbc.sql("SELECT concat_ws(' ', accession_no, priority) FROM sample WHERE department_id = :micro")
                .param("micro", SeededDepartments.MICRO_ID)
                .query(String.class)
                .list());
        texts.addAll(jdbc.sql("SELECT attributes::text FROM result WHERE department_id = :micro")
                .param("micro", SeededDepartments.MICRO_ID)
                .query(String.class)
                .list());
        // Plan M1.8 (C30): a failure prints counts and categories only, never a stored text (it may hold an accession
        // number or a patient code). The patterns and the texts scanned are unchanged.
        assertThat(texts.size()).as("stored texts scanned").isGreaterThan(9000);
        LooksLikePersonalData.scan(
                        texts,
                        List.of(
                                new LooksLikePersonalData.Check(LooksLikePersonalData.NAME, NAME),
                                new LooksLikePersonalData.Check(LooksLikePersonalData.EMAIL_ADDRESS, EMAIL),
                                new LooksLikePersonalData.Check(LooksLikePersonalData.PHONE_NUMBER, PHONE)))
                .assertNoneMatch();
        assertThat(count("""
                        SELECT count(*) FROM patient p
                         WHERE EXISTS (SELECT 1 FROM sample s WHERE s.patient_id = p.id AND s.department_id = :micro)
                           AND (p.patient_code !~ '^P-[2-9A-HJKMNP-Z]{6}$' OR NOT p.is_synthetic)
                        """)).isZero();
        // Microbiology patients have no sample in another department (codes never shared with the clinical seed).
        assertThat(count("""
                        SELECT count(*) FROM sample a JOIN sample b ON a.patient_id = b.patient_id
                         WHERE a.department_id = :micro AND b.department_id <> :micro
                        """)).isZero();
    }

    // ---- facilities, alerts, the stories through the metrics ----

    @Test
    void everySampleHasAnActiveFacilityAndTheSeedRaisedNoAlert() {
        stories().facilitiesAndNoAlerts(jdbc);
    }

    /**
     * Plan S3b.11 (acceptance row 14): the seeded CRE cluster raises nothing. The seed writes cultures with plain JDBC
     * and never publishes {@code ResistancePhenotypesRecorded} (only result entry constructs it, architecture test), so
     * there is no publication for the CRE alert listener, no alert and no notification.
     */
    @Test
    void theSeededCreCulturesRaiseNoAlertAndPublishNothingForTheCreListener() {
        assertThat(count("""
                        SELECT count(*) FROM result_isolate
                         WHERE department_id = :micro AND 'CRE' = ANY(phenotypes)
                        """)).as("the seed has CRE isolates").isPositive();
        assertThat(jdbc.sql("SELECT count(*) FROM event_publication WHERE listener_id LIKE '%CreAlertListener%'")
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM alert_event")
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM notification")
                        .query(Long.class)
                        .single())
                .isZero();
    }

    @Test
    void theEsblRiseShowsThroughTheMetrics() {
        stories().esblRise();
    }

    @Test
    void theCreClusterShowsThroughTheMetrics() {
        stories().creCluster(false);
    }

    @Test
    void theContaminationStoryShowsThroughTheMetrics() {
        stories().contamination();
    }

    @Test
    void theThirtyRuleIsVisible() {
        stories().thirtyRule();
    }

    @Test
    void weekdayVolumesAndTheIsolateYieldAreInTheirBands() {
        stories().volumes(jdbc, true);
    }

    /**
     * Plan S3b.15, acceptance row 15 (no generator change): over the 180 days ending at the golden anchor (21 May to 16
     * Nov 2026; June to October are the complete months), {@code amr.organisms} as the Microbiology lab head sees it
     * gives every complete month at least {@value #MONTHLY_BLOOD_FIRST_ISOLATES} blood and at least
     * {@value #MONTHLY_URINE_FIRST_ISOLATES} urine first isolates nationally (per-month keys, {@code months[].total}),
     * and at {@code DEMO-A} the ESBL story's planted <i>Klebsiella pneumoniae</i> (up to {@value
     * MicroSeedGenerator#ESBL_PLANTS} over the last 60 days) lifts October's all-specimens count (per-month key) above
     * the mean of June, July and August. The figures are printed ({@code [seed organisms]}) before they are checked.
     */
    @Test
    void organismsByMonthHaveEnoughBloodAndUrineAndShowTheKlebsiellaRiseAtDemoA() {
        AmrMetricsProbe probe = new AmrMetricsProbe(context);
        AccessContext head = access("micro.head");
        String[] window = stories().window(0, SeedContext.DAYS - 1);
        assertThat(window).containsExactly("2026-05-21", "2026-11-16");

        JsonNode national = probe.organisms(head, null, window[0], window[1], null);
        JsonNode demoA = probe.organisms(head, null, window[0], window[1], "DEMO-A");
        assertThat(national.path("facility").isNull()).isTrue();
        assertThat(demoA.path("facility").asString()).isEqualTo("DEMO-A");

        List<String> keys = new ArrayList<>();
        national.path("months").forEach(month -> keys.add(month.path("key").asString()));
        assertThat(keys).containsExactly("2026-05", "2026-06", "2026-07", "2026-08", "2026-09", "2026-10", "2026-11");
        JsonNode klebsiella = organism(demoA, "KLEBSIELLA_PNEUMONIAE");
        for (int i = 0; i < keys.size(); i++) {
            JsonNode month = national.path("months").get(i);
            JsonNode total = month.path("total");
            System.out.printf(
                    "[seed organisms] %s (%s to %s): national all %d, blood %d, urine %d, other %d;"
                            + " DEMO-A K. pneumoniae all %d%n",
                    month.path("key").asString(),
                    month.path("firstDay").asString(),
                    month.path("lastDay").asString(),
                    total.path("all").asLong(),
                    total.path("blood").asLong(),
                    total.path("urine").asLong(),
                    total.path("other").asLong(),
                    klebsiella.path("byMonth").get(i).path("all").asLong());
        }

        for (int i = 1; i <= 5; i++) {
            JsonNode month = national.path("months").get(i);
            LocalDate first = LocalDate.parse(month.path("firstDay").asString());
            assertThat(first.getDayOfMonth())
                    .as("%s is a complete month", keys.get(i))
                    .isEqualTo(1);
            assertThat(LocalDate.parse(month.path("lastDay").asString()))
                    .as("%s is a complete month", keys.get(i))
                    .isEqualTo(first.withDayOfMonth(first.lengthOfMonth()));
            assertThat(month.path("total").path("blood").asLong())
                    .as("national blood first isolates in %s", keys.get(i))
                    .isGreaterThanOrEqualTo(MONTHLY_BLOOD_FIRST_ISOLATES);
            assertThat(month.path("total").path("urine").asLong())
                    .as("national urine first isolates in %s", keys.get(i))
                    .isGreaterThanOrEqualTo(MONTHLY_URINE_FIRST_ISOLATES);
        }

        JsonNode byMonth = klebsiella.path("byMonth");
        assertThat(byMonth.size()).isEqualTo(keys.size());
        long june = byMonth.get(keys.indexOf("2026-06")).path("all").asLong();
        long july = byMonth.get(keys.indexOf("2026-07")).path("all").asLong();
        long august = byMonth.get(keys.indexOf("2026-08")).path("all").asLong();
        long october = byMonth.get(keys.indexOf("2026-10")).path("all").asLong();
        // october > (june + july + august) / 3, in whole numbers.
        assertThat(3 * october)
                .as(
                        "DEMO-A K. pneumoniae in October (%d) above the mean of June to August (%d, %d, %d)",
                        october, june, july, august)
                .isGreaterThan(june + july + august);
    }

    // ---- determinism ----

    @Test
    void aResetGivesIdenticalMicrobiologyRows() {
        String before = checksum();
        String letters = lettersChecksum();
        long samples = count("SELECT count(*) FROM sample WHERE department_id = :micro");
        long isolates = count("SELECT count(*) FROM result_isolate WHERE department_id = :micro");
        long susceptibilities = letterCount();
        assertThat(susceptibilities).isGreaterThan(5000);

        SeedReport report = seeder.run(ANCHOR, true);

        ComponentReport micro = report.component("micro");
        assertThat(micro.written()).isTrue();
        assertThat(micro.deleted())
                .containsEntry("samples", samples)
                .containsEntry("isolates", isolates)
                .containsEntry(MicroSeed.LETTERS, susceptibilities);
        assertThat(micro.counts())
                .containsEntry("samples", samples)
                .containsEntry("isolates", isolates)
                .containsEntry(MicroSeed.LETTERS, susceptibilities);
        // S3b.13 U4b: the same letters again.
        assertThat(lettersChecksum()).isEqualTo(letters);
        assertThat(jdbc.sql(ISOLATES_CHECKSUM_SQL).query(String.class).single()).isEqualTo(PINNED_ISOLATES_MD5);
        assertThat(letters).isEqualTo(PINNED_LETTERS_MD5);
        assertThat(report.component("clinical").deleted()).containsEntry("result isolates", 0L);
        // The made-up facilities go last, after every component's samples, and come back first (privacy review S3).
        ComponentReport madeUp = report.component("facilities");
        assertThat(madeUp.deleted()).containsExactly(Map.entry("made-up facilities", 3L));
        assertThat(madeUp.counts()).containsExactly(Map.entry("made-up facilities", 3L));
        assertThat(report.components())
                .extracting(ComponentReport::name)
                // Stage 5, S5.3: the imports component (seeds nothing) sits between clinical and micro.
                .startsWith("facilities", "clinical", "imports", "micro", "qc");
        assertThat(checksum()).isEqualTo(before);
        assertThat(count("SELECT count(*) FROM alert_event")).isZero();
        assertThat(count("SELECT count(*) FROM facility WHERE is_synthetic AND active"))
                .isEqualTo(3);
    }

    /**
     * S3b.13 U1d follow-up: susceptibility results saved on seeded isolates (synthetic, as result entry writes them in
     * the MVP) do not stop a reset with the same anchor: they are deleted before their isolates, and the reset leaves
     * none of them behind and identical Microbiology rows. From U4b the seed writes letters itself, so the extra ones
     * go on isolates the seed left without letters (unscreened or without a panel; a seeded isolate already holds CIP),
     * the reset deletes the seeded letters and the three, and writes exactly the seeded letters again.
     */
    @Test
    void aResetAfterSusceptibilityResultsWereSavedSucceedsAndLeavesNoneBehind() {
        String before = checksum();
        String letters = lettersChecksum();
        long seededLetters = letterCount();
        List<UUID> seeded = isolatesWithoutLetters(2);
        assertThat(seeded).hasSize(2);
        insertLetter(seeded.get(0), "CIP", "S", true);
        insertLetter(seeded.get(0), "IPM", "R", true);
        insertLetter(seeded.get(1), "CIP", "I", true);

        SeedReport report = seeder.run(ANCHOR, true);

        assertThat(report.component("micro").deleted()).containsEntry(MicroSeed.LETTERS, seededLetters + 3);
        assertThat(jdbc.sql("""
                                SELECT count(*) FROM ast_result x JOIN ast_test t ON t.id = x.ast_test_id
                                 WHERE t.isolate_id IN (:ids)
                                """).param("ids", seeded).query(Long.class).single())
                .isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM ast_test WHERE isolate_id IN (:ids)")
                        .param("ids", seeded)
                        .query(Long.class)
                        .single())
                .as("nor their letters tests")
                .isZero();
        assertThat(letterCount()).isEqualTo(seededLetters);
        assertThat(lettersChecksum()).isEqualTo(letters);
        assertThat(checksum()).isEqualTo(before);
    }

    /**
     * S3b.13 U1d follow-up: a non-synthetic susceptibility result makes the seed refuse to write or delete anything, as
     * for every other demo-data table.
     */
    @Test
    void aNonSyntheticSusceptibilityResultMakesTheSeedRefuse() {
        String before = checksum();
        String letters = lettersChecksum();
        long seededLetters = letterCount();
        long seededTests = count("SELECT count(*) FROM ast_test");
        // S3b.13 U4b: on an isolate the seed left without letters (a seeded isolate may already hold CIP).
        UUID isolate = isolatesWithoutLetters(1).getFirst();
        insertLetter(isolate, "CIP", "S", false);
        try {
            assertThatThrownBy(() -> seeder.run(ANCHOR, true))
                    .isInstanceOf(SeedRefusedException.class)
                    .hasMessage("The database holds rows that are not synthetic, so the synthetic seed refuses to"
                            + " write or delete anything.");
            assertThat(checksum()).isEqualTo(before);
            // Nothing deleted or written: the seeded letters and the one non-synthetic row, in the new tables (stage 7,
            // M7.6: the old table's two counts moved here, where the review of unit M7-U1, code 6, counted them too).
            assertThat(count("SELECT count(*) FROM ast_result")).isEqualTo(seededLetters + 1);
            assertThat(count("SELECT count(*) FROM ast_result WHERE NOT is_synthetic"))
                    .isEqualTo(1);
            assertThat(count("SELECT count(*) FROM ast_test")).isEqualTo(seededTests + 1);
        } finally {
            // Both tables (stage 7, M7.3): the one letter's old row, its ast_result row and the isolate's letters test.
            LetterRows.deleteForIsolates(jdbc, List.of(isolate));
        }
        assertThat(lettersChecksum()).isEqualTo(letters);
    }

    /**
     * Stage 7 (review of unit M7-U1, code 6 and privacy 1): a non-synthetic row that exists only in the new tables (a
     * letters test and its result under a seeded isolate without letters, no old row) makes the seed refuse, as for
     * every other demo-data table, and nothing is deleted or written.
     */
    @Test
    void aNonSyntheticRowOnlyInTheNewTablesMakesTheSeedRefuse() {
        String before = checksum();
        long seededTests = count("SELECT count(*) FROM ast_test");
        long seededResults = count("SELECT count(*) FROM ast_result");
        UUID isolate = isolatesWithoutLetters(1).getFirst();
        UUID test = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO ast_test (id, department_id, isolate_id, source, card_code,
                                              interpretation_setting_id, recorded_at, recorded_by, is_synthetic)
                        SELECT :test, i.department_id, i.id, 'FORM_LETTERS', NULL, s.id, r.entered_at, r.entered_by,
                               false
                          FROM result_isolate i JOIN result r ON r.id = i.result_id
                          JOIN interpretation_setting s
                            ON s.department_id = i.department_id AND s.standard = 'CLSI'
                           AND s.guideline_text = :statement AND s.origin = 'FORM_STATEMENT'
                           AND s.parameter_set_name IS NULL AND s.parameter_set_modified_on IS NULL
                           AND s.software_version IS NULL
                         WHERE i.id = :isolate
                        """)
                .param("test", test)
                .param("statement", MicroSeedGenerator.FORM_STATEMENT)
                .param("isolate", isolate)
                .update();
        jdbc.sql("""
                        INSERT INTO ast_result (id, ast_test_id, department_id, antibiotic_code, outcome, category,
                                                method, reported, is_synthetic)
                        VALUES (:id, :test, :micro, 'CIP', 'TESTED', 'S', 'NOT_RECORDED', 'REPORTED', false)
                        """)
                .param("id", UUID.randomUUID())
                .param("test", test)
                .param("micro", SeededDepartments.MICRO_ID)
                .update();
        // Stage 7, M7.6 (Erratum 1 to 5f, Y30): the letters' checksum reads ast_result, all of Microbiology's rows, so
        // it is taken after this case's own row; the refused seed must leave it as it is.
        String letters = lettersChecksum();
        try {
            assertThat(count("SELECT count(*) FROM result_isolate_susceptibility WHERE NOT is_synthetic"))
                    .as("no old row: only the new tables hold the non-synthetic row")
                    .isZero();
            assertThatThrownBy(() -> seeder.run(ANCHOR, true))
                    .isInstanceOf(SeedRefusedException.class)
                    .hasMessage("The database holds rows that are not synthetic, so the synthetic seed refuses to"
                            + " write or delete anything.");
            assertThat(checksum()).isEqualTo(before);
            assertThat(lettersChecksum()).isEqualTo(letters);
            assertThat(count("SELECT count(*) FROM ast_test")).isEqualTo(seededTests + 1);
            assertThat(count("SELECT count(*) FROM ast_result")).isEqualTo(seededResults + 1);
        } finally {
            LetterRows.deleteForIsolates(jdbc, List.of(isolate));
        }
        assertThat(count("SELECT count(*) FROM ast_test")).isEqualTo(seededTests);
        assertThat(count("SELECT count(*) FROM ast_result")).isEqualTo(seededResults);
    }

    /**
     * Stage 7 (review of unit M7-U1, code 6): when the interpretation setting the seed's letters tests cite is missing,
     * {@code SeedJdbc.insertLetterTests} refuses and the whole seed run rolls back, its reset included, so nothing is
     * deleted or written. The setting's text is changed for the length of the case (it cannot be deleted: the seeded
     * tests refer to it) and put back in {@code finally}.
     */
    @Test
    void aMissingSettingMakesTheSeedRefuseAndWriteNothing() {
        String before = checksum();
        String letters = lettersChecksum();
        long tests = count("SELECT count(*) FROM ast_test");
        long results = count("SELECT count(*) FROM ast_result");
        String renamed = "Renamed for a test";
        rename(MicroSeedGenerator.FORM_STATEMENT, renamed);
        try {
            Throwable refused = catchThrowable(() -> seeder.run(ANCHOR, true));

            assertThat(refused)
                    .isNotNull()
                    .hasStackTraceContaining(
                            "A seeded letters test or result could not be written, so the synthetic seed writes"
                                    + " nothing.");
        } finally {
            rename(renamed, MicroSeedGenerator.FORM_STATEMENT);
        }
        assertThat(checksum()).isEqualTo(before);
        assertThat(lettersChecksum()).isEqualTo(letters);
        assertThat(count("SELECT count(*) FROM ast_test")).isEqualTo(tests);
        assertThat(count("SELECT count(*) FROM ast_result")).isEqualTo(results);
    }

    /** Microbiology's form-statement setting, renamed from {@code from} to {@code to} (exactly one row). */
    private void rename(String from, String to) {
        assertThat(jdbc.sql("""
                                UPDATE interpretation_setting SET guideline_text = :to
                                 WHERE department_id = :micro AND standard = 'CLSI' AND guideline_text = :from
                                   AND origin = 'FORM_STATEMENT' AND parameter_set_name IS NULL
                                   AND parameter_set_modified_on IS NULL AND software_version IS NULL
                                """)
                        .param("to", to)
                        .param("from", from)
                        .param("micro", SeededDepartments.MICRO_ID)
                        .update())
                .isEqualTo(1);
    }

    /**
     * Up to {@code limit} seeded Microbiology isolates without susceptibility results, in id order: from stage 7's M7.6
     * those with no susceptibility test (the seed writes a letters test exactly for an isolate with letters).
     */
    private List<UUID> isolatesWithoutLetters(int limit) {
        return jdbc.sql("""
                        SELECT i.id FROM result_isolate i
                         WHERE i.department_id = :micro
                           AND NOT EXISTS (SELECT 1 FROM ast_test t WHERE t.isolate_id = i.id)
                         ORDER BY i.id LIMIT :limit
                        """)
                .param("micro", SeededDepartments.MICRO_ID)
                .param("limit", limit)
                .query(UUID.class)
                .list();
    }

    /**
     * One susceptibility result of a Microbiology isolate, by plain SQL in both tables (stage 7, M7.3: through
     * {@link LetterRows}, the old row and its copy with the same id); returns its id.
     */
    private UUID insertLetter(UUID isolate, String code, String letter, boolean synthetic) {
        return LetterRows.insert(jdbc, isolate, SeededDepartments.MICRO_ID, code, letter, synthetic);
    }

    /**
     * D66 and the S3b.8 review: the Microbiology reset alone deletes its own rows and its own patients, and nothing of
     * the clinical seed; the made-up facilities stay until the reset of the facilities themselves, after every sample,
     * which removes all three (none left behind), and a seed restores them and identical Microbiology rows.
     */
    @Test
    void aMicrobiologyResetLeavesTheClinicalRowsAloneAndTheFacilitiesResetRemovesTheMadeUpFacilities() {
        String micro = checksum();
        String letters = lettersChecksum();
        String clinical = clinicalChecksum();
        long clinicalPatients = count("SELECT count(*) FROM patient WHERE " + NOT_MICRO_PATIENT);
        // Stage 7, M7.6a: the new tables' synthetic rows first, committed, with this context's client (5f (h)'s owner
        // rule moves the call later), so the delete below meets no susceptibility test, before step M7.7a and after it.
        LetterRows.deleteSyntheticOfDepartment(jdbc, SeededDepartments.MICRO_ID);

        inSeedScope(() -> microSeed.deleteSynthetic());

        assertThat(count("SELECT count(*) FROM sample WHERE department_id = :micro"))
                .isZero();
        // The set-up line has emptied ast_result already, so the letters say nothing of the component's delete; the
        // isolates do, before step M7.7a and after it (review of unit M7-U2b, round 1).
        assertThat(count("SELECT count(*) FROM result_isolate WHERE department_id = :micro"))
                .isZero();
        assertThat(letterCount()).isZero();
        assertThat(clinicalChecksum()).isEqualTo(clinical);
        assertThat(count("SELECT count(*) FROM patient")).isEqualTo(clinicalPatients);
        assertThat(count("SELECT count(*) FROM facility WHERE is_synthetic")).isEqualTo(3);

        Map<String, Long> deleted = inSeedScope(() -> madeUpFacilities.deleteSynthetic());

        assertThat(deleted).containsExactly(Map.entry("made-up facilities", 3L));
        assertThat(count("SELECT count(*) FROM facility WHERE is_synthetic")).isZero();
        assertThat(count("SELECT count(*) FROM facility")).isEqualTo(10);
        assertThat(clinicalChecksum()).isEqualTo(clinical);

        inSeedScope(() -> madeUpFacilities.seed(SeedContext.of(ANCHOR)));
        inSeedScope(() -> microSeed.seed(SeedContext.of(ANCHOR)));

        assertThat(checksum()).isEqualTo(micro);
        assertThat(lettersChecksum()).isEqualTo(letters);
        assertThat(clinicalChecksum()).isEqualTo(clinical);
        assertThat(jdbc.sql("SELECT code FROM facility WHERE is_synthetic AND active ORDER BY code")
                        .query(String.class)
                        .list())
                .containsExactly("DEMO-A", "DEMO-B", "DEMO-C");
    }

    /**
     * Code review, round 2: a real (non-synthetic) facility with a made-up facility's code makes the Microbiology seed
     * fail; the real row is unchanged and nothing of the seed is written.
     */
    @Test
    void aRealFacilityWithAMadeUpCodeMakesTheSeedFailAndStaysUnchanged() {
        String micro = checksum();
        // Stage 7, M7.6a: as in the Microbiology reset case above.
        LetterRows.deleteSyntheticOfDepartment(jdbc, SeededDepartments.MICRO_ID);
        inSeedScope(() -> microSeed.deleteSynthetic());
        inSeedScope(() -> madeUpFacilities.deleteSynthetic());
        jdbc.sql("""
                        INSERT INTO facility (id, code, name, region, active, version, is_synthetic)
                        VALUES (:id, 'DEMO-A', 'Real facility with a reserved code (test only)', 7, false, 4, false)
                        """).param("id", UUID.randomUUID()).update();
        String row = "SELECT name || '|' || region || '|' || active || '|' || version || '|' || is_synthetic"
                + " FROM facility WHERE code = 'DEMO-A'";
        try {
            assertThatThrownBy(() -> seeder.run(ANCHOR, false))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("A made-up facility's code belongs to a real facility, so the synthetic seed writes"
                            + " nothing.");

            assertThat(jdbc.sql(row).query(String.class).single())
                    .isEqualTo("Real facility with a reserved code (test only)|7|false|4|false");
            assertThat(count("SELECT count(*) FROM sample WHERE department_id = :micro"))
                    .isZero();
            assertThat(count("SELECT count(*) FROM result_isolate")).isZero();
            assertThat(count("SELECT count(*) FROM facility WHERE is_synthetic"))
                    .isZero();
        } finally {
            jdbc.sql("DELETE FROM facility WHERE code = 'DEMO-A' AND NOT is_synthetic")
                    .update();
            seeder.run(ANCHOR, false);
        }
        assertThat(checksum()).isEqualTo(micro);
    }

    /**
     * Code review, round 2: a database whose synthetic Microbiology samples exist without the made-up facilities was
     * seeded before they existed (its stories sit at real facilities); the seed refuses with a clear message and
     * writes nothing. A reset then restores the rows.
     */
    @Test
    void aDatabaseSeededBeforeTheMadeUpFacilitiesIsRefused() {
        String micro = checksum();
        String clinical = clinicalChecksum();
        try {
            jdbc.sql("""
                            UPDATE sample SET facility_id = (SELECT id FROM facility WHERE code = 'GPH')
                             WHERE department_id = :micro
                            """).param("micro", SeededDepartments.MICRO_ID).update();
            jdbc.sql("DELETE FROM facility WHERE is_synthetic").update();
            long gph = count("""
                    SELECT count(*) FROM sample s JOIN facility f ON f.id = s.facility_id
                     WHERE s.department_id = :micro AND f.code = 'GPH'""");

            assertThatThrownBy(() -> seeder.run(ANCHOR, false))
                    .isInstanceOf(SeedRefusedException.class)
                    .hasMessage("This database was seeded before the made-up facilities existed; reset and seed"
                            + " again (dev or ci), or start from an empty database (demo).");

            assertThat(count("SELECT count(*) FROM facility WHERE is_synthetic"))
                    .isZero();
            assertThat(count("""
                            SELECT count(*) FROM sample s JOIN facility f ON f.id = s.facility_id
                             WHERE s.department_id = :micro AND f.code = 'GPH'""")).as("nothing written or deleted").isEqualTo(gph);
        } finally {
            seeder.run(ANCHOR, true);
        }
        assertThat(checksum()).isEqualTo(micro);
        assertThat(clinicalChecksum()).isEqualTo(clinical);
        assertThat(count("SELECT count(*) FROM facility WHERE is_synthetic")).isEqualTo(3);
    }

    /**
     * S3b.8 review: a database seeded before the Microbiology seed existed (clinical data present, Microbiology
     * missing) gets the Microbiology data from a seed run without reset; the clinical rows stay as they are, no patient
     * code is shared, and each seeded day's accession counter is at least its highest Microbiology number (7001 on).
     */
    @Test
    void aSeedWithoutResetAddsMicrobiologyToADatabaseSeededBeforeIt() {
        String micro = checksum();
        String letters = lettersChecksum();
        String clinical = clinicalChecksum();
        // Stage 7, M7.6a: as in the Microbiology reset case above.
        LetterRows.deleteSyntheticOfDepartment(jdbc, SeededDepartments.MICRO_ID);
        inSeedScope(() -> microSeed.deleteSynthetic());

        SeedReport report = seeder.run(ANCHOR, false);

        assertThat(report.component("clinical").written()).isFalse();
        assertThat(report.component("qc").written()).isFalse();
        assertThat(report.component("micro").written()).isTrue();
        assertThat(clinicalChecksum()).isEqualTo(clinical);
        assertThat(checksum()).isEqualTo(micro);
        assertThat(lettersChecksum()).isEqualTo(letters);
        assertThat(count("""
                        SELECT count(*) FROM (SELECT patient_code FROM patient GROUP BY patient_code
                                               HAVING count(*) > 1) duplicated
                        """)).isZero();
        assertThat(count("""
                        SELECT count(*) FROM sample a JOIN sample b ON a.patient_id = b.patient_id
                         WHERE a.department_id = :micro AND b.department_id <> :micro
                        """)).isZero();
        assertThat(count("""
                        SELECT count(*) FROM sample s
                          JOIN accession_counter c
                            ON c.day = (s.received_at AT TIME ZONE 'America/Guyana')::date
                         WHERE s.department_id = :micro
                           AND (c.last_number < 7001
                                OR c.last_number < substring(s.accession_no from 14 for 4)::int)
                        """)).isZero();
        assertThat(count("""
                        SELECT count(DISTINCT (received_at AT TIME ZONE 'America/Guyana')::date) FROM sample s
                         WHERE s.department_id = :micro
                           AND NOT EXISTS (SELECT 1 FROM accession_counter c
                                            WHERE c.day = (s.received_at AT TIME ZONE 'America/Guyana')::date)
                        """)).isZero();
    }

    // ---- susceptibility results and the antibiogram (S3b.13 U4b) ----

    /** Rows 22 and 23, seeded halves: the stored letters agree with the attributes and hold every invariant. */
    @Test
    void theSeededLettersAgreeWithTheAttributesAndHoldTheirInvariants() {
        stories().seededLetters(jdbc);
    }

    /**
     * Row 24 (golden anchor) through {@code amr.antibiogram} as the Microbiology lab head sees it: over the 180 days,
     * every national E. coli cell is a percentage; DEMO-A's K. pneumoniae CXM cell is a percentage below the national
     * one (the ESBL story); over the last 30 days at least one cell has too few isolates; no letter on a urine-only code
     * was left out (the seed writes those on urine only). Row 14 on seeded data: the first isolates equal
     * {@code amr.top_organisms} nationally and at DEMO-A, over 180 and 30 days. The figures are printed
     * ({@code [seed antibiogram]}) before they are checked.
     */
    @Test
    void theAntibiogramShowsTheSeededLettersAndAgreesWithTopOrganisms() {
        AmrMetricsProbe probe = new AmrMetricsProbe(context);
        AccessContext head = access("micro.head");
        MicroStoryAssertions stories = stories();
        String[] half = stories.window(0, SeedContext.DAYS - 1);
        String[] month = stories.window(SeedContext.DAYS - 30, SeedContext.DAYS - 1);
        assertThat(half).containsExactly("2026-05-21", "2026-11-16");

        JsonNode national = probe.antibiogram(head, null, half[0], half[1], null);
        JsonNode demoA = probe.antibiogram(head, null, half[0], half[1], "DEMO-A");
        JsonNode national30 = probe.antibiogram(head, null, month[0], month[1], null);
        JsonNode demoA30 = probe.antibiogram(head, null, month[0], month[1], "DEMO-A");
        for (JsonNode answer : List.of(national, demoA, national30, demoA30)) {
            System.out.printf(
                    "[seed antibiogram] %s %s to %s: %s%n",
                    answer.path("facility").isNull()
                            ? "national"
                            : answer.path("facility").asString(),
                    answer.path("range").path("firstDay").asString(),
                    answer.path("range").path("lastDay").asString(),
                    antibiogramSummary(answer));
        }

        JsonNode ecoli = antibiogramRow(national, "ESCHERICHIA_COLI");
        assertThat(ecoli.path("cells")).hasSize(11);
        ecoli.path("cells")
                .forEach(cell -> assertThat(cell.path("state").asString())
                        .as("national E. coli %s", cell.path("antibiotic").asString())
                        .isEqualTo("PERCENT"));
        JsonNode demoCxm = antibiogramCell(antibiogramRow(demoA, "KLEBSIELLA_PNEUMONIAE"), "CXM");
        JsonNode nationalCxm = antibiogramCell(antibiogramRow(national, "KLEBSIELLA_PNEUMONIAE"), "CXM");
        assertThat(demoCxm.path("state").asString()).isEqualTo("PERCENT");
        assertThat(nationalCxm.path("state").asString()).isEqualTo("PERCENT");
        assertThat(demoCxm.path("susceptibleShare").asDouble())
                .as("DEMO-A K. pneumoniae CXM below national")
                .isLessThan(nationalCxm.path("susceptibleShare").asDouble());
        List<String> states30 = new ArrayList<>();
        national30
                .path("panels")
                .forEach(panel -> panel.path("organisms")
                        .forEach(row -> row.path("cells")
                                .forEach(cell -> states30.add(cell.path("state").asString()))));
        assertThat(states30).contains("TOO_FEW_ISOLATES");
        for (JsonNode answer : List.of(national, demoA, national30, demoA30)) {
            assertThat(answer.path("excludedNonUrine").asLong()).isZero();
        }

        stories.antibiogramAgreesWithTopOrganisms(national, half, null);
        stories.antibiogramAgreesWithTopOrganisms(demoA, half, "DEMO-A");
        stories.antibiogramAgreesWithTopOrganisms(national30, month, null);
        stories.antibiogramAgreesWithTopOrganisms(demoA30, month, "DEMO-A");
    }

    private static JsonNode antibiogramRow(JsonNode answer, String organism) {
        for (JsonNode panel : answer.path("panels")) {
            for (JsonNode row : panel.path("organisms")) {
                if (row.path("code").asString().equals(organism)) {
                    return row;
                }
            }
        }
        throw new AssertionError("no antibiogram row " + organism);
    }

    private static JsonNode antibiogramCell(JsonNode row, String antibiotic) {
        for (JsonNode cell : row.path("cells")) {
            if (cell.path("antibiotic").asString().equals(antibiotic)) {
                return cell;
            }
        }
        throw new AssertionError("no antibiogram cell " + antibiotic);
    }

    /** Per organism its first isolates and per cell its state and tested count (aggregates only). */
    private static String antibiogramSummary(JsonNode answer) {
        StringBuilder text = new StringBuilder();
        for (JsonNode panel : answer.path("panels")) {
            for (JsonNode row : panel.path("organisms")) {
                text.append(row.path("code").asString())
                        .append(' ')
                        .append(row.path("firstIsolates").asLong())
                        .append(" [");
                row.path("cells")
                        .forEach(cell -> text.append(cell.path("antibiotic").asString())
                                .append(' ')
                                .append(cell.path("state").asString())
                                .append(' ')
                                .append(cell.path("tested").asLong())
                                .append("; "));
                text.append("] ");
            }
        }
        return text.toString();
    }

    /** The made-up story facilities, and no CRE and no contaminated culture at a real one (D66). */
    @Test
    void theStoriesSitAtTheMadeUpFacilities() {
        stories().storiesSitAtMadeUpFacilities(jdbc);
    }

    /** Privacy review, round 2: no real facility's ESBL or MRSA share stands out. */
    @Test
    void noRealFacilitysResistanceStandsOut() {
        stories().realFacilitiesShowNoResistanceThatStandsOut();
    }

    /** Privacy review: the seeded AMR figures are the Director's and Microbiology's, never a Haem/Chem user's. */
    @Test
    void aHaemChemUserIsDeniedTheSeededAmrFiguresWhileTheDirectorSeesThem() {
        AmrMetricsProbe probe = new AmrMetricsProbe(context);
        String[] window = stories().window(0, 179);

        // Microbiology is a department the Haem/Chem head does not know: 404, the same answer as for one that does
        // not exist (AmrMetricsService.authorised).
        Throwable refused = catchThrowable(
                () -> probe.metric(access("haemchem.head"), "amr.cultures", null, window[0], window[1], null, null));
        assertThat(refused).isInstanceOf(ErrorResponseException.class);
        assertThat(((ErrorResponseException) refused).getStatusCode().value()).isEqualTo(404);
        JsonNode director = probe.metric(access("director"), "amr.cultures", null, window[0], window[1], null, null);
        assertThat(director.path("value").path("count").asLong()).isGreaterThan(3000);
    }

    // ---- helpers ----

    /** The organism {@code code} of an {@code amr.organisms} answer (failing when it is not listed). */
    private static JsonNode organism(JsonNode answer, String code) {
        for (JsonNode organism : answer.path("organisms")) {
            if (organism.path("code").asString().equals(code)) {
                return organism;
            }
        }
        throw new AssertionError("no organism " + code + " in the answer");
    }

    private AccessContext access(String username) {
        return accessContexts
                .forUser(jdbc.sql("SELECT id FROM app_user WHERE username = :username")
                        .param("username", username)
                        .query(UUID.class)
                        .single())
                .orElseThrow()
                .access();
    }

    /** Runs {@code work} as the seed does: the seed's own scope and one committed transaction. */
    private <T> T inSeedScope(Supplier<T> work) {
        return AccessContextHolder.callInSystemScope(
                SeedJdbc.SCOPE_REASON, () -> new TransactionTemplate(transactionManager).execute(status -> work.get()));
    }

    private String clinicalChecksum() {
        return jdbc.sql(CLINICAL_CHECKSUM_SQL).query(String.class).single();
    }

    private MicroStoryAssertions stories() {
        AmrMetricsProbe probe = new AmrMetricsProbe(context);
        AccessContext head = accessContexts
                .forUser(jdbc.sql("SELECT id FROM app_user WHERE username = 'micro.head'")
                        .query(UUID.class)
                        .single())
                .orElseThrow()
                .access();
        return new MicroStoryAssertions(
                ANCHOR,
                (metric, range, from, to, groupBy, facility) ->
                        probe.metric(head, metric, range, from, to, groupBy, facility));
    }

    /** The generator's rows for this database: its culture form and facilities, the clinical patients' codes taken. */
    private MicroSeedData generated() {
        Set<String> clinicalCodes = new HashSet<>(jdbc.sql("""
                        SELECT p.patient_code FROM patient p
                         WHERE NOT EXISTS (SELECT 1 FROM sample s WHERE s.patient_id = p.id AND s.department_id = :micro)
                        """)
                .param("micro", SeededDepartments.MICRO_ID)
                .query(String.class)
                .list());
        return inSeedTransaction(() -> new MicroSeedGenerator()
                .generate(
                        MicroSeed.cultureForm(resultForms),
                        MicroSeed.cultureVocabulary(isolateVocabularies, MicroSeed.cultureForm(resultForms)),
                        MicroSeed.facilitiesByCode(facilities),
                        clinicalCodes,
                        SeedContext.of(ANCHOR)));
    }

    private <T> T inSeedTransaction(Supplier<T> work) {
        return AccessContextHolder.callInSystemScope(
                "seed-test", () -> new TransactionTemplate(transactionManager).execute(status -> work.get()));
    }

    private long count(String sql) {
        return jdbc.sql(sql)
                .param("micro", SeededDepartments.MICRO_ID)
                .query(Long.class)
                .single();
    }

    private String checksum() {
        return jdbc.sql(MICRO_CHECKSUM_SQL).query(String.class).single();
    }

    private List<Patient> storedPatients() {
        return jdbc.sql("""
                        SELECT * FROM patient p
                         WHERE EXISTS (SELECT 1 FROM sample s WHERE s.patient_id = p.id AND s.department_id = :micro)
                         ORDER BY p.id
                        """)
                .param("micro", SeededDepartments.MICRO_ID)
                .query((rs, n) -> new Patient(
                        rs.getObject("id", UUID.class),
                        rs.getString("patient_code"),
                        rs.getString("sex"),
                        rs.getString("age_band"),
                        rs.getInt("region"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    private List<MicroSample> storedSamples() {
        return jdbc.sql("""
                        SELECT s.*, f.code AS facility_code FROM sample s JOIN facility f ON f.id = s.facility_id
                         WHERE s.department_id = :micro ORDER BY s.id
                        """)
                .param("micro", SeededDepartments.MICRO_ID)
                .query((rs, n) -> {
                    Instant received =
                            rs.getObject("received_at", OffsetDateTime.class).toInstant();
                    return new MicroSample(
                            rs.getObject("id", UUID.class),
                            rs.getString("accession_no"),
                            rs.getObject("patient_id", UUID.class),
                            rs.getString("facility_code"),
                            rs.getObject("facility_id", UUID.class),
                            rs.getObject("collected_at", OffsetDateTime.class).toInstant(),
                            received,
                            rs.getString("priority"),
                            dayNumber(received));
                })
                .list();
    }

    private List<Result> storedResults() {
        ResultForm culture = inSeedTransaction(() -> MicroSeed.cultureForm(resultForms));
        return jdbc.sql("""
                        SELECT r.*, r.attributes::text AS attributes_text FROM result r
                         WHERE r.department_id = :micro ORDER BY r.id
                        """)
                .param("micro", SeededDepartments.MICRO_ID)
                .query((rs, n) -> {
                    Instant received =
                            rs.getObject("received_at", OffsetDateTime.class).toInstant();
                    OffsetDateTime released = rs.getObject("released_at", OffsetDateTime.class);
                    return new Result(
                            rs.getObject("id", UUID.class),
                            rs.getObject("sample_id", UUID.class),
                            rs.getObject("department_id", UUID.class),
                            rs.getObject("test_definition_id", UUID.class),
                            rs.getObject("form_schema_id", UUID.class),
                            culture.testCode(),
                            culture.version(),
                            received,
                            rs.getBigDecimal("value_numeric"),
                            rs.getString("interpretation"),
                            Arrays.stream((String[]) rs.getArray("flags").getArray())
                                    .map(gy.gov.moh.nphrl.labplatform.results.ResultFlag::valueOf)
                                    .toList(),
                            EXACT.readTree(rs.getString("attributes_text")),
                            rs.getObject("entered_at", OffsetDateTime.class).toInstant(),
                            released == null ? null : released.toInstant(),
                            dayNumber(received));
                })
                .list();
    }

    private List<Isolate> storedIsolates() {
        return jdbc.sql("SELECT * FROM result_isolate WHERE department_id = :micro ORDER BY id")
                .param("micro", SeededDepartments.MICRO_ID)
                .query((rs, n) -> new Isolate(
                        rs.getObject("id", UUID.class),
                        rs.getObject("result_id", UUID.class),
                        rs.getInt("position"),
                        rs.getString("organism_code"),
                        rs.getBoolean("screen_complete"),
                        List.of((String[]) rs.getArray("phenotypes").getArray())))
                .list();
    }

    /** Microbiology's {@code ast_result} rows as letters, each with its test's isolate, by id (stage 7, M7.6). */
    private List<Susceptibility> storedSusceptibilities() {
        return jdbc
                .sql("""
                        SELECT x.id, t.isolate_id, x.antibiotic_code, x.category
                          FROM ast_result x JOIN ast_test t ON t.id = x.ast_test_id
                         WHERE x.department_id = :micro
                        """)
                .param("micro", SeededDepartments.MICRO_ID)
                .query((rs, n) -> new Susceptibility(
                        rs.getObject("id", UUID.class),
                        rs.getObject("isolate_id", UUID.class),
                        rs.getString("antibiotic_code"),
                        rs.getString("category")))
                .list()
                .stream()
                .sorted(Comparator.comparing(Susceptibility::id))
                .toList();
    }

    /** Microbiology's {@code ast_test} rows, by id (stage 7, M7.6). */
    private List<LetterTest> storedLetterTests() {
        return jdbc
                .sql("SELECT id, isolate_id FROM ast_test WHERE department_id = :micro")
                .param("micro", SeededDepartments.MICRO_ID)
                .query((rs, n) ->
                        new LetterTest(rs.getObject("id", UUID.class), rs.getObject("isolate_id", UUID.class)))
                .list()
                .stream()
                .sorted(Comparator.comparing(LetterTest::id))
                .toList();
    }

    /** Microbiology's susceptibility results (stage 7, M7.6: the rows of {@code ast_result}). */
    private long letterCount() {
        return count("SELECT count(*) FROM ast_result WHERE department_id = :micro");
    }

    /**
     * Asserts that {@code stored} equals {@code generated} row for row, both in id order, as {@code isEqualTo} did (stage
     * 7, M7.6; register item 19). A failure names only the table, both counts, both lists' hash codes and the id of the
     * first row that differs, never a row: a row may hold a patient code or an accession number.
     */
    private static <T> void assertSameRows(String table, List<T> stored, List<T> generated, Function<T, UUID> id) {
        if (stored.equals(generated)) {
            return;
        }
        int first = 0;
        while (first < stored.size()
                && first < generated.size()
                && stored.get(first).equals(generated.get(first))) {
            first++;
        }
        UUID differing = first < generated.size() ? id.apply(generated.get(first)) : id.apply(stored.get(first));
        throw new AssertionError(("%s: %d stored and %d generated rows (hash codes %08x and %08x); the first row that"
                        + " differs has id %s")
                .formatted(table, stored.size(), generated.size(), stored.hashCode(), generated.hashCode(), differing));
    }

    private String lettersChecksum() {
        return jdbc.sql(LETTERS_CHECKSUM_SQL).query(String.class).single();
    }

    private static int dayNumber(Instant time) {
        return (int) java.time.temporal.ChronoUnit.DAYS.between(
                ANCHOR.minusDays(SeedContext.DAYS - 1), LocalDate.ofInstant(time, SeedContext.ZONE));
    }
}

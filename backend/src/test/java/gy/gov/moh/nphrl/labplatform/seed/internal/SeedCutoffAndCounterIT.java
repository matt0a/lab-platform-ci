package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import gy.gov.moh.nphrl.labplatform.accessioning.AccessionNumbers;
import gy.gov.moh.nphrl.labplatform.config.Facilities;
import gy.gov.moh.nphrl.labplatform.config.IsolateVocabularies;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Patient;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Result;
import gy.gov.moh.nphrl.labplatform.seed.internal.ClinicalSeedData.Sample;
import gy.gov.moh.nphrl.labplatform.seed.internal.SyntheticSeeder.SeedReport;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * The seed fixes of plan S2.14 through the real startup path, on a database of its own: the application starts with
 * the synthetic seed for the anchor 2026-11-16 and a fixed {@code Clock} at 14:00 Guyana time that day (18:00 UTC),
 * as if the seed ran that afternoon.
 *
 * <ul>
 *   <li><b>Cutoff:</b> no seeded row has a time after 14:00, the stored rows are exactly the generator's rows for that
 *       cutoff, and {@code GET /api/v1/results} (the observed defect: results released "in the future") shows none.
 *   <li><b>Accession counter:</b> each seeded day's counter is the day's highest seeded number; a seed never lowers
 *       it, a run that finds the data present does not move it, and a failed run rolls it back with the rows; a live
 *       registration then continues after the seeded numbers, skipping occupied ones, and a supplied duplicate is
 *       still 409.
 * </ul>
 *
 * The tests run in order: the first ones check the state the startup seed left; each later one restores it.
 */
@TestPropertySource(
        properties = {
            "labplatform.seed.enabled=true",
            "labplatform.seed.anchor=" + SeedCutoffAndCounterIT.ANCHOR_TEXT,
            // As SyntheticSeedIT: these tests reseed several times and read clinical rows and counters only.
            "labplatform.qc.backfill.enabled=false",
            // Short, so the counter contention test waits 2 s, not the default 30 s.
            "labplatform.entry.lock-timeout=PT2S"
        })
@Import({SeedCutoffAndCounterIT.FixedClock.class, SyntheticSeedIT.HookConfiguration.class})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SeedCutoffAndCounterIT extends SamplesAndResultsApiSupport {

    static final String ANCHOR_TEXT = "2026-11-16";

    private static final LocalDate ANCHOR = LocalDate.parse(ANCHOR_TEXT);

    /** 14:00 on the anchor day in Guyana (UTC-4). */
    private static final Instant TWO_PM = Instant.parse("2026-11-16T18:00:00Z");

    /** A safety stop for walking the results list by cursor: far more than two seeded days fill at 200 a page. */
    private static final int MAX_CURSOR_PAGES = 40;

    /** The seed's "now": the application's only {@code Clock} bean. */
    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClock {

        @Bean
        Clock seedClock() {
            return Clock.fixed(TWO_PM, ZoneOffset.UTC);
        }
    }

    private static final String CLINICAL_CHECKSUM_SQL = """
            SELECT md5(
                (SELECT string_agg(concat_ws('|', id, patient_code, created_at), ';' ORDER BY id) FROM patient)
                || (SELECT string_agg(concat_ws('|', id, accession_no, collected_at, received_at), ';' ORDER BY id)
                    FROM sample)
                || (SELECT string_agg(concat_ws('|', id, sample_id, entered_at, released_at, attributes), ';'
                    ORDER BY id) FROM result))
            """;

    /** Rows of the clinical departments (the Microbiology seed's rows, S3b.8, are checked apart). */
    private static final String NOT_MICRO = "department_id <> '" + SeededDepartments.MICRO_ID + "'";

    /** A patient (alias {@code p}) with a Microbiology sample. */
    private static final String MICRO_PATIENT = "EXISTS (SELECT 1 FROM sample s WHERE s.patient_id = p.id"
            + " AND s.department_id = '" + SeededDepartments.MICRO_ID + "')";

    @Autowired
    private SyntheticSeeder seeder;

    @Autowired
    private SeedJdbc seedJdbc;

    @Autowired
    private ResultForms resultForms;

    @Autowired
    private IsolateVocabularies isolateVocabularies;

    @Autowired
    private Facilities facilities;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private DataSource dataSource;

    /** Samples (and their new patients) registered through the API by a test, deleted after it. */
    private final List<String> registered = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        SyntheticSeedIT.HOOK.onSeed = () -> {};
        for (String accession : registered) {
            jdbc.sql("DELETE FROM sample WHERE accession_no = :accession AND NOT is_synthetic")
                    .param("accession", accession)
                    .update();
        }
        registered.clear();
        jdbc.sql("""
                        DELETE FROM patient p WHERE NOT p.is_synthetic
                           AND NOT EXISTS (SELECT 1 FROM sample s WHERE s.patient_id = p.id)
                        """).update();
        assertThat(count("SELECT count(*) FROM sample WHERE NOT is_synthetic")).isZero();
        assertThat(count("SELECT count(*) FROM patient WHERE NOT is_synthetic")).isZero();
    }

    // ---- the startup seed at 14:00 on the anchor day ----

    @Test
    @Order(1)
    void theStartupSeedAtTwoPmWroteNoRowAfterTwoPm() {
        assertThat(maxTime("SELECT max(collected_at) FROM sample")).isBeforeOrEqualTo(TWO_PM);
        assertThat(maxTime("SELECT max(received_at) FROM sample")).isBeforeOrEqualTo(TWO_PM);
        assertThat(maxTime("SELECT max(created_at) FROM sample")).isBeforeOrEqualTo(TWO_PM);
        assertThat(maxTime("SELECT max(created_at) FROM patient")).isBeforeOrEqualTo(TWO_PM);
        assertThat(maxTime("SELECT max(entered_at) FROM result")).isBeforeOrEqualTo(TWO_PM);
        assertThat(maxTime("SELECT max(released_at) FROM result")).isBeforeOrEqualTo(TWO_PM);
        assertThat(count("SELECT count(*) FROM result WHERE entered_at < received_at"))
                .isZero();
        assertThat(count("SELECT count(*) FROM sample WHERE received_at >= '2026-11-16T04:00:00Z'"))
                .as("the anchor day's morning is there")
                .isPositive();
    }

    @Test
    @Order(2)
    void theStoredRowsAreExactlyTheGeneratorsRowsForTheCutoff() {
        ClinicalSeedData expected = generated(SeedContext.of(ANCHOR, TWO_PM));
        ClinicalSeedData whole = generated(SeedContext.of(ANCHOR));

        assertThat(ids("SELECT id FROM patient p WHERE NOT " + MICRO_PATIENT))
                .isEqualTo(expected.patients().stream().map(Patient::id).collect(Collectors.toSet()));
        assertThat(ids("SELECT id FROM sample WHERE " + NOT_MICRO))
                .isEqualTo(expected.samples().stream().map(Sample::id).collect(Collectors.toSet()));
        assertThat(ids("SELECT id FROM result WHERE " + NOT_MICRO))
                .isEqualTo(expected.results().stream().map(Result::id).collect(Collectors.toSet()));
        assertThat(expected.results().size())
                .as("rows after 14:00 were left out")
                .isLessThan(whole.results().size());

        // S3b.8: the Microbiology rows are the Microbiology generator's for the same cutoff (after the clinical
        // patients' codes, which it never reuses).
        Set<String> clinicalCodes =
                expected.patients().stream().map(Patient::patientCode).collect(Collectors.toSet());
        MicroSeedData micro = inSeedTransaction(() -> new MicroSeedGenerator()
                .generate(
                        MicroSeed.cultureForm(resultForms),
                        MicroSeed.cultureVocabulary(isolateVocabularies, MicroSeed.cultureForm(resultForms)),
                        MicroSeed.facilitiesByCode(facilities),
                        clinicalCodes,
                        SeedContext.of(ANCHOR, TWO_PM)));
        assertThat(ids("SELECT id FROM patient p WHERE " + MICRO_PATIENT))
                .isEqualTo(micro.patients().stream().map(Patient::id).collect(Collectors.toSet()));
        assertThat(ids("SELECT id FROM sample WHERE NOT (" + NOT_MICRO + ")"))
                .isEqualTo(micro.samples().stream()
                        .map(MicroSeedData.MicroSample::id)
                        .collect(Collectors.toSet()));
        assertThat(ids("SELECT id FROM result WHERE NOT (" + NOT_MICRO + ")"))
                .isEqualTo(micro.results().stream().map(Result::id).collect(Collectors.toSet()));
        assertThat(ids("SELECT id FROM result_isolate"))
                .isEqualTo(
                        micro.isolates().stream().map(MicroSeedData.Isolate::id).collect(Collectors.toSet()));
        // S3b.13 U4b: and the kept isolates' susceptibility results, the generator's for the same cutoff; from stage
        // 7's M7.6 read from ast_result (the same ids as the old rows by construction).
        assertThat(micro.susceptibilities()).isNotEmpty();
        assertThat(ids("SELECT id FROM ast_result"))
                .isEqualTo(micro.susceptibilities().stream()
                        .map(MicroSeedData.Susceptibility::id)
                        .collect(Collectors.toSet()));
        // Stage 7 (Erratum 1 to 5f, Y11): a letters test is kept by the cutoff exactly when its isolate is.
        assertThat(ids("SELECT id FROM ast_test"))
                .isEqualTo(micro.letterTests().stream()
                        .map(MicroSeedData.LetterTest::id)
                        .collect(Collectors.toSet()));
    }

    /** The observed defect: the latest-results table showed results released after the time the seed ran. */
    @Test
    @Order(3)
    void getResultsShowsNoRowFromTheFuture() throws Exception {
        int mostPages = 0;
        for (String[] department : new String[][] {{"haem-chem", HAEM_CHEM_HEAD}, {"serology", SEROLOGY_HEAD}}) {
            String path = RESULTS + "?department=" + department[0] + "&size=200&from=2026-11-15T00:00:00-04:00";
            JsonNode first = json(getAs(department[1], path));
            assertThat(first.get("items")).as(department[0]).isNotEmpty();
            assertThat(Instant.parse(first.at("/items/0/receivedAt").asString()))
                    .as("newest first: the anchor day's morning")
                    .isAfterOrEqualTo(Instant.parse("2026-11-16T04:00:00Z"));
            // Every page, by cursor (main-application plan M1.18): each nextCursor sent back with the same query
            // until it is null, at most MAX_CURSOR_PAGES pages, no cursor twice, every row of the list exactly once.
            Set<String> cursors = new HashSet<>();
            Set<String> rows = new HashSet<>();
            JsonNode body = first;
            int pages = 1;
            for (; ; pages++) {
                for (JsonNode item : body.get("items")) {
                    assertThat(rows.add(item.get("id").asString()))
                            .as("%s: a row listed twice", department[0])
                            .isTrue();
                    assertThat(Instant.parse(item.get("receivedAt").asString())).isBeforeOrEqualTo(TWO_PM);
                    assertThat(Instant.parse(item.get("enteredAt").asString())).isBeforeOrEqualTo(TWO_PM);
                    if (!item.get("releasedAt").isNull()) {
                        assertThat(Instant.parse(item.get("releasedAt").asString()))
                                .isBeforeOrEqualTo(TWO_PM);
                    }
                }
                JsonNode next = body.get("nextCursor");
                if (next.isNull()) {
                    break;
                }
                assertThat(pages).as("%s: pages", department[0]).isLessThan(MAX_CURSOR_PAGES);
                assertThat(cursors.add(next.asString()))
                        .as("%s: a cursor returned twice", department[0])
                        .isTrue();
                MvcResult page = getAs(department[1], path + "&cursor=" + next.asString());
                assertThat(page.getResponse().getStatus()).as(department[0]).isEqualTo(200);
                body = json(page);
            }
            assertThat((long) rows.size())
                    .as("%s: every row of the list once", department[0])
                    .isEqualTo(first.get("totalItems").asLong());
            mostPages = Math.max(mostPages, pages);
        }
        // The fixed seed puts Serology's Sunday and Monday (to 14:00) over several pages of 200, so the walk above
        // follows real cursors and not only a first page.
        assertThat(mostPages).as("pages walked by cursor in one list").isGreaterThan(1);
    }

    /**
     * Plan S2.16: with the seed run at 14:00 on the anchor day (today for the application), where the data starts is
     * the seed's first day, 179 days before the anchor, for both departments, on the metrics and on the hub panels; the
     * window ending today (cut off at 14:00) does not change it.
     */
    @Test
    @Order(3)
    void dataFromIsTheSeedsFirstDayAfterASeedWithASameDayCutoff() throws Exception {
        LocalDate first = ANCHOR.minusDays(SeedContext.DAYS - 1L);
        assertThat(jdbc.sql("""
                        SELECT min(CAST(received_at AT TIME ZONE 'America/Guyana' AS date)) FROM result
                         WHERE department_id IN (:departments)
                        """)
                        .param("departments", List.of(SeededDepartments.HAEM_CHEM_ID, SeededDepartments.SEROLOGY_ID))
                        .query(LocalDate.class)
                        .single())
                .isEqualTo(first);
        for (String[] department : new String[][] {{"haem-chem", HAEM_CHEM_HEAD}, {"serology", SEROLOGY_HEAD}}) {
            String path = "/api/v1/metrics/results.volume?department=" + department[0] + "&range=7d";
            org.awaitility.Awaitility.await()
                    .atMost(java.time.Duration.ofSeconds(120))
                    .until(() -> getAs(department[1], path).getResponse().getStatus() == 200);
            JsonNode volume = json(getAs(department[1], path));
            assertThat(volume.at("/range/lastDay").asString())
                    .as("the period ends today, the anchor day")
                    .isEqualTo(ANCHOR.toString());
            assertThat(volume.get("dataFrom").asString()).as(department[0]).isEqualTo(first.toString());
        }
        MvcResult hub = getAs(DIRECTOR, "/api/v1/hub?range=7d");
        assertThat(hub.getResponse().getStatus())
                .as(hub.getResponse().getContentAsString())
                .isEqualTo(200);
        List<String> panels = new ArrayList<>();
        for (JsonNode panel : json(hub).get("departments")) {
            panels.add(panel.get("department").asString());
            if (panel.get("kind").asString().equals("AMR")) {
                // S3b.10: Microbiology's AMR panel has no volume and no dataFrom (the AMR KPIs carry none).
                assertThat(panel.get("volume").isNull()).isTrue();
                continue;
            }
            assertThat(panel.at("/volume/dataFrom").asString())
                    .as(panel.get("department").asString())
                    .isEqualTo(first.toString());
        }
        assertThat(panels).containsExactly("haem-chem", "micro", "serology");
    }

    @Test
    @Order(4)
    void theStartupSeedRaisedEachSeededDaysCounterToItsHighestSeededNumber() {
        Map<LocalDate, Integer> highest = highestSeeded();

        assertThat(highest).hasSize(180);
        assertThat(highest.get(ANCHOR))
                .as("the anchor day's numbers start at 5001")
                .isGreaterThan(ClinicalSeedGenerator.ACCESSION_SEQUENCE_START);
        assertThat(counters()).isEqualTo(highest);
    }

    // ---- the counter: absent, higher, replay, rollback ----

    @Test
    @Order(5)
    void aSeedCreatesAbsentCounterRows() {
        Map<LocalDate, Integer> highest = highestSeeded();
        jdbc.sql("DELETE FROM accession_counter").update();

        reseed();

        assertThat(counters()).isEqualTo(highest);
    }

    @Test
    @Order(6)
    void aSeedNeverLowersACounterThatIsAlreadyHigher() {
        Map<LocalDate, Integer> highest = highestSeeded();
        LocalDate higher = ANCHOR;
        LocalDate lower = ANCHOR.minusDays(1);
        setCounter(higher, highest.get(higher) + 50);
        setCounter(lower, 1);
        try {
            reseed();

            Map<LocalDate, Integer> counters = counters();
            assertThat(counters.get(higher)).isEqualTo(highest.get(higher) + 50);
            assertThat(counters.get(lower)).isEqualTo(highest.get(lower));
        } finally {
            setCounter(higher, highest.get(higher));
        }
        assertThat(counters()).isEqualTo(highest);
    }

    @Test
    @Order(7)
    void aRunThatFindsTheDataPresentDoesNotMoveTheCounter() {
        Map<LocalDate, Integer> highest = highestSeeded();
        LocalDate day = ANCHOR.minusDays(3);
        setCounter(day, 3);
        try {
            SeedReport report = seeder.run(ANCHOR, TWO_PM, false);

            assertThat(report.component("clinical").written()).isFalse();
            assertThat(counters().get(day)).isEqualTo(3);
        } finally {
            setCounter(day, highest.get(day));
        }
    }

    @Test
    @Order(8)
    void aFailedSeedRollsBackItsRowsAndItsCounterChanges() {
        String rows = checksum();
        Map<LocalDate, Integer> highest = highestSeeded();
        jdbc.sql("DELETE FROM accession_counter").update();
        Marker marker = markOnePatient();
        SyntheticSeedIT.HOOK.onSeed = () -> {
            throw new IllegalStateException("injected failure after the clinical and QC inserts");
        };
        try {
            assertThatThrownBy(() -> seeder.run(ANCHOR, TWO_PM, true))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("injected failure after the clinical and QC inserts");

            assertThat(count("SELECT count(*) FROM accession_counter")).isZero();
            assertThat(regionOf(marker.patient()))
                    .as("the reset's delete and re-insert were rolled back")
                    .isEqualTo(marker.marked());
        } finally {
            SyntheticSeedIT.HOOK.onSeed = () -> {};
            reseed();
        }
        assertThat(counters()).isEqualTo(highest);
        assertThat(regionOf(marker.patient())).isEqualTo(marker.original());
        assertThat(checksum()).isEqualTo(rows);
    }

    /**
     * Codex review of S2.14: the seed's wait for a day's counter row is bounded by {@code labplatform.entry.lock-timeout}
     * (2 s here). While another transaction holds the anchor day's row, the seed fails with a fixed message naming no
     * day or number, and everything rolls back: the reset's rows, and the counters of the earlier days, which the seed
     * had already raised (days are written in date order, the anchor day last).
     */
    @Test
    @Order(9)
    void aSeedThatWaitsTooLongForACounterRowRollsBackItsRowsAndCounters() throws Exception {
        String rows = checksum();
        Map<LocalDate, Integer> highest = highestSeeded();
        jdbc.sql("DELETE FROM accession_counter WHERE day <> :anchor")
                .param("anchor", ANCHOR)
                .update();
        Marker marker = markOnePatient();
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock =
                    holder.prepareStatement("SELECT 1 FROM accession_counter WHERE day = ? FOR UPDATE")) {
                lock.setObject(1, ANCHOR);
                lock.executeQuery().close();
            }
            try {
                assertThatThrownBy(() -> seeder.run(ANCHOR, TWO_PM, true))
                        .isInstanceOf(SeedCounterLockTimeoutException.class)
                        .hasMessage(SeedCounterLockTimeoutException.MESSAGE)
                        .hasNoCause()
                        .satisfies(failure -> assertThat(failure.getMessage())
                                .doesNotContain(ANCHOR.toString())
                                .doesNotContain("NPHRL-"));

                assertThat(counters())
                        .as("only the counter that existed before; the earlier days' upserts were rolled back")
                        .containsOnlyKeys(ANCHOR)
                        .containsEntry(ANCHOR, highest.get(ANCHOR));
                assertThat(regionOf(marker.patient()))
                        .as("the reset's delete and re-insert were rolled back")
                        .isEqualTo(marker.marked());
            } finally {
                holder.rollback();
            }
        } finally {
            reseed();
        }
        assertThat(counters()).isEqualTo(highest);
        assertThat(regionOf(marker.patient())).isEqualTo(marker.original());
        assertThat(checksum()).isEqualTo(rows);
    }

    /**
     * The seed analyses its tables after each component (fix of 22 Nov 2026). That wait is bounded too: while another
     * session holds a table in the mode {@code ANALYZE} needs, the seed fails with a fixed message and no cause, and
     * rolls back completely.
     */
    @Test
    @Order(9)
    void aSeedThatWaitsTooLongToAnalyseATableRollsBackCompletely() throws Exception {
        String rows = checksum();
        Map<LocalDate, Integer> highest = highestSeeded();
        Marker marker = markOnePatient();
        seedJdbc.analyzeLockWait(Duration.ofSeconds(2));
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock =
                    holder.prepareStatement("LOCK TABLE patient IN SHARE UPDATE EXCLUSIVE MODE")) {
                lock.execute();
            }
            try {
                assertThatThrownBy(() -> seeder.run(ANCHOR, TWO_PM, true))
                        .isInstanceOf(SeedStatisticsLockTimeoutException.class)
                        .hasMessage(SeedStatisticsLockTimeoutException.MESSAGE)
                        .hasNoCause()
                        .satisfies(failure -> assertThat(failure.getMessage())
                                .doesNotContain("patient")
                                .doesNotContain("NPHRL-"));

                assertThat(regionOf(marker.patient()))
                        .as("the reset's delete and re-insert were rolled back")
                        .isEqualTo(marker.marked());
                assertThat(counters()).isEqualTo(highest);
            } finally {
                holder.rollback();
            }
        } finally {
            seedJdbc.analyzeLockWait(SeedJdbc.ANALYZE_LOCK_WAIT);
            reseed();
        }
        assertThat(counters()).isEqualTo(highest);
        assertThat(regionOf(marker.patient())).isEqualTo(marker.original());
        assertThat(checksum()).isEqualTo(rows);
    }

    // ---- live registrations after the seed ----

    /**
     * A live registration on a seeded day gets the day's highest seeded number + 1; a supplied number leaves the
     * counter alone, so the next generated one skips it; a supplied seeded number is still a duplicate (409).
     */
    @Test
    @Order(10)
    void aLiveRegistrationContinuesAfterTheSeededNumbers() throws Exception {
        int highest = highestSeeded().get(ANCHOR);

        String first = register(null);
        assertThat(first).isEqualTo(AccessionNumbers.format(ANCHOR, highest + 1));
        assertThat(counters().get(ANCHOR)).isEqualTo(highest + 1);

        String supplied = register(AccessionNumbers.format(ANCHOR, highest + 2));
        assertThat(supplied).isEqualTo(AccessionNumbers.format(ANCHOR, highest + 2));
        assertThat(counters().get(ANCHOR))
                .as("a supplied number does not move the counter")
                .isEqualTo(highest + 1);

        assertThat(register(null))
                .as("the occupied next number is skipped")
                .isEqualTo(AccessionNumbers.format(ANCHOR, highest + 3));

        Map<String, Object> duplicate =
                body(AccessionNumbers.format(ANCHOR, ClinicalSeedGenerator.ACCESSION_SEQUENCE_START));
        MvcResult refused = postAs(HAEM_CHEM_ENTRY, SAMPLES, duplicate);
        assertThat(refused.getResponse().getStatus())
                .as("a seeded number supplied again")
                .isEqualTo(409);
        assertThat(counters().get(ANCHOR)).isEqualTo(highest + 3);
    }

    // ---- helpers ----

    /** Registers a Haem/Chem sample received at 10:00 on the anchor day; returns its accession number. */
    private String register(String accessionNo) throws Exception {
        JsonNode sample = registerSample(HAEM_CHEM_ENTRY, body(accessionNo));
        String accession = sample.get("accessionNo").asString();
        registered.add(accession);
        return accession;
    }

    private Map<String, Object> body(String accessionNo) {
        Map<String, Object> body = sampleBody("haem-chem");
        body.put("receivedAt", "2026-11-16T14:00:00Z");
        body.put("collectedAt", "2026-11-16T13:00:00Z");
        if (accessionNo != null) {
            body.put("accessionNo", accessionNo);
        }
        return body;
    }

    /**
     * A seeded patient whose region a test changed by hand: a committed reset would put the original back (the seed
     * re-inserts the generated row), a rolled-back one leaves the change.
     */
    private record Marker(UUID patient, int original, int marked) {}

    private Marker markOnePatient() {
        UUID patient = jdbc.sql("SELECT min(id::text)::uuid FROM patient WHERE is_synthetic")
                .query(UUID.class)
                .single();
        int original = regionOf(patient);
        int marked = original == 1 ? 2 : 1;
        jdbc.sql("UPDATE patient SET region = :region WHERE id = :id")
                .param("region", marked)
                .param("id", patient)
                .update();
        return new Marker(patient, original, marked);
    }

    private int regionOf(UUID patient) {
        return jdbc.sql("SELECT region FROM patient WHERE id = :id")
                .param("id", patient)
                .query(Integer.class)
                .single();
    }

    /** Deletes the synthetic rows and seeds again at the fixed cutoff. */
    private void reseed() {
        seeder.run(ANCHOR, TWO_PM, true);
    }

    /**
     * Each seeded day's highest seeded number: the clinical generator's for the cutoff, and the stored Microbiology
     * samples' (S3b.8; their numbers are a block of their own above the clinical ones).
     */
    private Map<LocalDate, Integer> highestSeeded() {
        Map<LocalDate, Integer> highest = new HashMap<>(ClinicalSeed.highestSequenceByDay(
                generated(SeedContext.of(ANCHOR, TWO_PM)).samples()));
        jdbc.sql("SELECT accession_no FROM sample WHERE is_synthetic AND NOT (" + NOT_MICRO + ")")
                .query(String.class)
                .list()
                .forEach(accession -> highest.merge(
                        AccessionNumbers.dayOf(accession).orElseThrow(),
                        AccessionNumbers.sequenceOf(accession).getAsInt(),
                        Math::max));
        return highest;
    }

    private Map<LocalDate, Integer> counters() {
        Map<LocalDate, Integer> counters = new HashMap<>();
        jdbc.sql("SELECT day, last_number FROM accession_counter")
                .query((rs, n) -> Map.entry(rs.getObject("day", LocalDate.class), rs.getInt("last_number")))
                .list()
                .forEach(row -> counters.put(row.getKey(), row.getValue()));
        return counters;
    }

    private void setCounter(LocalDate day, int value) {
        jdbc.sql("UPDATE accession_counter SET last_number = :value WHERE day = :day")
                .param("value", value)
                .param("day", day)
                .update();
    }

    private ClinicalSeedData generated(SeedContext context) {
        return inSeedTransaction(
                () -> new ClinicalSeedGenerator().generate(ClinicalSeed.currentForms(resultForms), context));
    }

    private <T> T inSeedTransaction(Supplier<T> work) {
        return AccessContextHolder.callInSystemScope(
                "seed-test", () -> new TransactionTemplate(transactionManager).execute(status -> work.get()));
    }

    private Set<UUID> ids(String sql) {
        return Set.copyOf(jdbc.sql(sql).query(UUID.class).list());
    }

    private Instant maxTime(String sql) {
        return jdbc.sql(sql).query(java.time.OffsetDateTime.class).single().toInstant();
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private String checksum() {
        return jdbc.sql(CLINICAL_CHECKSUM_SQL).query(String.class).single();
    }
}

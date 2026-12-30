package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusFile;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusSamples;
import gy.gov.moh.nphrl.labplatform.imports.corpus.HostileFiles;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * The upload and staging of a file (main-application plan 5c (c), (d), (e), (k), step S5.10, with Erratum 1's E20,
 * Erratum 2's E61, E65 and E69, and Erratum 4's E102), through the real endpoint, in the shared isolation context
 * ({@code ci} beside the test profile, so the loads are synthetic, (d)) on PostgreSQL 17.
 *
 * <ul>
 *   <li>A clean template of two tests is staged: every row {@code NEW}, the stored rows as (d) says, the load
 *       synthetic.
 *   <li>Each class in the stored rows: {@code NEW}, {@code SAME}, {@code DIFFERENT} (naming the field), {@code INVALID}.
 *   <li>A load with no {@code NEW} row is {@code NOTHING_TO_LOAD}.
 *   <li>S5.10's own permission check (E102 New (6)): a caller who holds {@code RESULT_READ} but not
 *       {@code IMPORT_LOAD} in the department is refused before the body is read, nothing written.
 *   <li>Department isolation: another department's Data entry user is refused, nothing written.
 *   <li>The bounded buffer: a body over the limit is refused, nothing written.
 * </ul>
 *
 * S5.10h (Erratum 4, E102, E96, E98, E114): one {@code IMPORT_BATCH_STAGED} audit row per load; the stored form
 * (the marker files, no accession number in {@code values}, another department's sample, the wrong-profile file and the
 * kit lot); the stored row numbers a spreadsheet shows; a duplicate whose twin is invalid.
 *
 * <p>Every load (none of them has a manifest row) and every result of a corpus sample is removed before and after each
 * test; the corpus's samples are registered once and kept. The audit log is append-only, so its rows are found by the
 * load's id.
 */
@ExtendWith(OutputCaptureExtension.class)
class ImportUploadIT extends DepartmentIsolationIT {

    static final String UPLOAD = "/api/v1/imports";

    /** A department role holding {@code RESULT_READ} alone (a fixture, as E61's cases make one). */
    static final String RESULT_READER_ROLE = "IMPORT_TEST_RESULT_READER";

    /** A login holding {@link #RESULT_READER_ROLE} in Haematology/Chemistry. */
    static final String HAEM_CHEM_RESULT_READER = "haemchem.resultreader";

    /** A second Data entry login of Haematology/Chemistry (S5.10q: one person holds one upload slot at a time). */
    static final String HAEM_CHEM_SECOND_ENTRY = "haemchem.entry.second";

    /** Microbiology's Data entry login (the dev user seeder's, in the {@code ci} profile). */
    static final String MICRO_ENTRY = "micro.entry";

    @Autowired
    private PasswordEncoder passwordEncoder;

    /** The test's own logger: the log scans' positive control writes through it (privacy review, note 5 c). */
    private static final Logger log = LoggerFactory.getLogger(ImportUploadIT.class);

    @Autowired
    private ImportProfiles profiles;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private Map<String, UUID> samples;

    /** The uploads counted per person (S5.10t): forgotten before each case, never the slots' holds or permits. */
    @Autowired
    private UploadCounts uploadCounts;

    @BeforeEach
    void corpusSamples() {
        UploadFixtures.removeLoadsAndCorpusResults(jdbc);
        uploadCounts.forgetAll();
        samples = UploadFixtures.registerCorpusSamples(jdbc);
    }

    @AfterEach
    void removeLoads() {
        // E96, over every load the class stages: checked before the loads are removed.
        long withTheKey = valuesWithTheAccessionKey();
        UploadFixtures.removeLoadsAndCorpusResults(jdbc);
        assertThat(withTheKey)
                .as("no stored row's values holds the key accession_no (E96)")
                .isZero();
    }

    // ==== staged ====

    @Test
    void aCleanTemplateOfTwoTestsIsStagedWithEveryRowNew() throws Exception {
        CorpusFile glucoseFile = SyntheticFiles.template("glucose");
        MvcResult glucose = upload(HAEM_CHEM_ENTRY, "haem-chem", "glucose", glucoseFile.bytes());
        MvcResult rapid = upload(
                SEROLOGY_ENTRY,
                "serology",
                "hiv_rapid",
                SyntheticFiles.template("hiv_rapid").bytes());

        for (MvcResult result : List.of(glucose, rapid)) {
            assertThat(result.getResponse().getStatus()).isEqualTo(201);
            JsonNode load = json(result);
            assertThat(load.get("status").asString()).isEqualTo("STAGED");
            assertThat(load.get("newRows").asInt()).isEqualTo(5);
            assertThat(load.get("sameRows").asInt()).isZero();
            assertThat(load.get("differentRows").asInt()).isZero();
            assertThat(load.get("invalidRows").asInt()).isZero();
            assertThat(load.get("outcomeCode").isNull()).isTrue();
            assertThat(load.get("sentence").isNull()).isTrue();
            Map<String, Object> batch = batch(id(load));
            assertThat(batch.get("status")).isEqualTo("STAGED");
            assertThat(batch.get("is_synthetic"))
                    .as("ci beside test: synthetic, (d)")
                    .isEqualTo(true);
            assertThat(batch.get("finished_at")).isNull();
            assertThat(batch.get("batch_no")).isEqualTo(load.get("batchNo").asInt());
        }
        JsonNode glucoseLoad = json(glucose);
        assertThat(glucoseLoad.get("department").asString()).isEqualTo("haem-chem");
        assertThat(glucoseLoad.get("test").asString()).isEqualTo("glucose");
        assertThat(glucoseLoad.get("periodFrom").asString()).isEqualTo("2026-11-23");
        assertThat(glucoseLoad.get("periodTo").asString()).isEqualTo("2026-11-24");
        Map<String, Object> batch = batch(id(glucoseLoad));
        assertThat(batch.get("department_id")).isEqualTo(HAEM_CHEM);
        assertThat(batch.get("created_by")).isEqualTo(userId(HAEM_CHEM_ENTRY));
        assertThat(batch.get("file_bytes")).isEqualTo((long) glucoseFile.size());
        assertThat(batch.get("file_sha256")).isEqualTo(ImportService.sha256(glucoseFile.bytes()));
        assertThat(glucose.getResponse().getContentAsString())
                .as("the answer holds no hash and no accession number (k)")
                .doesNotContain((String) batch.get("file_sha256"))
                .doesNotContain("NPHRL-");

        List<Map<String, Object>> rows = stagedRows(id(glucoseLoad));
        assertThat(rows).extracting(row -> row.get("row_no")).containsExactly(2, 3, 4, 5, 6);
        assertThat(rows).extracting(row -> row.get("class")).containsOnly("NEW");
        assertThat(rows).extracting(row -> row.get("department_id")).containsOnly(HAEM_CHEM);
        CorpusSamples.Sample first = CorpusSamples.HAEM_CHEM.getFirst();
        assertThat(rows.getFirst().get("sample_id")).isEqualTo(samples.get(first.accessionNo()));
        assertThat(rows.getFirst().get("accession_no")).isEqualTo(first.accessionNo());
        JsonNode values = jsonOf(rows.getFirst().get("values_json"));
        assertThat(values.get("value").decimalValue()).isEqualByComparingTo("5.4");
        assertThat(values.get("released_at").asString())
                .as("Guyana 11:30 as an instant")
                .isEqualTo("2026-11-23T15:30:00Z");
        assertThat(jsonOf(rows.getFirst().get("problems_json")).isEmpty()).isTrue();
    }

    @Test
    void eachClassIsStoredWithWhatItNeeds() throws Exception {
        String h1 = CorpusSamples.HAEM_CHEM.get(0).accessionNo();
        String h2 = CorpusSamples.HAEM_CHEM.get(1).accessionNo();
        String h3 = CorpusSamples.HAEM_CHEM.get(2).accessionNo();
        String h4 = CorpusSamples.HAEM_CHEM.get(3).accessionNo();
        UUID same = UploadFixtures.typedNumericResult(jdbc, "glucose", h2, "6.8");
        UUID different = UploadFixtures.typedNumericResult(jdbc, "glucose", h3, "9.9");
        String csv = header("glucose")
                + h1 + ",5.4,2026-11-23 11:30\r\n"
                + h2 + ",6.8,2026-11-23 11:45\r\n"
                + h3 + ",4.2,2026-11-23 12:10\r\n"
                + "NPHRL-261130-0999,7.1,2026-11-24 10:50\r\n"
                + h4 + ",abc,2026-11-24 13:05\r\n";

        JsonNode load = json(upload(HAEM_CHEM_ENTRY, "haem-chem", "glucose", ascii(csv)));

        assertThat(load.get("status").asString()).isEqualTo("STAGED");
        assertThat(load.get("newRows").asInt()).isEqualTo(1);
        assertThat(load.get("sameRows").asInt()).isEqualTo(1);
        assertThat(load.get("differentRows").asInt()).isEqualTo(1);
        assertThat(load.get("invalidRows").asInt()).isEqualTo(2);
        Map<Integer, Map<String, Object>> rows = byRowNo(id(load));
        assertThat(rows.keySet()).containsExactlyInAnyOrder(2, 3, 4, 5, 6);

        assertThat(rows.get(2).get("class")).isEqualTo("NEW");
        assertThat(rows.get(2).get("matched_result_id")).isNull();

        assertThat(rows.get(3).get("class")).isEqualTo("SAME");
        assertThat(rows.get(3).get("matched_result_id")).isEqualTo(same);
        assertThat(rows.get(3).get("matched_result_version")).isEqualTo(0);

        assertThat(rows.get(4).get("class")).isEqualTo("DIFFERENT");
        assertThat(rows.get(4).get("matched_result_id")).isEqualTo(different);
        assertThat(rows.get(4).get("different_fields")).isEqualTo(List.of("value"));
        assertThat(jsonOf(rows.get(4).get("values_json")).get("value").decimalValue())
                .isEqualByComparingTo("4.2");

        assertThat(rows.get(5).get("class")).isEqualTo("INVALID");
        assertThat(rows.get(5).get("sample_id"))
                .as("an unknown sample: neither id nor number (d)")
                .isNull();
        assertThat(rows.get(5).get("accession_no")).isNull();
        assertThat(problems(rows.get(5))).containsExactly("accession_no:SAMPLE_NOT_FOUND");

        assertThat(rows.get(6).get("class")).isEqualTo("INVALID");
        assertThat(rows.get(6).get("sample_id")).isEqualTo(samples.get(h4));
        assertThat(problems(rows.get(6))).containsExactly("value:NOT_A_NUMBER");
        assertThat(jsonOf(rows.get(6).get("values_json")).has("value"))
                .as("an invalid cell is never stored (d)")
                .isFalse();
    }

    @Test
    void aLoadWithNoNewRowIsNothingToLoad() throws Exception {
        String h2 = CorpusSamples.HAEM_CHEM.get(1).accessionNo();
        UploadFixtures.typedNumericResult(jdbc, "glucose", h2, "6.8");
        String csv =
                header("glucose") + h2 + ",6.8,2026-11-23 11:45\r\n" + "NPHRL-261130-0998,7.1,2026-11-24 10:50\r\n";

        MvcResult result = upload(HAEM_CHEM_ENTRY, "haem-chem", "glucose", ascii(csv));

        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        JsonNode load = json(result);
        assertThat(load.get("status").asString()).isEqualTo("NOTHING_TO_LOAD");
        assertThat(load.get("sentence").asString()).isEqualTo("Nothing new to load.");
        assertThat(load.get("sameRows").asInt()).isEqualTo(1);
        assertThat(load.get("invalidRows").asInt()).isEqualTo(1);
        Map<String, Object> batch = batch(id(load));
        assertThat(batch.get("status")).isEqualTo("NOTHING_TO_LOAD");
        assertThat(batch.get("finished_at")).as("created final (d)").isNotNull();
        assertThat(stagedRows(id(load))).hasSize(2);
    }

    @Test
    void loadNumbersFollowEachOtherInTheDepartment() throws Exception {
        JsonNode first = json(upload(
                HAEM_CHEM_ENTRY,
                "haem-chem",
                "glucose",
                SyntheticFiles.template("glucose").bytes()));
        JsonNode second = json(upload(
                HAEM_CHEM_ENTRY,
                "haem-chem",
                "wbc",
                SyntheticFiles.template("wbc").bytes()));

        assertThat(second.get("batchNo").asInt()).isEqualTo(first.get("batchNo").asInt() + 1);
    }

    // ==== S5.10h: the audit row of a load, and the stored form proved ====

    /** (j), E68: one {@code IMPORT_BATCH_STAGED} row per load, the uploading person, the department, codes and counts. */
    @Test
    void eachLoadHasOneAuditRowNamingTheUploaderWithCodesAndCountsOnly() throws Exception {
        UploadFixtures.typedNumericResult(
                jdbc, "glucose", CorpusSamples.HAEM_CHEM.get(1).accessionNo(), "6.8");
        JsonNode staged = json(upload(
                HAEM_CHEM_ENTRY,
                "haem-chem",
                "glucose",
                SyntheticFiles.template("glucose").bytes()));
        String h2 = CorpusSamples.HAEM_CHEM.get(1).accessionNo();
        JsonNode nothing = json(upload(
                HAEM_CHEM_HEAD, "haem-chem", "glucose", ascii(header("glucose") + h2 + ",6.8,2026-11-23 11:45\r\n")));

        assertThat(auditRows(id(staged))).as("one row per load").isOne();
        assertThat(auditRows(id(nothing))).isOne();
        Map<String, Object> row = auditRow(id(staged));
        assertThat(row.get("action")).isEqualTo("IMPORT_BATCH_STAGED");
        assertThat(row.get("entity_type")).isEqualTo("LOAD");
        assertThat(row.get("actor_id")).isEqualTo(userId(HAEM_CHEM_ENTRY));
        assertThat(row.get("department_id")).as("the load's department").isEqualTo(HAEM_CHEM);
        JsonNode diff = jsonOf(row.get("diff_json"));
        assertThat(diff.propertyNames())
                .containsExactlyInAnyOrder(
                        "testCode", "outcome", "refusalCode", "newRows", "sameRows", "differentRows", "invalidRows");
        assertThat(diff.get("testCode").asString()).isEqualTo("glucose");
        assertThat(diff.get("outcome").asString()).isEqualTo("STAGED");
        assertThat(diff.get("refusalCode").isNull()).isTrue();
        assertThat(diff.get("newRows").asInt()).isEqualTo(4);
        assertThat(diff.get("sameRows").asInt()).isEqualTo(1);
        assertThat(diff.get("differentRows").asInt()).isZero();
        assertThat(diff.get("invalidRows").asInt()).isZero();
        assertThat(row.get("diff_json").toString()).doesNotContain("NPHRL-").doesNotContain("P-");
        Map<String, Object> other = auditRow(id(nothing));
        assertThat(other.get("actor_id")).as("each load names its own uploader").isEqualTo(userId(HAEM_CHEM_HEAD));
        assertThat(jsonOf(other.get("diff_json")).get("outcome").asString()).isEqualTo("NOTHING_TO_LOAD");
    }

    /**
     * (d), (k): the four right-header marker files leave no marker in any text or JSON column of any table (the
     * catalogue scan), nor in an answer or a log line, and their invalid rows hold only {@code {field, code}}.
     */
    @Test
    void theFourRightHeaderMarkerFilesLeaveNoMarkerInAnyTable(CapturedOutput output) throws Exception {
        List<String> names = List.of(
                "marker/number-and-released-at.csv",
                "marker/kit-lot-not-conforming.csv",
                "marker/accession-malformed.csv",
                "marker/cell-beyond-last-column.csv");
        for (String name : names) {
            CorpusFile file = UploadFixtures.file(name);
            String user = file.department().equals(SyntheticFiles.HAEM_CHEM) ? HAEM_CHEM_ENTRY : SEROLOGY_ENTRY;

            MvcResult result = upload(user, file.department(), file.test(), file.bytes());

            assertThat(result.getResponse().getStatus()).as(name).isEqualTo(201);
            assertThat(HostileFiles.MARKERS
                            .matcher(result.getResponse().getContentAsString())
                            .find())
                    .as(name + ": the answer")
                    .isFalse();
            List<Map<String, Object>> rows = stagedRows(id(json(result)));
            assertThat(rows).as(name).isNotEmpty();
            for (Map<String, Object> row : rows) {
                assertThat(row.get("class")).as(name).isEqualTo("INVALID");
                for (JsonNode problem : jsonOf(row.get("problems_json"))) {
                    assertThat(problem.propertyNames()).as(name).containsExactlyInAnyOrder("field", "code");
                }
            }
        }
        assertThat(UploadFixtures.columnsMatching(jdbc, HostileFiles.MARKERS))
                .as("no marker token in any text or JSON column of any table")
                .isEmpty();
        assertThat(HostileFiles.MARKERS.matcher(output.getAll()).find())
                .as("no marker token in a log line")
                .isFalse();
        assertALoggedMarkerIsFound(output);
    }

    /**
     * The positive control of a log scan (privacy review of unit S5-U4a, note 5 c): a marker token taken from a corpus
     * file at run time, logged through this test's own logger (so through the application's logging configuration and
     * its scrubbing encoder), is found by the same scan of the captured output. Called after the scan it controls.
     */
    private void assertALoggedMarkerIsFound(CapturedOutput output) {
        String text = new String(
                UploadFixtures.file("marker/number-and-released-at.csv").bytes(), StandardCharsets.ISO_8859_1);
        java.util.regex.Matcher marker = HostileFiles.MARKERS.matcher(text);
        assertThat(marker.find()).as("the marker file holds a marker").isTrue();
        int before = output.getAll().length();

        log.info("Positive control of the marker scan: {}", marker.group());

        assertThat(HostileFiles.MARKERS
                        .matcher(output.getAll().substring(before))
                        .find())
                .as("the scan finds a marker that was logged")
                .isTrue();
    }

    /**
     * E96: no stored row's {@code values} holds the key {@code accession_no}, over every load the class stages (also
     * checked after each test, {@link #removeLoads}), while a row that named a sample of the department holds its
     * number in {@code accession_no} (the positive control).
     */
    @Test
    void theStoredValuesNeverHoldTheAccessionNumberWhileItsColumnDoes() throws Exception {
        JsonNode load = json(upload(
                HAEM_CHEM_ENTRY,
                "haem-chem",
                "glucose",
                SyntheticFiles.template("glucose").bytes()));

        List<Map<String, Object>> rows = stagedRows(id(load));
        assertThat(rows).hasSize(5);
        for (int i = 0; i < rows.size(); i++) {
            assertThat(rows.get(i).get("accession_no"))
                    .as("the positive control")
                    .isEqualTo(CorpusSamples.HAEM_CHEM.get(i).accessionNo());
            assertThat(jsonOf(rows.get(i).get("values_json")).has("accession_no"))
                    .isFalse();
        }
        assertThat(valuesWithTheAccessionKey()).isZero();
    }

    /**
     * E65 New (2): a row naming another department's sample stores neither its accession number nor its sample id, and
     * its problem is the unknown sample's, one code ({@code SAMPLE_NOT_FOUND}, the privacy review of S5-U3, point 7 c).
     */
    @Test
    void aRowNamingAnotherDepartmentsSampleStoresNothingOfIt() throws Exception {
        String serologySample = CorpusSamples.SEROLOGY.getFirst().accessionNo();
        String csv = header("glucose") + serologySample + ",5.4,2026-11-23 11:30\r\n"
                + "NPHRL-261199-0999,5.4,2026-11-23 11:30\r\n";

        JsonNode load = json(upload(HAEM_CHEM_ENTRY, "haem-chem", "glucose", ascii(csv)));

        List<Map<String, Object>> rows = stagedRows(id(load));
        assertThat(rows).hasSize(2);
        for (Map<String, Object> row : rows) {
            assertThat(row.get("class")).isEqualTo("INVALID");
            assertThat(row.get("accession_no")).isNull();
            assertThat(row.get("sample_id")).isNull();
            assertThat(problems(row)).containsExactly("accession_no:SAMPLE_NOT_FOUND");
        }
        assertThat(rows.get(0).get("values_json"))
                .as("the two cannot be told apart")
                .isEqualTo(rows.get(1).get("values_json"));
        assertThat(load.get("periodFrom").isNull())
                .as("no row named a sample of the department")
                .isTrue();
        assertThat(rowsHolding(id(load), serologySample))
                .as("nothing of the other department's number in any column of the load's rows")
                .isZero();

        // The positive control (privacy review of unit S5-U4a, note 5 b): the same query finds a number that is
        // stored, in a load of the department's own samples.
        JsonNode own = json(upload(
                HAEM_CHEM_ENTRY,
                "haem-chem",
                "glucose",
                SyntheticFiles.template("glucose").bytes()));
        assertThat(rowsHolding(id(own), CorpusSamples.HAEM_CHEM.getFirst().accessionNo()))
                .as("the scan finds a stored number")
                .isOne();
    }

    /** The load's stored rows in any of whose columns (as one JSON text) {@code text} appears. */
    long rowsHolding(UUID batchId, String text) {
        return jdbc.sql("""
                        SELECT count(*) FROM import_row
                         WHERE batch_id = :batch AND CAST(to_jsonb(import_row) AS text) LIKE :text
                        """)
                .param("batch", batchId)
                .param("text", "%" + text + "%")
                .query(Long.class)
                .single();
    }

    /**
     * (b): a file in a wrong profile's layout with markers that fit the kit-lot pattern in every cell is refused at the
     * header, and no marker reaches any table, the answer or a log line. S5.10a (E90, a named change of S5.10h's case):
     * the refusal is a {@code REFUSED} load with its code and no row, answered 201, and audited.
     */
    @Test
    void aFileInAWrongProfilesLayoutIsRefusedAndNoMarkerReachesAnything(CapturedOutput output) throws Exception {
        CorpusFile file = UploadFixtures.file("wrong-profile/hiv-rapid-layout-with-markers.csv");

        MvcResult result = upload(SEROLOGY_ENTRY, "serology", file.test(), file.bytes());

        assertThat(result.getResponse().getStatus()).isEqualTo(201);
        JsonNode load = json(result);
        assertThat(load.get("status").asString()).isEqualTo("REFUSED");
        assertThat(load.get("outcomeCode").asString()).isEqualTo("HEADER_NOT_THE_TEMPLATE");
        assertThat(load.get("sentence").asString()).isEqualTo(ReadCode.HEADER_NOT_THE_TEMPLATE.sentence());
        assertThat(stagedRows(id(load))).isEmpty();
        assertThat(auditRows(id(load))).isOne();
        assertThat(HostileFiles.MARKERS
                        .matcher(result.getResponse().getContentAsString())
                        .find())
                .isFalse();
        assertThat(UploadFixtures.columnsMatching(jdbc, HostileFiles.MARKERS)).isEmpty();
        assertThat(HostileFiles.MARKERS.matcher(output.getAll()).find()).isFalse();
        assertALoggedMarkerIsFound(output);
    }

    /**
     * (b): a kit lot not of its pattern gives an invalid row whose problem names the field, never the value; a
     * conforming one is stored as typed entry would store it.
     */
    @Test
    void aKitLotIsStoredOnlyWhenItHasItsPattern() throws Exception {
        JsonNode refused = json(upload(
                SEROLOGY_ENTRY,
                "serology",
                "dengue_igm",
                UploadFixtures.file("marker/kit-lot-not-conforming.csv").bytes()));
        JsonNode kept = json(upload(
                SEROLOGY_ENTRY,
                "serology",
                "dengue_igm",
                UploadFixtures.file("marker/kit-lot-dash.csv").bytes()));

        Map<String, Object> invalid = stagedRows(id(refused)).getFirst();
        assertThat(invalid.get("class")).isEqualTo("INVALID");
        assertThat(problems(invalid)).containsExactly("kit_lot:pattern");
        assertThat(jsonOf(invalid.get("values_json")).has("kit_lot")).isFalse();
        Map<String, Object> valid = stagedRows(id(kept)).getFirst();
        assertThat(valid.get("class")).isEqualTo("NEW");
        assertThat(jsonOf(valid.get("values_json")).get("kit_lot").asString()).isEqualTo("-AB1");
    }

    /**
     * E98 with E74 (i): the stored row numbers are the rows a spreadsheet shows (D292). The first data row is row 2;
     * a blank record (row 3) holds no row; a quoted cell with a line break (row 4) is one row; each stored row has the
     * class its own row earns ({@code NEW}, {@code INVALID}, {@code SAME}, {@code DIFFERENT}, {@code INVALID}), so a
     * classification joined to the wrong row shows a wrong class.
     */
    @Test
    void theStoredRowNumbersAreTheRowsASpreadsheetShows() throws Exception {
        List<List<String>> template = SyntheticFiles.templateRows("glucose");
        UploadFixtures.typedNumericResult(
                jdbc, "glucose", template.get(2).get(0), template.get(2).get(1));
        UploadFixtures.typedNumericResult(jdbc, "glucose", template.get(3).get(0), "9.9");
        String csv = header("glucose")
                + String.join(",", template.get(0)) + "\r\n"
                + "\r\n"
                + template.get(1).get(0) + ",\"6.8\r\n7.1\"," + template.get(1).get(2) + "\r\n"
                + String.join(",", template.get(2)) + "\r\n"
                + String.join(",", template.get(3)) + "\r\n"
                + template.get(4).get(0) + "," + template.get(4).get(1) + ",\r\n";

        JsonNode load = json(upload(HAEM_CHEM_ENTRY, "haem-chem", "glucose", ascii(csv)));

        Map<Integer, Map<String, Object>> rows = byRowNo(id(load));
        assertThat(new java.util.TreeSet<>(rows.keySet()))
                .as("2 for the first data row; the blank record (3) holds no row")
                .containsExactly(2, 4, 5, 6, 7);
        assertThat(rows.get(2).get("class")).isEqualTo("NEW");
        assertThat(rows.get(4).get("class")).isEqualTo("INVALID");
        assertThat(problems(rows.get(4))).containsExactly("value:NOT_A_NUMBER");
        assertThat(rows.get(5).get("class")).isEqualTo("SAME");
        assertThat(rows.get(6).get("class")).isEqualTo("DIFFERENT");
        assertThat(rows.get(7).get("class")).isEqualTo("INVALID");
        assertThat(problems(rows.get(7))).containsExactly("released_at:REQUIRED");
        assertThat(rows.get(2).get("accession_no")).isEqualTo(template.get(0).get(0));
        assertThat(rows.get(6).get("accession_no")).isEqualTo(template.get(3).get(0));
    }

    /**
     * E114 (S5.10's rule, E102 New (3)): every row whose sample was found is passed to {@code classify}, valid or not,
     * so a valid row and an invalid row (a value above its form's maximum) for the same sample are both
     * {@code INVALID} with {@code DUPLICATE_IN_FILE}, and nothing of that sample is staged {@code NEW}.
     */
    @Test
    void aDuplicateIsInvalidEvenWhenItsTwinIsInvalidForAnotherReason() throws Exception {
        String h1 = CorpusSamples.HAEM_CHEM.get(0).accessionNo();
        String csv = header("glucose") + h1 + ",5.4,2026-11-23 11:30\r\n" + h1 + ",99.0,2026-11-23 11:30\r\n";

        JsonNode load = json(upload(HAEM_CHEM_ENTRY, "haem-chem", "glucose", ascii(csv)));

        Map<Integer, Map<String, Object>> rows = byRowNo(id(load));
        assertThat(rows.get(2).get("class")).isEqualTo("INVALID");
        assertThat(problems(rows.get(2))).containsExactly("accession_no:DUPLICATE_IN_FILE");
        assertThat(rows.get(3).get("class")).isEqualTo("INVALID");
        assertThat(problems(rows.get(3))).containsExactlyInAnyOrder("value:maximum", "accession_no:DUPLICATE_IN_FILE");
        assertThat(load.get("newRows").asInt()).isZero();
        assertThat(load.get("status").asString()).isEqualTo("NOTHING_TO_LOAD");
    }

    // ==== S5.10a: the refusals and SAME_FILE ====

    /**
     * (e), E90 New (2): the same file again is a {@code REFUSED} load with the next number, no rows and one
     * {@code IMPORT_BATCH_STAGED} audit row ({@code REFUSED}, {@code SAME_FILE}), answered 201; its sentence names the
     * earlier load; the hash is never answered.
     */
    @Test
    void theSameFileTwiceIsARefusedLoadWithTheNextNumberNamingTheEarlierLoad() throws Exception {
        byte[] file = SyntheticFiles.template("glucose").bytes();
        JsonNode first = json(upload(HAEM_CHEM_ENTRY, "haem-chem", "glucose", file));

        MvcResult second = upload(HAEM_CHEM_ENTRY, "haem-chem", "glucose", file);

        assertThat(second.getResponse().getStatus()).isEqualTo(201);
        JsonNode refused = json(second);
        assertThat(refused.get("status").asString()).isEqualTo("REFUSED");
        assertThat(refused.get("outcomeCode").asString()).isEqualTo(ImportService.SAME_FILE);
        UUID id = id(refused);
        assertThat(auditRows(id)).as("the refusal's audit row").isOne();
        JsonNode diff = jsonOf(auditRow(id).get("diff_json"));
        assertThat(diff.get("outcome").asString()).isEqualTo("REFUSED");
        assertThat(diff.get("refusalCode").asString()).isEqualTo(ImportService.SAME_FILE);
        assertThat(diff.get("newRows").asInt() + diff.get("invalidRows").asInt())
                .isZero();
        assertThat(refused.get("batchNo").asInt())
                .isEqualTo(first.get("batchNo").asInt() + 1);
        assertThat(refused.get("sentence").asString())
                .isEqualTo("This file was already uploaded as Load "
                        + first.get("batchNo").asInt()
                        + ". To load rows that were not loaded, upload a file with only those rows.");
        assertThat(refused.get("newRows").asInt()).isZero();
        assertThat(stagedRows(id)).as("a refused load has no row").isEmpty();
        Map<String, Object> batch = batch(id);
        assertThat(batch.get("status")).isEqualTo("REFUSED");
        assertThat(batch.get("outcome_code")).isEqualTo(ImportService.SAME_FILE);
        assertThat(batch.get("finished_at")).as("created final").isNotNull();
        assertThat(second.getResponse().getContentAsString())
                .as("E64: the hash is never answered")
                .doesNotContain(ImportService.sha256(file));
    }

    /**
     * (e): the check is made under the department's staging lock, so two identical uploads give one load and one refusal.
     * Two people send them (S5.10q: one person's second upload at once would be busy, never a load).
     */
    @Test
    void twoIdenticalUploadsAtOnceGiveOneLoadAndOneRefusal() throws Exception {
        byte[] body = SyntheticFiles.template("glucose").bytes();
        secondHaemChemEntry();
        List<String> tokens = List.of(tokenFor(HAEM_CHEM_ENTRY), tokenFor(HAEM_CHEM_SECOND_ENTRY));
        long before = loads();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Function<String, Callable<MvcResult>> sendWith = token -> () -> {
                start.await();
                return mockMvc.perform(post(UPLOAD)
                                .param("department", "haem-chem")
                                .param("test", "glucose")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                .contentType("text/csv")
                                .content(body))
                        .andReturn();
            };
            Future<MvcResult> one = pool.submit(sendWith.apply(tokens.get(0)));
            Future<MvcResult> two = pool.submit(sendWith.apply(tokens.get(1)));
            start.countDown();
            List<JsonNode> answers = List.of(json(one.get(60, TimeUnit.SECONDS)), json(two.get(60, TimeUnit.SECONDS)));

            assertThat(answers)
                    .extracting(answer -> answer.get("status").asString())
                    .containsExactlyInAnyOrder("STAGED", "REFUSED");
            assertThat(loads()).as("both are recorded as loads").isEqualTo(before + 2);
            JsonNode staged = answers.stream()
                    .filter(answer -> answer.get("status").asString().equals("STAGED"))
                    .findFirst()
                    .orElseThrow();
            JsonNode refused = answers.stream()
                    .filter(answer -> answer.get("status").asString().equals("REFUSED"))
                    .findFirst()
                    .orElseThrow();
            assertThat(refused.get("outcomeCode").asString()).isEqualTo(ImportService.SAME_FILE);
            assertThat(refused.get("batchNo").asInt())
                    .isEqualTo(staged.get("batchNo").asInt() + 1);
            assertThat(refused.get("sentence").asString())
                    .contains("Load " + staged.get("batchNo").asInt() + ".");
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * (e), S5.10a (code review of unit S5-U4a, round 1, suggestion 1): the {@code SAME_FILE} read is made under the
     * department's staging lock, deterministically. The test holds the lock in its own transaction and, in it, stages
     * a load of the glucose template's hash; the upload of that template, started on another thread, is seen waiting
     * on the lock ({@code pg_locks}); then the test commits. Read under the lock, the upload sees the committed load
     * and is refused ({@code SAME_FILE}, naming it); read before the lock, it would have seen nothing and staged the
     * file.
     */
    @Test
    void theSameFileReadWaitsForTheStagingLockAndSeesTheLoadCommittedMeanwhile() throws Exception {
        byte[] body = SyntheticFiles.template("glucose").bytes();
        String token = tokenFor(HAEM_CHEM_ENTRY);
        int profileVersion =
                profiles.find("haem-chem", "glucose").profile().orElseThrow().version();
        UUID creator = userId(HAEM_CHEM_ENTRY);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            int[] heldBatchNo = new int[1];
            Future<MvcResult> upload = new TransactionTemplate(transactionManager).execute(status -> {
                jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                        .param("key", ImportLocks.stagingKey(HAEM_CHEM))
                        .query((row, number) -> 1)
                        .single();
                heldBatchNo[0] = jdbc.sql(
                                "SELECT COALESCE(MAX(batch_no), 0) + 1 FROM import_batch WHERE department_id = :d")
                        .param("d", HAEM_CHEM)
                        .query(Integer.class)
                        .single();
                jdbc.sql("""
                                INSERT INTO import_batch (id, department_id, batch_no, test_code, profile_version,
                                    status, file_sha256, file_bytes, new_rows, same_rows, different_rows,
                                    invalid_rows, classification_version, operation_generation, created_by,
                                    created_at, version, is_synthetic)
                                VALUES (:id, :department, :batchNo, 'glucose', :profileVersion, 'STAGED', :sha, :bytes,
                                        5, 0, 0, 0, 1, 0, :createdBy, now(), 0, true)
                                """)
                        .param("id", UUID.randomUUID())
                        .param("department", HAEM_CHEM)
                        .param("batchNo", heldBatchNo[0])
                        .param("profileVersion", profileVersion)
                        .param("sha", ImportService.sha256(body))
                        .param("bytes", body.length)
                        .param("createdBy", creator)
                        .update();
                Future<MvcResult> started = pool.submit(() -> mockMvc.perform(post(UPLOAD)
                                .param("department", "haem-chem")
                                .param("test", "glucose")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                                .contentType("text/csv")
                                .content(body))
                        .andReturn());
                awaitAnotherSessionWaitingOnAnAdvisoryLock(started);
                return started;
            });

            JsonNode answer = json(upload.get(60, TimeUnit.SECONDS));

            assertThat(answer.get("status").asString())
                    .as("read under the lock: the load committed while the upload waited is seen")
                    .isEqualTo("REFUSED");
            assertThat(answer.get("outcomeCode").asString()).isEqualTo(ImportService.SAME_FILE);
            assertThat(answer.get("batchNo").asInt()).isEqualTo(heldBatchNo[0] + 1);
            assertThat(answer.get("sentence").asString()).isEqualTo(ImportService.sameFileSentence(heldBatchNo[0]));
            assertThat(stagedRows(id(answer))).isEmpty();
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * Polls {@code pg_locks} (at most 30 s) until a session other than this one waits on an advisory lock; fails if the
     * upload ends first (it did not wait on the lock) or the time runs out.
     */
    private void awaitAnotherSessionWaitingOnAnAdvisoryLock(Future<MvcResult> upload) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (true) {
            long waiting = jdbc.sql("""
                            SELECT count(*) FROM pg_locks
                             WHERE locktype = 'advisory' AND NOT granted AND pid <> pg_backend_pid()
                            """).query(Long.class).single();
            if (waiting > 0) {
                return;
            }
            assertThat(upload.isDone())
                    .as("the upload ended without waiting on the staging lock")
                    .isFalse();
            assertThat(System.nanoTime() - deadline)
                    .as("the upload was never seen waiting on the staging lock")
                    .isNegative();
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    /**
     * S5.10a, E65 New (3), E90: every file of the corpus that the reader refuses (the reader is the oracle: S5.5
     * compares it with the corpus's independent checks), within the body limit, for each department and test with a
     * profile (code review of unit S5-U4a, round 1, suggestion 5: not glucose only), uploaded by that department's Data
     * entry login, is a {@code REFUSED} load with the reader's code, no row (a file refused after rows were handed out
     * included) and its audit row, answered 201.
     *
     * <p>The case makes 25 counted uploads by one login (28 Dec 2026), and the default allows 30 an hour (S5.10t). When
     * new corpus files bring it to a 31st, that upload is answered 429, and the plan's remedy is due (Erratum 6's E176a):
     * {@code uploadCounts.forgetAll()} before each upload of the loop.
     */
    @Test
    void eachReaderRefusalOfTheCorpusIsARefusedLoadWithNoRowAndItsAuditRow() throws Exception {
        int checked = 0;
        Map<String, Integer> checkedByDepartment = new HashMap<>();
        for (CorpusFile file : java.util.stream.Stream.concat(
                        SyntheticFiles.all().stream(), HostileFiles.all().stream())
                .filter(file -> file.size() <= Integer.parseInt(ImportsProperties.DEFAULT_BODY_LIMIT_BYTES))
                .toList()) {
            java.util.Optional<ImportProfiles.ImportProfile> profile =
                    profiles.find(file.department(), file.test()).profile();
            if (profile.isEmpty()) {
                continue;
            }
            java.util.Optional<ReadCode> expected = new CsvRowSource(
                            file.bytes(), profile.get(), CsvRowSource.Limits.DEFAULTS)
                    .read(row -> {}, () -> false)
                    .refusal();
            if (expected.isEmpty()) {
                continue;
            }

            MvcResult result = upload(dataEntryOf(file.department()), file.department(), file.test(), file.bytes());

            assertThat(result.getResponse().getStatus()).as(file.name()).isEqualTo(201);
            JsonNode load = json(result);
            assertThat(load.get("status").asString()).as(file.name()).isEqualTo("REFUSED");
            assertThat(load.get("outcomeCode").asString())
                    .as(file.name())
                    .isEqualTo(expected.get().code());
            assertThat(load.get("sentence").asString())
                    .as(file.name())
                    .isEqualTo(expected.get().sentence());
            UUID id = id(load);
            assertThat(stagedRows(id)).as(file.name()).isEmpty();
            assertThat(auditRows(id)).as(file.name()).isOne();
            assertThat(jsonOf(auditRow(id).get("diff_json")).get("refusalCode").asString())
                    .as(file.name())
                    .isEqualTo(expected.get().code());
            assertThat(batch(id).get("department_id"))
                    .as(file.name())
                    .isEqualTo(profile.get().departmentId());
            checked++;
            checkedByDepartment.merge(file.department(), 1, Integer::sum);
        }
        assertThat(checked)
                .as("the control: the corpus has files the reader refuses (encodings, NUL, records, headers)")
                .isGreaterThanOrEqualTo(5);
        assertThat(checkedByDepartment.keySet())
                .as("refused files of both departments with profiles went through the stored refusal")
                .containsExactlyInAnyOrder(SyntheticFiles.HAEM_CHEM, SyntheticFiles.SEROLOGY);
    }

    /** The Data entry login of a department with import profiles. */
    static String dataEntryOf(String department) {
        return switch (department) {
            case SyntheticFiles.HAEM_CHEM -> HAEM_CHEM_ENTRY;
            case SyntheticFiles.SEROLOGY -> SEROLOGY_ENTRY;
            default -> throw new IllegalArgumentException("no Data entry login for this department");
        };
    }

    // ==== refused before the body is read; isolation ====

    /**
     * E102 New (6): nothing behind S5.10's own check refuses this caller (the lookup and the import SQL ask only that
     * it see the department; {@code classify} asks {@code RESULT_READ}, which it holds), so this case fails for the
     * check alone. The body is over the limit: had it been read first, the answer would be the buffer's 413.
     */
    @Test
    void aCallerWithResultReadButNotImportLoadIsRefusedBeforeTheBodyIsRead() throws Exception {
        resultReader();
        long before = loads();

        MvcResult result = upload(
                HAEM_CHEM_RESULT_READER,
                "haem-chem",
                "glucose",
                UploadFixtures.file("size/body-5mib-plus-one.csv").bytes());

        assertThat(result.getResponse().getStatus()).isEqualTo(403);
        assertThat(loads()).isEqualTo(before);

        MvcResult clean = upload(
                HAEM_CHEM_RESULT_READER,
                "haem-chem",
                "glucose",
                SyntheticFiles.template("glucose").bytes());
        assertThat(clean.getResponse().getStatus()).isEqualTo(403);
        assertThat(loads()).isEqualTo(before);
    }

    @Test
    void anotherDepartmentsDataEntryUserIsRefusedAndNothingIsWritten() throws Exception {
        long before = loads();

        MvcResult result = upload(
                SEROLOGY_ENTRY,
                "haem-chem",
                "glucose",
                SyntheticFiles.template("glucose").bytes());

        // S5.10g (E93 (i), D326): Serology's Data entry user cannot see Haematology/Chemistry, so the department is
        // unknown to it: 404, not 403 (S5.10's interim answer was 403).
        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(result).get("detail").asString()).isEqualTo("Department not found.");
        assertThat(loads()).isEqualTo(before);
        assertThat(result.getResponse().getContentAsString()).doesNotContain("NPHRL-");
    }

    @Test
    void aBodyOverTheLimitIsRefusedAndNothingIsWritten() throws Exception {
        long before = loads();
        CorpusFile file = UploadFixtures.file("size/body-5mib-plus-one.csv");
        assertThat(file.size()).isEqualTo(Integer.parseInt(ImportsProperties.DEFAULT_BODY_LIMIT_BYTES) + 1);

        MvcResult result = upload(HAEM_CHEM_ENTRY, "haem-chem", "glucose", file.bytes());

        assertThat(result.getResponse().getStatus()).isEqualTo(413);
        assertThat(json(result).get("type").asString()).isEqualTo("/problems/file-too-large");
        assertThat(loads()).isEqualTo(before);
    }

    // ==== S5.10g: the department and test checks, and the bodies refused before reading ====

    @Test
    void aRetiredTestIsRefusedBeforeTheBodyIsRead() throws Exception {
        long before = loads();

        MvcResult result = upload(
                SEROLOGY_ENTRY,
                "serology",
                SyntheticFiles.RETIRED,
                UploadFixtures.file("size/body-5mib-plus-one.csv").bytes());

        assertThat(result.getResponse().getStatus()).isEqualTo(409);
        JsonNode problem = json(result);
        assertThat(problem.get("code").asString()).isEqualTo("TEST_RETIRED");
        assertThat(problem.get("detail").asString())
                .isEqualTo("This test is no longer in use. Its results cannot be loaded.");
        assertThat(loads()).isEqualTo(before);
    }

    /** E61 New (2): they see the department and hold no import permission there. */
    @Test
    void theDirectorAndTheAdminAreRefusedBeforeTheBodyIsRead() throws Exception {
        long before = loads();
        for (String user : List.of(DIRECTOR, ADMIN)) {
            MvcResult result = upload(
                    user,
                    "haem-chem",
                    "glucose",
                    UploadFixtures.file("size/body-5mib-plus-one.csv").bytes());

            assertThat(result.getResponse().getStatus()).as(user).isEqualTo(403);
        }
        assertThat(loads()).isEqualTo(before);
    }

    /** E93 (a): an unknown test, and a test that has no import profile here, get one 404 with one body. */
    @Test
    void anUnknownTestAndAnotherDepartmentsTestGetOneAndTheSame404() throws Exception {
        long before = loads();

        MvcResult unknown = upload(
                HAEM_CHEM_ENTRY,
                "haem-chem",
                "no_such_test",
                SyntheticFiles.template("glucose").bytes());
        MvcResult elsewhere = upload(
                HAEM_CHEM_ENTRY,
                "haem-chem",
                "hiv_rapid",
                SyntheticFiles.template("hiv_rapid").bytes());

        for (MvcResult result : List.of(unknown, elsewhere)) {
            assertThat(result.getResponse().getStatus()).isEqualTo(404);
            assertThat(json(result).get("type").asString()).isEqualTo("/problems/import-not-offered");
        }
        assertThat(withoutInstance(elsewhere)).isEqualTo(withoutInstance(unknown));
        assertThat(loads()).isEqualTo(before);
    }

    /** E93 (b): Microbiology's own Data entry user, for {@code culture}: no profile names Microbiology. */
    @Test
    void microbiologysOwnStaffGetTheSame404ForCulture() throws Exception {
        long before = loads();

        MvcResult culture = upload(MICRO_ENTRY, "micro", "culture", ascii("accession_no\r\n"));
        MvcResult unknown = upload(HAEM_CHEM_ENTRY, "haem-chem", "no_such_test", ascii("accession_no\r\n"));

        assertThat(culture.getResponse().getStatus()).isEqualTo(404);
        assertThat(json(culture).get("type").asString()).isEqualTo("/problems/import-not-offered");
        assertThat(withoutInstance(culture)).isEqualTo(withoutInstance(unknown));
        assertThat(loads()).isEqualTo(before);
    }

    /**
     * E93 (c): a department the caller cannot see (Serology, whose test is offered), and a code that names no
     * department, get the unknown department's 404, equal to each other and, {@code instance} aside, to an export's
     * answer for the code that names no department (asked by a holder of {@code EXPORT}).
     */
    @Test
    void aDepartmentTheCallerCannotSeeAndAnUnknownCodeGetTheUnknownDepartments404() throws Exception {
        long before = loads();

        MvcResult serology = upload(
                HAEM_CHEM_ENTRY,
                "serology",
                "dengue_igm",
                SyntheticFiles.template("dengue_igm").bytes());
        MvcResult unknown = upload(
                HAEM_CHEM_ENTRY,
                "no-such-department",
                "dengue_igm",
                SyntheticFiles.template("dengue_igm").bytes());
        MvcResult export = mockMvc.perform(get("/api/v1/exports/csv")
                        .param("department", "no-such-department")
                        .param("range", "30d")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(HAEM_CHEM_HEAD)))
                .andReturn();

        assertThat(serology.getResponse().getStatus()).isEqualTo(404);
        assertThat(unknown.getResponse().getStatus()).isEqualTo(404);
        assertThat(export.getResponse().getStatus()).isEqualTo(404);
        assertThat(withoutInstance(serology)).isEqualTo(withoutInstance(unknown));
        assertThat(withoutInstance(unknown)).isEqualTo(withoutInstance(export));
        assertThat(serology.getResponse().getContentType())
                .isEqualTo(export.getResponse().getContentType());
        assertThat(loads()).isEqualTo(before);
    }

    @Test
    void aFormEncodedBodyIsUnsupportedAndNothingIsWritten() throws Exception {
        long before = loads();

        MvcResult result = mockMvc.perform(post(UPLOAD)
                        .param("department", "haem-chem")
                        .param("test", "glucose")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(HAEM_CHEM_ENTRY))
                        .contentType("application/x-www-form-urlencoded")
                        .content(SyntheticFiles.template("glucose").bytes()))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(415);
        assertThat(loads()).isEqualTo(before);
    }

    /**
     * The second reader's finding 9: no {@code .content(…)} call, so MockMvc reports no length
     * ({@code getContentLengthLong()} is -1) and adds no header. The 411 for a chunked request on the wire is S5.10f's.
     */
    @Test
    void aRequestWithNoLengthIs411BeforeItIsRead() throws Exception {
        long before = loads();

        MvcResult result = mockMvc.perform(post(UPLOAD)
                        .param("department", "haem-chem")
                        .param("test", "glucose")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(HAEM_CHEM_ENTRY))
                        .contentType("text/csv"))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(411);
        assertThat(json(result).get("type").asString()).isEqualTo("/problems/length-required");
        assertThat(loads()).isEqualTo(before);
    }

    // ==== helpers ====

    /** The answer's body without its {@code instance}. */
    JsonNode withoutInstance(MvcResult result) throws Exception {
        tools.jackson.databind.node.ObjectNode body = (tools.jackson.databind.node.ObjectNode)
                jsonMapper.readTree(result.getResponse().getContentAsString());
        body.remove("instance");
        return body;
    }

    MvcResult upload(String user, String department, String test, byte[] body) throws Exception {
        return mockMvc.perform(post(UPLOAD)
                        .param("department", department)
                        .param("test", test)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(user))
                        .contentType("text/csv")
                        .content(body))
                .andReturn();
    }

    static String header(String test) {
        return String.join(",", SyntheticFiles.header(test)) + "\r\n";
    }

    static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    static UUID id(JsonNode load) {
        return UUID.fromString(load.get("id").asString());
    }

    long loads() {
        return jdbc.sql("SELECT count(*) FROM import_batch").query(Long.class).single();
    }

    /** The stored rows, of every load now in the table, whose {@code values} hold the key {@code accession_no}. */
    long valuesWithTheAccessionKey() {
        return jdbc.sql("SELECT count(*) FROM import_row WHERE jsonb_exists(\"values\", 'accession_no')")
                .query(Long.class)
                .single();
    }

    /** The load's {@code IMPORT_BATCH_STAGED} audit rows (the audit log is append-only: counted by the load's id). */
    long auditRows(UUID batchId) {
        return jdbc.sql("""
                        SELECT count(*) FROM audit_event
                         WHERE entity_id = :id AND action = 'IMPORT_BATCH_STAGED'
                        """).param("id", batchId).query(Long.class).single();
    }

    Map<String, Object> auditRow(UUID batchId) {
        return jdbc.sql("""
                        SELECT action, actor_id, department_id, entity_type, CAST(diff AS text) AS diff_json
                          FROM audit_event
                         WHERE entity_id = :id
                        """).param("id", batchId).query().singleRow();
    }

    Map<String, Object> batch(UUID id) {
        return jdbc.sql("SELECT * FROM import_batch WHERE id = :id")
                .param("id", id)
                .query()
                .singleRow();
    }

    List<Map<String, Object>> stagedRows(UUID batchId) {
        List<Map<String, Object>> rows = new ArrayList<>();
        jdbc.sql("""
                        SELECT row_no, department_id, sample_id, accession_no, CAST("values" AS text) AS values_json,
                               class, CAST(problems AS text) AS problems_json, different_fields, matched_result_id,
                               matched_result_version
                          FROM import_row WHERE batch_id = :batch ORDER BY row_no
                        """)
                .param("batch", batchId)
                .query((rs, n) -> {
                    Map<String, Object> row = new HashMap<>();
                    row.put("row_no", rs.getInt("row_no"));
                    row.put("department_id", rs.getObject("department_id", UUID.class));
                    row.put("sample_id", rs.getObject("sample_id", UUID.class));
                    row.put("accession_no", rs.getString("accession_no"));
                    row.put("values_json", rs.getString("values_json"));
                    row.put("class", rs.getString("class"));
                    row.put("problems_json", rs.getString("problems_json"));
                    row.put("different_fields", List.of((String[])
                            rs.getArray("different_fields").getArray()));
                    row.put("matched_result_id", rs.getObject("matched_result_id", UUID.class));
                    row.put("matched_result_version", rs.getObject("matched_result_version"));
                    return row;
                })
                .list()
                .forEach(rows::add);
        return rows;
    }

    Map<Integer, Map<String, Object>> byRowNo(UUID batchId) {
        Map<Integer, Map<String, Object>> rows = new HashMap<>();
        stagedRows(batchId).forEach(row -> rows.put((Integer) row.get("row_no"), row));
        return rows;
    }

    /** A row's problems as {@code field:code} texts, in order. */
    List<String> problems(Map<String, Object> row) {
        List<String> problems = new ArrayList<>();
        jsonOf(row.get("problems_json"))
                .forEach(problem -> problems.add((problem.get("field").isNull()
                                ? "null"
                                : problem.get("field").asString())
                        + ":" + problem.get("code").asString()));
        return problems;
    }

    JsonNode jsonOf(Object text) {
        return jsonMapper.readTree((String) text);
    }

    /**
     * A holder of the quality assurance role (main-application plan M3.4b, D324: the audit log and account management
     * only) and the upload, which has no coarse gate by design (D326, E93: the department first, then the
     * permissions; unit M3-U3a's route sweep lists it so). The holder knows no department: its upload to Haematology/
     * Chemistry is the unknown department's 404, body for body as for a code that names no department; to Microbiology
     * it is 403, since an all-departments grant makes a restricted department "withheld"
     * ({@code AccessContext.isWithheldByRestriction}). Neither writes a load or an {@code IMPORT_BATCH_STAGED} row. The
     * control: Haematology/Chemistry's Data entry login gets 201 on the very same request. In this class, not in
     * {@code QualityAssuranceRoleIT}, because the control needs the corpus samples of {@link UploadFixtures}, which is
     * this package's.
     */
    @Test
    void aQualityAssuranceHolderIsAnsweredAsUnknownOrWithheldAndStagesNothing() throws Exception {
        String holder = qualityAssuranceHolder();
        byte[] body = SyntheticFiles.template("glucose").bytes();
        long batchesBefore = countOf("SELECT count(*) FROM import_batch");
        long stagedBefore = countOf("SELECT count(*) FROM audit_event WHERE action = 'IMPORT_BATCH_STAGED'");

        MvcResult haemChem = upload(holder, "haem-chem", "glucose", body);
        MvcResult unknown = upload(holder, "no-such-department", "glucose", body);
        MvcResult micro = upload(holder, "micro", "glucose", body);

        assertThat(haemChem.getResponse().getStatus())
                .as("the holder in Haem/Chem")
                .isEqualTo(404);
        assertThat(unknown.getResponse().getStatus())
                .as("a code that names no department")
                .isEqualTo(404);
        assertThat(withoutInstance(haemChem))
                .as("the unknown department's answer, body for body")
                .isEqualTo(withoutInstance(unknown));
        assertThat(withoutInstance(haemChem).get("detail").asString()).isEqualTo("Department not found.");
        assertThat(micro.getResponse().getStatus())
                .as("the holder in Microbiology")
                .isEqualTo(403);
        assertThat(countOf("SELECT count(*) FROM import_batch")).as("no load").isEqualTo(batchesBefore);
        assertThat(countOf("SELECT count(*) FROM audit_event WHERE action = 'IMPORT_BATCH_STAGED'"))
                .as("no staged row")
                .isEqualTo(stagedBefore);

        MvcResult control = upload(HAEM_CHEM_ENTRY, "haem-chem", "glucose", body);
        assertThat(control.getResponse().getStatus())
                .as("control: Haem/Chem's Data entry on the same request")
                .isEqualTo(201);
        assertThat(countOf("SELECT count(*) FROM import_batch"))
                .as("control: one load")
                .isEqualTo(batchesBefore + 1);
    }

    private long countOf(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    /** The fixture holder of the quality assurance role: an all-departments grant (created once per database). */
    private String qualityAssuranceHolder() {
        String username = "qa.upload.holder";
        boolean exists = jdbc.sql("SELECT count(*) FROM app_user WHERE username = :username")
                        .param("username", username)
                        .query(Long.class)
                        .single()
                > 0;
        if (!exists) {
            UUID id = UUID.randomUUID();
            jdbc.sql("""
                            INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                            VALUES (:id, :username, :hash, 'Synthetic test login', true, now())
                            """)
                    .param("id", id)
                    .param("username", username)
                    .param("hash", passwordEncoder.encode(SEED_PASSWORD))
                    .update();
            jdbc.sql("""
                            INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                            SELECT :id, :user, CAST(NULL AS uuid), r.id, r.all_departments FROM role r
                             WHERE r.code = 'QUALITY_ASSURANCE'
                            """).param("id", UUID.randomUUID()).param("user", id).update();
            identityLookup.evictAll();
        }
        return username;
    }

    /** The fixture login {@link #HAEM_CHEM_SECOND_ENTRY} (created once per database). */
    private void secondHaemChemEntry() {
        boolean exists = jdbc.sql("SELECT count(*) FROM app_user WHERE username = :username")
                        .param("username", HAEM_CHEM_SECOND_ENTRY)
                        .query(Long.class)
                        .single()
                > 0;
        if (exists) {
            return;
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Synthetic test login', true, now())
                        """)
                .param("id", id)
                .param("username", HAEM_CHEM_SECOND_ENTRY)
                .param("hash", passwordEncoder.encode(SEED_PASSWORD))
                .update();
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = 'DATA_ENTRY'
                        """)
                .param("id", UUID.randomUUID())
                .param("user", id)
                .param("department", HAEM_CHEM)
                .update();
        identityLookup.evictAll();
    }

    /** The fixture login of {@link #HAEM_CHEM_RESULT_READER} (created once per database). */
    void resultReader() {
        jdbc.sql("""
                        INSERT INTO role (id, code, name, all_departments)
                        VALUES (:id, :code, 'Test role (test only)', false)
                        ON CONFLICT (code) DO NOTHING
                        """)
                .param("id", UUID.randomUUID())
                .param("code", RESULT_READER_ROLE)
                .update();
        jdbc.sql("""
                        INSERT INTO role_permission (role_id, permission_id)
                        SELECT r.id, p.id FROM role r, permission p WHERE r.code = :role AND p.code = 'RESULT_READ'
                        ON CONFLICT DO NOTHING
                        """).param("role", RESULT_READER_ROLE).update();
        boolean exists = jdbc.sql("SELECT count(*) FROM app_user WHERE username = :username")
                        .param("username", HAEM_CHEM_RESULT_READER)
                        .query(Long.class)
                        .single()
                > 0;
        if (exists) {
            return;
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Synthetic test login', true, now())
                        """)
                .param("id", id)
                .param("username", HAEM_CHEM_RESULT_READER)
                .param("hash", passwordEncoder.encode(SEED_PASSWORD))
                .update();
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = :role
                        """)
                .param("id", UUID.randomUUID())
                .param("user", id)
                .param("department", HAEM_CHEM)
                .param("role", RESULT_READER_ROLE)
                .update();
    }
}

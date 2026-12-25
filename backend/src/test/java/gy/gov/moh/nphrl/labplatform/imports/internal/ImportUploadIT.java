package gy.gov.moh.nphrl.labplatform.imports.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.DepartmentIsolationIT;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusFile;
import gy.gov.moh.nphrl.labplatform.imports.corpus.CorpusSamples;
import gy.gov.moh.nphrl.labplatform.imports.corpus.SyntheticFiles;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MvcResult;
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
 * Every load (none of them has a manifest row) and every result of a corpus sample is removed before and after each
 * test; the corpus's samples are registered once and kept.
 */
class ImportUploadIT extends DepartmentIsolationIT {

    static final String UPLOAD = "/api/v1/imports";

    /** A department role holding {@code RESULT_READ} alone (a fixture, as E61's cases make one). */
    static final String RESULT_READER_ROLE = "IMPORT_TEST_RESULT_READER";

    /** A login holding {@link #RESULT_READER_ROLE} in Haematology/Chemistry. */
    static final String HAEM_CHEM_RESULT_READER = "haemchem.resultreader";

    /** Microbiology's Data entry login (the dev user seeder's, in the {@code ci} profile). */
    static final String MICRO_ENTRY = "micro.entry";

    @Autowired
    private PasswordEncoder passwordEncoder;

    private Map<String, UUID> samples;

    @BeforeEach
    void corpusSamples() {
        UploadFixtures.removeLoadsAndCorpusResults(jdbc);
        samples = UploadFixtures.registerCorpusSamples(jdbc);
    }

    @AfterEach
    void removeLoads() {
        UploadFixtures.removeLoadsAndCorpusResults(jdbc);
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
        assertThat(file.size()).isEqualTo(ImportService.BODY_LIMIT_BYTES + 1);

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

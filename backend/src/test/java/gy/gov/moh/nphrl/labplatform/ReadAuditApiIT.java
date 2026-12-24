package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.testsupport.AuditInsertFailure;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The four reads, audited, through the API (main-application plan, section 5d, step M4.6, "ReadAuditApiIT"): each
 * read writes exactly one row with the record's own department and the served record's id; a list writes one row per
 * page with its filters and page kind; the lookup records its four refusals ({@code found: false}, no department);
 * the order of the lookup's checks (a recorded 403 before the body is read); a failed audit answers 503 and shows
 * nothing; a refused detail and an invalid query write nothing; and no line logged during these tests holds an
 * accession number or a patient code.
 *
 * <p>Each case reads as a user of its own, made with plain SQL (a role-style login, test only), so its rows are found by
 * their actor. The case with an ended session is M4.7's, after M3.
 */
@ExtendWith(OutputCaptureExtension.class)
class ReadAuditApiIT extends SamplesAndResultsApiSupport {

    /** The list row's page key (part (a)'s table); NoOffsetPagingRequestsTest refuses the quoted key in test text. */
    private static final String PAGE = "page";

    /** Two Guyana days no other test uses: the list cases' results are received on them. */
    private static final Instant DAY_ONE = Instant.parse("1997-05-10T14:00:00Z");

    private static final Instant DAY_TWO = Instant.parse("1997-05-11T14:00:00Z");

    /** The identifiers used by the case now running; none may appear in a logged line. */
    private final List<String> identifiers = new ArrayList<>();

    @AfterEach
    void nothingIdentifyingWasLogged(CapturedOutput output) {
        assertThat(AuditInsertFailure.isInstalled(jdbc)).isFalse();
        for (String identifier : identifiers) {
            assertThat(output.getAll()).as("a logged line").doesNotContain(identifier);
        }
    }

    // ==== One row per read, with the record's own facts ====

    @Test
    void getSampleWritesOneRowWithTheSamplesDepartmentAndTheServedId() throws Exception {
        String reader = reader("SEROLOGY", "DATA_ENTRY");
        JsonNode sample = registerSample(SEROLOGY_ENTRY, sampleBody("serology"));
        remember(sample);

        MvcResult read = getAs(reader, SAMPLES + "/" + sample.get("id").asString());

        assertThat(read.getResponse().getStatus()).isEqualTo(200);
        UUID served = UUID.fromString(json(read).get("id").asString());
        assertThat(rows(reader))
                .singleElement()
                .isEqualTo(new Row(
                        "SAMPLE_VIEWED", "SAMPLE", served, departmentOfSample(served), canonical("{\"count\": 1}")));
    }

    /**
     * A Haem/Chem result entered through the API, so it has an event id distinct from its id: the row names the
     * result's own id and department, not the event and not some fixed department.
     */
    @Test
    void getResultWritesOneRowWithTheResultsDepartmentAndTheServedId() throws Exception {
        String reader = reader("HAEM_CHEM", "DATA_ENTRY");
        String accession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        identifiers.add(accession);
        JsonNode entered =
                enterResult(HAEM_CHEM_ENTRY, resultBody("haem-chem", accession, "glucose", 1, Map.of("value", 5.2)));
        assertThat(entered.get("eventId").isNull())
                .as("an event id to tell apart from the id")
                .isFalse();

        MvcResult read = getAs(reader, RESULTS + "/" + entered.get("id").asString());

        assertThat(read.getResponse().getStatus()).isEqualTo(200);
        UUID served = UUID.fromString(json(read).get("id").asString());
        assertThat(departmentOfResult(served)).isEqualTo(HAEM_CHEM);
        assertThat(rows(reader))
                .singleElement()
                .isEqualTo(new Row("RESULT_VIEWED", "RESULT", served, HAEM_CHEM, canonical("{\"count\": 1}")));
    }

    /**
     * A {@code HEAD} request runs the {@code GET} handler, so it writes the same row although no body is served: the
     * over-recording {@code ENVIRONMENT.md} states (privacy review, round 1, note 8).
     */
    @Test
    void aHeadRequestRunsTheGetHandlerAndWritesItsRow() throws Exception {
        String reader = reader("SEROLOGY", "DATA_ENTRY");
        JsonNode sample = registerSample(SEROLOGY_ENTRY, sampleBody("serology"));
        remember(sample);

        MvcResult result = mockMvc.perform(head(SAMPLES + "/" + sample.get("id").asString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(reader)))
                .andReturn();

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        UUID id = UUID.fromString(sample.get("id").asString());
        assertThat(rows(reader))
                .singleElement()
                .isEqualTo(new Row("SAMPLE_VIEWED", "SAMPLE", id, SEROLOGY, canonical("{\"count\": 1}")));
    }

    @Test
    void aFoundLookupWritesOneRowWithTheSamplesDepartmentAndTheServedId() throws Exception {
        String reader = reader("SEROLOGY", "DATA_ENTRY");
        JsonNode sample = registerSample(SEROLOGY_ENTRY, sampleBody("serology"));
        remember(sample);

        MvcResult found = lookupAs(reader, sample.get("accessionNo").asString());

        assertThat(found.getResponse().getStatus()).isEqualTo(200);
        UUID served = UUID.fromString(json(found).get("id").asString());
        assertThat(rows(reader))
                .singleElement()
                .isEqualTo(new Row(
                        "SAMPLE_LOOKED_UP",
                        "SAMPLE",
                        served,
                        departmentOfSample(served),
                        canonical("{\"found\": true}")));
    }

    @Test
    void aListWritesOneRowPerPageWithItsFiltersAndPageKind() throws Exception {
        String reader = reader("SEROLOGY", "DATA_ENTRY");
        UUID test = testId(SEROLOGY, "dengue_igm");
        UUID schema = schemaId(test);
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        for (Instant received : List.of(DAY_ONE, DAY_ONE.plusSeconds(600), DAY_TWO)) {
            String accession = "NPHRL-970510-" + String.format(Locale.ROOT, "%04d", nextSequence());
            identifiers.add(accession);
            String code = patientCode();
            identifiers.add(code);
            UUID sample = fixtures.sample(SEROLOGY, fixtures.patient(code), accession, received);
            fixtures.qualitativeResult(SEROLOGY, sample, test, schema, received, userId(SEROLOGY_ENTRY));
        }
        // "from" at 22:00 Guyana time on 9 May is 02:00 UTC on 10 May: the first day named is the Guyana date, 9 May.
        // "to" exactly at Guyana midnight: the last day named is the day before.
        String filters = "?department=serology&test=dengue_igm&status=ENTERED&size=1"
                + "&from=1997-05-09T22:00:00-04:00&to=1997-05-11T00:00:00-04:00";

        JsonNode first = json(okGet(reader, RESULTS + filters));
        JsonNode second = json(okGet(
                reader, RESULTS + filters + "&cursor=" + first.get("nextCursor").asString()));
        JsonNode back = json(okGet(
                reader,
                RESULTS + filters + "&cursor=" + second.get("previousCursor").asString()));
        JsonNode unfiltered = json(okGet(reader, RESULTS + "?department=serology&size=3"));

        assertThat(first.get("items")).hasSize(1);
        assertThat(second.get("items")).hasSize(1);
        assertThat(back.get("items")).hasSize(1);
        assertThat(first.get("totalItems").asLong()).isEqualTo(2);
        List<Row> rows = rows(reader);
        assertThat(rows).hasSize(4);
        assertThat(rows.get(0)).isEqualTo(listRow(SEROLOGY, filtered(1, "first")));
        assertThat(rows.get(1)).isEqualTo(listRow(SEROLOGY, filtered(1, "after")));
        assertThat(rows.get(2)).isEqualTo(listRow(SEROLOGY, filtered(1, "before")));
        ObjectNode none = jsonMapper
                .createObjectNode()
                .put("count", unfiltered.get("items").size());
        none.putNull("test").putNull("status").putNull("firstDay").putNull("lastDay");
        none.put(PAGE, "first");
        assertThat(rows.get(3)).isEqualTo(listRow(SEROLOGY, none));
    }

    @Test
    void anEmptyPageWritesItsRowWithCountZero() throws Exception {
        String reader = reader("SEROLOGY", "DATA_ENTRY");

        JsonNode page = json(okGet(
                reader, RESULTS + "?department=serology&from=1996-01-01T00:00:00-04:00&to=1996-01-02T00:00:00-04:00"));

        assertThat(page.get("items")).isEmpty();
        ObjectNode diff = jsonMapper.createObjectNode().put("count", 0);
        diff.putNull("test").putNull("status").put("firstDay", "1996-01-01").put("lastDay", "1996-01-01");
        diff.put(PAGE, "first");
        assertThat(rows(reader)).singleElement().isEqualTo(listRow(SEROLOGY, diff));
    }

    // ==== The lookup's refusals ====

    @Test
    void anUnknownNumberIsRecordedAsNotFound() throws Exception {
        String reader = reader("SEROLOGY", "DATA_ENTRY");
        String unknown = "NPHRL-970101-" + String.format(Locale.ROOT, "%04d", nextSequence());
        identifiers.add(unknown);

        MvcResult result = lookupAs(reader, unknown);

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        assertThat(rows(reader)).singleElement().isEqualTo(refusedLookup());
    }

    @Test
    void anotherDepartmentsNumberIsRecordedAsNotFound() throws Exception {
        String reader = reader("SEROLOGY", "DATA_ENTRY");
        JsonNode haem = registerSample(HAEM_CHEM_ENTRY, sampleBody("haem-chem"));
        remember(haem);

        MvcResult result = lookupAs(reader, haem.get("accessionNo").asString());

        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain(haem.get("accessionNo").asString());
        assertThat(rows(reader)).singleElement().isEqualTo(refusedLookup());
    }

    /** A test-only role with QC_READ only: RESULT_READ in no department (M3.4's Viewer once merged). */
    @Test
    void aCallerWithResultReadNowhereIsRecordedAsRefused() throws Exception {
        String reader = testUser("readaudit.noread", Map.of(SEROLOGY, List.of(QC_READER_ROLE)));
        JsonNode sample = registerSample(SEROLOGY_ENTRY, sampleBody("serology"));
        remember(sample);

        MvcResult result = lookupAs(reader, sample.get("accessionNo").asString());

        assertThat(result.getResponse().getStatus()).isEqualTo(403);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(rows(reader)).singleElement().isEqualTo(refusedLookup());
    }

    /**
     * The coarse check holds for an unknown number too: 403 and one {@code found:false} row. Without the check inside the
     * lookup, the service would answer this caller's unknown number 404 (code review, round 1, suggestion 5).
     */
    @Test
    void aCallerWithResultReadNowhereLookingUpAnUnknownNumberIsRecordedAsRefused() throws Exception {
        String reader = testUser("readaudit.noread", Map.of(SEROLOGY, List.of(QC_READER_ROLE)));
        String unknown = "NPHRL-970104-" + String.format(Locale.ROOT, "%04d", nextSequence());
        identifiers.add(unknown);

        MvcResult result = lookupAs(reader, unknown);

        assertThat(result.getResponse().getStatus()).isEqualTo(403);
        assertThat(rows(reader)).singleElement().isEqualTo(refusedLookup());
    }

    @Test
    void aCallerRefusedInTheSamplesDepartmentIsRecordedAsRefused() throws Exception {
        String reader = testUser(
                "readaudit.mixed", Map.of(SEROLOGY, List.of("DATA_ENTRY"), HAEM_CHEM, List.of(QC_READER_ROLE)));
        JsonNode haem = registerSample(HAEM_CHEM_ENTRY, sampleBody("haem-chem"));
        remember(haem);

        MvcResult result = lookupAs(reader, haem.get("accessionNo").asString());

        // Since the merge with unit M3-U2 (register item 104, d): a 404 like an unknown number; the row unchanged.
        assertThat(result.getResponse().getStatus()).isEqualTo(404);
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain(haem.get("accessionNo").asString());
        assertThat(rows(reader)).singleElement().isEqualTo(refusedLookup());
    }

    /**
     * Register item 104 (b), as merged with unit M3-U2: the service's refusals (an unknown number, a number of an
     * impossible date, a department the caller cannot see, one it sees but may not read results in) are ONE answer: the
     * same status, the same headers (the content type included) and a byte-identical body, each with one identical
     * {@code found:false} row; and with the audit insert failing, the same 503, headers and body. So neither the answer
     * nor the log nor a failing audit tells an existing record from an unknown one.
     */
    @Test
    void theLookupsRefusalsAreOneAnswerOneRowAndOne503() throws Exception {
        String reader = testUser(
                "readaudit.mixed", Map.of(SEROLOGY, List.of("DATA_ENTRY"), HAEM_CHEM, List.of(QC_READER_ROLE)));
        String token = tokenFor(reader);
        JsonNode haem = registerSample(HAEM_CHEM_ENTRY, sampleBody("haem-chem"));
        remember(haem);
        String micro = microAccession("micro.entry");
        identifiers.add(micro);
        String unknown = "NPHRL-970105-" + String.format(Locale.ROOT, "%04d", nextSequence());
        identifiers.add(unknown);
        String impossibleDate = "NPHRL-261399-0001";
        identifiers.add(impossibleDate);
        Map<String, String> refusals = new java.util.LinkedHashMap<>();
        refusals.put("unknown", unknown);
        refusals.put("impossible date", impossibleDate);
        refusals.put("not visible", micro);
        refusals.put("not readable", haem.get("accessionNo").asString());

        Map<String, Answer> answers = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> refusal : refusals.entrySet()) {
            answers.put(refusal.getKey(), answer(lookupWithToken(token, refusal.getValue())));
        }
        Map<String, Answer> failing = new java.util.LinkedHashMap<>();
        try (AuditInsertFailure refused = AuditInsertFailure.install(jdbc)) {
            for (Map.Entry<String, String> refusal : refusals.entrySet()) {
                failing.put(refusal.getKey(), answer(lookupWithToken(token, refusal.getValue())));
            }
        }

        Answer first = answers.get("unknown");
        assertThat(first.status()).isEqualTo(404);
        assertThat(answers)
                .allSatisfy((kind, answer) -> assertThat(answer).as(kind).isEqualTo(first));
        assertThat(rows(reader))
                .hasSize(refusals.size())
                .allSatisfy(row -> assertThat(row).isEqualTo(refusedLookup()));
        Answer firstFailing = failing.get("unknown");
        assertThat(firstFailing.status()).isEqualTo(503);
        assertThat(failing)
                .allSatisfy((kind, answer) -> assertThat(answer).as(kind).isEqualTo(firstFailing));
        for (Answer answer : List.copyOf(answers.values())) {
            assertThat(answer.body()).doesNotContain("NPHRL-");
        }
    }

    /** An answer as the caller sees it: status, every header with its values, and the body as written. */
    private record Answer(int status, Map<String, List<String>> headers, String body) {}

    private static Answer answer(MvcResult result) throws Exception {
        Map<String, List<String>> headers = new java.util.TreeMap<>();
        for (String name : result.getResponse().getHeaderNames()) {
            headers.put(name, List.copyOf(result.getResponse().getHeaders(name)));
        }
        return new Answer(
                result.getResponse().getStatus(),
                headers,
                result.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }

    /** The coarse check comes before the body is read: a malformed body is a recorded 403 for a caller without it. */
    @Test
    void aMalformedBodyIsARecordedRefusalWithoutResultReadAndAnUnrecorded400WithIt() throws Exception {
        String withoutRead = testUser("readaudit.noread", Map.of(SEROLOGY, List.of(QC_READER_ROLE)));
        String withRead = reader("SEROLOGY", "DATA_ENTRY");

        for (String body : List.of("{\"accessionNo\": 5}", "not json", "{}")) {
            MvcResult refused = rawLookup(tokenFor(withoutRead), body);
            MvcResult invalid = rawLookup(tokenFor(withRead), body);

            assertThat(refused.getResponse().getStatus()).as(body).isEqualTo(403);
            assertThat(invalid.getResponse().getStatus()).as(body).isEqualTo(400);
        }
        assertThat(rows(withoutRead))
                .hasSize(3)
                .allSatisfy(row -> assertThat(row).isEqualTo(refusedLookup()));
        assertThat(rows(withRead)).isEmpty();
    }

    // ==== A failed audit shows nothing ====

    @Test
    void withTheAuditFailingEveryReadAndEveryLookupOutcomeAnswers503AndShowsNothing() throws Exception {
        String reader = reader("SEROLOGY", "DATA_ENTRY");
        String withoutRead = testUser("readaudit.noread", Map.of(SEROLOGY, List.of(QC_READER_ROLE)));
        String mixed = testUser(
                "readaudit.mixed", Map.of(SEROLOGY, List.of("DATA_ENTRY"), HAEM_CHEM, List.of(QC_READER_ROLE)));
        String readerToken = tokenFor(reader);
        String withoutReadToken = tokenFor(withoutRead);
        String mixedToken = tokenFor(mixed);
        JsonNode sample = registerSample(SEROLOGY_ENTRY, sampleBody("serology"));
        JsonNode haem = registerSample(HAEM_CHEM_ENTRY, sampleBody("haem-chem"));
        remember(sample);
        remember(haem);
        DepartmentRows rows = departmentRows(SEROLOGY);
        String accession = sample.get("accessionNo").asString();
        String unknown = "NPHRL-970102-" + String.format(Locale.ROOT, "%04d", nextSequence());
        identifiers.add(unknown);
        long before = auditRows();

        Map<String, MvcResult> answers = new java.util.LinkedHashMap<>();
        try (AuditInsertFailure failing = AuditInsertFailure.install(jdbc)) {
            answers.put(
                    "getSample",
                    getWithToken(readerToken, SAMPLES + "/" + sample.get("id").asString()));
            answers.put("getResult", getWithToken(readerToken, RESULTS + "/" + rows.resultId()));
            answers.put("list", getWithToken(readerToken, RESULTS + "?department=serology&size=5"));
            answers.put("lookup found", lookupWithToken(readerToken, accession));
            answers.put("lookup unknown", lookupWithToken(readerToken, unknown));
            answers.put(
                    "lookup another department",
                    lookupWithToken(readerToken, haem.get("accessionNo").asString()));
            answers.put("lookup without RESULT_READ", lookupWithToken(withoutReadToken, accession));
            answers.put(
                    "lookup refused in the department",
                    lookupWithToken(mixedToken, haem.get("accessionNo").asString()));
        }

        for (Map.Entry<String, MvcResult> answer : answers.entrySet()) {
            String raw = answer.getValue().getResponse().getContentAsString();
            assertThat(answer.getValue().getResponse().getStatus())
                    .as(answer.getKey() + ": " + raw)
                    .isEqualTo(503);
            JsonNode problem = jsonMapper.readTree(raw);
            assertThat(problem.get("type").asString())
                    .as(answer.getKey())
                    .isEqualTo(Problems.AUDIT_UNAVAILABLE_TYPE.toString());
            assertThat(raw)
                    .as(answer.getKey())
                    .doesNotContain(accession)
                    .doesNotContain(haem.get("accessionNo").asString())
                    .doesNotContain(unknown)
                    .doesNotContain(sample.get("patientCode").asString())
                    .doesNotContain("NPHRL-");
        }
        assertThat(auditRows()).isEqualTo(before);
    }

    // ==== A refused detail and an invalid query write nothing ====

    @Test
    void aRefusedDetailAndAnInvalidQueryWriteNothing() throws Exception {
        String reader = reader("SEROLOGY", "DATA_ENTRY");
        String mixed = testUser(
                "readaudit.mixed", Map.of(SEROLOGY, List.of("DATA_ENTRY"), HAEM_CHEM, List.of(QC_READER_ROLE)));
        DepartmentRows haem = departmentRows(HAEM_CHEM);
        String accession = accessionOf(haem.sampleId());
        identifiers.add(accession);

        List<MvcResult> notFound = List.of(
                getAs(reader, SAMPLES + "/" + haem.sampleId()),
                getAs(reader, RESULTS + "/" + haem.resultId()),
                getAs(reader, SAMPLES + "/" + UUID.randomUUID()),
                getAs(reader, RESULTS + "/" + UUID.randomUUID()),
                getAs(reader, RESULTS + "?department=haem-chem"));
        // Since the merge with unit M3-U2 (register item 104, d): a record the caller may not read is a 404, like an
        // unknown one; the list of a visible department without RESULT_READ stays a 403 (item 104, c: no row either
        // way).
        List<MvcResult> notReadable =
                List.of(getAs(mixed, SAMPLES + "/" + haem.sampleId()), getAs(mixed, RESULTS + "/" + haem.resultId()));
        List<MvcResult> forbidden = List.of(getAs(mixed, RESULTS + "?department=haem-chem"));
        List<MvcResult> invalid = List.of(
                getAs(reader, RESULTS + "?department=serology&status=SIGNED"),
                getAs(reader, RESULTS + "?department=serology&from=yesterday"),
                getAs(reader, RESULTS));

        notFound.forEach(result -> assertThat(result.getResponse().getStatus()).isEqualTo(404));
        notReadable.forEach(
                result -> assertThat(result.getResponse().getStatus()).isEqualTo(404));
        forbidden.forEach(result -> assertThat(result.getResponse().getStatus()).isEqualTo(403));
        invalid.forEach(result -> assertThat(result.getResponse().getStatus()).isEqualTo(400));
        assertThat(rows(reader)).isEmpty();
        assertThat(rows(mixed)).isEmpty();
    }

    // ==== Helpers ====

    private record Row(String action, String entityType, UUID entityId, UUID departmentId, String diff) {}

    /** A fresh reader with {@code role} in {@code department} (by name: SEROLOGY or HAEM_CHEM). */
    private String reader(String department, String role) {
        UUID id = department.equals("SEROLOGY") ? SEROLOGY : HAEM_CHEM;
        return testUser("readaudit.reader", Map.of(id, List.of(role)));
    }

    private void remember(JsonNode record) {
        for (String field : List.of("accessionNo", "patientCode")) {
            if (record.hasNonNull(field)) {
                identifiers.add(record.get(field).asString());
            }
        }
    }

    private MvcResult okGet(String user, String path) throws Exception {
        MvcResult result = getAs(user, path);
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        return result;
    }

    private MvcResult rawLookup(String token, String body) throws Exception {
        return mockMvc.perform(post(SAMPLES + "/lookup")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
    }

    private List<Row> rows(String username) {
        return jdbc.sql("""
                        SELECT action, entity_type, entity_id, department_id, diff::text AS diff
                          FROM audit_event
                         WHERE actor_id = :actor
                         ORDER BY occurred_at, id
                        """)
                .param("actor", userId(username))
                .query((rs, n) -> new Row(
                        rs.getString("action"),
                        rs.getString("entity_type"),
                        rs.getObject("entity_id", UUID.class),
                        rs.getObject("department_id", UUID.class),
                        canonical(rs.getString("diff"))))
                .list();
    }

    /** A flat JSON object as text with its keys sorted, so PostgreSQL's jsonb text compares with ours. */
    private String canonical(String json) {
        Map<String, Object> sorted = new java.util.TreeMap<>(
                jsonMapper.readValue(json, new tools.jackson.core.type.TypeReference<Map<String, Object>>() {}));
        return jsonMapper.writeValueAsString(sorted);
    }

    private long auditRows() {
        return jdbc.sql("SELECT count(*) FROM audit_event").query(Long.class).single();
    }

    private Row refusedLookup() {
        return new Row("SAMPLE_LOOKED_UP", "SAMPLE", null, null, canonical("{\"found\": false}"));
    }

    private Row listRow(UUID department, ObjectNode diff) {
        return new Row("RESULTS_LISTED", "RESULT", null, department, canonical(diff.toString()));
    }

    private ObjectNode filtered(int count, String page) {
        ObjectNode diff = jsonMapper
                .createObjectNode()
                .put("count", count)
                .put("test", "dengue_igm")
                .put("status", "ENTERED")
                .put("firstDay", "1997-05-09")
                .put("lastDay", "1997-05-10");
        diff.put(PAGE, page);
        return diff;
    }

    private UUID departmentOfSample(UUID sample) {
        return jdbc.sql("SELECT department_id FROM sample WHERE id = :id")
                .param("id", sample)
                .query(UUID.class)
                .single();
    }

    private UUID departmentOfResult(UUID result) {
        return jdbc.sql("SELECT department_id FROM result WHERE id = :id")
                .param("id", result)
                .query(UUID.class)
                .single();
    }

    private UUID testId(UUID department, String code) {
        return jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = :code")
                .param("department", department)
                .param("code", code)
                .query(UUID.class)
                .single();
    }

    private UUID schemaId(UUID test) {
        return jdbc.sql("SELECT id FROM form_schema WHERE test_definition_id = :test ORDER BY version DESC LIMIT 1")
                .param("test", test)
                .query(UUID.class)
                .single();
    }

    private static int nextSequence() {
        return ThreadLocalRandom.current().nextInt(10_000);
    }

    private static String patientCode() {
        String alphabet = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
        StringBuilder code = new StringBuilder("P-");
        for (int i = 0; i < 6; i++) {
            code.append(alphabet.charAt(ThreadLocalRandom.current().nextInt(alphabet.length())));
        }
        return code.toString();
    }
}

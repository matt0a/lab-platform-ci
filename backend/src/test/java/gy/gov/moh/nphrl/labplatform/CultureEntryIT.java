package gy.gov.moh.nphrl.labplatform;

import static gy.gov.moh.nphrl.labplatform.ConstraintAssertions.assertViolates;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.results.ResultRecorded;
import gy.gov.moh.nphrl.labplatform.results.internal.Result;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultIsolate;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultIsolateRepository;
import gy.gov.moh.nphrl.labplatform.results.internal.ResultRepository;
import jakarta.persistence.EntityManager;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.hibernate.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Microbiology culture entry and its isolates (plan step S3b.4; tests first): the {@code culture} test of the
 * restricted Microbiology department, its form's rules enforced on the server with field-level Problem Details at
 * nested JSON Pointer paths, and the {@code result_isolate} rows written in the result's transaction (ownership and
 * position constraints, the department filter and the write guard, idempotent retries and rollback). From S3b.13 U1d
 * each isolate's susceptibility results (culture v3) are written in the same transaction (acceptance row 6), as
 * {@code ast_result} rows under the isolate's {@code ast_test}. All data is synthetic: coded patients, standard
 * organism, phenotype and antibiotic vocabulary, illustrative facility codes.
 */
class CultureEntryIT extends SamplesAndResultsApiSupport {

    static final UUID MICRO = SeededDepartments.MICRO_ID;
    static final String MICRO_HEAD = "micro.head";
    static final String MICRO_ENTRY = "micro.entry";

    /** The shared fixtures of the current culture form version (S3b.13 U1d: v3, with susceptibility results). */
    private static final Path FIXTURES = Path.of("src/test/resources/config-fixtures/micro/culture/v3");

    private static final JsonMapper FIXTURE_JSON = JsonMapper.builder().build();

    /** The messages result entry gives per JSON Schema keyword (ResultService). */
    private static final Map<String, String> MESSAGES = Map.of(
            "required", "is required",
            "additionalProperties", "contains a field that is not part of this form",
            "type", "has the wrong type",
            "enum", "is not one of the allowed values",
            "false", "must be left empty for this result",
            "uniqueItems", "lists the same value more than once",
            "maxItems", "has too many entries",
            "minItems", "needs at least one entry");

    @Autowired
    private CreateHooks.Hook hook;

    @Autowired
    private ResultIsolateRepository isolates;

    @Autowired
    private ResultRepository results;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private TransactionTemplate transactions;

    @AfterEach
    void disarm() {
        hook.disarm();
    }

    // ---- saving cultures ----

    @Test
    void aCultureWithThreeIsolatesIsSavedWithOneIsolateRowEachInTheResultsDepartment() throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        Map<String, Object> attributes = culture(
                "URINE",
                isolate("ESCHERICHIA_COLI", true, List.of("ESBL")),
                isolate("STAPHYLOCOCCUS_AUREUS", true, List.of("MRSA", "ICR")),
                isolate("ENTEROCOCCUS_FAECIUM", false, null));

        JsonNode saved = enterResult(MICRO_ENTRY, cultureBody(accession, attributes));

        assertThat(saved.get("department").asString()).isEqualTo("micro");
        assertThat(saved.get("test").asString()).isEqualTo("culture");
        assertThat(saved.get("formSchemaVersion").asInt())
                .as("the current culture form (S3b.13 U1c: v3, with susceptibility results)")
                .isEqualTo(CULTURE_FORM_VERSION)
                .isEqualTo(3);
        assertThat(saved.get("interpretation").asString()).isEqualTo("ORGANISM_ISOLATED");
        assertThat(saved.get("valueNumeric").isNull()).isTrue();
        assertThat(saved.at("/attributes/isolates")).hasSize(3);
        UUID resultId = UUID.fromString(saved.get("id").asString());
        assertThat(isolateRows(resultId))
                .containsExactly(
                        "1|ESCHERICHIA_COLI|true|{ESBL}|micro|true",
                        "2|STAPHYLOCOCCUS_AUREUS|true|{MRSA,ICR}|micro|true",
                        "3|ENTEROCOCCUS_FAECIUM|false|{}|micro|true");
    }

    /**
     * S3.13 U2 and S3b.13 U1c: cultures v1 and v2 are stored (D31) but no longer current, so a culture posted on either
     * is 409 "Form out of date" and writes no result, no isolate and no susceptibility result.
     */
    @Test
    void aCultureOnAnOldFormVersionIsAConflictAndWritesNothing() throws Exception {
        for (int version : List.of(1, 2)) {
            String accession = microAccession(MICRO_ENTRY);
            RowCounts before = counts();
            long isolatesBefore = isolateCount();
            long lettersBefore = letterCount();
            Map<String, Object> body =
                    cultureBody(accession, culture("BLOOD", isolate("ESCHERICHIA_COLI", true, List.of("ESBL"))));
            body.put("formSchemaVersion", version);

            MvcResult stale = postAs(MICRO_ENTRY, RESULTS, body);

            assertThat(stale.getResponse().getStatus())
                    .as("v%d: %s", version, stale.getResponse().getContentAsString())
                    .isEqualTo(409);
            assertThat(stale.getResponse().getContentType()).startsWith("application/problem+json");
            assertThat(json(stale).get("title").asString()).isEqualTo("Form out of date");
            assertThat(counts()).isEqualTo(before);
            assertThat(isolateCount()).isEqualTo(isolatesBefore);
            assertThat(letterCount()).isEqualTo(lettersBefore);
        }
    }

    // ---- susceptibility results (S3b.13 U1d, acceptance row 6) ----

    /**
     * A culture with letters on three isolates saves the result, its isolates and every letter in one transaction, each
     * letter on its own isolate and in the result's department, exactly as recorded (and as the attributes keep them).
     */
    @Test
    void aCultureWithLettersOnThreeIsolatesSavesEveryLetterOnItsIsolate() throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        long lettersBefore = letterCount();
        Map<String, Object> attributes = culture(
                "URINE",
                letters(
                        isolate("ESCHERICHIA_COLI", true, List.of("ESBL")),
                        "AMP",
                        "R",
                        "CXM",
                        "R",
                        "CIP",
                        "I",
                        "NIT",
                        "S"),
                letters(isolate("STAPHYLOCOCCUS_AUREUS", true, List.of("MRSA")), "OXA", "R", "VAN", "S"),
                letters(isolate("ENTEROCOCCUS_FAECIUM", false, null), "VAN", "R", "LNZ", "S"));

        JsonNode saved = enterResult(MICRO_ENTRY, cultureBody(accession, attributes));

        UUID resultId = UUID.fromString(saved.get("id").asString());
        assertThat(isolateRows(resultId)).hasSize(3);
        assertThat(letterRows(resultId))
                .containsExactly(
                        "1|AMP|R|micro|true",
                        "1|CIP|I|micro|true",
                        "1|CXM|R|micro|true",
                        "1|NIT|S|micro|true",
                        "2|OXA|R|micro|true",
                        "2|VAN|S|micro|true",
                        "3|LNZ|S|micro|true",
                        "3|VAN|R|micro|true");
        assertThat(letterCount()).isEqualTo(lettersBefore + 8);
        assertThat(saved.at("/attributes/isolates/0/susceptibility/CIP").asString())
                .isEqualTo("I");
        MvcResult read = getAs(MICRO_HEAD, RESULTS + "/" + resultId);
        assertThat(read.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(read).at("/attributes/isolates/2/susceptibility/VAN").asString())
                .isEqualTo("R");
    }

    /** No new form rule for urine-only antibiotics: NIT on a blood E. coli isolate is accepted and stored. */
    @Test
    void aUrineOnlyLetterOnABloodIsolateIsAcceptedAndStored() throws Exception {
        JsonNode saved = enterResult(
                MICRO_ENTRY,
                cultureBody(
                        microAccession(MICRO_ENTRY),
                        culture("BLOOD", letters(isolate("ESCHERICHIA_COLI", false, null), "NIT", "S", "FOS", "R"))));

        assertThat(letterRows(UUID.fromString(saved.get("id").asString())))
                .containsExactly("1|FOS|R|micro|true", "1|NIT|S|micro|true");
    }

    /**
     * A bad or off-panel letter is a field error at its nested pointer, naming the antibiotic's code (a member the form
     * declares), on the second isolate too; nothing is written.
     */
    @Test
    void aBadOrOffPanelLetterIsAFieldErrorAtItsNestedPointerAndWritesNothing() throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        RowCounts before = counts();
        long isolatesBefore = isolateCount();
        long lettersBefore = letterCount();

        MvcResult badLetter = postAs(
                MICRO_ENTRY,
                RESULTS,
                cultureBody(
                        accession,
                        culture(
                                "URINE",
                                letters(isolate("STAPHYLOCOCCUS_AUREUS", false, null), "OXA", "S"),
                                letters(isolate("ESCHERICHIA_COLI", false, null), "CIP", "SDD"))));
        MvcResult offPanel = postAs(
                MICRO_ENTRY,
                RESULTS,
                cultureBody(
                        accession,
                        culture(
                                "URINE",
                                letters(isolate("STAPHYLOCOCCUS_AUREUS", false, null), "OXA", "S"),
                                letters(isolate("KLEBSIELLA_PNEUMONIAE", false, null), "CIP", "S", "AMP", "R"))));

        assertFieldErrors(badLetter, Map.of("attributes/isolates/1/susceptibility/CIP", MESSAGES.get("enum")));
        assertFieldErrors(offPanel, Map.of("attributes/isolates/1/susceptibility/AMP", MESSAGES.get("false")));
        assertThat(counts()).isEqualTo(before);
        assertThat(isolateCount()).isEqualTo(isolatesBefore);
        assertThat(letterCount()).isEqualTo(lettersBefore);
    }

    /**
     * A code that is not an antibiotic of the form is reported on the susceptibility object that holds it, never
     * echoed back, even when it looks like a code; nothing is written.
     */
    @Test
    void anUnknownAntibioticCodeIsReportedOnTheObjectWithoutEchoingIt() throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        long lettersBefore = letterCount();
        for (String member : List.of("XYZ", "P_7F3K9Q", "NPHRL_261116_0042", "cip", "C/IP")) {
            MvcResult result = postAs(
                    MICRO_ENTRY,
                    RESULTS,
                    cultureBody(
                            accession,
                            culture(
                                    "BLOOD",
                                    letters(isolate("ESCHERICHIA_COLI", false, null), "CIP", "S", member, "S"))));

            assertFieldErrors(
                    result, Map.of("attributes/isolates/0/susceptibility", MESSAGES.get("additionalProperties")));
            assertThat(result.getResponse().getContentAsString()).as(member).doesNotContain(member);
        }
        assertThat(letterCount()).isEqualTo(lettersBefore);
    }

    @Test
    void aCreCultureIsReadBackByTheMicrobiologyHeadAndTheDirector() throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        JsonNode saved = enterResult(
                MICRO_ENTRY,
                cultureBody(accession, culture("BLOOD", isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")))));
        String id = saved.get("id").asString();

        for (String user : List.of(MICRO_HEAD, MICRO_ENTRY, DIRECTOR)) {
            MvcResult read = getAs(user, RESULTS + "/" + id);
            assertThat(read.getResponse().getStatus()).as(user).isEqualTo(200);
            assertThat(json(read).at("/attributes/isolates/0/phenotypes/0").asString())
                    .as(user)
                    .isEqualTo("CRE");
        }
    }

    /**
     * The definitions: anything only partly assessed is recorded as not complete. ESBL found but CRE still pending is
     * saved as an isolate with the screen not complete and no phenotypes; recording the ESBL with it is refused.
     */
    @Test
    void aPartiallyAssessedIsolateIsSavedWithTheScreenNotComplete() throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        RowCounts before = counts();
        long isolatesBefore = isolateCount();

        MvcResult refused = postAs(
                MICRO_ENTRY,
                RESULTS,
                cultureBody(accession, culture("BLOOD", isolate("KLEBSIELLA_PNEUMONIAE", false, List.of("ESBL")))));

        assertFieldErrors(refused, Map.of("attributes/isolates/0/phenotypes", MESSAGES.get("false")));
        assertThat(counts()).isEqualTo(before);
        assertThat(isolateCount()).isEqualTo(isolatesBefore);

        JsonNode saved = enterResult(
                MICRO_ENTRY, cultureBody(accession, culture("BLOOD", isolate("KLEBSIELLA_PNEUMONIAE", false, null))));

        assertThat(isolateRows(UUID.fromString(saved.get("id").asString())))
                .containsExactly("1|KLEBSIELLA_PNEUMONIAE|false|{}|micro|true");
    }

    @Test
    void aCultureWithoutAnOrganismWritesNoIsolates() throws Exception {
        long isolatesBefore = isolateCount();

        for (String category : List.of("NO_GROWTH", "NO_SIGNIFICANT_GROWTH", "MIXED_GROWTH", "REJECTED")) {
            Map<String, Object> attributes = new LinkedHashMap<>();
            attributes.put("specimen", "URINE");
            attributes.put("category", category);
            JsonNode saved = enterResult(MICRO_ENTRY, cultureBody(microAccession(MICRO_ENTRY), attributes));
            assertThat(saved.get("interpretation").asString()).isEqualTo(category);
        }
        Map<String, Object> contaminated = new LinkedHashMap<>();
        contaminated.put("specimen", "OTHER");
        contaminated.put("specimen_other", "WOUND");
        contaminated.put("category", "CONTAMINATED");
        enterResult(MICRO_ENTRY, cultureBody(microAccession(MICRO_HEAD), contaminated));

        assertThat(isolateCount()).isEqualTo(isolatesBefore);
    }

    /** Every valid shared fixture saves, with exactly its isolates. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("validFixtures")
    void everyValidFixtureIsSavedWithItsIsolates(String file, JsonNode document) throws Exception {
        JsonNode saved = enterResult(MICRO_ENTRY, cultureBody(microAccession(MICRO_ENTRY), document));

        List<String> expected = new ArrayList<>();
        int position = 1;
        for (JsonNode entry : document.path("isolates")) {
            List<String> phenotypes = new ArrayList<>();
            entry.path("phenotypes").forEach(phenotype -> phenotypes.add(phenotype.asString()));
            expected.add(position++ + "|" + entry.path("organism").asString() + "|"
                    + entry.path("screen_complete").booleanValue() + "|{" + String.join(",", phenotypes)
                    + "}|micro|true");
        }
        assertThat(isolateRows(UUID.fromString(saved.get("id").asString())))
                .as(file)
                .containsExactlyElementsOf(expected);
        // S3b.13 U1d: and exactly its letters, each on its isolate.
        List<String> expectedLetters = new ArrayList<>();
        int next = 1;
        for (JsonNode entry : document.path("isolates")) {
            int number = next++;
            entry.path("susceptibility")
                    .properties()
                    .forEach(letter -> expectedLetters.add(number + "|" + letter.getKey() + "|"
                            + letter.getValue().asString() + "|micro|true"));
        }
        assertThat(letterRows(UUID.fromString(saved.get("id").asString())))
                .as(file)
                .containsExactlyInAnyOrderElementsOf(expectedLetters);
        assertThat(saved.get("interpretation").asString())
                .isEqualTo(document.path("category").asString());
    }

    // ---- every rule, at its nested path ----

    /**
     * Every invalid shared fixture (one per rule of the definitions) is a 400 with one field error per expected error
     * at {@code attributes/<JSON Pointer>} (an unknown member on the object that holds it), a fixed message per
     * keyword, and nothing written.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("invalidFixtures")
    void everyRuleIsAFieldErrorAtItsNestedPathAndWritesNothing(String file, JsonNode document, JsonNode errors)
            throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        RowCounts before = counts();
        long isolatesBefore = isolateCount();

        MvcResult result = postAs(MICRO_ENTRY, RESULTS, cultureBody(accession, document));

        Map<String, String> expected = new LinkedHashMap<>();
        for (JsonNode error : errors) {
            String path = error.path("path").asString();
            String keyword = error.path("keyword").asString();
            String field = keyword.equals("additionalProperties") ? path.substring(0, path.lastIndexOf('/')) : path;
            expected.put("attributes" + field, MESSAGES.get(keyword));
        }
        assertFieldErrors(result, expected);
        assertThat(counts()).as(file).isEqualTo(before);
        assertThat(isolateCount()).as(file).isEqualTo(isolatesBefore);
    }

    @Test
    void anUnknownMemberInsideAnIsolateIsReportedOnTheIsolateWithoutEchoingIt() throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        for (String member : List.of("P-7F3K9Q", "NPHRL-261116-0042", "patient_code", "0", "a/b", "~1x")) {
            Map<String, Object> entry = isolate("ESCHERICHIA_COLI", false, null);
            entry.put(member, "x");

            MvcResult result = postAs(MICRO_ENTRY, RESULTS, cultureBody(accession, culture("BLOOD", entry)));

            assertFieldErrors(result, Map.of("attributes/isolates/0", MESSAGES.get("additionalProperties")));
            if (member.length() > 1) {
                assertThat(result.getResponse().getContentAsString()).as(member).doesNotContain(member);
            }
        }
    }

    /**
     * S3b.13 U1 privacy review: the pointer pattern admits upper-case segments (antibiotic codes), so it alone would not
     * stop a submitted member name shaped like a code. Pinned here: an unknown member is reported on the object that
     * holds it and a missing member at its declared name, so no field carries a submitted name and the body never
     * echoes it, for names shaped like a patient code and an accession number (with hyphens, and with underscores, which
     * the pattern's upper-case segment would admit), at the top of the attributes, inside an isolate (with its required
     * organism missing) and inside the susceptibility object.
     */
    @Test
    void additionalPropertiesAndRequiredPointersNeverCarryASubmittedName() throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        long lettersBefore = letterCount();
        for (String member : List.of("P_7F3K9Q", "P-7F3K9Q", "NPHRL_261116_0042", "NPHRL-261116-0042")) {
            Map<String, Object> top = culture("BLOOD", isolate("ESCHERICHIA_COLI", false, null));
            top.remove("category");
            top.put(member, "x");
            Map<String, Object> entry = isolate("ESCHERICHIA_COLI", false, null);
            entry.remove("organism");
            entry.put(member, "x");
            Map<String, Object> inSusceptibility =
                    culture("URINE", letters(isolate("ESCHERICHIA_COLI", false, null), "CIP", "S", member, "R"));

            MvcResult atTop = postAs(MICRO_ENTRY, RESULTS, cultureBody(accession, top));
            MvcResult inIsolate = postAs(MICRO_ENTRY, RESULTS, cultureBody(accession, culture("BLOOD", entry)));
            MvcResult inLetters = postAs(MICRO_ENTRY, RESULTS, cultureBody(accession, inSusceptibility));

            assertThat(fieldErrors(atTop))
                    .as(member)
                    .contains(
                            "attributes -> " + MESSAGES.get("additionalProperties"),
                            "attributes/category -> " + MESSAGES.get("required"));
            assertThat(fieldErrors(inIsolate))
                    .as(member)
                    .contains(
                            "attributes/isolates/0 -> " + MESSAGES.get("additionalProperties"),
                            "attributes/isolates/0/organism -> " + MESSAGES.get("required"));
            assertThat(fieldErrors(inLetters))
                    .as(member)
                    .containsExactly("attributes/isolates/0/susceptibility -> " + MESSAGES.get("additionalProperties"));
            for (MvcResult result : List.of(atTop, inIsolate, inLetters)) {
                assertThat(fieldErrors(result))
                        .as("%s: no field names the submitted member", member)
                        .noneMatch(field -> field.contains(member));
                assertThat(result.getResponse().getContentAsString())
                        .as("%s: never echoed", member)
                        .doesNotContain(member);
            }
        }
        assertThat(letterCount()).isEqualTo(lettersBefore);
    }

    /**
     * S3b.13 U1 code review: results already stored on culture v1 and v2 (D31: published versions are frozen and kept)
     * still read back through the API after v3 became current, each with its own form version and its attributes
     * unchanged. Each is written as v1 or v2 entry stored it (the version's own valid three-isolate fixture).
     */
    @Test
    void resultsStoredOnOlderCultureVersionsStillReadBackUnchanged() throws Exception {
        Map<Integer, Path> fixtures = Map.of(
                1, Path.of("src/test/resources/config-fixtures/micro/culture/valid-three-isolates.json"),
                2, Path.of("src/test/resources/config-fixtures/micro/culture/v2/valid-three-isolates.json"));
        for (int version : List.of(1, 2)) {
            JsonNode attributes = FIXTURE_JSON.readTree(Files.readString(fixtures.get(version)));
            String accession = microAccession(MICRO_ENTRY);
            UUID sample = jdbc.sql("SELECT id FROM sample WHERE accession_no = :accession")
                    .param("accession", accession)
                    .query(UUID.class)
                    .single();
            UUID result = UUID.randomUUID();
            int written = jdbc.sql("""
                            INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                                received_at, interpretation, attributes, status, entered_by,
                                                entered_at, released_at)
                            SELECT :id, s.id, s.department_id, t.id, f.id, s.received_at, 'ORGANISM_ISOLATED',
                                   CAST(:attributes AS jsonb), 'ENTERED', :enteredBy, now(), now()
                              FROM sample s
                              JOIN test_definition t ON t.department_id = s.department_id AND t.code = 'culture'
                              JOIN form_schema f ON f.test_definition_id = t.id AND f.version = :version
                             WHERE s.id = :sample
                            """)
                    .param("id", result)
                    .param("attributes", FIXTURE_JSON.writeValueAsString(attributes))
                    .param("enteredBy", userId(MICRO_ENTRY))
                    .param("version", version)
                    .param("sample", sample)
                    .update();
            assertThat(written).as("v%d is stored", version).isEqualTo(1);

            for (String user : List.of(MICRO_HEAD, MICRO_ENTRY, DIRECTOR)) {
                MvcResult read = getAs(user, RESULTS + "/" + result);
                assertThat(read.getResponse().getStatus())
                        .as("v%d %s: %s", version, user, read.getResponse().getContentAsString())
                        .isEqualTo(200);
                JsonNode body = json(read);
                assertThat(body.get("formSchemaVersion").asInt())
                        .as("v%d %s", version, user)
                        .isEqualTo(version);
                assertThat(body.get("attributes"))
                        .as("v%d %s: the attributes as stored", version, user)
                        .isEqualTo(attributes);
            }
        }
    }

    // ---- idempotency and the transaction ----

    @Test
    void concurrentRetriesWithTheSameKeyWriteOneResultAndOneSetOfIsolates() throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        Map<String, Object> body = cultureBody(
                accession,
                culture(
                        "BLOOD",
                        letters(isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE", "ESBL")), "IPM", "R", "CIP", "S"),
                        letters(isolate("ACINETOBACTER_BAUMANNII", true, List.of("MBL")), "IPM", "R")));
        String token = tokenFor(MICRO_ENTRY);
        String key = issueKeyWithToken(token, "result", "micro");
        RowCounts before = counts();
        long isolatesBefore = isolateCount();
        long lettersBefore = letterCount();

        List<MvcResult> both = concurrently(token, body, key);

        assertThat(both)
                .allSatisfy(result -> assertThat(result.getResponse().getStatus())
                        .as(result.getResponse().getContentAsString())
                        .isEqualTo(201));
        assertThat(json(both.get(0))).isEqualTo(json(both.get(1)));
        assertThat(counts())
                .isEqualTo(new RowCounts(
                        before.patients(),
                        before.samples(),
                        before.results() + 1,
                        before.auditEvents() + 1,
                        before.idempotencyRecords() + 1));
        assertThat(isolateCount()).isEqualTo(isolatesBefore + 2);
        assertThat(isolateRows(UUID.fromString(json(both.get(0)).get("id").asString())))
                .containsExactly(
                        "1|KLEBSIELLA_PNEUMONIAE|true|{CRE,ESBL}|micro|true",
                        "2|ACINETOBACTER_BAUMANNII|true|{MBL}|micro|true");
        assertThat(letterCount()).as("one set of letters (S3b.13 U1d)").isEqualTo(lettersBefore + 3);
        assertThat(letterRows(UUID.fromString(json(both.get(0)).get("id").asString())))
                .containsExactly("1|CIP|S|micro|true", "1|IPM|R|micro|true", "2|IPM|R|micro|true");

        MvcResult replay = postWithTokenAndKey(token, RESULTS, body, key);
        assertThat(replay.getResponse().getStatus()).isEqualTo(201);
        assertThat(isolateCount()).as("a later retry writes nothing").isEqualTo(isolatesBefore + 2);
        assertThat(letterCount()).as("a later retry writes no letter").isEqualTo(lettersBefore + 3);
    }

    @Test
    void anInjectedFailureRollsBackTheResultItsIsolatesAndTheAuditRowTogether() throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        List<Long> seenInsideTheTransaction = new ArrayList<>();
        hook.armOnce(event -> {
            UUID resultId = ((ResultRecorded) event).resultId();
            seenInsideTheTransaction.add(count("SELECT count(*) FROM result WHERE id = :id", resultId));
            seenInsideTheTransaction.add(count("SELECT count(*) FROM result_isolate WHERE result_id = :id", resultId));
            // Stage 7, M7.6: the letters as the results of the isolates' letters tests.
            seenInsideTheTransaction.add(count("""
                    SELECT count(*) FROM ast_result x
                      JOIN ast_test a ON a.id = x.ast_test_id AND a.source = 'FORM_LETTERS'
                      JOIN result_isolate i ON i.id = a.isolate_id WHERE i.result_id = :id
                    """, resultId));
            seenInsideTheTransaction.add(count("SELECT count(*) FROM audit_event WHERE entity_id = :id", resultId));
            throw new IllegalStateException("injected failure after the writes (test only)");
        });
        RowCounts before = counts();
        long isolatesBefore = isolateCount();
        long lettersBefore = letterCount();

        Throwable failure = catchThrowable(() -> postAs(
                MICRO_ENTRY,
                RESULTS,
                cultureBody(
                        accession,
                        culture(
                                "BLOOD",
                                letters(isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")), "IPM", "R", "CAZ", "R"),
                                letters(isolate("ESCHERICHIA_COLI", false, null), "CIP", "S")))));

        assertThat(failure).isNotNull();
        assertThat(seenInsideTheTransaction)
                .as("the result, both isolates, the three letters and the audit row existed in the transaction")
                .containsExactly(1L, 2L, 3L, 1L);
        assertThat(counts()).isEqualTo(before);
        assertThat(isolateCount()).isEqualTo(isolatesBefore);
        assertThat(letterCount())
                .as("the letters are rolled back with the result")
                .isEqualTo(lettersBefore);
    }

    /**
     * Stage 7, step M7.3 (design choice (d)): a culture save writes exactly one {@code FORM_LETTERS} test per isolate
     * with letters (none for an isolate without), at Microbiology's CLSI form statement, with the result's entry time and
     * user, and one {@code ast_result} row per letter of the saved attributes, with the letter and the result's flag
     * ({@link #savedLetters}).
     */
    @Test
    void aCultureSaveWritesOneLettersTestPerIsolateWithLettersAndOneResultPerSavedLetter() throws Exception {
        String accession = microAccession(MICRO_ENTRY);

        MvcResult saved = postAs(
                MICRO_ENTRY,
                RESULTS,
                cultureBody(
                        accession,
                        culture(
                                "URINE",
                                letters(isolate("ESCHERICHIA_COLI", true, List.of("ESBL")), "AMP", "R", "CIP", "S"),
                                isolate("STAPHYLOCOCCUS_AUREUS", false, null),
                                letters(isolate("KLEBSIELLA_PNEUMONIAE", true, List.of()), "GEN", "I"))));

        assertThat(saved.getResponse().getStatus())
                .as(saved.getResponse().getContentAsString())
                .isEqualTo(201);
        UUID resultId = UUID.fromString(json(saved).get("id").asString());
        assertThat(jdbc.sql("""
                                SELECT i.position || '|' || a.source || '|' || coalesce(a.card_code, '-') || '|'
                                       || s.standard || '|' || s.guideline_text || '|' || s.origin || '|'
                                       || (a.recorded_at = r.entered_at AND a.recorded_by = r.entered_by) || '|'
                                       || a.is_synthetic
                                  FROM ast_test a
                                  JOIN result_isolate i ON i.id = a.isolate_id
                                  JOIN result r ON r.id = i.result_id
                                  JOIN interpretation_setting s ON s.id = a.interpretation_setting_id
                                 WHERE r.id = :id
                                 ORDER BY i.position
                                """).param("id", resultId).query(String.class).list())
                .as("one letters test per isolate with letters, none for the isolate without")
                .containsExactly(
                        "1|FORM_LETTERS|-|CLSI|CLSI M100, 36th edition|FORM_STATEMENT|true|true",
                        "3|FORM_LETTERS|-|CLSI|CLSI M100, 36th edition|FORM_STATEMENT|true|true");
        List<String> inTheAttributes = savedLetters(resultId);
        assertThat(inTheAttributes).containsExactly("1|AMP|R|true", "1|CIP|S|true", "3|GEN|I|true");
        assertThat(jdbc.sql("""
                                SELECT i.position || '|' || x.antibiotic_code || '|' || x.category || '|'
                                       || x.is_synthetic
                                  FROM ast_result x
                                  JOIN ast_test a ON a.id = x.ast_test_id
                                  JOIN result_isolate i ON i.id = a.isolate_id
                                 WHERE i.result_id = :id AND x.outcome = 'TESTED' AND x.method = 'NOT_RECORDED'
                                   AND x.reported = 'REPORTED' AND x.department_id = i.department_id
                                 ORDER BY i.position, x.antibiotic_code
                                """).param("id", resultId).query(String.class).list())
                .as("ast_result holds exactly the letters of the saved attributes")
                .containsExactlyElementsOf(inTheAttributes);
    }

    // ---- other departments ----

    @Test
    void haemChemAndSerologyResultsWriteNoIsolatesAndKeepTheirShape() throws Exception {
        long isolatesBefore = isolateCount();

        JsonNode glucose = enterResult(
                HAEM_CHEM_ENTRY,
                resultBody(
                        "haem-chem", newAccession(HAEM_CHEM_ENTRY, "haem-chem"), "glucose", 1, Map.of("value", 5.2)));
        JsonNode hiv = enterResult(
                SEROLOGY_ENTRY,
                resultBody(
                        "serology",
                        newAccession(SEROLOGY_ENTRY, "serology"),
                        "hiv_rapid",
                        1,
                        Map.of("result", "NEGATIVE", "kit_lot", "HIVR-2611")));

        assertThat(isolateCount()).isEqualTo(isolatesBefore);
        assertThat(glucose.propertyNames()).containsExactlyInAnyOrderElementsOf(hiv.propertyNames());
        assertThat(glucose.propertyNames()).doesNotContain("isolates");
        assertThat(glucose.get("valueNumeric").decimalValue()).isEqualByComparingTo("5.2");
        assertThat(hiv.get("interpretation").asString()).isEqualTo("NEGATIVE");
    }

    /** The restricted model (S3b.1, D50): the Admin and other departments never see a culture. */
    @Test
    void aCultureIsInvisibleToTheAdminAndToOtherDepartments() throws Exception {
        JsonNode saved = enterResult(
                MICRO_ENTRY,
                cultureBody(
                        microAccession(MICRO_ENTRY),
                        culture("BLOOD", isolate("KLEBSIELLA_PNEUMONIAE", true, List.of("CRE")))));
        String id = saved.get("id").asString();
        JsonNode unknown = withoutInstance(getAs(DIRECTOR, RESULTS + "/" + UUID.randomUUID()));

        for (String user : List.of(ADMIN, HAEM_CHEM_HEAD, SEROLOGY_ENTRY)) {
            MvcResult read = getAs(user, RESULTS + "/" + id);
            assertThat(read.getResponse().getStatus()).as(user).isEqualTo(404);
            assertThat(withoutInstance(read))
                    .as("%s: same body as an unknown result", user)
                    .isEqualTo(unknown);
            assertThat(read.getResponse().getContentAsString()).doesNotContain("KLEBSIELLA");
        }
        assertThat(getAs(ADMIN, RESULTS + "?department=micro").getResponse().getStatus())
                .as("Admin: the restricted department is withheld (S3b.1)")
                .isEqualTo(403);
        assertThat(getAs(SEROLOGY_ENTRY, RESULTS + "?department=micro")
                        .getResponse()
                        .getStatus())
                .isEqualTo(404);
        MvcResult adminEntry = postAs(
                ADMIN,
                RESULTS,
                cultureBody(microAccession(MICRO_ENTRY), culture("BLOOD", isolate("ESCHERICHIA_COLI", false, null))));
        assertThat(adminEntry.getResponse().getStatus()).isEqualTo(403);
    }

    // ---- the department filter and the write guard ----

    @Test
    void aForeignIsolateIsNotLoadedAndCannotBeWrittenEvenWithTheFilterDisabled() {
        DepartmentRows micro = departmentRows(MICRO);
        DepartmentRows serology = departmentRows(SEROLOGY);

        for (String user : List.of(SEROLOGY_ENTRY, ADMIN)) {
            Boolean loaded = asUser(
                    user,
                    () -> transactions.execute(
                            status -> isolates.findById(micro.resultIsolateId()).isPresent()));
            assertThat(loaded).as("%s loads a Microbiology isolate by id", user).isFalse();
            assertThatThrownBy(() -> asUser(
                            user,
                            () -> transactions.execute(status -> {
                                disableFilter();
                                isolates.delete(isolates.findById(micro.resultIsolateId())
                                        .orElseThrow());
                                isolates.flush();
                                return null;
                            })))
                    .as("%s deletes a Microbiology isolate", user)
                    .satisfies(CultureEntryIT::refusedForTheDepartment);
            assertThatThrownBy(() -> asUser(
                            user,
                            () -> transactions.execute(status -> {
                                disableFilter();
                                Result foreign =
                                        results.findById(micro.resultId()).orElseThrow();
                                return isolates.saveAndFlush(
                                        new ResultIsolate(foreign, 2, "ESCHERICHIA_COLI", false, List.of()));
                            })))
                    .as("%s adds an isolate to a Microbiology result", user)
                    .satisfies(CultureEntryIT::refusedForTheDepartment);
        }
        assertThat(count("SELECT count(*) FROM result_isolate WHERE result_id = :id", micro.resultId()))
                .isOne();
        Boolean foreignLoaded = asUser(
                MICRO_ENTRY,
                () -> transactions.execute(
                        status -> isolates.findById(serology.resultIsolateId()).isPresent()));
        assertThat(foreignLoaded)
                .as("Microbiology does not load another department's isolate either")
                .isFalse();

        asUser(
                MICRO_ENTRY,
                () -> transactions.execute(status -> isolates.saveAndFlush(new ResultIsolate(
                        results.findById(micro.resultId()).orElseThrow(), 2, "ESCHERICHIA_COLI", false, List.of()))));
        assertThat(count("SELECT count(*) FROM result_isolate WHERE result_id = :id", micro.resultId()))
                .as("the department's own staff may write it")
                .isEqualTo(2);
        List<ResultIsolate> seenByTheDirector = asUser(
                DIRECTOR,
                () -> transactions.execute(status -> isolates.findByResultIdOrderByPosition(micro.resultId())));
        assertThat(seenByTheDirector).extracting(ResultIsolate::getPosition).containsExactly(1, 2);
    }

    // ---- direct SQL: ownership, position and value constraints ----

    @Test
    void anIsolateCannotPointAtAResultOfAnotherDepartment() {
        DepartmentRows micro = departmentRows(MICRO);

        assertViolates("result_isolate_result_fk", () -> insertIsolate(micro.resultId(), SEROLOGY, 2, "true", "{}"));
        assertViolates("result_isolate_result_fk", () -> insertIsolate(UUID.randomUUID(), MICRO, 1, "false", "{}"));
    }

    @Test
    void positionsAreOneToThreeAndUniqueWithinTheirResult() {
        DepartmentRows micro = departmentRows(MICRO);

        assertViolates("result_isolate_position_check", () -> insertIsolate(micro.resultId(), MICRO, 0, "false", "{}"));
        assertViolates("result_isolate_position_check", () -> insertIsolate(micro.resultId(), MICRO, 4, "false", "{}"));
        assertViolates(
                "result_isolate_result_position_key", () -> insertIsolate(micro.resultId(), MICRO, 1, "false", "{}"));
        insertIsolate(micro.resultId(), MICRO, 2, "false", "{}");
        insertIsolate(micro.resultId(), MICRO, 3, "true", "{ESBL,CRE,MBL}");
        assertThat(count("SELECT count(*) FROM result_isolate WHERE result_id = :id", micro.resultId()))
                .isEqualTo(3);
    }

    @Test
    void phenotypesAreTheKnownCodesEachOnceAndOnlyWithACompleteScreen() {
        DepartmentRows micro = departmentRows(MICRO);

        for (String phenotypes : List.of("{KPC}", "{CRE,CRE}", "{CRE,NULL}", "{esbl}")) {
            assertViolates(
                    "result_isolate_phenotypes_check",
                    () -> insertIsolate(micro.resultId(), MICRO, 2, "true", phenotypes));
        }
        assertViolates(
                "result_isolate_screen_check", () -> insertIsolate(micro.resultId(), MICRO, 2, "false", "{CRE}"));
        assertViolates(
                "result_isolate_organism_code_check",
                () -> jdbc.sql("""
                                INSERT INTO result_isolate (id, result_id, department_id, position, organism_code,
                                                            screen_complete, phenotypes)
                                VALUES (:id, :result, :department, 2, 'e_coli', false, '{}')
                                """)
                        .param("id", UUID.randomUUID())
                        .param("result", micro.resultId())
                        .param("department", MICRO)
                        .update());
        insertIsolate(micro.resultId(), MICRO, 2, "true", "{ESBL,CRE,MBL,MRSA,VRE,ICR}");
    }

    @Test
    void aResultWithIsolatesCannotBeDeleted() {
        DepartmentRows micro = departmentRows(MICRO);
        jdbc.sql("DELETE FROM result_component WHERE result_id = :id")
                .param("id", micro.resultId())
                .update();

        assertViolates(
                "result_isolate_result_fk",
                () -> jdbc.sql("DELETE FROM result WHERE id = :id")
                        .param("id", micro.resultId())
                        .update());
    }

    // ---- sources ----

    static Stream<Object[]> validFixtures() throws Exception {
        return fixtures(true);
    }

    static Stream<Object[]> invalidFixtures() throws Exception {
        return fixtures(false);
    }

    private static Stream<Object[]> fixtures(boolean valid) throws Exception {
        JsonNode manifest = FIXTURE_JSON.readTree(Files.readString(FIXTURES.resolve("fixtures.json")));
        List<Object[]> cases = new ArrayList<>();
        for (JsonNode fixture : manifest.path("fixtures")) {
            if (fixture.path("valid").booleanValue() != valid) {
                continue;
            }
            String file = fixture.path("file").asString();
            JsonNode document = FIXTURE_JSON.readTree(Files.readString(FIXTURES.resolve(file)));
            cases.add(valid ? new Object[] {file, document} : new Object[] {file, document, fixture.path("errors")});
        }
        assertThat(cases).as("fixtures with valid = %s", valid).isNotEmpty();
        return cases.stream();
    }

    // ---- helpers ----
    // microAccession, cultureBody, culture and isolate live in SamplesAndResultsApiSupport (S3b.11 shares them).

    /** {@code position|organism|screen|phenotypes|department code|synthetic} of a result's isolates, by position. */
    private List<String> isolateRows(UUID resultId) {
        return jdbc.sql("""
                        SELECT i.position || '|' || i.organism_code || '|' || i.screen_complete || '|'
                               || i.phenotypes::text || '|' || d.code || '|' || i.is_synthetic
                          FROM result_isolate i JOIN department d ON d.id = i.department_id
                         WHERE i.result_id = :id
                         ORDER BY i.position
                        """).param("id", resultId).query(String.class).list();
    }

    private long isolateCount() {
        return jdbc.sql("SELECT count(*) FROM result_isolate").query(Long.class).single();
    }

    /**
     * {@code isolate position|antibiotic|letter|department code|synthetic} of a result's susceptibility results, by
     * position and code (S3b.13 U1d); from stage 7's M7.6 read as the results of the isolates' {@code FORM_LETTERS}
     * tests, the letter as the category and the department the result's, which must be its isolate's.
     */
    private List<String> letterRows(UUID resultId) {
        return jdbc.sql("""
                        SELECT i.position || '|' || x.antibiotic_code || '|' || x.category || '|' || d.code || '|'
                               || x.is_synthetic
                          FROM ast_result x
                          JOIN ast_test a ON a.id = x.ast_test_id AND a.source = 'FORM_LETTERS'
                          JOIN result_isolate i ON i.id = a.isolate_id AND i.department_id = x.department_id
                          JOIN department d ON d.id = x.department_id
                         WHERE i.result_id = :id
                         ORDER BY i.position, x.antibiotic_code
                        """).param("id", resultId).query(String.class).list();
    }

    /**
     * The letters of the result's saved attributes, {@code position|code|letter|flag}, by position and code: isolate
     * {@code n} is the entry {@code n - 1} of {@code isolates}, the flag the result's.
     */
    private List<String> savedLetters(UUID resultId) {
        return jdbc.sql("""
                        SELECT entry.position || '|' || letter.key || '|' || (letter.value #>> '{}') || '|'
                               || r.is_synthetic
                          FROM result r
                         CROSS JOIN LATERAL jsonb_array_elements(r.attributes -> 'isolates')
                               WITH ORDINALITY AS entry(value, position)
                         CROSS JOIN LATERAL jsonb_each(entry.value -> 'susceptibility') AS letter
                         WHERE r.id = :id
                         ORDER BY entry.position, letter.key
                        """).param("id", resultId).query(String.class).list();
    }

    /** Every susceptibility result of a letters test (stage 7, M7.6: of the new tables). */
    private long letterCount() {
        return jdbc.sql("""
                        SELECT count(*) FROM ast_result x
                          JOIN ast_test a ON a.id = x.ast_test_id AND a.source = 'FORM_LETTERS'
                        """).query(Long.class).single();
    }

    /** {@code isolate} with a susceptibility object of the given code and letter pairs, in that order. */
    private static Map<String, Object> letters(Map<String, Object> isolate, String... codesAndLetters) {
        Map<String, Object> letters = new LinkedHashMap<>();
        for (int i = 0; i < codesAndLetters.length; i += 2) {
            letters.put(codesAndLetters[i], codesAndLetters[i + 1]);
        }
        isolate.put("susceptibility", letters);
        return isolate;
    }

    private long count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Long.class).single();
    }

    private void insertIsolate(UUID resultId, UUID departmentId, int position, String screen, String phenotypes) {
        jdbc.sql("""
                        INSERT INTO result_isolate (id, result_id, department_id, position, organism_code,
                                                    screen_complete, phenotypes)
                        VALUES (:id, :result, :department, :position, 'KLEBSIELLA_PNEUMONIAE',
                                CAST(:screen AS boolean), CAST(:phenotypes AS text[]))
                        """)
                .param("id", UUID.randomUUID())
                .param("result", resultId)
                .param("department", departmentId)
                .param("position", position)
                .param("screen", screen)
                .param("phenotypes", phenotypes)
                .update();
    }

    private void assertFieldErrors(MvcResult result, Map<String, String> expected) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(400);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        List<String> reported = new ArrayList<>();
        json(result)
                .get("errors")
                .forEach(error -> reported.add(error.get("field").asString() + " -> "
                        + error.get("message").asString()));
        assertThat(reported)
                .containsExactlyInAnyOrderElementsOf(expected.entrySet().stream()
                        .map(entry -> entry.getKey() + " -> " + entry.getValue())
                        .toList());
    }

    /** {@code field -> message} of each field error of a 400 Problem Details answer. */
    private List<String> fieldErrors(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(400);
        List<String> reported = new ArrayList<>();
        json(result)
                .get("errors")
                .forEach(error -> reported.add(error.get("field").asString() + " -> "
                        + error.get("message").asString()));
        return reported;
    }

    private void disableFilter() {
        entityManager.unwrap(Session.class).disableFilter(DepartmentFilter.NAME);
    }

    private <T> T asUser(String username, Supplier<T> work) {
        AccessContext context = accessContextOf(username);
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(context)) {
            return work.get();
        }
    }

    private static void refusedForTheDepartment(Throwable thrown) {
        assertThat(NestedExceptionUtils.getMostSpecificCause(thrown)).isInstanceOf(AccessDeniedException.class);
    }

    /**
     * The same request twice with the same key: the first pauses inside its transaction (after the result, its
     * isolates and the audit row were written) until the second waits on the key's operation row, then both finish.
     */
    private List<MvcResult> concurrently(String token, Object body, String key) throws Exception {
        CountDownLatch firstInside = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        hook.armOnce(event -> {
            firstInside.countDown();
            try {
                releaseFirst.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<MvcResult> first = threads.submit(() -> postWithTokenAndKey(token, RESULTS, body, key));
            assertThat(firstInside.await(30, TimeUnit.SECONDS)).isTrue();
            Future<MvcResult> second = threads.submit(() -> postWithTokenAndKey(token, RESULTS, body, key));
            awaitBlockedOn(OPERATION_ROW_LOCK);
            releaseFirst.countDown();
            return List.of(first.get(60, TimeUnit.SECONDS), second.get(60, TimeUnit.SECONDS));
        } finally {
            releaseFirst.countDown();
            threads.shutdownNow();
        }
    }
}

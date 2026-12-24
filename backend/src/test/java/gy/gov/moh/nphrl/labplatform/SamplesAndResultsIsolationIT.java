package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Endpoint layer of the department isolation proof (plan §2.6 item 6) for the sample and result endpoints of step
 * S1.8, written before the controllers.
 *
 * <ul>
 *   <li>Lists return only the caller's department; another department's list is 404, like an unknown department.
 *   <li>A result or sample of another department is 404 (never 403), with the same body as one that does not
 *       exist, so a response never confirms that it exists.
 *   <li>Writing into another department is 403, and an authorised request that references another department's
 *       records (an accession number, a test code) is 404. Neither writes a row.
 *   <li>Form versions are resolved per test: Dengue NS1 v2 and HIV screen v1 (their current versions) are both
 *       accepted, and each stored result points at its own test's form schema.
 *   <li>The Director and the Admin (D36, S1.13b) read both departments and cannot write; role permissions of plan
 *       §2.4.
 *   <li>Samples are read by accession number in a request body ({@code POST /samples/lookup}, D37) or by internal
 *       id ({@code GET /samples/{id}}, S1.13b), with the same fixed 404 for another department's sample.
 *   <li>The audit rows the four reads write (main-application plan, section 5d, step M4.6) name the reader's own
 *       department only: a refused read of another department's record names no department.
 * </ul>
 */
class SamplesAndResultsIsolationIT extends SamplesAndResultsApiSupport {

    // ---- the read audit (M4.6) ----

    @Test
    void theReadsOfASerologyReaderWriteAuditRowsOfSerologyOnly() throws Exception {
        String reader = testUser("isolation.reader", Map.of(SEROLOGY, List.of("DATA_ENTRY")));
        DepartmentRows serology = departmentRows(SEROLOGY);
        DepartmentRows haemChem = departmentRows(HAEM_CHEM);

        List<MvcResult> own = List.of(
                getAs(reader, SAMPLES + "/" + serology.sampleId()),
                getAs(reader, RESULTS + "/" + serology.resultId()),
                getAs(reader, RESULTS + "?department=serology&size=5"),
                lookupAs(reader, accessionOf(serology.sampleId())));
        List<MvcResult> foreign = List.of(
                getAs(reader, SAMPLES + "/" + haemChem.sampleId()),
                getAs(reader, RESULTS + "/" + haemChem.resultId()),
                getAs(reader, RESULTS + "?department=haem-chem"),
                lookupAs(reader, accessionOf(haemChem.sampleId())));

        own.forEach(result -> assertThat(result.getResponse().getStatus()).isEqualTo(200));
        foreign.forEach(this::assertNotFoundUnchecked);
        List<Map<String, Object>> rows =
                jdbc.sql("""
                        SELECT action, department_id FROM audit_event WHERE actor_id = :actor ORDER BY occurred_at, id
                        """).param("actor", userId(reader)).query().listOfRows();
        assertThat(rows)
                .extracting(row -> row.get("action"))
                .containsExactly(
                        "SAMPLE_VIEWED", "RESULT_VIEWED", "RESULTS_LISTED", "SAMPLE_LOOKED_UP", "SAMPLE_LOOKED_UP");
        assertThat(rows.subList(0, 4))
                .allSatisfy(row -> assertThat(row.get("department_id")).isEqualTo(SEROLOGY));
        assertThat(rows.get(4).get("department_id"))
                .as("the refused lookup names no department")
                .isNull();
    }

    private void assertNotFoundUnchecked(MvcResult result) {
        try {
            assertNotFound(result);
        } catch (Exception unreadable) {
            throw new AssertionError(unreadable);
        }
    }

    private static final Map<String, Object> DENGUE_POS =
            Map.of("result", "POSITIVE", "od_value", 1.284, "kit_lot", "DIGM-2611");
    private static final Map<String, Object> HIV_NON_REACTIVE = Map.of("result", "NEGATIVE", "kit_lot", "HIVR-2611");
    private static final Map<String, Object> GLUCOSE_NORMAL = Map.of("value", 5.2);

    // ---- GET /api/v1/results ----

    @Test
    void serologyEntryListsOnlySerologyResults() throws Exception {
        DepartmentRows serology = departmentRows(SEROLOGY);
        DepartmentRows haemChem = departmentRows(HAEM_CHEM);

        List<String> ids = resultIds(getAs(SEROLOGY_ENTRY, RESULTS + "?department=serology&size=200"));

        assertThat(ids)
                .contains(serology.resultId().toString())
                .doesNotContain(haemChem.resultId().toString());
        assertThat(departmentsOf(getAs(SEROLOGY_ENTRY, RESULTS + "?department=serology&size=200")))
                .containsOnly("serology");
    }

    @Test
    void anotherDepartmentsResultListIsNotFoundLikeAnUnknownDepartment() throws Exception {
        departmentRows(HAEM_CHEM);

        MvcResult foreign = getAs(SEROLOGY_ENTRY, RESULTS + "?department=haem-chem");
        MvcResult unknown = getAs(SEROLOGY_ENTRY, RESULTS + "?department=microbiology");

        assertNotFound(foreign);
        assertNotFound(unknown);
        assertThat(withoutInstance(foreign)).isEqualTo(withoutInstance(unknown));
        assertThat(foreign.getResponse().getContentAsString()).doesNotContain("NPHRL-");
    }

    @ParameterizedTest
    @ValueSource(strings = {DIRECTOR, ADMIN})
    void directorAndAdminListResultsOfBothDepartments(String user) throws Exception {
        DepartmentRows serology = departmentRows(SEROLOGY);
        DepartmentRows haemChem = departmentRows(HAEM_CHEM);

        assertThat(resultIds(getAs(user, RESULTS + "?department=serology&size=200")))
                .contains(serology.resultId().toString())
                .doesNotContain(haemChem.resultId().toString());
        assertThat(resultIds(getAs(user, RESULTS + "?department=haem-chem&size=200")))
                .contains(haemChem.resultId().toString())
                .doesNotContain(serology.resultId().toString());
    }

    /**
     * M1.10: a cursor is only a position. With a cursor, another department's list is still 404 like an unknown
     * department, and a cursor taken from (or forged on) another department's row lists only the caller's rows.
     */
    @Test
    void aCursorNeitherOpensAnotherDepartmentsListNorShowsItsRows() throws Exception {
        DepartmentRows serology = departmentRows(SEROLOGY);
        DepartmentRows haemChem = departmentRows(HAEM_CHEM);
        Instant serologyReceived = receivedAt(serology.resultId());
        // Newer than the Serology row and standing on the Haem/Chem row's id.
        String cursor = KeysetCursor.after(serologyReceived.plusSeconds(1), haemChem.resultId())
                .encode();

        MvcResult foreign = getAs(SEROLOGY_ENTRY, RESULTS + "?department=haem-chem&cursor=" + cursor);
        MvcResult unknown = getAs(SEROLOGY_ENTRY, RESULTS + "?department=microbiology&cursor=" + cursor);
        assertNotFound(foreign);
        assertNotFound(unknown);
        assertThat(withoutInstance(foreign)).isEqualTo(withoutInstance(unknown));
        assertThat(foreign.getResponse().getContentAsString()).doesNotContain("NPHRL-");

        String window = "&from=" + serologyReceived + "&to=" + serologyReceived.plusSeconds(1);
        MvcResult own = getAs(SEROLOGY_ENTRY, RESULTS + "?department=serology&size=200" + window + "&cursor=" + cursor);
        assertThat(resultIds(own))
                .contains(serology.resultId().toString())
                .doesNotContain(haemChem.resultId().toString());
        assertThat(departmentsOf(own)).containsOnly("serology");
        // The same forged position in the Haem/Chem list of a lab head who may read it lists only Haem/Chem rows.
        MvcResult haemChemList = getAs(
                HAEM_CHEM_HEAD,
                RESULTS + "?department=haem-chem&size=200&from=" + receivedAt(haemChem.resultId()) + "&to="
                        + receivedAt(haemChem.resultId()).plusSeconds(1)
                        + "&cursor="
                        + KeysetCursor.before(receivedAt(haemChem.resultId()).minusSeconds(1), serology.resultId())
                                .encode());
        assertThat(departmentsOf(haemChemList)).containsOnly("haem-chem");
        assertThat(resultIds(haemChemList))
                .contains(haemChem.resultId().toString())
                .doesNotContain(serology.resultId().toString());
    }

    private Instant receivedAt(UUID result) {
        return jdbc.sql("SELECT received_at FROM result WHERE id = :id")
                .param("id", result)
                .query(java.time.OffsetDateTime.class)
                .single()
                .toInstant();
    }

    // ---- GET /api/v1/results/{id} ----

    @Test
    void aHaemChemResultByIdIsNotFoundForSerologyLikeAnUnknownId() throws Exception {
        DepartmentRows haemChem = departmentRows(HAEM_CHEM);

        MvcResult foreign = getAs(SEROLOGY_ENTRY, RESULTS + "/" + haemChem.resultId());
        MvcResult unknown = getAs(SEROLOGY_ENTRY, RESULTS + "/" + UUID.randomUUID());

        assertNotFound(foreign);
        assertNotFound(unknown);
        assertThat(withoutInstance(foreign)).isEqualTo(withoutInstance(unknown));
        assertThat(foreign.getResponse().getContentAsString())
                .doesNotContain(accessionOf(haemChem.sampleId()))
                .doesNotContain("haem-chem");
    }

    @Test
    void ownResultByIdIsReturned() throws Exception {
        DepartmentRows serology = departmentRows(SEROLOGY);

        MvcResult result = getAs(SEROLOGY_ENTRY, RESULTS + "/" + serology.resultId());

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(result).get("id").asString())
                .isEqualTo(serology.resultId().toString());
        assertThat(json(result).get("department").asString()).isEqualTo("serology");
    }

    @ParameterizedTest
    @ValueSource(strings = {DIRECTOR, ADMIN})
    void directorAndAdminReadResultsOfBothDepartmentsById(String user) throws Exception {
        for (UUID department : List.of(SEROLOGY, HAEM_CHEM)) {
            DepartmentRows rows = departmentRows(department);
            assertThat(getAs(user, RESULTS + "/" + rows.resultId())
                            .getResponse()
                            .getStatus())
                    .isEqualTo(200);
        }
    }

    // ---- POST /api/v1/results ----

    @Test
    void serologyEntryCannotEnterAResultInHaemChem() throws Exception {
        String haemAccession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        RowCounts before = counts();

        MvcResult result =
                postAs(SEROLOGY_ENTRY, RESULTS, resultBody("haem-chem", haemAccession, "glucose", 1, GLUCOSE_NORMAL));

        assertForbidden(result);
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void aHaemChemAccessionNumberInASerologyResultIsNotFoundAndWritesNothing() throws Exception {
        String haemAccession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        DepartmentRows haemRows = departmentRows(HAEM_CHEM);
        RowCounts before = counts();

        MvcResult viaApiSample =
                postAs(SEROLOGY_ENTRY, RESULTS, resultBody("serology", haemAccession, "dengue_igm", 1, DENGUE_POS));
        MvcResult viaFixtureSample = postAs(
                SEROLOGY_ENTRY,
                RESULTS,
                resultBody("serology", accessionOf(haemRows.sampleId()), "dengue_igm", 1, DENGUE_POS));
        MvcResult unknown =
                postAs(SEROLOGY_ENTRY, RESULTS, resultBody("serology", randomAccession(), "dengue_igm", 1, DENGUE_POS));

        assertNotFound(viaApiSample);
        assertNotFound(viaFixtureSample);
        assertNotFound(unknown);
        assertThat(withoutInstance(viaApiSample)).isEqualTo(withoutInstance(unknown));
        assertThat(withoutInstance(viaFixtureSample)).isEqualTo(withoutInstance(unknown));
        assertThat(viaApiSample.getResponse().getContentAsString()).doesNotContain(haemAccession);
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void aHaemChemTestCodeInTheSerologyDepartmentIsNotFoundAndWritesNothing() throws Exception {
        String serologyAccession = newAccession(SEROLOGY_ENTRY, "serology");
        RowCounts before = counts();

        MvcResult foreignTest = postAs(
                SEROLOGY_ENTRY, RESULTS, resultBody("serology", serologyAccession, "glucose", 1, GLUCOSE_NORMAL));
        MvcResult unknownTest = postAs(
                SEROLOGY_ENTRY, RESULTS, resultBody("serology", serologyAccession, "no_such_test", 1, GLUCOSE_NORMAL));

        assertNotFound(foreignTest);
        assertNotFound(unknownTest);
        assertThat(withoutInstance(foreignTest)).isEqualTo(withoutInstance(unknownTest));
        assertThat(foreignTest.getResponse().getContentAsString()).doesNotContain("mmol");
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void dengueAndHivCurrentVersionsAreBothAcceptedEachWithItsOwnTestsFormSchema() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");

        JsonNode dengue = enterResult(SEROLOGY_ENTRY, resultBody("serology", accession, "dengue_igm", 1, DENGUE_POS));
        JsonNode hiv = enterResult(SEROLOGY_ENTRY, resultBody("serology", accession, "hiv_rapid", 1, HIV_NON_REACTIVE));

        for (JsonNode result : List.of(dengue, hiv)) {
            String test = result.get("test").asString();
            Map<String, Object> stored = jdbc.sql("""
                            SELECT t.code AS test_code, f.version AS form_version,
                                   f.test_definition_id = r.test_definition_id AS own_form
                              FROM result r
                              JOIN form_schema f ON f.id = r.form_schema_id
                              JOIN test_definition t ON t.id = r.test_definition_id
                             WHERE r.id = :id
                            """)
                    .param("id", UUID.fromString(result.get("id").asString()))
                    .query()
                    .singleRow();
            // S2.15: dengue IgM and HIV rapid are both at their first version.
            int current = 1;
            assertThat(stored.get("test_code")).isEqualTo(test);
            assertThat(stored.get("form_version")).isEqualTo(current);
            assertThat(stored.get("own_form")).as(test).isEqualTo(true);
            assertThat(result.get("formSchemaVersion").asInt()).isEqualTo(current);
        }
        assertThat(dengue.get("test").asString()).isEqualTo("dengue_igm");
        assertThat(hiv.get("test").asString()).isEqualTo("hiv_rapid");
    }

    @Test
    void theDirectorCannotEnterResultsOrRegisterSamples() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");
        RowCounts before = counts();

        assertForbidden(postAs(DIRECTOR, RESULTS, resultBody("serology", accession, "dengue_igm", 1, DENGUE_POS)));
        assertForbidden(postAs(DIRECTOR, SAMPLES, sampleBody("serology")));
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void labHeadsEnterResultsInTheirDepartments() throws Exception {
        enterResult(
                HAEM_CHEM_HEAD,
                resultBody("haem-chem", newAccession(HAEM_CHEM_HEAD, "haem-chem"), "glucose", 1, GLUCOSE_NORMAL));
        enterResult(
                SEROLOGY_HEAD,
                resultBody("serology", newAccession(SEROLOGY_HEAD, "serology"), "hiv_rapid", 1, HIV_NON_REACTIVE));
    }

    /** D36: the Admin role is read-only for laboratory data; no key is issued and no create gets through. */
    @Test
    void theAdminCannotRegisterSamplesEnterResultsOrGetAKey() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");
        RowCounts before = counts();
        String token = tokenFor(ADMIN);

        for (String department : List.of("serology", "haem-chem")) {
            assertForbidden(postAs(ADMIN, SAMPLES, sampleBody(department)));
            for (String kind : List.of("sample", "result")) {
                assertForbidden(issueWithToken(token, kind, department));
            }
        }
        assertForbidden(postAs(ADMIN, RESULTS, resultBody("serology", accession, "hiv_rapid", 1, HIV_NON_REACTIVE)));
        assertForbidden(postAs(ADMIN, RESULTS, resultBody("haem-chem", accession, "glucose", 1, GLUCOSE_NORMAL)));
        assertThat(counts()).isEqualTo(before);
        assertThat(jdbc.sql("SELECT count(*) FROM operation WHERE user_id = :admin")
                        .param("admin", userId(ADMIN))
                        .query(Long.class)
                        .single())
                .isZero();
        // Reading stays: the Admin still reads both departments' samples.
        assertThat(lookupAs(ADMIN, accession).getResponse().getStatus()).isEqualTo(200);
    }

    // ---- POST /api/v1/samples, POST /api/v1/samples/lookup and GET /api/v1/samples/{id} ----

    @Test
    void serologyEntryCannotRegisterASampleInHaemChem() throws Exception {
        RowCounts before = counts();

        assertForbidden(postAs(SEROLOGY_ENTRY, SAMPLES, sampleBody("haem-chem")));
        assertForbidden(postAs(SEROLOGY_ENTRY, SAMPLES, sampleBody("microbiology")));
        assertThat(counts()).isEqualTo(before);
    }

    @Test
    void aHaemChemSampleIsNotFoundForSerologyLikeAnUnknownAccessionNumber() throws Exception {
        String haemAccession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");

        MvcResult foreign = lookupAs(SEROLOGY_ENTRY, haemAccession);
        MvcResult unknown = lookupAs(SEROLOGY_ENTRY, randomAccession());

        assertNotFound(foreign);
        assertNotFound(unknown);
        assertThat(json(foreign)).isEqualTo(json(unknown));
        assertThat(json(foreign).get("instance").asString())
                .as("a fixed, path-free instance")
                .isEqualTo("/");
        assertThat(foreign.getResponse().getContentAsString()).doesNotContain(haemAccession);
        assertThat(lookupAs(HAEM_CHEM_ENTRY, haemAccession).getResponse().getStatus())
                .isEqualTo(200);
        assertThat(lookupAs(DIRECTOR, haemAccession).getResponse().getStatus()).isEqualTo(200);
    }

    /** D37: the accession number is never in a URL path; the old path matches no endpoint and echoes nothing. */
    @Test
    void theOldPathLookupNoLongerExists() throws Exception {
        String accession = newAccession(SEROLOGY_ENTRY, "serology");

        MvcResult old = getAs(SEROLOGY_ENTRY, SAMPLES + "/by-accession/" + accession);

        assertNotFound(old);
        assertThat(old.getResponse().getContentAsString()).doesNotContain(accession);
    }

    @Test
    void aMalformedAccessionNumberInALookupIsAFieldErrorThatEchoesNothing() throws Exception {
        MvcResult result = lookupAs(SEROLOGY_ENTRY, "SENTINEL-NOT-AN-ACCESSION");

        assertThat(result.getResponse().getStatus()).isEqualTo(400);
        assertThat(json(result).at("/errors/0/field").asString()).isEqualTo("accessionNo");
        assertThat(json(result).get("errors")).hasSize(1);
        assertThat(result.getResponse().getContentAsString()).doesNotContain("SENTINEL");
    }

    @Test
    void aHaemChemSampleByIdIsNotFoundForSerologyLikeAnUnknownId() throws Exception {
        UUID haemSample = UUID.fromString(registerSample(HAEM_CHEM_ENTRY, sampleBody("haem-chem"))
                .get("id")
                .asString());

        MvcResult foreign = getAs(SEROLOGY_ENTRY, SAMPLES + "/" + haemSample);
        MvcResult unknown = getAs(SEROLOGY_ENTRY, SAMPLES + "/" + UUID.randomUUID());
        MvcResult malformed = getAs(SEROLOGY_ENTRY, SAMPLES + "/not-a-uuid");

        for (MvcResult result : List.of(foreign, unknown, malformed)) {
            assertNotFound(result);
        }
        assertThat(json(foreign)).isEqualTo(json(unknown)).isEqualTo(json(malformed));
        assertThat(foreign.getResponse().getContentAsString())
                .doesNotContain(accessionOf(haemSample))
                .doesNotContain("haem-chem");
    }

    @Test
    void ownSampleByIdIsReturnedAndTheDirectorReadsBoth() throws Exception {
        JsonNode registered = registerSample(SEROLOGY_ENTRY, sampleBody("serology"));
        String path = SAMPLES + "/" + registered.get("id").asString();

        MvcResult own = getAs(SEROLOGY_ENTRY, path);

        assertThat(own.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(own)).isEqualTo(registered);
        assertThat(json(getAs(DIRECTOR, path))).isEqualTo(registered);
        assertThat(json(getAs(ADMIN, path))).isEqualTo(registered);
    }

    /**
     * Accession numbers are unique across the laboratory, so a number already used by Haem/Chem is a conflict for
     * Serology too, but the answer is exactly the one Serology gets for its own duplicate: it never says which
     * department holds the number, or that it is another department's.
     */
    @Test
    void aDuplicateAccessionNumberOfAnotherDepartmentLooksLikeAnyDuplicate() throws Exception {
        String haemAccession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        String serologyAccession = newAccession(SEROLOGY_ENTRY, "serology");
        RowCounts before = counts();

        Map<String, Object> foreignDuplicate = sampleBody("serology");
        foreignDuplicate.put("accessionNo", haemAccession);
        Map<String, Object> ownDuplicate = sampleBody("serology");
        ownDuplicate.put("accessionNo", serologyAccession);
        MvcResult foreign = postAs(SEROLOGY_ENTRY, SAMPLES, foreignDuplicate);
        MvcResult own = postAs(SEROLOGY_ENTRY, SAMPLES, ownDuplicate);

        assertThat(foreign.getResponse().getStatus()).isEqualTo(409);
        assertThat(own.getResponse().getStatus()).isEqualTo(409);
        assertThat(withoutInstance(foreign)).isEqualTo(withoutInstance(own));
        assertThat(foreign.getResponse().getContentAsString())
                .doesNotContain("haem")
                .doesNotContain("Haem")
                .doesNotContain(haemAccession);
        assertThat(counts()).isEqualTo(before);
    }

    // ---- a visible department without RESULT_READ (service check, not the coarse gate) ----

    /**
     * A synthetic user who reads results in Serology but holds only QC_READ in Haem/Chem: the coarse gate passes
     * (RESULT_READ in some department) and Haem/Chem is visible. Its list, a department-level read, is refused by
     * {@code requireDepartment} (403: the department is on the user's own {@code /me}, so the 403 tells nothing new).
     * Its records, read by id or by accession number, are not found: the same 404 and body as an unknown id or number,
     * so nothing tells whether such a record exists (privacy review of unit M3-U2, P1, which changed these three reads
     * from 403 to 404; the refusal stays, only what it reveals is less).
     */
    @Test
    void aVisibleDepartmentWithoutResultReadIsForbiddenForItsListAndUnknownForItsRecords() throws Exception {
        DepartmentRows haemChem = departmentRows(HAEM_CHEM);
        String haemAccession = newAccession(HAEM_CHEM_ENTRY, "haem-chem");
        String token = mixedReaderToken();

        MvcResult list = getWithToken(token, RESULTS + "?department=haem-chem");
        assertForbidden(list);
        assertThat(list.getResponse().getContentAsString()).doesNotContain(haemAccession);

        Map<MvcResult, MvcResult> recordAndUnknown = new LinkedHashMap<>();
        recordAndUnknown.put(
                getWithToken(token, RESULTS + "/" + haemChem.resultId()),
                getWithToken(token, RESULTS + "/" + UUID.randomUUID()));
        recordAndUnknown.put(
                getWithToken(token, SAMPLES + "/" + haemChem.sampleId()),
                getWithToken(token, SAMPLES + "/" + UUID.randomUUID()));
        recordAndUnknown.put(lookupWithToken(token, haemAccession), lookupWithToken(token, "NPHRL-991231-9998"));
        for (Map.Entry<MvcResult, MvcResult> pair : recordAndUnknown.entrySet()) {
            MvcResult result = pair.getKey();
            assertNotFound(result);
            assertThat(result.getResponse().getContentAsString())
                    .isEqualTo(pair.getValue().getResponse().getContentAsString())
                    .doesNotContain(haemAccession)
                    .doesNotContain("haem-chem");
        }
        assertThat(getWithToken(token, RESULTS + "?department=serology")
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
    }

    private static final String MIXED_READER = "mixed.results.reader";

    /** Creates (once per database) the mixed-permission user; returns a real access token. */
    private String mixedReaderToken() throws Exception {
        jdbc.sql("""
                        INSERT INTO role (id, code, name, all_departments)
                        VALUES (:id, 'TEST_QC_READER', 'QC reader (test only)', false)
                        ON CONFLICT (code) DO NOTHING
                        """).param("id", UUID.randomUUID()).update();
        UUID role = jdbc.sql("SELECT id FROM role WHERE code = 'TEST_QC_READER'")
                .query(UUID.class)
                .single();
        jdbc.sql("""
                        INSERT INTO role_permission (role_id, permission_id)
                        SELECT :role, id FROM permission WHERE code = 'QC_READ'
                        ON CONFLICT DO NOTHING
                        """).param("role", role).update();
        jdbc.sql("""
                        INSERT INTO app_user (id, username, password_hash, display_name, enabled, created_at)
                        VALUES (:id, :username, :hash, 'Mixed-permission results reader (test only)', true, now())
                        ON CONFLICT (username) DO NOTHING
                        """)
                .param("id", UUID.randomUUID())
                .param("username", MIXED_READER)
                .param(
                        "hash",
                        new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder().encode(SEED_PASSWORD))
                .update();
        UUID user = userId(MIXED_READER);
        for (Map.Entry<UUID, String> grant :
                Map.of(SEROLOGY, "DATA_ENTRY", HAEM_CHEM, "TEST_QC_READER").entrySet()) {
            jdbc.sql("""
                            INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                            SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = :role
                            ON CONFLICT DO NOTHING
                            """)
                    .param("id", UUID.randomUUID())
                    .param("user", user)
                    .param("department", grant.getKey())
                    .param("role", grant.getValue())
                    .update();
        }
        return login(MIXED_READER, SEED_PASSWORD);
    }

    // ---- helpers ----

    private void assertNotFound(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(404);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(json(result).get("status").asInt()).isEqualTo(404);
    }

    private void assertForbidden(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(403);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(result.getResponse().getContentAsString()).doesNotContain("NPHRL-");
    }

    private List<String> resultIds(MvcResult result) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        List<String> ids = new ArrayList<>();
        json(result).get("items").forEach(item -> ids.add(item.get("id").asString()));
        return ids;
    }

    private List<String> departmentsOf(MvcResult result) throws Exception {
        List<String> departments = new ArrayList<>();
        json(result)
                .get("items")
                .forEach(item -> departments.add(item.get("department").asString()));
        return departments;
    }
}

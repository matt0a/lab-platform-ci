package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * Microbiology, its accounts and facilities (plan step S3b.2; tests first): {@code GET /api/v1/facilities}, the
 * facility a sample registration names (required in Microbiology, optional elsewhere, always an active facility), the
 * facility kept and shown after it is deactivated, the Microbiology role logins registering samples, and the restricted
 * department's visibility (the Admin neither sees nor registers in it, the Director sees it).
 *
 * <p>Shares the isolation tests' database, where the startup config loader ran: a facility is deactivated only for the
 * duration of a test and restored afterwards ({@link #deactivated}), and no test inserts a facility of its own (a
 * reload would refuse a stored facility missing from the file).
 */
class FacilitiesIT extends SamplesAndResultsApiSupport {

    static final UUID MICRO = SeededDepartments.MICRO_ID;
    static final String MICRO_HEAD = "micro.head";
    static final String MICRO_ENTRY = "micro.entry";

    private static final String FACILITIES = "/api/v1/facilities";
    private static final String NOT_LISTED = "Choose a facility from the list";

    /** The illustrative list of config/facilities.json, ordered by name. */
    private static final List<String> ACTIVE_BY_NAME =
            List.of("BRH", "FWH", "GPH", "LRH", "LHC", "MRH", "MDRH", "NARH", "SRH", "WDRH");

    // ---- GET /api/v1/facilities ----

    @Test
    void everySignedInUserListsTheActiveFacilitiesByName() throws Exception {
        for (String user : List.of(ADMIN, DIRECTOR, SEROLOGY_ENTRY, HAEM_CHEM_HEAD, MICRO_ENTRY)) {
            MvcResult result = getAs(user, FACILITIES);
            assertThat(result.getResponse().getStatus()).as(user).isEqualTo(200);
            JsonNode facilities = json(result);
            assertThat(codes(facilities)).as(user).containsExactlyElementsOf(ACTIVE_BY_NAME);
            JsonNode narh = byCode(facilities, "NARH");
            assertThat(narh.get("name").asString()).isEqualTo("New Amsterdam Regional Hospital");
            assertThat(narh.get("region").asInt()).isEqualTo(6);
            assertThat(narh.get("active").asBoolean()).isTrue();
            assertThat(narh.propertyNames()).containsExactlyInAnyOrder("code", "name", "region", "active");
            assertThat(byCode(facilities, "GPH").get("name").asString()).isEqualTo("Georgetown Public Hospital");
        }
    }

    /**
     * The narrowest signed-in login lists them too: a Viewer in Haem/Chem only (plan M3.4: {@code DASHBOARD_READ} and
     * nothing else), who may read no record of any department. The list is reference data, not department-owned and not
     * a record (section 5a, Errata 2, H1 does not apply: there is no record it may not read), so the endpoint's only gate
     * is a sign-in: the Viewer gets the same 200 and the same body as the Admin, with and without inactive facilities.
     */
    @Test
    void aViewerOnlyLoginListsTheSameFacilities() throws Exception {
        String viewerOnly = testUser("probe.viewer.", Map.of(HAEM_CHEM, List.of("VIEWER")));
        assertThat(jdbc.sql("""
                        SELECT r.code FROM user_department_role g
                          JOIN role r ON r.id = g.role_id JOIN app_user u ON u.id = g.user_id
                         WHERE u.username = :username
                        """)
                        .param("username", viewerOnly)
                        .query(String.class)
                        .list())
                .as("the login's only grant")
                .containsExactly("VIEWER");

        for (String path : List.of(FACILITIES, FACILITIES + "?include=inactive")) {
            MvcResult viewer = getAs(viewerOnly, path);
            MvcResult admin = getAs(ADMIN, path);
            assertThat(viewer.getResponse().getStatus()).as(path).isEqualTo(200);
            assertThat(viewer.getResponse().getContentAsString())
                    .as(path)
                    .isEqualTo(admin.getResponse().getContentAsString());
        }
        assertThat(codes(json(getAs(viewerOnly, FACILITIES)))).containsExactlyElementsOf(ACTIVE_BY_NAME);
    }

    @Test
    void facilitiesNeedASignIn() throws Exception {
        assertThat(mockMvc.perform(get(FACILITIES)).andReturn().getResponse().getStatus())
                .isEqualTo(401);
    }

    @Test
    void anInactiveFacilityIsListedOnlyWithIncludeInactive() throws Exception {
        try (Deactivated ignored = deactivated("LHC")) {
            assertThat(codes(json(getAs(MICRO_ENTRY, FACILITIES)))).doesNotContain("LHC");

            JsonNode all = json(getAs(MICRO_ENTRY, FACILITIES + "?include=inactive"));
            assertThat(codes(all)).containsExactlyElementsOf(ACTIVE_BY_NAME);
            assertThat(byCode(all, "LHC").get("active").asBoolean()).isFalse();
        }
    }

    @Test
    void anUnknownIncludeIsAFieldError() throws Exception {
        MvcResult result = getAs(MICRO_ENTRY, FACILITIES + "?include=everything");

        assertFieldError(result, "include", "must be inactive, or left out");
    }

    // ---- registration with a facility ----

    @Test
    void theMicrobiologyHeadAndEntryRegisterASampleWithAFacility() throws Exception {
        for (String user : List.of(MICRO_HEAD, MICRO_ENTRY)) {
            JsonNode sample = registerSample(user, microBody("NARH"));

            assertThat(sample.get("department").asString()).isEqualTo("micro");
            assertThat(sample.at("/facility/code").asString()).isEqualTo("NARH");
            assertThat(sample.at("/facility/name").asString()).isEqualTo("New Amsterdam Regional Hospital");
            assertThat(sample.get("facility").propertyNames()).containsExactlyInAnyOrder("code", "name");
            UUID id = UUID.fromString(sample.get("id").asString());
            assertThat(storedFacilityCode(id)).isEqualTo("NARH");

            JsonNode read = json(getAs(user, SAMPLES + "/" + id));
            assertThat(read.at("/facility/code").asString()).isEqualTo("NARH");
            JsonNode found = json(lookupAs(user, sample.get("accessionNo").asString()));
            assertThat(found.at("/facility/name").asString()).isEqualTo("New Amsterdam Regional Hospital");
        }
    }

    @Test
    void microbiologyRequiresAFacilityAndWritesNothingWithout() throws Exception {
        for (Object missing : new Object[] {null, ""}) {
            Map<String, Object> body = microBody(null);
            if (missing != null) {
                body.put("facilityCode", missing);
            }
            RowCounts before = counts();

            MvcResult result = postAs(MICRO_ENTRY, SAMPLES, body);

            assertFieldError(result, "facilityCode", "is required");
            assertThat(counts()).isEqualTo(before);
        }
    }

    @Test
    void anUnknownFacilityCodeIsRefusedWithTheListMessage() throws Exception {
        for (String unknown : List.of("NOPE", "narh", "NARH ", "x".repeat(33))) {
            for (String department : List.of("micro", "serology")) {
                Map<String, Object> body =
                        department.equals("micro") ? microBody(unknown) : withFacility(sampleBody(department), unknown);
                RowCounts before = counts();

                MvcResult result = postAs(department.equals("micro") ? MICRO_ENTRY : SEROLOGY_ENTRY, SAMPLES, body);

                assertFieldError(result, "facilityCode", NOT_LISTED);
                assertThat(counts()).as("%s in %s", unknown, department).isEqualTo(before);
            }
        }
    }

    @Test
    void anInactiveFacilityIsRefusedWithTheListMessage() throws Exception {
        try (Deactivated ignored = deactivated("MDRH")) {
            RowCounts before = counts();

            MvcResult result = postAs(MICRO_ENTRY, SAMPLES, microBody("MDRH"));

            assertFieldError(result, "facilityCode", NOT_LISTED);
            assertThat(counts()).isEqualTo(before);
        }
        assertThat(registerSample(MICRO_ENTRY, microBody("MDRH"))
                        .at("/facility/code")
                        .asString())
                .as("active again")
                .isEqualTo("MDRH");
    }

    @Test
    void aSampleKeepsAndShowsItsFacilityAfterTheFacilityIsDeactivated() throws Exception {
        JsonNode sample = registerSample(MICRO_ENTRY, microBody("BRH"));
        UUID id = UUID.fromString(sample.get("id").asString());

        try (Deactivated ignored = deactivated("BRH")) {
            for (String user : List.of(MICRO_ENTRY, MICRO_HEAD, DIRECTOR)) {
                JsonNode read = json(getAs(user, SAMPLES + "/" + id));
                assertThat(read.at("/facility/code").asString()).as(user).isEqualTo("BRH");
                assertThat(read.at("/facility/name").asString()).as(user).isEqualTo("Bartica Regional Hospital");
            }
            // S3b.14: the result page's sample lookup, for every reader of a culture.
            for (String user : List.of(MICRO_ENTRY, MICRO_HEAD, DIRECTOR)) {
                MvcResult lookup = lookupAs(user, sample.get("accessionNo").asString());
                assertThat(lookup.getResponse().getStatus()).as(user).isEqualTo(200);
                JsonNode found = json(lookup);
                assertThat(found.at("/facility/code").asString()).as(user).isEqualTo("BRH");
                assertThat(found.at("/facility/name").asString()).as(user).isEqualTo("Bartica Regional Hospital");
            }
            assertThat(storedFacilityCode(id)).isEqualTo("BRH");
        }
    }

    /** A replay of the same save returns the stored response, facility included, and registers nothing more. */
    @Test
    void aReplayReturnsTheSameFacility() throws Exception {
        Map<String, Object> body = microBody("SRH");
        String key = issueKey(MICRO_ENTRY, "sample", "micro");
        MvcResult first = postWithKey(MICRO_ENTRY, SAMPLES, body, key);
        RowCounts after = counts();

        MvcResult replay = postWithKey(MICRO_ENTRY, SAMPLES, body, key);

        assertThat(first.getResponse().getStatus()).isEqualTo(201);
        assertThat(replay.getResponse().getStatus()).isEqualTo(201);
        assertThat(json(replay)).isEqualTo(json(first));
        assertThat(json(replay).at("/facility/code").asString()).isEqualTo("SRH");
        assertThat(counts()).isEqualTo(after);
        settle(tokenFor(MICRO_ENTRY), key);
    }

    // ---- Haem/Chem and Serology unchanged ----

    @Test
    void haemChemAndSerologyRegisterWithoutAFacilityAsBefore() throws Exception {
        for (String[] entry :
                List.of(new String[] {HAEM_CHEM_ENTRY, "haem-chem"}, new String[] {SEROLOGY_ENTRY, "serology"})) {
            JsonNode sample = registerSample(entry[0], sampleBody(entry[1]));

            assertThat(sample.get("facility").isNull()).as(entry[1]).isTrue();
            UUID id = UUID.fromString(sample.get("id").asString());
            assertThat(storedFacilityCode(id)).isNull();
            assertThat(json(getAs(entry[0], SAMPLES + "/" + id)).get("facility").isNull())
                    .isTrue();
        }
    }

    @Test
    void haemChemAndSerologyMayNameAnActiveFacility() throws Exception {
        JsonNode haem = registerSample(HAEM_CHEM_ENTRY, withFacility(sampleBody("haem-chem"), "GPH"));
        JsonNode serology = registerSample(SEROLOGY_HEAD, withFacility(sampleBody("serology"), "WDRH"));

        assertThat(haem.at("/facility/code").asString()).isEqualTo("GPH");
        assertThat(serology.at("/facility/name").asString()).isEqualTo("West Demerara Regional Hospital");
    }

    // ---- the restricted department (D54): Admin no, Director yes ----

    @Test
    void theAdminCannotRegisterOrSeeMicrobiologySamples() throws Exception {
        JsonNode sample = registerSample(MICRO_ENTRY, microBody("NARH"));
        RowCounts before = counts();
        long refusedLookups = refusedLookups(ADMIN);

        MvcResult register = postAs(ADMIN, SAMPLES, microBody("NARH"));
        MvcResult read = getAs(ADMIN, SAMPLES + "/" + sample.get("id").asString());
        MvcResult lookup = lookupAs(ADMIN, sample.get("accessionNo").asString());

        assertThat(register.getResponse().getStatus()).isEqualTo(403);
        assertThat(read.getResponse().getStatus()).isEqualTo(404);
        assertThat(lookup.getResponse().getStatus()).isEqualTo(404);
        for (MvcResult refused : List.of(register, read, lookup)) {
            assertThat(refused.getResponse().getContentAsString())
                    .doesNotContain(sample.get("accessionNo").asString())
                    .doesNotContain("NARH")
                    .doesNotContain(MICRO.toString());
        }
        // Plan M4.6: the refused lookup writes one found:false row (no department); the refused GET writes nothing.
        assertThat(counts())
                .isEqualTo(new RowCounts(
                        before.patients(),
                        before.samples(),
                        before.results(),
                        before.auditEvents() + 1,
                        before.idempotencyRecords()));
        assertThat(refusedLookups(ADMIN)).isEqualTo(refusedLookups + 1);
        assertThat(departmentCodes(ADMIN)).containsExactly("haem-chem", "serology");
    }

    /** The user's {@code SAMPLE_LOOKED_UP} rows with {@code found: false} and no department (plan M4.6). */
    private long refusedLookups(String username) {
        return jdbc.sql("""
                        SELECT count(*) FROM audit_event
                         WHERE actor_id = :actor AND action = 'SAMPLE_LOOKED_UP' AND department_id IS NULL
                           AND entity_id IS NULL AND diff = CAST('{"found": false}' AS jsonb)
                        """).param("actor", userId(username)).query(Long.class).single();
    }

    /** The user's {@code SAMPLE_VIEWED} rows of one sample in its department (plan M4.6). */
    private long sampleViews(String username, String sampleId, UUID department) {
        return jdbc.sql("""
                        SELECT count(*) FROM audit_event
                         WHERE actor_id = :actor AND action = 'SAMPLE_VIEWED' AND entity_id = CAST(:sample AS uuid)
                           AND department_id = :department
                        """)
                .param("actor", userId(username))
                .param("sample", sampleId)
                .param("department", department)
                .query(Long.class)
                .single();
    }

    @Test
    void theDirectorSeesMicrobiologySamplesButDoesNotRegisterThem() throws Exception {
        JsonNode sample = registerSample(MICRO_HEAD, microBody("GPH"));
        RowCounts before = counts();

        JsonNode read = json(getAs(DIRECTOR, SAMPLES + "/" + sample.get("id").asString()));
        MvcResult register = postAs(DIRECTOR, SAMPLES, microBody("GPH"));

        assertThat(read.at("/facility/code").asString()).isEqualTo("GPH");
        assertThat(read.get("department").asString()).isEqualTo("micro");
        assertThat(register.getResponse().getStatus()).as("no SAMPLE_REGISTER").isEqualTo(403);
        // Plan M4.6: the GET (200) writes one SAMPLE_VIEWED row in Microbiology; the refused create writes nothing.
        assertThat(counts())
                .isEqualTo(new RowCounts(
                        before.patients(),
                        before.samples(),
                        before.results(),
                        before.auditEvents() + 1,
                        before.idempotencyRecords()));
        assertThat(sampleViews(DIRECTOR, sample.get("id").asString(), MICRO)).isEqualTo(1);
        assertThat(departmentCodes(DIRECTOR)).containsExactly("haem-chem", "micro", "serology");
    }

    @Test
    void otherDepartmentsCannotRegisterInMicrobiologyNorMicrobiologyElsewhere() throws Exception {
        RowCounts before = counts();

        List<MvcResult> refused = new ArrayList<>();
        refused.add(postAs(SEROLOGY_ENTRY, SAMPLES, microBody("NARH")));
        refused.add(postAs(HAEM_CHEM_HEAD, SAMPLES, microBody("NARH")));
        refused.add(postAs(MICRO_ENTRY, SAMPLES, sampleBody("haem-chem")));
        refused.add(postAs(MICRO_HEAD, SAMPLES, withFacility(sampleBody("serology"), "NARH")));

        for (MvcResult result : refused) {
            assertThat(result.getResponse().getStatus())
                    .as(result.getResponse().getContentAsString())
                    .isEqualTo(403);
        }
        assertThat(counts()).isEqualTo(before);
        JsonNode sample = registerSample(MICRO_ENTRY, microBody("NARH"));
        assertThat(getAs(SEROLOGY_ENTRY, SAMPLES + "/" + sample.get("id").asString())
                        .getResponse()
                        .getStatus())
                .isEqualTo(404);
    }

    @Test
    void theMicrobiologyLoginsSeeOnlyMicrobiologyWhichRequiresAFacility() throws Exception {
        for (String user : List.of(MICRO_HEAD, MICRO_ENTRY)) {
            JsonNode departments = json(getAs(user, "/api/v1/departments"));
            assertThat(departments).hasSize(1);
            assertThat(departments.get(0).get("code").asString()).isEqualTo("micro");
            assertThat(departments.get(0).get("name").asString()).isEqualTo("Microbiology");
            assertThat(departments.get(0).get("facilityRequired").asBoolean()).isTrue();
            assertThat(departments.get(0).get("qcConfigured").isBoolean())
                    .as("S3.6a: Microbiology has no QC configured")
                    .isTrue();
            assertThat(departments.get(0).get("qcConfigured").booleanValue()).isFalse();
        }
        for (JsonNode department : json(getAs(DIRECTOR, "/api/v1/departments"))) {
            assertThat(department.get("facilityRequired").asBoolean())
                    .as(department.get("code").asString())
                    .isEqualTo(department.get("code").asString().equals("micro"));
        }
    }

    /**
     * Privacy review S3b.2, S2: the real seeded Microbiology department, with a sample of its own, through every
     * department endpoint, for users its restriction or their grants keep out (the Admin, a Haem/Chem head, a Serology
     * data entry user): each answer is 403 or 404 and names neither the sample's accession number nor its facility.
     */
    @ParameterizedTest
    @ValueSource(strings = {ADMIN, HAEM_CHEM_HEAD, SEROLOGY_ENTRY})
    void usersOutsideMicrobiologyGetNothingOfIt(String user) throws Exception {
        String accession =
                registerSample(MICRO_ENTRY, microBody("LRH")).get("accessionNo").asString();
        long exports = jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'EXPORT_CREATED'")
                .query(Long.class)
                .single();

        Map<String, MvcResult> answers = new java.util.LinkedHashMap<>();
        answers.put("export csv", getAs(user, "/api/v1/exports/csv?department=micro&range=7d"));
        answers.put("export xlsx", getAs(user, "/api/v1/exports/xlsx?department=micro&range=7d"));
        answers.put("metric", getAs(user, "/api/v1/metrics/results.volume?department=micro&range=7d"));
        answers.put("dashboard", getAs(user, "/api/v1/departments/micro/dashboard?range=7d"));
        answers.put("tests", getAs(user, "/api/v1/departments/micro/tests"));
        answers.put("lookup", lookupAs(user, accession));

        answers.forEach((endpoint, result) -> {
            try {
                assertThat(result.getResponse().getStatus())
                        .as("%s: %s", endpoint, result.getResponse().getContentAsString())
                        .isIn(403, 404);
                assertThat(result.getResponse().getContentAsString())
                        .as(endpoint)
                        .doesNotContain(accession)
                        .doesNotContain("LRH")
                        .doesNotContain("Lethem");
            } catch (java.io.UnsupportedEncodingException e) {
                throw new AssertionError(e);
            }
        });
        assertThat(jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'EXPORT_CREATED'")
                        .query(Long.class)
                        .single())
                .as("a refused export is not audited")
                .isEqualTo(exports);
    }

    /** S3b.4: Microbiology's one test is the culture; its form goes to Microbiology staff and the Director only. */
    @Test
    void theMicrobiologyDepartmentOffersTheCultureToItsStaffAndTheDirectorOnly() throws Exception {
        for (String user : List.of(MICRO_HEAD, MICRO_ENTRY, DIRECTOR)) {
            MvcResult tests = getAs(user, "/api/v1/departments/micro/tests");
            assertThat(tests.getResponse().getStatus()).as(user).isEqualTo(200);
            assertThat(json(tests)).as(user).hasSize(1);
            assertThat(json(tests).get(0).get("code").asString()).isEqualTo("culture");
            assertThat(json(tests).get(0).get("resultType").asString()).isEqualTo("qualitative");

            MvcResult form = getAs(user, "/api/v1/departments/micro/form-schema?test=culture");
            assertThat(form.getResponse().getStatus()).as(user).isEqualTo(200);
            // S3b.13 U1c: the current culture form is v3 (susceptibility results; v2's wording is kept).
            assertThat(json(form).get("version").asInt()).isEqualTo(3);
            assertThat(json(form).get("schema").get("$id").asString()).isEqualTo("nphrl:micro/culture/v3");
            assertThat(json(form)
                            .at("/schema/properties/category/x-enum-labels/NO_SIGNIFICANT_GROWTH")
                            .asString())
                    .isEqualTo("No significant growth after 48 hrs");
            assertThat(json(form).at("/schema/properties/isolates/x-item-label").asString())
                    .isEqualTo("Isolate");
        }
        for (String path :
                List.of("/api/v1/departments/micro/tests", "/api/v1/departments/micro/form-schema?test=culture")) {
            assertThat(getAs(ADMIN, path).getResponse().getStatus())
                    .as("restricted: the Admin's grant does not cover %s", path)
                    .isEqualTo(403);
            MvcResult other = getAs(SEROLOGY_ENTRY, path);
            assertThat(other.getResponse().getStatus())
                    .as("another department: %s", path)
                    .isEqualTo(404);
            assertThat(other.getResponse().getContentAsString()).doesNotContain("KLEBSIELLA");
        }
    }

    // ---- the sending facility on the culture result page (S3b.14, D87: from the sample lookup, results unchanged)
    // ----

    private static final String NARH_NAME = "New Amsterdam Regional Hospital";

    /**
     * S3b.14 rows 1 and 4: every reader of a culture (Microbiology entry and head, the Director) reads the result and
     * finds its sample's facility through the lookup the result page makes; the result itself, in the create answer,
     * the detail and the Microbiology list, carries no facility. The isolate's screen is incomplete, so no phenotype is
     * recorded and no alert work follows.
     */
    @Test
    void everyReaderOfACultureFindsItsSampleFacility() throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        JsonNode saved = enterResult(
                MICRO_ENTRY, cultureBody(accession, culture("BLOOD", isolate("ESCHERICHIA_COLI", false, null))));
        String id = saved.get("id").asString();
        assertThat(saved.propertyNames()).as("create").doesNotContain("facility");
        Instant received = Instant.parse(saved.get("receivedAt").asString());
        String list = RESULTS + "?department=micro&size=200&from=" + received + "&to=" + received.plusSeconds(1);

        for (String user : List.of(MICRO_ENTRY, MICRO_HEAD, DIRECTOR)) {
            MvcResult read = getAs(user, RESULTS + "/" + id);
            assertThat(read.getResponse().getStatus()).as(user).isEqualTo(200);
            JsonNode result = json(read);
            assertThat(result.get("accessionNo").asString()).as(user).isEqualTo(accession);
            assertThat(result.propertyNames()).as("%s: detail", user).doesNotContain("facility");
            assertThat(read.getResponse().getContentAsString())
                    .as("%s: detail", user)
                    .doesNotContain("NARH")
                    .doesNotContain(NARH_NAME);

            MvcResult listed = getAs(user, list);
            assertThat(listed.getResponse().getStatus()).as(user).isEqualTo(200);
            JsonNode item = itemById(json(listed).get("items"), id);
            assertThat(item.propertyNames()).as("%s: list item", user).doesNotContain("facility");

            MvcResult lookup = lookupAs(user, accession);
            assertThat(lookup.getResponse().getStatus()).as(user).isEqualTo(200);
            JsonNode facility = json(lookup).get("facility");
            assertThat(facility.propertyNames()).as(user).containsExactlyInAnyOrder("code", "name");
            assertThat(facility.get("code").asString()).as(user).isEqualTo("NARH");
            assertThat(facility.get("name").asString()).as(user).isEqualTo(NARH_NAME);
        }
    }

    /**
     * S3b.14 row 3 (pattern of {@link #usersOutsideMicrobiologyGetNothingOfIt}): whoever cannot read a culture (the
     * Admin under the restriction, a Haem/Chem head, a Serology data entry user) gets 404 for the result and for its
     * sample lookup, the Microbiology list is refused as before (Admin 403, others 404), and no answer names the
     * accession number or the facility.
     */
    @ParameterizedTest
    @ValueSource(strings = {ADMIN, HAEM_CHEM_HEAD, SEROLOGY_ENTRY})
    void whoeverCannotReadACultureGetsNeitherItNorItsFacility(String user) throws Exception {
        String accession = microAccession(MICRO_ENTRY);
        String id = enterResult(
                        MICRO_ENTRY, cultureBody(accession, culture("BLOOD", isolate("ESCHERICHIA_COLI", false, null))))
                .get("id")
                .asString();

        MvcResult read = getAs(user, RESULTS + "/" + id);
        MvcResult lookup = lookupAs(user, accession);
        MvcResult list = getAs(user, RESULTS + "?department=micro");

        assertThat(read.getResponse().getStatus()).as("result").isEqualTo(404);
        assertThat(lookup.getResponse().getStatus()).as("lookup").isEqualTo(404);
        assertThat(list.getResponse().getStatus()).as("Microbiology list").isEqualTo(user.equals(ADMIN) ? 403 : 404);
        for (MvcResult refused : List.of(read, lookup, list)) {
            assertThat(refused.getResponse().getContentAsString())
                    .doesNotContain(accession)
                    .doesNotContain("NARH")
                    .doesNotContain(NARH_NAME);
        }
    }

    // ---- helpers ----

    private static JsonNode itemById(JsonNode items, String id) {
        for (JsonNode item : items) {
            if (item.get("id").asString().equals(id)) {
                return item;
            }
        }
        throw new AssertionError("result not listed: " + id);
    }

    private Map<String, Object> microBody(String facilityCode) {
        Map<String, Object> body = sampleBody("micro");
        if (facilityCode != null) {
            body.put("facilityCode", facilityCode);
        }
        return body;
    }

    private static Map<String, Object> withFacility(Map<String, Object> body, String facilityCode) {
        body.put("facilityCode", facilityCode);
        return body;
    }

    private String storedFacilityCode(UUID sampleId) {
        return jdbc.sql("""
                        SELECT f.code FROM sample s LEFT JOIN facility f ON f.id = s.facility_id WHERE s.id = :id
                        """)
                .param("id", sampleId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    private List<String> departmentCodes(String user) throws Exception {
        List<String> codes = new ArrayList<>();
        json(getAs(user, "/api/v1/departments"))
                .forEach(department -> codes.add(department.get("code").asString()));
        return codes;
    }

    private static List<String> codes(JsonNode facilities) {
        List<String> codes = new ArrayList<>();
        facilities.forEach(facility -> codes.add(facility.get("code").asString()));
        return codes;
    }

    private static JsonNode byCode(JsonNode facilities, String code) {
        for (JsonNode facility : facilities) {
            if (facility.get("code").asString().equals(code)) {
                return facility;
            }
        }
        throw new AssertionError("facility not listed: " + code);
    }

    private void assertFieldError(MvcResult result, String field, String message) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(400);
        assertThat(result.getResponse().getContentType()).startsWith("application/problem+json");
        JsonNode errors = json(result).get("errors");
        assertThat(errors).hasSize(1);
        assertThat(errors.get(0).get("field").asString()).isEqualTo(field);
        assertThat(errors.get(0).get("message").asString()).isEqualTo(message);
    }

    /** Marks a configured facility inactive until closed (then active again, as the file says). */
    private Deactivated deactivated(String code) {
        assertThat(jdbc.sql("UPDATE facility SET active = false, version = version + 1 WHERE code = :code AND active")
                        .param("code", code)
                        .update())
                .as("an active configured facility")
                .isEqualTo(1);
        return () -> jdbc.sql("UPDATE facility SET active = true, version = version + 1 WHERE code = :code")
                .param("code", code)
                .update();
    }

    @FunctionalInterface
    private interface Deactivated extends AutoCloseable {
        @Override
        void close();
    }
}

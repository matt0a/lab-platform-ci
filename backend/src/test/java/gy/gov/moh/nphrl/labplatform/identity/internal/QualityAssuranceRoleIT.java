package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.SamplesAndResultsApiSupport;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * What a holder of the quality assurance role reaches (main-application plan M3.4b, D324: the audit log and account
 * management only, with no reading of results and no export). The role holds exactly {@code AUDIT_READ} and
 * {@code USER_ADMIN} through an all-departments grant, both GLOBAL_ONLY, so no department is visible to it.
 *
 * <p>Reachable: the department list (empty), the antibiotic and facility reference lists. Refused by the endpoint's
 * coarse permission gate, before any department or record is looked at, with one and the same 403 body (apart from
 * {@code instance}): the dashboard of each shipped department and of an unknown code, the hub, a sample and a result
 * by a real id, the sample lookup by a real accession number (whose refusal is recorded: one {@code SAMPLE_LOOKED_UP}
 * row with no department, naming the holder), the CSV export of each shipped department, and the notifications list.
 *
 * <p>Every request is well-formed (a valid period, a valid body), and each row has its control: a holder of the row's
 * permission gets 200 on the very same request (for the unknown code, the 404 of the department check, which shows
 * the request passed the gate and validation), so each 403 comes from the gate and not from validation. Synthetic
 * data only: role-style logins, generated codes.
 */
class QualityAssuranceRoleIT extends SamplesAndResultsApiSupport {

    private static final String PERIOD = "range=30d";

    private String holder;

    @BeforeEach
    void qualityAssuranceHolder() {
        holder = testUser("qa.holder.", Map.of());
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        VALUES (:id, :user, CAST(NULL AS uuid), :role, true)
                        """)
                .param("id", UUID.randomUUID())
                .param("user", userId(holder))
                .param("role", SeededRoles.QUALITY_ASSURANCE_ID)
                .update();
        identityLookup.evictAll();
    }

    /** What the holder reaches with its two permissions: the shell's department list and the reference lists. */
    @Test
    void theHolderReachesTheEmptyDepartmentListAndTheReferenceLists() throws Exception {
        MvcResult departments = getAs(holder, "/api/v1/departments");
        assertThat(departments.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(departments).isArray()).isTrue();
        assertThat(json(departments))
                .as("no department is visible to the holder")
                .isEmpty();
        assertThat(json(getAs(ADMIN, "/api/v1/departments")))
                .as("control: the Admin is listed departments")
                .isNotEmpty();

        assertThat(getAs(holder, "/api/v1/config/antibiotics").getResponse().getStatus())
                .isEqualTo(200);
        assertThat(getAs(holder, "/api/v1/facilities").getResponse().getStatus())
                .isEqualTo(200);
        // Unit M6-U3: the organism list and the susceptibility cards, reference data for every signed-in role.
        assertThat(getAs(holder, "/api/v1/config/organisms").getResponse().getStatus())
                .isEqualTo(200);
        assertThat(getAs(holder, "/api/v1/config/ast-cards").getResponse().getStatus())
                .isEqualTo(200);
    }

    /**
     * The endpoint families the plan names (the three shipped departments' dashboards and an unknown code's, the hub, a
     * sample and a result by id, the sample lookup, the three CSV exports and the notifications list) answer the holder
     * the gate's 403, all with the same body apart from {@code instance}; the control on each same request is a holder
     * of the row's permission. Every other route: {@link #everyRouteRefusesTheHolderExceptTheAllowList()}.
     */
    @Test
    void theDashboardsHubSampleResultLookupExportsAndNotificationsRefuseTheHolderAtTheirGates() throws Exception {
        DepartmentRows haemChem = departmentRows(HAEM_CHEM);

        // path -> (the control's login, the control's expected status)
        Map<String, Control> gets = new LinkedHashMap<>();
        gets.put("/api/v1/departments/haem-chem/dashboard?" + PERIOD, new Control(ADMIN, 200));
        gets.put("/api/v1/departments/serology/dashboard?" + PERIOD, new Control(ADMIN, 200));
        gets.put("/api/v1/departments/micro/dashboard?" + PERIOD, new Control(DIRECTOR, 200));
        gets.put("/api/v1/departments/no-such-department/dashboard?" + PERIOD, new Control(ADMIN, 404));
        gets.put("/api/v1/hub?" + PERIOD, new Control(ADMIN, 200));
        gets.put(SAMPLES + "/" + haemChem.sampleId(), new Control(HAEM_CHEM_HEAD, 200));
        gets.put(RESULTS + "/" + haemChem.resultId(), new Control(HAEM_CHEM_HEAD, 200));
        gets.put("/api/v1/exports/csv?department=haem-chem&" + PERIOD, new Control(ADMIN, 200));
        gets.put("/api/v1/exports/csv?department=serology&" + PERIOD, new Control(ADMIN, 200));
        gets.put("/api/v1/exports/csv?department=micro&" + PERIOD, new Control(DIRECTOR, 200));
        gets.put("/api/v1/notifications", new Control(HAEM_CHEM_HEAD, 200));

        List<JsonNode> refusals = new ArrayList<>();
        for (Map.Entry<String, Control> row : gets.entrySet()) {
            String path = row.getKey();
            MvcResult refused = getAs(holder, path);
            assertThat(refused.getResponse().getStatus())
                    // The path and the status only: a body that passed the gate may hold synthetic sample codes, which
                    // never go into a test's message.
                    .as("the holder on %s", path)
                    .isEqualTo(403);
            refusals.add(withoutInstance(refused));

            MvcResult control = getAs(row.getValue().login(), path);
            assertThat(control.getResponse().getStatus())
                    .as("control, %s on %s", row.getValue().login(), path)
                    .isEqualTo(row.getValue().status());
        }

        String accession = accessionOf(haemChem.sampleId());
        MvcResult lookup = lookupAs(holder, accession);
        assertThat(lookup.getResponse().getStatus()).as("the holder's lookup").isEqualTo(403);
        assertThat(lookup.getResponse().getContentAsString().contains(accession))
                .as("the refusal repeats the accession number")
                .isFalse();
        refusals.add(withoutInstance(lookup));
        assertThat(lookupAs(HAEM_CHEM_HEAD, accession).getResponse().getStatus())
                .as("control: the Haem/Chem lab head finds the sample")
                .isEqualTo(200);

        JsonNode first = refusals.get(0);
        assertThat(first.get("status").asInt()).isEqualTo(403);
        assertThat(refusals)
                .as("one and the same refusal everywhere")
                .allSatisfy(body -> assertThat(body).isEqualTo(first));
    }

    /**
     * D318 for the role: the holder's refused lookup writes exactly one {@code SAMPLE_LOOKED_UP} row, with no
     * department and no entity, naming the holder; the refused gated reads write none.
     */
    @Test
    void theHoldersRefusedLookupIsRecordedOnceWithNoDepartment() throws Exception {
        DepartmentRows serology = departmentRows(SEROLOGY);

        assertThat(getAs(holder, SAMPLES + "/" + serology.sampleId())
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);
        assertThat(lookupAs(holder, accessionOf(serology.sampleId()))
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);

        List<Map<String, Object>> rows =
                jdbc.sql("""
                        SELECT action, department_id, entity_id FROM audit_event
                         WHERE actor_id = :actor AND action IN ('SAMPLE_LOOKED_UP', 'SAMPLE_VIEWED')
                        """).param("actor", userId(holder)).query().listOfRows();
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).get("action")).isEqualTo("SAMPLE_LOOKED_UP");
        assertThat(rows.get(0).get("department_id")).as("no department").isNull();
        assertThat(rows.get(0).get("entity_id")).as("no entity").isNull();
    }

    /**
     * The role on the session path (merge of the design branch into unit M3-U4a): the holder signs in at the local
     * sign-in, reads its own session, the audit log and the two reference lists of unit M6-U3 (the organism list and the
     * susceptibility cards; register item 177 (g)) by the session cookie alone (200), is refused a result by id
     * with the gate's 403, exactly as by its bearer token (the same body apart from {@code instance}), and signs out;
     * the cookie is then refused as {@code session-ended}. {@code GET /api/v1/me} by the session cookie answers the same
     * user, role, permissions and empty department list as by the bearer token (Erratum 7 to section 5a, X145 (n)).
     */
    @Test
    void theHolderSignsInReadsTheAuditLogAndIsRefusedResultsThroughTheSession() throws Exception {
        DepartmentRows haemChem = departmentRows(HAEM_CHEM);
        SessionTestSupport.Browser browser = SessionTestSupport.signedIn(mockMvc, jsonMapper, holder, SEED_PASSWORD);

        MvcResult session = mockMvc.perform(SessionTestSupport.as(
                        browser,
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/session")))
                .andReturn();
        MvcResult meBySession = mockMvc.perform(SessionTestSupport.as(
                        browser, org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/me")))
                .andReturn();
        MvcResult meByToken = getAs(holder, "/api/v1/me");
        MvcResult audit = mockMvc.perform(SessionTestSupport.as(
                        browser,
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                "/api/v1/audit-events")))
                .andReturn();
        // Register item 177 (g): the two reference lists of unit M6-U3 by the session cookie alone (the sweep below
        // asks every route by bearer token only).
        MvcResult organisms = mockMvc.perform(SessionTestSupport.as(
                        browser,
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                "/api/v1/config/organisms")))
                .andReturn();
        MvcResult cards = mockMvc.perform(SessionTestSupport.as(
                        browser,
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                "/api/v1/config/ast-cards")))
                .andReturn();
        MvcResult result = mockMvc.perform(SessionTestSupport.as(
                        browser,
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                RESULTS + "/" + haemChem.resultId())))
                .andReturn();
        MvcResult byToken = getAs(holder, RESULTS + "/" + haemChem.resultId());
        MvcResult signOut = mockMvc.perform(SessionTestSupport.as(
                        browser,
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                                SecurityConfiguration.LOGOUT_PATH)))
                .andReturn();
        MvcResult afterSignOut = mockMvc.perform(SessionTestSupport.as(
                        browser,
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                "/api/v1/audit-events")))
                .andReturn();

        assertThat(session.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(session).at("/user/username").asString()).isEqualTo(holder);
        // Erratum 7 to section 5a, X145 (n): /me by the session cookie answers as /me by the holder's bearer token: the
        // same user, the same role, the same permissions and the same, empty, department list.
        assertThat(meBySession.getResponse().getStatus())
                .as("/me by the session")
                .isEqualTo(200);
        assertThat(meByToken.getResponse().getStatus()).as("/me by the token").isEqualTo(200);
        JsonNode meSession = json(meBySession);
        JsonNode meToken = json(meByToken);
        assertThat(meSession.get("username")).as("the same user").isEqualTo(meToken.get("username"));
        assertThat(meSession.get("role")).as("the same role").isEqualTo(meToken.get("role"));
        assertThat(meSession.get("permissions")).as("the same permissions").isEqualTo(meToken.get("permissions"));
        assertThat(meSession.get("allDepartments"))
                .as("the same all-departments flag")
                .isEqualTo(meToken.get("allDepartments"));
        assertThat(meSession.get("departments")).as("the same department list").isEqualTo(meToken.get("departments"));
        assertThat(meSession.get("departments")).as("no department").isEmpty();
        assertThat(meSession.get("role").asString()).isEqualTo("QUALITY_ASSURANCE");
        assertThat(audit.getResponse().getStatus())
                .as("AUDIT_READ by the session")
                .isEqualTo(200);
        assertThat(organisms.getResponse().getStatus())
                .as("the organism list by the session")
                .isEqualTo(200);
        assertThat(json(organisms).has("organisms"))
                .as("the organism list's own body")
                .isTrue();
        assertThat(cards.getResponse().getStatus())
                .as("the susceptibility cards by the session")
                .isEqualTo(200);
        assertThat(json(cards).has("cards")).as("the card list's own body").isTrue();
        assertThat(result.getResponse().getStatus())
                .as("no result by the session")
                .isEqualTo(403);
        assertThat(withoutInstance(result))
                .as("the same refusal as by the bearer token")
                .isEqualTo(withoutInstance(byToken));
        assertThat(signOut.getResponse().getStatus()).isEqualTo(200);
        assertThat(afterSignOut.getResponse().getStatus()).isEqualTo(401);
        assertThat(afterSignOut.getResponse().getContentAsString()).isEqualTo(SessionProblems.SESSION_ENDED_BODY);
    }

    /**
     * Erratum 7 to section 5a, X145 (o) (D351): the holder's live session cookie with its own bearer token is refused, as
     * any request with both credentials: the refused token's 401 (the entry point's body, a {@code Bearer} challenge),
     * and no session row changes. The control: the cookie alone answers as the holder.
     */
    @Test
    void theHolderWithBothItsSessionCookieAndItsBearerTokenIsRefused() throws Exception {
        SessionTestSupport.Browser browser = SessionTestSupport.signedIn(mockMvc, jsonMapper, holder, SEED_PASSWORD);
        String token = tokenFor(holder);
        List<Map<String, Object>> before = sessionRowsOf(holder);

        MvcResult both = mockMvc.perform(SessionTestSupport.as(
                                browser,
                                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/me"))
                        .header(org.springframework.http.HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn();
        List<Map<String, Object>> after = sessionRowsOf(holder);
        MvcResult cookieAlone = mockMvc.perform(SessionTestSupport.as(
                        browser, org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/me")))
                .andReturn();

        assertThat(both.getResponse().getStatus()).isEqualTo(401);
        assertThat(both.getResponse().getContentAsString()).isEqualTo(ProblemDetailsAuthenticationEntryPoint.BODY);
        assertThat(both.getResponse().getHeader(org.springframework.http.HttpHeaders.WWW_AUTHENTICATE))
                .startsWith("Bearer");
        assertThat(after).as("no session row changes").isEqualTo(before);
        assertThat(cookieAlone.getResponse().getStatus())
                .as("control: the cookie alone")
                .isEqualTo(200);
        assertThat(json(cookieAlone).get("username").asString()).isEqualTo(holder);
    }

    /**
     * Erratum 7 to section 5a, X145 (p), allowed by design (a sign-in proves identity; access comes only from grants,
     * as on the token path): an active test login with no grant signs in at the local sign-in and gets, by its session
     * cookie, the same empty access as by its bearer token: {@code /me} answers no role, no permission and no
     * department alike, and a department endpoint answers the same 403 alike.
     */
    @Test
    void aLoginWithNoGrantSignsInBySessionAndGetsTheSameEmptyAccessAsByToken() throws Exception {
        String noGrant = testUser("no.grant.", Map.of());
        SessionTestSupport.Browser browser = SessionTestSupport.signedIn(mockMvc, jsonMapper, noGrant, SEED_PASSWORD);
        String dashboard = "/api/v1/departments/haem-chem/dashboard?" + PERIOD;

        MvcResult meBySession = mockMvc.perform(SessionTestSupport.as(
                        browser, org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v1/me")))
                .andReturn();
        MvcResult meByToken = getAs(noGrant, "/api/v1/me");
        MvcResult dashboardBySession = mockMvc.perform(SessionTestSupport.as(
                        browser, org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(dashboard)))
                .andReturn();
        MvcResult dashboardByToken = getAs(noGrant, dashboard);

        assertThat(meBySession.getResponse().getStatus())
                .as("/me by the session")
                .isEqualTo(200);
        assertThat(meByToken.getResponse().getStatus()).as("/me by the token").isEqualTo(200);
        assertThat(json(meBySession))
                .as("the same answer by session as by token")
                .isEqualTo(json(meByToken));
        assertThat(json(meBySession).get("role").isNull()).as("no role").isTrue();
        assertThat(json(meBySession).get("permissions")).as("no permission").isEmpty();
        assertThat(json(meBySession).get("departments")).as("no department").isEmpty();
        assertThat(dashboardBySession.getResponse().getStatus())
                .as("a department endpoint by the session")
                .isEqualTo(403);
        assertThat(withoutInstance(dashboardBySession))
                .as("the same refusal as by the token")
                .isEqualTo(withoutInstance(dashboardByToken));
        assertThat(dashboardByToken.getResponse().getStatus()).isEqualTo(403);
    }

    /** The session rows of {@code username}: activity, deadlines and end only (no id, token hash or binding). */
    private List<Map<String, Object>> sessionRowsOf(String username) {
        return jdbc.sql("""
                        SELECT last_activity_at, idle_deadline, absolute_deadline, ended_at, end_reason
                          FROM user_session WHERE user_id = :user ORDER BY created_at, id
                        """).param("user", userId(username)).query().listOfRows();
    }

    // ---- every route (privacy review of unit M3-U3a, round 1, finding 1) ----

    /** A fixed synthetic id for every id in a path: no such record exists, and it names no patient or sample. */
    private static final String SWEEP_ID = "01900000-0000-7000-8000-00000000fa11";

    /**
     * The routes the holder passes (any answer but 403), each with why that is right. Every other route of the
     * application must answer the holder 403. "METHOD pattern", as the handler mapping declares it.
     */
    private static final Map<String, String> ALLOWED = Map.ofEntries(
            Map.entry("POST /api/v1/auth/login", "the public sign-in; it answers the body (no credentials here: 400)"),
            Map.entry("GET /api/v1/me", "who is signed in: the holder's own role and two permissions, no department"),
            Map.entry("GET /api/v1/departments", "isAuthenticated(): the departments the caller sees, empty here"),
            Map.entry("GET /api/v1/config/antibiotics", "isAuthenticated(): reference data, no patient data"),
            Map.entry("GET /api/v1/facilities", "isAuthenticated(): reference data, no patient data"),
            // Unit M6-U3 (stage 6, M6.9): the organism list and the susceptibility cards.
            Map.entry(
                    "GET /api/v1/config/organisms",
                    "isAuthenticated(): reference data, the same list for every signed-in role; no department data,"
                            + " no patient data"),
            Map.entry(
                    "GET /api/v1/config/ast-cards",
                    "isAuthenticated(): reference data, the same list for every signed-in role; no department data,"
                            + " no patient data"),
            Map.entry("GET /api/v1/audit-events", "AUDIT_READ: the audit log, metadata only (D324)"),
            // Main-application plan S5.10l (E88): an endpoint that takes a load's id declares no coarse gate.
            Map.entry(
                    "GET /api/v1/imports/{id}",
                    "404, the unknown load's answer, for every load: ImportLoadLookup looks only in departments where"
                            + " the caller holds an import permission, and the holder has none"),
            // Unit M3-U4a's session routes (merged with unit M3-U3a): the holder must be able to sign in, read its own
            // session and sign out. The sweep asks by bearer token, with no session cookie.
            Map.entry(
                    "POST /api/v1/auth/local/sign-in",
                    "the public local sign-in, as the legacy login: it answers the body (no credentials here: 400); the"
                            + " holder signs in here (theHolderSignsInReadsTheAuditLogAndIsRefusedResultsThroughTheSession)"),
            Map.entry("GET /api/v1/auth/mode", "public: how users sign in (local or oidc), the same for every caller"),
            Map.entry(
                    "GET /api/v1/auth/csrf",
                    "public: the browser's own forgery-protection token, needed to sign in; no user, no department and no"
                            + " data (M3.12e)"),
            Map.entry(
                    "GET /api/v1/session",
                    "the caller's own session only; it needs the session cookie, so by the sweep's bearer token it"
                            + " answers 401 session-ended (pinned, PINNED); signed in, the holder reads its own (200,"
                            + " the session case)"),
            Map.entry(
                    "POST /api/v1/auth/logout",
                    "ends the caller's own session only; it needs the session cookie, so by the sweep's bearer token it"
                            + " answers 401 session-ended (pinned, PINNED); signed in, the holder signs out (200, the"
                            + " session case)"),
            Map.entry(
                    "GET /error",
                    "Spring Boot's error controller: asked directly it has no error to show and answers 500 with no"
                            + " data; it serves every caller alike"));

    /**
     * The routes with no coarse permission gate because their service refuses by department first (the main session's
     * choice, 26 Dec 2026: such a route keeps its approved order), each with why. For the holder, who knows no
     * department, such a route must answer exactly the unknown department's 404: the same body, apart from
     * {@code instance}, as the same route gives for a code that names no department; anything else (201, 200, 403, or
     * a 404 with another body) is a finding, and so is a listed route that no longer exists.
     */
    private static final Map<String, String> DEPARTMENT_FIRST = Map.of(
            "POST /api/v1/imports",
            "no coarse gate by design: ImportService.admit asks whether the caller's context knows the department"
                    + " before the permissions (D326); the holder knows no department",
            // Main-application plan S5.10d: the list of loads, in the upload's order (E99).
            "GET /api/v1/imports",
            "no coarse gate by design: ImportLoadsService.list asks whether the caller's context knows the department"
                    + " before the permissions (E99, D326); the holder knows no department");

    /** A department code that names no department: the unknown department's answer, to compare with. */
    private static final String NO_SUCH_DEPARTMENT = "no-such-department";

    /**
     * Walks every route of the handler mapping and asks it as the holder, with fixed synthetic path values, a body of
     * {@code {}} for writes in the content type the route consumes, its request parameters as {@link RouteForm} says,
     * and a fresh idempotency key: every route answers 403, except those on {@link #ALLOWED}, which answer something
     * else, and those on {@link #DEPARTMENT_FIRST}, which answer exactly the unknown department's 404. A new route the
     * holder passes that is on neither list turns this red, as does a listed route that starts to answer otherwise
     * (shown with one entry of each list left out, below). The sample lookup is a route like the others here (403; its
     * audit row is the other case's).
     */
    @Test
    void everyRouteRefusesTheHolderExceptTheAllowList() throws Exception {
        Map<String, Integer> statuses = new java.util.TreeMap<>();
        java.util.Set<String> unknownDepartmentAnswers = new java.util.TreeSet<>();
        Map<String, Answer> pinnedAnswers = new java.util.TreeMap<>();
        for (String route : routes()) {
            Answer answer = ask(route, Map.of());
            statuses.put(route, answer.status());
            if (PINNED.containsKey(route)) {
                pinnedAnswers.put(route, answer);
            }
            if (DEPARTMENT_FIRST.containsKey(route)
                    && answer.status() == 404
                    && forms.get(route).parameters().containsKey("department")) {
                Answer unknown = ask(route, Map.of("department", NO_SUCH_DEPARTMENT));
                // A 404 whose body is not JSON (body null) is no unknown department's answer: reported as a finding
                // below, never thrown (privacy review of unit M3-U3a, confirm round, finding 3).
                if (unknown.status() == 404
                        && answer.body() != null
                        && java.util.Objects.equals(answer.body(), unknown.body())) {
                    unknownDepartmentAnswers.add(route);
                }
            }
        }

        // The walk is pinned (code review of unit M3-U3a, confirm round, finding 2): the exact number of routes, every
        // application controller seen, and no application mapping without a declared method.
        assertThat(statuses)
                .as("the number of routes the walk found: a step that adds or removes a route updates ROUTE_COUNT (and"
                        + " puts a route the holder may pass on one of the two lists)")
                .hasSize(ROUTE_COUNT);
        assertThat(controllersWalked)
                .as("every @RestController of the application has at least one route in the walk")
                .containsAll(applicationControllers());
        assertThat(methodlessMappings)
                .as("application mappings that declare no HTTP method (only Spring Boot's /error may)")
                .isEmpty();
        assertThat(findings(statuses, unknownDepartmentAnswers, ALLOWED, DEPARTMENT_FIRST))
                .as("routes the holder passes, with their status, against the two lists")
                .isEmpty();

        // The check is not vacuous: with one allowed route left off its list, it is found ...
        Map<String, String> gap = new java.util.HashMap<>(ALLOWED);
        gap.remove("GET /api/v1/audit-events");
        assertThat(findings(statuses, unknownDepartmentAnswers, gap, DEPARTMENT_FIRST))
                .containsExactly("passes but is not allowed: GET /api/v1/audit-events ("
                        + statuses.get("GET /api/v1/audit-events") + ")");
        // ... and with the upload and the list of loads left off the second list, their 404s are found.
        assertThat(findings(statuses, unknownDepartmentAnswers, ALLOWED, Map.of()))
                .containsExactly(
                        "passes but is not allowed: GET /api/v1/imports (404)",
                        "passes but is not allowed: POST /api/v1/imports (404)");

        // Erratum 7 to section 5a, X145 (m): the session read and the sign-out answer exactly their pinned answer, not
        // merely "any answer but 403"; and the check is not vacuous: the session read answering 200 is found.
        assertThat(pinnedFindings(pinnedAnswers))
                .as("allowed routes whose pinned answer differs")
                .isEmpty();
        Map<String, Answer> otherwise = new java.util.TreeMap<>(pinnedAnswers);
        otherwise.put("GET /api/v1/session", new Answer(200, null, ""));
        assertThat(pinnedFindings(otherwise))
                .containsExactly("answers otherwise than pinned: GET /api/v1/session (200)");
    }

    /**
     * Erratum 7 to section 5a, X145 (m): the allowed routes whose answer to the sweep's request (the holder's bearer
     * token, no session cookie) is pinned, status and body exactly: the session read and the sign-out need the session
     * cookie, so each answers the 401 {@code session-ended}. Every other allowed route keeps "any answer but 403".
     */
    private static final Map<String, Answer> PINNED = Map.of(
            "GET /api/v1/session", new Answer(401, null, SessionProblems.SESSION_ENDED_BODY),
            "POST /api/v1/auth/logout", new Answer(401, null, SessionProblems.SESSION_ENDED_BODY));

    /**
     * The routes that need the forgery-protection token even without a session cookie (step M3.12k): the sweep sends its
     * cookie and header on them, so that the forged-request 403, whose body is every 403's, never stands for a refusal
     * of the holder's permissions.
     */
    private static final java.util.Set<String> NEED_THE_CSRF_TOKEN =
            java.util.Set.of("POST /api/v1/auth/local/sign-in", "POST /api/v1/auth/logout");

    /** The pinned routes whose answer is not their pinned status and body, or that were not asked, in words. */
    private static List<String> pinnedFindings(Map<String, Answer> answers) {
        List<String> findings = new ArrayList<>();
        PINNED.keySet().stream().sorted().forEach(route -> {
            Answer answer = answers.get(route);
            Answer pinned = PINNED.get(route);
            if (answer == null) {
                findings.add("pinned but not asked: " + route);
            } else if (answer.status() != pinned.status() || !pinned.text().equals(answer.text())) {
                // The status only: the body is compared, never printed.
                findings.add("answers otherwise than pinned: " + route + " (" + answer.status() + ")");
            }
        });
        return findings;
    }

    /** The differences between what the routes answered and the two lists, in words. */
    private static List<String> findings(
            Map<String, Integer> statuses,
            java.util.Set<String> unknownDepartmentAnswers,
            Map<String, String> allowed,
            Map<String, String> departmentFirst) {
        List<String> findings = new ArrayList<>();
        statuses.forEach((route, status) -> {
            if (departmentFirst.containsKey(route)) {
                if (!unknownDepartmentAnswers.contains(route)) {
                    findings.add(
                            "department-first but not the unknown department's 404: " + route + " (" + status + ")");
                }
            } else if (status != 403 && !allowed.containsKey(route)) {
                findings.add("passes but is not allowed: " + route + " (" + status + ")");
            }
        });
        allowed.keySet().stream().sorted().forEach(route -> {
            if (!statuses.containsKey(route)) {
                findings.add("allowed but does not exist: " + route);
            } else if (statuses.get(route) == 403) {
                findings.add("allowed but refused: " + route);
            }
        });
        departmentFirst.keySet().stream()
                .filter(route -> !statuses.containsKey(route))
                .sorted()
                .forEach(route -> findings.add("department-first but does not exist: " + route));
        return findings;
    }

    /**
     * A route's answer: its status, its body without {@code instance} (null when it is not a JSON object), and its body
     * as sent (for the {@link #PINNED} routes; never printed).
     */
    private record Answer(int status, JsonNode body, String text) {}

    /**
     * Every "METHOD pattern" of the application's request mappings (a mapping without methods counts as GET), sign-in
     * and session routes last, so that nothing the walk does to a session comes before the other routes.
     */
    private List<String> routes() {
        org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping mapping =
                applicationContext.getBean(
                        "requestMappingHandlerMapping",
                        org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping.class);
        java.util.TreeSet<String> routes = new java.util.TreeSet<>();
        mapping.getHandlerMethods().forEach((info, handler) -> {
            if (testOnly(handler.getBeanType())) {
                return; // a test-only controller of this context (ScopingTestConfiguration's probes), not the
                // application
            }
            controllersWalked.add(org.springframework.util.ClassUtils.getUserClass(handler.getBeanType()));
            java.util.Set<String> methods = new java.util.TreeSet<>();
            info.getMethodsCondition().getMethods().forEach(method -> methods.add(method.name()));
            if (methods.isEmpty()) {
                // Only Spring Boot's error controller may map without a method (asked as GET); any application mapping
                // that does would leave its other methods unasked, so it fails the sweep.
                if (!info.getPatternValues().equals(java.util.Set.of("/error"))) {
                    methodlessMappings.add(info.getPatternValues() + " of "
                            + handler.getBeanType().getName());
                }
                methods.add("GET");
            }
            RouteForm form = formOf(info, handler);
            for (String pattern : info.getPatternValues()) {
                for (String method : methods) {
                    routes.add(method + " " + pattern);
                    forms.put(method + " " + pattern, form);
                }
            }
        });
        List<String> ordered = new ArrayList<>();
        routes.stream().filter(route -> !lastRoute(route)).forEach(ordered::add);
        routes.stream().filter(QualityAssuranceRoleIT::lastRoute).forEach(ordered::add);
        return ordered;
    }

    /**
     * How a route is asked so that it reaches its permission check (round 2 of this sweep, after unit S5-U4a's upload
     * of {@code text/csv}): the content type of the mapping's {@code consumes} condition where it declares one (else
     * JSON), and the handler's request parameters filled with fixed synthetic values: every required one, and the
     * department and test codes wherever a handler takes them, since a handler that checks them itself (the upload)
     * answers 400 for a missing code before it checks the caller. Values: {@code haem-chem} for a department code,
     * {@code glucose} for a test code, the fixed id otherwise. Nothing here names a route.
     */
    private record RouteForm(org.springframework.http.MediaType contentType, Map<String, String> parameters) {}

    private final Map<String, RouteForm> forms = new java.util.HashMap<>();

    /**
     * The number of routes ("METHOD pattern") of the application's handler mapping, test-only controllers left out, on
     * the unit's merged head (unit S5-U4a's upload included). A step that adds or removes a route changes it. 46 on
     * the design branch at f5b9813c; 50 since unit M3-U4a's merge, which adds the local sign-in, the mode, the session
     * read and the sign-out; 52 since unit M6-U3's merge, which adds the organism list and the susceptibility cards; 53
     * since step M3.12e, which adds the CSRF bootstrap; 55 with stage 5's S5.10d, the list of loads, and S5.10l, one
     * load.
     */
    private static final int ROUTE_COUNT = 55;

    /** The controller classes whose routes the walk saw. */
    private final java.util.Set<Class<?>> controllersWalked = new java.util.HashSet<>();

    /** Application mappings that declare no HTTP method (see {@link #routes()}). */
    private final List<String> methodlessMappings = new ArrayList<>();

    /** Every {@code @RestController} bean of the application's package, test-only ones left out. */
    private java.util.Set<Class<?>> applicationControllers() {
        java.util.Set<Class<?>> controllers = new java.util.HashSet<>();
        applicationContext
                .getBeansWithAnnotation(org.springframework.web.bind.annotation.RestController.class)
                .values()
                .forEach(bean -> {
                    Class<?> type = org.springframework.util.ClassUtils.getUserClass(bean);
                    if (type.getName().startsWith("gy.gov.moh.nphrl.labplatform.") && !testOnly(type)) {
                        controllers.add(type);
                    }
                });
        return controllers;
    }

    private static RouteForm formOf(
            org.springframework.web.servlet.mvc.method.RequestMappingInfo info,
            org.springframework.web.method.HandlerMethod handler) {
        org.springframework.http.MediaType contentType = info.getConsumesCondition().getConsumableMediaTypes().stream()
                .findFirst()
                .orElse(org.springframework.http.MediaType.APPLICATION_JSON);
        Map<String, String> parameters = new java.util.TreeMap<>();
        for (org.springframework.core.MethodParameter parameter : handler.getMethodParameters()) {
            org.springframework.web.bind.annotation.RequestParam requestParam =
                    parameter.getParameterAnnotation(org.springframework.web.bind.annotation.RequestParam.class);
            if (requestParam == null) {
                continue;
            }
            String name = requestParam.name().isEmpty() ? requestParam.value() : requestParam.name();
            if (name.isEmpty()) {
                parameter.initParameterNameDiscovery(new org.springframework.core.DefaultParameterNameDiscoverer());
                name = parameter.getParameterName();
            }
            boolean required = requestParam.required()
                    && requestParam
                            .defaultValue()
                            .equals(org.springframework.web.bind.annotation.ValueConstants.DEFAULT_NONE);
            if (name != null && (required || name.equals("department") || name.equals("test"))) {
                parameters.put(
                        name, name.equals("department") ? "haem-chem" : name.equals("test") ? "glucose" : SWEEP_ID);
            }
        }
        return new RouteForm(contentType, parameters);
    }

    /** True for a class compiled from the test sources (loaded from {@code test-classes}), never shipped. */
    private static boolean testOnly(Class<?> beanType) {
        Class<?> type = org.springframework.util.ClassUtils.getUserClass(beanType);
        java.security.CodeSource source = type.getProtectionDomain().getCodeSource();
        return source != null && source.getLocation().getPath().contains("/test-classes/");
    }

    private static boolean lastRoute(String route) {
        return route.contains("/auth/") || route.contains("/session");
    }

    /** Asks one route as the holder and answers the status. */
    private Answer ask(String route, Map<String, String> overrides) throws Exception {
        String method = route.substring(0, route.indexOf(' '));
        String path = route.substring(route.indexOf(' ') + 1)
                .replaceAll("\\{code[^}]*}", "haem-chem")
                .replaceAll("\\{format[^}]*}", "csv")
                .replaceAll("\\{metric[^}]*}", "results.volume")
                .replaceAll("\\{[^}]*}", SWEEP_ID)
                .replace("/**", "/x");
        org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request =
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request(
                                org.springframework.http.HttpMethod.valueOf(method), path)
                        .header(org.springframework.http.HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(holder))
                        .header(IDEMPOTENCY_KEY, UUID.randomUUID().toString());
        RouteForm form = forms.get(route);
        Map<String, String> parameters = new java.util.TreeMap<>(form.parameters());
        parameters.putAll(overrides);
        for (Map.Entry<String, String> parameter : parameters.entrySet()) {
            request = request.param(parameter.getKey(), parameter.getValue());
        }
        if (method.equals("POST") || method.equals("PUT") || method.equals("PATCH")) {
            request = request.contentType(form.contentType()).content("{}");
        }
        if (NEED_THE_CSRF_TOKEN.contains(route)) {
            request = SessionTestSupport.withCsrf(SessionTestSupport.TEST_CSRF_TOKEN, request);
        }
        try {
            MvcResult result = mockMvc.perform(request).andReturn();
            JsonNode body = null;
            String text = result.getResponse().getContentAsString();
            if (text.startsWith("{")) {
                tools.jackson.databind.node.ObjectNode object =
                        (tools.jackson.databind.node.ObjectNode) jsonMapper.readTree(text);
                object.remove("instance");
                body = object;
            }
            return new Answer(result.getResponse().getStatus(), body, text);
        } catch (jakarta.servlet.ServletException unhandled) {
            // An exception that escaped every handler: listed as passing (not a 403), never thrown on.
            return new Answer(500, null, "");
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.context.ApplicationContext applicationContext;

    private record Control(String login, int status) {}
}

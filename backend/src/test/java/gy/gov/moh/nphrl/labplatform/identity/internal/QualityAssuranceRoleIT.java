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
            Map.entry("GET /api/v1/audit-events", "AUDIT_READ: the audit log, metadata only (D324)"),
            Map.entry(
                    "GET /error",
                    "Spring Boot's error controller: asked directly it has no error to show and answers 500 with no"
                            + " data; it serves every caller alike"));

    /**
     * Walks every route of the handler mapping and asks it as the holder, with fixed synthetic path values, a JSON body
     * of {@code {}} for writes and a fresh idempotency key: every route answers 403 except those on {@link #ALLOWED},
     * and every route on it answers something else. A new route the holder passes that is not on the list turns this
     * red, as does a listed route that starts to refuse it (shown on the list with one entry left out, below). The
     * sample lookup is a route like the others here (403; its audit row is the other case's).
     */
    @Test
    void everyRouteRefusesTheHolderExceptTheAllowList() throws Exception {
        Map<String, Integer> passed = new java.util.TreeMap<>();
        List<String> asked = new ArrayList<>();
        for (String route : routes()) {
            int status = ask(route);
            asked.add(route);
            if (status != 403) {
                passed.put(route, status);
            }
        }

        assertThat(asked).as("positive control: the walk found the routes").hasSizeGreaterThan(40);
        assertThat(asked).as("every allowed route exists").containsAll(ALLOWED.keySet());
        assertThat(findings(passed, ALLOWED))
                .as("routes the holder passes, with their status, against the allow-list")
                .isEmpty();

        // The check is not vacuous: with one allowed route left off the list, it is found.
        Map<String, String> gap = new java.util.HashMap<>(ALLOWED);
        gap.remove("GET /api/v1/audit-events");
        assertThat(findings(passed, gap))
                .containsExactly("passes but is not allowed: GET /api/v1/audit-events ("
                        + passed.get("GET /api/v1/audit-events") + ")");
    }

    /** The differences between the routes passed and the allow-list, in words. */
    private static List<String> findings(Map<String, Integer> passed, Map<String, String> allowed) {
        List<String> findings = new ArrayList<>();
        passed.forEach((route, status) -> {
            if (!allowed.containsKey(route)) {
                findings.add("passes but is not allowed: " + route + " (" + status + ")");
            }
        });
        allowed.keySet().stream()
                .filter(route -> !passed.containsKey(route))
                .sorted()
                .forEach(route -> findings.add("allowed but refused: " + route));
        return findings;
    }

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
            java.util.Set<String> methods = new java.util.TreeSet<>();
            info.getMethodsCondition().getMethods().forEach(method -> methods.add(method.name()));
            if (methods.isEmpty()) {
                methods.add("GET");
            }
            for (String pattern : info.getPatternValues()) {
                for (String method : methods) {
                    routes.add(method + " " + pattern);
                }
            }
        });
        List<String> ordered = new ArrayList<>();
        routes.stream().filter(route -> !lastRoute(route)).forEach(ordered::add);
        routes.stream().filter(QualityAssuranceRoleIT::lastRoute).forEach(ordered::add);
        return ordered;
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
    private int ask(String route) throws Exception {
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
        if (method.equals("POST") || method.equals("PUT") || method.equals("PATCH")) {
            request = request.contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content("{}");
        }
        try {
            return mockMvc.perform(request).andReturn().getResponse().getStatus();
        } catch (jakarta.servlet.ServletException unhandled) {
            return 500; // an exception that escaped every handler: listed as passing (not a 403), never thrown on
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.context.ApplicationContext applicationContext;

    private record Control(String login, int status) {}
}

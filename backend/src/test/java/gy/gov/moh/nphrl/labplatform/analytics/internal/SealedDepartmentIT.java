package gy.gov.moh.nphrl.labplatform.analytics.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.ScopingTestConfiguration.ScopedProbeService;
import gy.gov.moh.nphrl.labplatform.config.SealedFixtureDepartment;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.DepartmentFilter;
import gy.gov.moh.nphrl.labplatform.identity.internal.DepartmentFilterBinder;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport;
import gy.gov.moh.nphrl.labplatform.identity.internal.SessionTestSupport.Browser;
import jakarta.persistence.EntityManagerFactory;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;
import org.hibernate.Session;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;

/**
 * The sealed tier in the access context and the filter (main-application plan, stage M3, step M3.6, section 5a (e)).
 * A synthetic {@code sealedtest} department, sealed and therefore restricted, holds a result test, results and a QC
 * run. No all-departments grant covers it, the Director's included: as the Director, the ORM lists (results, samples,
 * QC runs and readings), the native allowed list, each dashboard reader (the department dashboard, the metric API, the
 * hub), the export and {@code /me} hold none of its rows and never name it; a department grant in it reads them; the
 * answer to outsiders is 404, never the 403 of a restricted department; and with the Hibernate filter deliberately
 * switched off in a test transaction, by-id and list reads still answer "not found" or refuse through the services'
 * checks. The real by-id endpoints answer outsiders the unknown record's 404 byte for byte (unit M3-U2's rule), a QC
 * write on its run as well, and every export format answers them the 404 of an unknown department code (erratum F1).
 * Step M3.7 adds the checks of the hub and {@code /departments}: the hub has no panel for it even for a Director who is
 * also its lab head, and the department list never names it outside.
 *
 * <p>Its own test context (marker property), as {@link RestrictedDepartmentSupport} has: the sealed department must not
 * reach the database of the shared contexts. Synthetic only: role-style logins, codes from the fixtures. The fixture
 * department is {@link SealedFixtureDepartment}'s (unit S5-U4a moved its id, code and insert there, to share them with
 * the import's sealed cases) and is in the import catalog as its department file would put it
 * ({@link SealedFixtureDepartment.InTheImportCatalog}), so the upload's row of the sweep below reaches the caller's
 * context.
 */
@TestPropertySource(properties = "labplatform.test.fixture=sealed-department")
@Import(SealedFixtureDepartment.InTheImportCatalog.class)
class SealedDepartmentIT extends MetricsApiSupport {

    static final UUID SEALED = SealedFixtureDepartment.ID;
    static final String SEALED_CODE = SealedFixtureDepartment.CODE;

    /** The export route (as {@code ExportsIT.EXPORTS}, in another package). */
    private static final String EXPORTS = "/api/v1/exports/";

    @Autowired
    private ScopedProbeService probe;

    @Autowired
    private MetricCache metricCache;

    private String sealedHead;
    private String test;
    private LocalDate d0;
    private List<UUID> sealedResults;
    private UUID sealedLot;
    private UUID sealedRun;

    @BeforeEach
    void sealedDepartmentFixture() {
        SealedFixtureDepartment.insert(jdbc);
        sealedHead = testUser("sealed.head.", Map.of(SEALED, List.of("LAB_HEAD")));
        identityLookup.evictAll();
        accessContexts.evictDepartments();

        d0 = nextWindow();
        test = newResultTest(SEALED);
        sealedResults = new ArrayList<>();
        for (StoredResult stored : store(
                NewResult.numeric(SEALED, test, at(d0.plusDays(1), 9), at(d0.plusDays(1), 11), "5.1"),
                NewResult.numeric(SEALED, test, at(d0.plusDays(2), 9), at(d0.plusDays(2), 12), "5.3"))) {
            sealedResults.add(stored.resultId());
        }
        sealedLot = numericLot(SEALED, test, 1, "SEAL-" + d0, "5.0", "0.2", at(d0.minusDays(10), 0));
        sealedRun = run(
                        sealedHead,
                        SEALED,
                        test,
                        at(d0.plusDays(2), 8),
                        reading(sealedLot, "5.1", at(d0.plusDays(2), 8)))
                .runId();
    }

    // ---- the access context ----

    @Test
    void noAllDepartmentsGrantCoversTheSealedDepartment() {
        for (String outsider : List.of(DIRECTOR, ADMIN)) {
            AccessContext context = accessContextOf(outsider);
            assertThat(context.allDepartments()).as(outsider).isFalse();
            assertThat(context.canSeeDepartment(SEALED)).as(outsider).isFalse();
            assertThat(context.knowsDepartment(SEALED))
                    .as("%s: unknown, so 404", outsider)
                    .isFalse();
            assertThat(context.departmentIds()).as(outsider).doesNotContain(SEALED);
        }
        assertThat(accessContextOf(DIRECTOR).departmentIds())
                .as("the Director's explicit list: every unsealed department")
                .containsExactlyInAnyOrderElementsOf(jdbc.sql("SELECT id FROM department WHERE NOT sealed")
                        .query(UUID.class)
                        .list());
        assertThat(accessContextOf(sealedHead).departmentIds()).containsExactly(SEALED);
    }

    // ---- the Director holds none of its rows ----

    @Test
    void theOrmListsHoldNoneOfItsRowsForTheDirectorAndAllOfThemForItsLabHead() {
        Map<String, Map<UUID, UUID>> director = as(DIRECTOR, probe::listAll);
        director.forEach((entity, rows) ->
                assertThat(Set.copyOf(rows.values())).as(entity).doesNotContain(SEALED));

        Map<String, Map<UUID, UUID>> head = as(sealedHead, probe::listAll);
        assertThat(head.get("Result")).containsKeys(sealedResults.toArray(UUID[]::new));
        assertThat(head.get("QcRun").values()).as("the run is the department's").contains(SEALED);
        assertThat(head.get("QcMeasurement").values()).contains(SEALED);
        // Every row the lab head lists is the department's (an entity with no row here, such as isolates, passes).
        head.forEach((entity, rows) -> assertThat(rows.values()).as(entity).allMatch(SEALED::equals));
    }

    @Test
    void theNativeAllowedListAndTheCountLeaveItOutForTheDirector() {
        assertThat(Set.of(ResultMetricsJdbc.allowed(jdbc, accessContextOf(DIRECTOR))))
                .doesNotContain(SEALED);
        assertThat(Set.of(ResultMetricsJdbc.allowed(jdbc, accessContextOf(sealedHead))))
                .containsExactly(SEALED);
        long unsealed = jdbc.sql("""
                        SELECT count(*) FROM result r JOIN department d ON d.id = r.department_id WHERE NOT d.sealed
                        """).query(Long.class).single();
        assertThat(as(DIRECTOR, probe::countResults)).isEqualTo(unsealed);
    }

    @Test
    void everyDashboardReaderAndTheExportAnswer404ToTheDirectorAnd200ToTheLabHead() throws Exception {
        String period = period(d0, 7);
        String metricQuery = "department=" + SEALED_CODE + "&" + period;
        String export = "/api/v1/exports/csv?department=" + SEALED_CODE + "&" + period;

        assertThat(dashboard(DIRECTOR, SEALED_CODE, period).getResponse().getStatus())
                .isEqualTo(404);
        assertThat(metric(DIRECTOR, "results.volume", metricQuery).getResponse().getStatus())
                .isEqualTo(404);
        assertThat(getAs(DIRECTOR, export).getResponse().getStatus()).isEqualTo(404);
        JsonNode hub = json(getAs(DIRECTOR, HubIT.HUB + "?" + period));
        assertThat(codes(hub.get("departments"), "department")).doesNotContain(SEALED_CODE);

        // The positive control: the department grant reads every one of them.
        assertThat(dashboard(sealedHead, SEALED_CODE, period).getResponse().getStatus())
                .isEqualTo(200);
        assertThat(metricOk(sealedHead, "results.volume", metricQuery)
                        .at("/value/count")
                        .asLong())
                .isEqualTo(sealedResults.size());
        assertThat(getAs(sealedHead, export).getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void meNeverNamesItToTheDirectorAndListsItForItsLabHead() throws Exception {
        JsonNode director = json(getAs(DIRECTOR, "/api/v1/me"));
        assertThat(codes(director.get("departments"), "code")).doesNotContain(SEALED_CODE);
        assertThat(director.get("allDepartments").asBoolean())
                .as("\"all departments\" means every unsealed one")
                .isTrue();

        JsonNode head = json(getAs(sealedHead, "/api/v1/me"));
        assertThat(codes(head.get("departments"), "code")).containsExactly(SEALED_CODE);
    }

    /**
     * The sealed tier through the session cookie (main-application plan M3.11 and M3.11b, with the sealed tier of
     * M3.6, at the merge of unit M3-U4 into unit M3-U4a): a user granted only in the sealed department signs in, reads
     * the session and {@code /me} by the cookie alone, and {@code /me} lists exactly that department; the Director
     * signed in the same way is never told of it. The session path builds the same access context as the token path
     * ({@link #meNeverNamesItToTheDirectorAndListsItForItsLabHead}).
     */
    @Test
    void throughTheSessionCookieASealedOnlyUserSeesItsDepartmentAndTheDirectorDoesNot() throws Exception {
        Browser head = SessionTestSupport.signedIn(mockMvc, jsonMapper, sealedHead, SEED_PASSWORD);
        MvcResult session = mockMvc.perform(SessionTestSupport.as(head, MockMvcRequestBuilders.get("/api/v1/session")))
                .andReturn();
        assertThat(session.getResponse().getStatus()).isEqualTo(200);
        assertThat(json(session).at("/user/username").asString()).isEqualTo(sealedHead);
        MvcResult headMe = mockMvc.perform(SessionTestSupport.as(head, MockMvcRequestBuilders.get("/api/v1/me")))
                .andReturn();
        assertThat(headMe.getResponse().getStatus()).isEqualTo(200);
        assertThat(codes(json(headMe).get("departments"), "code")).containsExactly(SEALED_CODE);

        Browser director = SessionTestSupport.signedIn(mockMvc, jsonMapper, DIRECTOR, SEED_PASSWORD);
        MvcResult directorMe = mockMvc.perform(
                        SessionTestSupport.as(director, MockMvcRequestBuilders.get("/api/v1/me")))
                .andReturn();
        assertThat(directorMe.getResponse().getStatus()).isEqualTo(200);
        assertThat(codes(json(directorMe).get("departments"), "code")).doesNotContain(SEALED_CODE);
        assertThat(directorMe.getResponse().getContentAsString()).doesNotContain(SEALED_CODE);
    }

    // ---- 404, never 403 ----

    @Test
    void outsidersGet404WhereARestrictedDepartmentGives403() throws Exception {
        String period = period(d0, 7);
        for (String outsider : List.of(DIRECTOR, ADMIN)) {
            assertThat(dashboard(outsider, SEALED_CODE, period).getResponse().getStatus())
                    .as("%s on the sealed department", outsider)
                    .isEqualTo(404);
        }
        // The contrast that makes the 404 meaningful: the Admin is told the restricted Microbiology exists (403).
        assertThat(dashboard(ADMIN, "micro", period).getResponse().getStatus())
                .as("the Admin on the restricted, unsealed department")
                .isEqualTo(403);
    }

    // ---- the filter switched off: the services' checks still hold ----

    /**
     * The real by-id reads (a result, a sample, a QC run) and the real results list, through their endpoints, with the
     * Hibernate department filter switched off in every transaction of the request (unit M3-U3, review 1, finding 4;
     * the test-only hook {@link FilterSwitchConfiguration}): the Director's and the Admin's reads of the sealed
     * department's records still answer exactly the unknown record's 404, and the list the unknown department's 404,
     * through the services' own checks alone. The controls: the hook really switches the filter off (with it, the
     * probe's unchecked list as the Director reads the sealed rows; without it, none), it fired in each of those
     * requests, and the department's lab head passes the access checks on the same ids with the hook on.
     */
    @Test
    void withTheFilterSwitchedOffTheServicesChecksStillAnswerNotFoundOrRefuse() throws Exception {
        UUID result = sealedResults.get(0);
        UUID sample = jdbc.sql("SELECT sample_id FROM result WHERE id = :id")
                .param("id", result)
                .query(UUID.class)
                .single();
        Map<String, UUID> records = new LinkedHashMap<>();
        records.put("/api/v1/results/%s", result);
        records.put("/api/v1/samples/%s", sample);
        records.put("/api/v1/qc/runs/%s", sealedRun);

        assertThat(switchedOff(() -> as(DIRECTOR, () -> probe.resultIdsOfDepartmentUnchecked(SEALED))))
                .as("the hook switches the filter off: the Director's unchecked list reads the sealed rows")
                .containsAll(sealedResults);
        assertThat(as(DIRECTOR, () -> probe.resultIdsOfDepartmentUnchecked(SEALED)))
                .as("without the hook the filter is on")
                .isEmpty();

        for (Map.Entry<String, UUID> record : records.entrySet()) {
            String pattern = record.getKey();
            for (String outsider : List.of(DIRECTOR, ADMIN)) {
                MvcResult unknown = switchedOff(() -> getAs(outsider, pattern.formatted(UUID.randomUUID())));
                int before = SwitchableBinder.SWITCHED_OFF.get();
                MvcResult answer = switchedOff(() -> getAs(outsider, pattern.formatted(record.getValue())));
                assertThat(SwitchableBinder.SWITCHED_OFF.get())
                        .as("%s %s: the filter was switched off in the request", outsider, pattern)
                        .isGreaterThan(before);
                assertSameAnswer(answer, unknown, "filter off, " + outsider + " " + pattern);
            }
            assertPassesTheAccessChecks(
                    switchedOff(() -> getAs(sealedHead, pattern.formatted(record.getValue()))),
                    "control, filter off: its lab head, " + pattern);
        }

        // The results list takes no dashboard period: its from and to are date-times with an offset, and a date
        // there is refused (400) before the department check is reached. The department alone, as
        // SamplesAndResultsIsolationIT asks it.
        for (String outsider : List.of(DIRECTOR, ADMIN)) {
            MvcResult unknown = switchedOff(() -> getAs(outsider, RESULTS + "?department=no-such-department"));
            assertThat(unknown.getResponse().getStatus())
                    .as(
                            "filter off, the results list, %s, an unknown code: %s",
                            outsider, unknown.getResponse().getContentAsString())
                    .isEqualTo(404);
            assertSameAnswer(
                    switchedOff(() -> getAs(outsider, RESULTS + "?department=" + SEALED_CODE)),
                    unknown,
                    "filter off, the results list, " + outsider);
        }
    }

    // ---- every endpoint that takes a department code (unit M3-U3, review 1, finding 5) ----

    /** One request that names a department code, asked as {@code user}. */
    private interface Ask {
        MvcResult ask(String user, String code) throws Exception;
    }

    /**
     * One department-code endpoint: who asks it as an outsider, the status an unknown code gets (404 for the reads;
     * by design 400 for the audit page's department filter and 403 for the creates, whose departments are checked
     * "may you create here", existing or not, erratum F5), and a control that the sealed code is really resolved.
     */
    private record Endpoint(String name, List<String> outsiders, int unknownStatus, Ask ask, String controlUser) {}

    /**
     * Every endpoint that takes a department code, listed from the controllers module folder by module folder
     * (accessioning, alerts, analytics, audit, config, exports, identity, imports, qc, results; the others take none): an
     * outsider's answer for the sealed code equals the answer for a code no department has, status and body
     * ({@code instance}, the request path, left out), and the unknown code gets the status stated for it. Reads are asked
     * by the Director and the Admin (both pass every read's permission gate); the operations list and the creates by
     * the Haem/Chem lab head, who passes their gates (the Director and the Admin do not). Where the answer is 400 or 403
     * for both by design, that equality is what is asserted. The control of every row: the sealed code really reaches
     * the endpoint's department check, because the department's own lab head (for the audit page, the Director with a
     * real code) gets an answer that differs from the unknown code's; a request malformed for every caller would give
     * equal answers there and fail.
     */
    @Test
    void everyDepartmentCodeEndpointAnswersOutsidersForItExactlyAsForAnUnknownCode() throws Exception {
        String period = period(d0, 7);
        List<String> readers = List.of(DIRECTOR, ADMIN);
        List<String> creator = List.of(HAEM_CHEM_HEAD);
        List<Endpoint> endpoints = new ArrayList<>();
        endpoints.add(new Endpoint(
                "dashboard",
                readers,
                404,
                (user, code) -> getAs(user, "/api/v1/departments/" + code + "/dashboard?" + period),
                sealedHead));
        endpoints.add(new Endpoint(
                "metric API",
                readers,
                404,
                (user, code) -> getAs(user, METRICS + "results.volume?department=" + code + "&" + period),
                sealedHead));
        for (String amr : List.of(
                "amr.cultures",
                "amr.positivity",
                "amr.contamination",
                "amr.priority_resistance",
                "amr.top_organisms",
                "amr.organisms",
                "amr.antibiogram")) {
            endpoints.add(new Endpoint(
                    amr,
                    readers,
                    404,
                    (user, code) -> getAs(user, METRICS + amr + "?department=" + code + "&" + period),
                    sealedHead));
        }
        endpoints.add(new Endpoint(
                "tests",
                readers,
                404,
                (user, code) -> getAs(user, "/api/v1/departments/" + code + "/tests"),
                sealedHead));
        endpoints.add(new Endpoint(
                "form schema",
                readers,
                404,
                (user, code) -> getAs(user, "/api/v1/departments/" + code + "/form-schema?test=" + test),
                sealedHead));
        for (String format : List.of("csv", "xlsx", "pdf")) {
            endpoints.add(new Endpoint(
                    "export " + format,
                    readers,
                    404,
                    (user, code) -> getAs(user, EXPORTS + format + "?department=" + code + "&" + period),
                    sealedHead));
        }
        endpoints.add(new Endpoint(
                "results list",
                readers,
                404,
                // No period: the results list's from and to are date-times with an offset, not the dashboards' dates.
                (user, code) -> getAs(user, RESULTS + "?department=" + code),
                sealedHead));
        endpoints.add(new Endpoint(
                "QC runs list",
                readers,
                404,
                (user, code) -> getAs(user, "/api/v1/qc/runs?department=" + code),
                sealedHead));
        endpoints.add(new Endpoint(
                "QC lots list",
                readers,
                404,
                (user, code) -> getAs(user, "/api/v1/qc/lots?department=" + code + "&test=" + test),
                sealedHead));
        endpoints.add(new Endpoint(
                "operations list",
                creator,
                404,
                (user, code) -> getAs(user, OPERATIONS + "?department=" + code),
                sealedHead));
        endpoints.add(new Endpoint(
                "audit page (400 by design)",
                readers,
                400,
                (user, code) -> getAs(user, "/api/v1/audit-events?department=" + code),
                null));
        endpoints.add(new Endpoint(
                "issue an operation key (403 by design, F5)",
                creator,
                403,
                (user, code) -> issueAndSettle(user, "sample", code),
                sealedHead));
        endpoints.add(new Endpoint(
                "register a sample (403 by design, F5)",
                creator,
                403,
                (user, code) -> postAs(user, SAMPLES, sampleBody(code)),
                sealedHead));
        endpoints.add(new Endpoint(
                "enter a result (403 by design)",
                creator,
                403,
                (user, code) -> postAs(user, RESULTS, resultBody(code, randomAccession(), test, 1, Map.of())),
                sealedHead));
        endpoints.add(new Endpoint(
                "create a QC run (403 by design)",
                creator,
                403,
                (user, code) -> postAs(user, "/api/v1/qc/runs", qcRunBody(code)),
                sealedHead));
        // Unit S5-U4a (Errata 3 to section 5a, the sealed-sweep rule; register item 137): the upload, asked by the
        // readers and by Haem/Chem's Data entry login, which holds IMPORT_LOAD there. Its lab head's control passes the
        // department checks and the gate (ci) and meets the test lookup: no profile names the department.
        endpoints.add(new Endpoint(
                "upload a file",
                List.of(DIRECTOR, ADMIN, HAEM_CHEM_ENTRY),
                404,
                (user, code) -> mockMvc.perform(post("/api/v1/imports")
                                .param("department", code)
                                .param("test", "glucose")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(user))
                                .contentType("text/csv")
                                .content("accession_no\r\n".getBytes(StandardCharsets.US_ASCII)))
                        .andReturn(),
                sealedHead));
        // S5.10d (E138): the list of a department's loads, asked by the same callers.
        endpoints.add(new Endpoint(
                "list the loads",
                List.of(DIRECTOR, ADMIN, HAEM_CHEM_ENTRY),
                404,
                (user, code) -> getAs(user, "/api/v1/imports?department=" + code),
                sealedHead));

        for (Endpoint endpoint : endpoints) {
            for (String outsider : endpoint.outsiders()) {
                MvcResult unknown = endpoint.ask().ask(outsider, "no-such-department");
                MvcResult sealed = endpoint.ask().ask(outsider, SEALED_CODE);
                assertThat(unknown.getResponse().getStatus())
                        .as(
                                "%s, %s, an unknown code: %s",
                                endpoint.name(), outsider, unknown.getResponse().getContentAsString())
                        .isEqualTo(endpoint.unknownStatus());
                assertThat(answer(sealed))
                        .as("%s, %s: the sealed code is answered as an unknown one", endpoint.name(), outsider)
                        .isEqualTo(answer(unknown));
                assertThat(sealed.getResponse().getContentAsString())
                        .as("%s, %s: the body never names it", endpoint.name(), outsider)
                        .doesNotContain(SEALED_CODE);
            }
            MvcResult unknownForControl = endpoint.controlUser() == null
                    ? endpoint.ask().ask(DIRECTOR, "no-such-department")
                    : endpoint.ask().ask(endpoint.controlUser(), "no-such-department");
            MvcResult control = endpoint.controlUser() == null
                    ? endpoint.ask().ask(DIRECTOR, "haem-chem")
                    : endpoint.ask().ask(endpoint.controlUser(), SEALED_CODE);
            assertThat(answer(control))
                    .as(
                            "%s, control: the code reaches the department check (%s)",
                            endpoint.name(), control.getResponse().getStatus())
                    .isNotEqualTo(answer(unknownForControl));
        }
    }

    /** {@code POST /api/v1/operations} as {@code user}; a key it issues is settled at once. */
    private MvcResult issueAndSettle(String user, String kind, String code) throws Exception {
        String token = tokenFor(user);
        MvcResult issued = issueWithToken(token, kind, code);
        if (issued.getResponse().getStatus() == 201) {
            settle(token, json(issued).get("key").asString());
        }
        return issued;
    }

    /** A QC run body of the sealed department's test and lot, for the department {@code code}. */
    private Map<String, Object> qcRunBody(String code) {
        Map<String, Object> reading = new LinkedHashMap<>();
        reading.put("lotId", sealedLot.toString());
        reading.put("value", 5.2);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("department", code);
        body.put("testCode", test);
        body.put("runAt", at(d0.plusDays(3), 8).toString());
        body.put("readings", List.of(reading));
        return body;
    }

    /** Status, content type and body of an answer; a JSON body without {@code instance} (the request path). */
    private String answer(MvcResult result) throws Exception {
        String type = String.valueOf(result.getResponse().getContentType());
        String body;
        if (type.contains("json")) {
            JsonNode node = json(result);
            if (node instanceof tools.jackson.databind.node.ObjectNode object) {
                object.remove("instance");
            }
            body = node.toString();
        } else {
            body = result.getResponse().getContentAsString();
        }
        return result.getResponse().getStatus() + " | " + type + " | " + body;
    }

    /** {@code work} with the department filter switched off in every transaction begun on this thread meanwhile. */
    private static <T> T switchedOff(Callable<T> work) throws Exception {
        SwitchableBinder.OFF.set(true);
        try {
            return work.call();
        } finally {
            SwitchableBinder.OFF.set(false);
        }
    }

    /**
     * The test-only hook of the filter-off case (unit M3-U3, review 1, finding 4): the department filter's binder bean
     * is replaced by {@link SwitchableBinder}, which binds exactly as the binder does and then, only while
     * {@link SwitchableBinder#OFF} is set on the thread, switches the filter off for the transaction. MockMvc handles a
     * request on the test's thread, so a request made inside {@link #switchedOff} runs every transaction (the real
     * service's included) with the filter off, and nothing else does. Nested here, so only this class's context has it.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class FilterSwitchConfiguration {

        @Bean
        static BeanPostProcessor departmentFilterSwitch(ObjectProvider<EntityManagerFactory> factories) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    return bean instanceof DepartmentFilterBinder && !(bean instanceof SwitchableBinder)
                            ? new SwitchableBinder(factories)
                            : bean;
                }
            };
        }
    }

    /** The binder, plus the switch: after binding, the filter is disabled while {@link #OFF} is set on the thread. */
    static final class SwitchableBinder extends DepartmentFilterBinder {

        static final ThreadLocal<Boolean> OFF = ThreadLocal.withInitial(() -> false);

        /** How many transactions had the filter switched off (the hook's own evidence that it fired). */
        static final AtomicInteger SWITCHED_OFF = new AtomicInteger();

        private final ObjectProvider<EntityManagerFactory> factories;

        SwitchableBinder(ObjectProvider<EntityManagerFactory> factories) {
            super(factories);
            this.factories = factories;
        }

        @Override
        public void afterBegin(TransactionExecution transaction, @Nullable Throwable beginFailure) {
            super.afterBegin(transaction, beginFailure);
            if (beginFailure != null || !OFF.get()) {
                return;
            }
            EntityManagerFactory factory = factories.getIfUnique();
            if (factory != null
                    && TransactionSynchronizationManager.getResource(factory) instanceof EntityManagerHolder holder) {
                holder.getEntityManager().unwrap(Session.class).disableFilter(DepartmentFilter.NAME);
                SWITCHED_OFF.incrementAndGet();
            }
        }
    }

    // ---- the export (erratum F1: the export's sealed rule is M3.6's) ----

    /**
     * Every export format answers the outsiders (the Director, the Admin) with the very 404 of a department code that
     * does not exist, never a 403 that would confirm it, and audits nothing. The contrasts that keep the 404 narrow:
     * the Admin on the restricted Microbiology and a lab head on another department keep their 403. Positive control:
     * the department's own lab head exports it.
     */
    @Test
    void everyExportFormatAnswersOutsidersTheSame404AsAnUnknownDepartment() throws Exception {
        String period = period(d0, 7);
        long audits = exportAudits();
        for (String outsider : List.of(DIRECTOR, ADMIN)) {
            for (String format : List.of("csv", "xlsx", "pdf")) {
                MvcResult sealed = getAs(outsider, EXPORTS + format + "?department=" + SEALED_CODE + "&" + period);
                MvcResult unknown = getAs(outsider, EXPORTS + format + "?department=no-such-department&" + period);
                assertThat(unknown.getResponse().getStatus())
                        .as("%s, %s: an unknown code", outsider, format)
                        .isEqualTo(404);
                assertThat(sealed.getResponse().getStatus())
                        .as("%s, %s: %s", outsider, format, sealed.getResponse().getContentAsString())
                        .isEqualTo(404);
                assertThat(withoutInstance(sealed))
                        .as("%s, %s: the body of an unknown department", outsider, format)
                        .isEqualTo(withoutInstance(unknown));
                assertThat(sealed.getResponse().getContentAsString()).doesNotContain(SEALED_CODE);
            }
        }
        assertThat(exportAudits()).as("no refusal is audited").isEqualTo(audits);

        assertThat(getAs(ADMIN, EXPORTS + "csv?department=micro&" + period)
                        .getResponse()
                        .getStatus())
                .as("the Admin on the restricted, unsealed department")
                .isEqualTo(403);
        assertThat(getAs(sealedHead, EXPORTS + "csv?department=haem-chem&" + period)
                        .getResponse()
                        .getStatus())
                .as("a lab head on another, unsealed department")
                .isEqualTo(403);
        assertThat(getAs(sealedHead, EXPORTS + "csv?department=" + SEALED_CODE + "&" + period)
                        .getResponse()
                        .getStatus())
                .as("positive control")
                .isEqualTo(200);
    }

    // ---- by-id reads and a QC write: the unknown record's answer (unit M3-U2's rule) ----

    /**
     * The by-id reads (a sample by id and by accession number, a result, a QC run, a Levey-Jennings lot) answer the
     * Director and the Admin exactly the unknown record's 404 for the sealed department's records: same status, content
     * type and body. Positive control: the department's lab head passes the access checks on the same ids (200, or for
     * a QC read the 503 "being prepared", answered only after them).
     */
    @Test
    void outsidersReadingItsRecordsByIdGetTheUnknownRecordsAnswer() throws Exception {
        UUID result = sealedResults.get(0);
        UUID sample = jdbc.sql("SELECT sample_id FROM result WHERE id = :id")
                .param("id", result)
                .query(UUID.class)
                .single();
        String accession = jdbc.sql("SELECT accession_no FROM sample WHERE id = :id")
                .param("id", sample)
                .query(String.class)
                .single();
        Map<String, UUID> records = new java.util.LinkedHashMap<>();
        records.put("/api/v1/samples/%s", sample);
        records.put("/api/v1/results/%s", result);
        records.put("/api/v1/qc/runs/%s", sealedRun);
        records.put("/api/v1/qc/levey-jennings?lot=%s", sealedLot);
        for (Map.Entry<String, UUID> record : records.entrySet()) {
            String pattern = record.getKey();
            for (String outsider : List.of(DIRECTOR, ADMIN)) {
                MvcResult unknown = getAs(outsider, pattern.formatted(UUID.randomUUID()));
                assertThat(unknown.getResponse().getStatus())
                        .as("%s %s: an unknown id", outsider, pattern)
                        .isEqualTo(404);
                assertSameAnswer(
                        getAs(outsider, pattern.formatted(record.getValue())), unknown, outsider + " " + pattern);
            }
            assertPassesTheAccessChecks(
                    getAs(sealedHead, pattern.formatted(record.getValue())), "control: its lab head, " + pattern);
        }
        for (String outsider : List.of(DIRECTOR, ADMIN)) {
            MvcResult unknown = lookup(outsider, "NPHRL-991231-9999");
            assertThat(unknown.getResponse().getStatus())
                    .as("an unknown number")
                    .isEqualTo(404);
            assertSameAnswer(lookup(outsider, accession), unknown, outsider + ": its accession number");
        }
        assertThat(lookup(sealedHead, accession).getResponse().getStatus())
                .as("control: its lab head looks the number up")
                .isEqualTo(200);
    }

    /**
     * The read audit (stage 4, unit M4-C1b) against the sealed tier: the Director's and the Admin's by-id reads of the
     * sealed department's sample and result answer 404 and write no read row ({@code SAMPLE_VIEWED},
     * {@code RESULT_VIEWED}), and their lookup of its accession number writes only the lookup's refusal row, which
     * names no record and no department. So nothing the audit log keeps for them names the sealed department, its
     * records or the number. Positive control: its lab head's reads of the same ids write a {@code SAMPLE_VIEWED} and a
     * {@code RESULT_VIEWED} row with the sealed department.
     */
    @Test
    void outsidersReadingItsRecordsByIdLeaveNoAuditRowThatNamesThem() throws Exception {
        UUID result = sealedResults.get(1);
        UUID sample = jdbc.sql("SELECT sample_id FROM result WHERE id = :id")
                .param("id", result)
                .query(UUID.class)
                .single();
        String accession = jdbc.sql("SELECT accession_no FROM sample WHERE id = :id")
                .param("id", sample)
                .query(String.class)
                .single();
        for (String outsider : List.of(DIRECTOR, ADMIN)) {
            long lookupsBefore = lookupRefusals(outsider);

            assertThat(getAs(outsider, "/api/v1/samples/" + sample)
                            .getResponse()
                            .getStatus())
                    .as("%s reads the sample by id", outsider)
                    .isEqualTo(404);
            assertThat(getAs(outsider, "/api/v1/results/" + result)
                            .getResponse()
                            .getStatus())
                    .as("%s reads the result by id", outsider)
                    .isEqualTo(404);
            assertThat(lookup(outsider, accession).getResponse().getStatus())
                    .as("%s looks the number up", outsider)
                    .isEqualTo(404);

            assertThat(jdbc.sql("""
                            SELECT count(*) FROM audit_event
                             WHERE actor_id = :actor
                               AND (department_id = :sealed OR entity_id IN (:sample, :result)
                                    OR strpos(diff::text, :accession) > 0)
                            """)
                            .param("actor", userId(outsider))
                            .param("sealed", SEALED)
                            .param("sample", sample)
                            .param("result", result)
                            .param("accession", accession)
                            .query(Long.class)
                            .single())
                    .as("%s: no audit row names the sealed department, its records or the number", outsider)
                    .isZero();
            assertThat(lookupRefusals(outsider) - lookupsBefore)
                    .as("%s: the lookup's one refusal row (no record, no department)", outsider)
                    .isOne();
        }

        assertThat(getAs(sealedHead, "/api/v1/samples/" + sample).getResponse().getStatus())
                .isEqualTo(200);
        assertThat(getAs(sealedHead, "/api/v1/results/" + result).getResponse().getStatus())
                .isEqualTo(200);
        assertThat(jdbc.sql("""
                        SELECT action || '|' || entity_id FROM audit_event
                         WHERE actor_id = :actor AND department_id = :sealed AND entity_id IN (:sample, :result)
                         ORDER BY action
                        """)
                        .param("actor", userId(sealedHead))
                        .param("sealed", SEALED)
                        .param("sample", sample)
                        .param("result", result)
                        .query(String.class)
                        .list())
                .as("positive control: its lab head's reads are recorded with the sealed department")
                .containsExactly("RESULT_VIEWED|" + result, "SAMPLE_VIEWED|" + sample);
    }

    /**
     * The caller's lookup refusals: {@code SAMPLE_LOOKED_UP} rows with no record, no department and
     * {@code found: false}.
     */
    private long lookupRefusals(String username) {
        return jdbc.sql("""
                        SELECT count(*) FROM audit_event
                         WHERE actor_id = :actor AND action = 'SAMPLE_LOOKED_UP' AND entity_id IS NULL
                           AND department_id IS NULL AND diff = '{"found": false}'::jsonb
                        """).param("actor", userId(username)).query(Long.class).single();
    }

    /**
     * A Director who may also write QC in Haem/Chem (Lab head there) passes the QC write's coarse gate, but his
     * all-departments grant gives nothing in the sealed department: adding a reading to its run answers the unknown
     * run's 404, the same body, and writes nothing.
     */
    @Test
    void aDirectorWhoMayWriteQcElsewhereGetsTheUnknownRunsAnswerOnItsRun() throws Exception {
        String both = directorAndLabHeadIn(HAEM_CHEM, "director.haem.head.");
        long readings = sealedReadings();
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("lotId", sealedLot.toString());
        body.put("value", 5.2);

        MvcResult unknown = withHaemKey(both, "/api/v1/qc/runs/" + UUID.randomUUID() + "/readings", body);
        assertThat(unknown.getResponse().getStatus())
                .as("an unknown run: %s", unknown.getResponse().getContentAsString())
                .isEqualTo(404);
        assertSameAnswer(
                withHaemKey(both, "/api/v1/qc/runs/" + sealedRun + "/readings", body), unknown, "the sealed run");
        assertThat(sealedReadings()).as("nothing written").isEqualTo(readings);
    }

    private MvcResult withHaemKey(String username, String path, Object body) throws Exception {
        String token = tokenFor(username);
        String key = issueKeyWithToken(token, "qc_run", "haem-chem");
        try {
            return postWithTokenAndKey(token, path, body, key);
        } finally {
            settle(token, key);
        }
    }

    private long sealedReadings() {
        return jdbc.sql("SELECT count(*) FROM qc_measurement WHERE department_id = :department")
                .param("department", SEALED)
                .query(Long.class)
                .single();
    }

    private MvcResult lookup(String username, String accessionNo) throws Exception {
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                                "/api/v1/samples/lookup")
                        .header(org.springframework.http.HttpHeaders.AUTHORIZATION, "Bearer " + tokenFor(username))
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(jsonMapper.writeValueAsString(Map.of("accessionNo", accessionNo))))
                .andReturn();
    }

    private static void assertSameAnswer(MvcResult actual, MvcResult unknown, String what) throws Exception {
        assertThat(actual.getResponse().getStatus())
                .as("%s: status (%s)", what, actual.getResponse().getContentAsString())
                .isEqualTo(404);
        assertThat(actual.getResponse().getContentType())
                .as("%s: content type", what)
                .isEqualTo(unknown.getResponse().getContentType());
        assertThat(actual.getResponse().getContentAsString())
                .as("%s: body", what)
                .isEqualTo(unknown.getResponse().getContentAsString());
    }

    /** 200, or for a QC read the 503 "being prepared", which is answered only after the access checks. */
    private void assertPassesTheAccessChecks(MvcResult result, String what) throws Exception {
        int status = result.getResponse().getStatus();
        if (status == 503) {
            assertThat(json(result).get("title").asString())
                    .as(what)
                    .isEqualTo(gy.gov.moh.nphrl.labplatform.qc.QcPreparingException.TITLE);
            return;
        }
        assertThat(status)
                .as("%s: %s", what, result.getResponse().getContentAsString())
                .isEqualTo(200);
    }

    /** {@code EXPORT_CREATED} rows in the audit log (every department). */
    private long exportAudits() {
        return jdbc.sql("SELECT count(*) FROM audit_event WHERE action = 'EXPORT_CREATED'")
                .query(Long.class)
                .single();
    }

    // ---- the metric cache: no entry shared between callers of different tiers ----

    /**
     * The metric cache keys an entry by the caller's visible departments, so a caller who also sees the sealed
     * department (a Director who is its lab head) and the Director alone never share an entry, even for the same
     * metric of the same unsealed department; and a department the caller cannot see is refused before the cache or the
     * loader is touched. Positive controls: the same caller is served its stored entry, and its lab head reads the
     * sealed department through the cache.
     */
    @Test
    void theMetricCacheNeverSharesAnEntryBetweenCallersOfDifferentTiers() {
        String both = directorAndLabHeadIn(SEALED, "director.sealed.head.");
        String parameters = "tier-probe-" + UUID.randomUUID();
        Set<UUID> haem = Set.of(HAEM_CHEM);
        java.util.concurrent.atomic.AtomicInteger loads = new java.util.concurrent.atomic.AtomicInteger();

        assertThat(as(both, () -> metricCache.get("results.volume", parameters, haem, () -> "stored for both")))
                .isEqualTo("stored for both");
        assertThat(as(both, () -> metricCache.get("results.volume", parameters, haem, () -> "loaded again")))
                .as("positive control: the same tier is served the stored entry")
                .isEqualTo("stored for both");
        assertThat(as(DIRECTOR, () -> metricCache.get("results.volume", parameters, haem, () -> "the Director's")))
                .as("another tier never gets that entry")
                .isEqualTo("the Director's");

        assertThatThrownBy(() -> as(
                        DIRECTOR,
                        () -> metricCache.get("results.volume", parameters, Set.of(SEALED), () -> {
                            loads.incrementAndGet();
                            return "never";
                        })))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(loads).as("refused before the loader").hasValue(0);
        // The same refusal for a metric the cache never stores, where no rollup version is read first: the cache's own
        // check alone (for the cached metric above, RollupService.versions refuses too, a second protection).
        assertThatThrownBy(() -> as(
                        DIRECTOR,
                        () -> metricCache.get("qc.status", parameters, Set.of(SEALED), () -> {
                            loads.incrementAndGet();
                            return "never";
                        })))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(loads).as("refused before the loader, uncached metric").hasValue(0);
        assertThat(as(sealedHead, () -> metricCache.get("results.volume", parameters, Set.of(SEALED), () -> "head")))
                .as("positive control: the department grant passes the cache's check")
                .isEqualTo("head");
    }

    // ---- M3.7: the hub and /departments, checked ----

    /**
     * The hub: a Director who is also the sealed department's lab head still gets no panel for it (his Director grant
     * does not cover it and his lab head grant holds no {@code HUB_READ}), while that grant reads its dashboard; the lab
     * head alone gets 403 from the hub. Positive control: the same hub answer holds Haem/Chem's panel.
     */
    @Test
    void theHubHasNoPanelForItEvenForADirectorWhoIsAlsoItsLabHead() throws Exception {
        String both = directorAndLabHeadIn(SEALED, "director.sealed.hub.");
        String period = period(d0, 7);

        JsonNode hub = json(getAs(both, HubIT.HUB + "?" + period));
        assertThat(codes(hub.get("departments"), "department"))
                .contains("haem-chem")
                .doesNotContain(SEALED_CODE);
        assertThat(hub.toString()).doesNotContain(SEALED_CODE);
        assertThat(dashboard(both, SEALED_CODE, period).getResponse().getStatus())
                .as("the lab head grant reads its dashboard")
                .isEqualTo(200);
        assertThat(getAs(sealedHead, HubIT.HUB + "?" + period).getResponse().getStatus())
                .isEqualTo(403);
    }

    /**
     * {@code GET /api/v1/departments} never lists it to the Director or the Admin, and its tests answer them the 404 of
     * an unknown code, byte for byte; its lab head's list holds it (the positive control), and the Director's list
     * holds every unsealed department.
     */
    @Test
    void theDepartmentListNeverNamesItToOutsiders() throws Exception {
        for (String outsider : List.of(DIRECTOR, ADMIN)) {
            JsonNode listed = json(getAs(outsider, "/api/v1/departments"));
            assertThat(codes(listed, "code")).as(outsider).contains("haem-chem").doesNotContain(SEALED_CODE);
            MvcResult tests = getAs(outsider, "/api/v1/departments/" + SEALED_CODE + "/tests");
            MvcResult unknown = getAs(outsider, "/api/v1/departments/no-such-department/tests");
            assertThat(tests.getResponse().getStatus()).as(outsider).isEqualTo(404);
            assertThat(withoutInstance(tests)).as(outsider).isEqualTo(withoutInstance(unknown));
        }
        assertThat(codes(json(getAs(DIRECTOR, "/api/v1/departments")), "code"))
                .containsExactlyInAnyOrderElementsOf(jdbc.sql("SELECT code FROM department WHERE NOT sealed")
                        .query(String.class)
                        .list());
        assertThat(codes(json(getAs(sealedHead, "/api/v1/departments")), "code"))
                .containsExactly(SEALED_CODE);
    }

    /** A login holding the Director's all-departments grant and a Lab head grant in {@code department}. */
    private String directorAndLabHeadIn(UUID department, String prefix) {
        String both = testUser(prefix, Map.of(department, List.of("LAB_HEAD")));
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, CAST(NULL AS uuid), r.id, r.all_departments FROM role r
                         WHERE r.code = 'DIRECTOR'
                        """).param("id", UUID.randomUUID()).param("user", userId(both)).update();
        identityLookup.evictAll();
        return both;
    }

    /**
     * The department codes of a list answer: {@code /me} names them {@code code}, the hub's panels {@code department}.
     */
    private static List<String> codes(JsonNode departments, String field) {
        assertThat(departments).as("the list").isNotNull();
        List<String> codes = new ArrayList<>();
        departments.forEach(department -> codes.add(department.get(field).asString()));
        return codes;
    }
}

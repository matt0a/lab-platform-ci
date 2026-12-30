package gy.gov.moh.nphrl.labplatform.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import gy.gov.moh.nphrl.labplatform.SqlFixtures;
import gy.gov.moh.nphrl.labplatform.TestcontainersConfiguration;
import gy.gov.moh.nphrl.labplatform.config.SeededDepartments;
import gy.gov.moh.nphrl.labplatform.identity.internal.AccessContextBuilder;
import gy.gov.moh.nphrl.labplatform.identity.internal.NoServletSessionExtension;
import gy.gov.moh.nphrl.labplatform.identity.internal.NoServletSessionMockMvc;
import gy.gov.moh.nphrl.labplatform.shared.AuditedEntityType;
import gy.gov.moh.nphrl.labplatform.shared.AuditedPage;
import gy.gov.moh.nphrl.labplatform.shared.AuditedRecord;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import gy.gov.moh.nphrl.labplatform.testsupport.AuditInsertFailure;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springdoc.core.converters.ConverterUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@link ReadAudit#detail} and {@link ReadAudit#list} and the {@link Audited} answer in the application (main-application
 * plan, section 5d, part (c); step M4.5a), on PostgreSQL 17, with test-only controllers nested in this test's
 * configuration (never in the main output). Each case signs in a user of its own, so its rows are found by their actor.
 *
 * <ul>
 *   <li>Called directly (a request bound, a user scope open): the row names the body's own id and the directory's id for
 *       the body's department code, and the wrapper holds the same instance; a list's row counts the page's items; the
 *       refusals (no id, a type that is not the kind's, an unknown department code, a page item of another type or
 *       department, a parent where none is expected; with a test-only expectation, a missing or wrong parent) write
 *       nothing.
 *   <li>Over HTTP (MockMvc, a mock token): a failed audit insert answers the fixed 503 problem with no identifier in the
 *       raw body; a handler that audits only on a flag writes no body without it; an {@link ErrorResponseException} thrown
 *       inside the recording core (a test listener standing in for M3's 401 {@code session-ended}) reaches the client
 *       unchanged; an {@code Audited} kept from one request and returned on a second answers an error with no identifier.
 *   <li>The API description of a handler declared {@code Audited<T>} (and {@code ResponseEntity<Audited<T>>}) is byte for
 *       byte that of the same handler declared {@code T} (springdoc, through {@code identity.internal.AuditedOpenApi}).
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, ReadAuditWrapIT.Endpoints.class, NoServletSessionMockMvc.class})
// Main-application plan M3.11: no servlet session in any run of this class.
@ExtendWith(NoServletSessionExtension.class)
class ReadAuditWrapIT {

    private static final String BASE = "/api/v1/test-only/read-audit";
    private static final UUID SEROLOGY = SeededDepartments.SEROLOGY_ID;

    /** A marker in the answer's components, which no refusal may repeat (no patient identifier). */
    static final String MARKER = "MARKER-7F3K9Q";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Autowired
    private ReadAudit readAudit;

    @Autowired
    private JdbcClient jdbc;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private AccessContextBuilder accessContexts;

    private UUID reader;

    // ==== Test-only answers ====

    /** A sample-like answer that states its audit facts. */
    record PlantedRecord(UUID id, String department, String marker) implements AuditedRecord {
        @Override
        public UUID auditedEntityId() {
            return id;
        }

        @Override
        public AuditedEntityType auditedEntityType() {
            return AuditedEntityType.SAMPLE;
        }

        @Override
        public String auditedDepartmentCode() {
            return department;
        }

        @Override
        public String toString() {
            return "PlantedRecord[id=" + id + "]";
        }
    }

    /** A result-like item. */
    record PlantedResult(UUID id, String department) implements AuditedRecord {
        @Override
        public UUID auditedEntityId() {
            return id;
        }

        @Override
        public AuditedEntityType auditedEntityType() {
            return AuditedEntityType.RESULT;
        }

        @Override
        public String auditedDepartmentCode() {
            return department;
        }
    }

    /** A page of items, with an optional parent (no kind of today has one). */
    record PlantedPage(List<AuditedRecord> items, UUID parentId, AuditedEntityType parentType)
            implements AuditedPage<AuditedRecord> {
        @Override
        public List<AuditedRecord> auditedItems() {
            return items;
        }

        @Override
        public UUID auditedParentId() {
            return parentId;
        }

        @Override
        public AuditedEntityType auditedParentType() {
            return parentType;
        }
    }

    /** Not found by component scanning (nested in a test); registered only in this test's context. */
    @TestConfiguration(proxyBeanMethods = false)
    @Import(Endpoints.ReadAuditTestController.class)
    static class Endpoints {

        /** When true, the recording core's transaction meets a 401 (a stand-in for M3's commit guard). */
        static final AtomicBoolean SESSION_ENDED = new AtomicBoolean();

        /** An {@code Audited} kept from one request (the fault the request tie closes). */
        static final AtomicReference<Audited<PlantedRecord>> KEPT = new AtomicReference<>();

        @Bean
        SessionEndedStandIn sessionEndedStandIn() {
            return new SessionEndedStandIn();
        }

        static PlantedRecord planted() {
            return new PlantedRecord(UuidV7.next(), "serology", MARKER);
        }

        @RestController
        @RequestMapping(BASE)
        static class ReadAuditTestController {

            private final ReadAudit readAudit;

            ReadAuditTestController(ReadAudit readAudit) {
                this.readAudit = readAudit;
            }

            @GetMapping("/bare")
            PlantedRecord bare() {
                return planted();
            }

            @GetMapping("/audited")
            Audited<PlantedRecord> audited() {
                return readAudit.detail(ReadKind.SAMPLE_VIEWED, planted());
            }

            @GetMapping("/bare-entity")
            ResponseEntity<PlantedRecord> bareEntity() {
                return ResponseEntity.ok(planted());
            }

            @GetMapping("/audited-entity")
            ResponseEntity<Audited<PlantedRecord>> auditedEntity() {
                return ResponseEntity.ok(readAudit.detail(ReadKind.SAMPLE_VIEWED, planted()));
            }

            /** Audits only when asked; otherwise it can only answer null (no body), never the record. */
            @GetMapping("/conditional")
            Audited<PlantedRecord> conditional(@RequestParam boolean audit) {
                return audit ? readAudit.detail(ReadKind.SAMPLE_VIEWED, planted()) : null;
            }

            @GetMapping("/session-ended")
            Audited<PlantedRecord> sessionEnded() {
                SESSION_ENDED.set(true);
                try {
                    return readAudit.detail(ReadKind.SAMPLE_VIEWED, planted());
                } finally {
                    SESSION_ENDED.set(false);
                }
            }

            @GetMapping("/keep")
            Audited<PlantedRecord> keep() {
                Audited<PlantedRecord> audited = readAudit.detail(ReadKind.SAMPLE_VIEWED, planted());
                KEPT.set(audited);
                return audited;
            }

            @GetMapping("/replay")
            Audited<PlantedRecord> replay() {
                return KEPT.get();
            }
        }
    }

    /** Throws M3's kind of refusal inside the recording core's transaction, when asked. */
    static class SessionEndedStandIn {

        @EventListener
        void on(ReadAudited event) {
            if (Endpoints.SESSION_ENDED.get()) {
                ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "Signed out.");
                problem.setType(URI.create("/problems/session-ended"));
                throw new ErrorResponseException(HttpStatus.UNAUTHORIZED, problem, null);
            }
        }
    }

    @BeforeEach
    void signIn() {
        reader = new SqlFixtures(jdbc)
                .user("wrap.u"
                        + Long.toHexString(ThreadLocalRandom.current().nextLong() & Long.MAX_VALUE)
                                .toLowerCase(Locale.ROOT));
        Endpoints.KEPT.set(null);
    }

    @AfterEach
    void signOut() {
        RequestContextHolder.resetRequestAttributes();
        assertThat(AccessContextHolder.current()).isEmpty();
        assertThat(AuditInsertFailure.isInstalled(jdbc)).isFalse();
    }

    // ==== detail and list, called directly ====

    @Test
    void detailRecordsTheBodysOwnIdAndDepartmentAndWrapsThatSameInstance() {
        PlantedRecord body = Endpoints.planted();

        Audited<PlantedRecord> audited = inRequest(() -> {
            Audited<PlantedRecord> wrapped = readAudit.detail(ReadKind.SAMPLE_VIEWED, body);
            assertThat(wrapped.body()).isSameAs(body);
            return wrapped;
        });

        assertThat(audited).isNotNull();
        List<Row> rows = rowsOf(reader);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).action()).isEqualTo("SAMPLE_VIEWED");
        assertThat(rows.get(0).entityType()).isEqualTo("SAMPLE");
        assertThat(rows.get(0).entityId()).isEqualTo(body.id());
        assertThat(rows.get(0).departmentId())
                .as("the directory's id for the body's code")
                .isEqualTo(SEROLOGY);
        assertThat(JSON.readTree(rows.get(0).diff())).isEqualTo(JSON.readTree("{\"count\": 1}"));
    }

    @Test
    void aFoundLookupIsRecordedAsFound() {
        PlantedRecord body = Endpoints.planted();

        inRequest(() -> readAudit.detail(ReadKind.SAMPLE_LOOKED_UP, body));

        List<Row> rows = rowsOf(reader);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).action()).isEqualTo("SAMPLE_LOOKED_UP");
        assertThat(rows.get(0).entityId()).isEqualTo(body.id());
        assertThat(rows.get(0).departmentId()).isEqualTo(SEROLOGY);
        assertThat(JSON.readTree(rows.get(0).diff())).isEqualTo(JSON.readTree("{\"found\": true}"));
    }

    @Test
    void listRecordsTheNumberOfItemsServedAndTheFilters() {
        PlantedPage page = page(result("serology"), result("serology"), result("serology"));
        ReadFilters filters = new ReadFilters("dengue_ns1", "ENTERED", LocalDate.of(2026, 12, 1), null);

        Audited<PlantedPage> audited = inRequest(() -> {
            Audited<PlantedPage> wrapped =
                    readAudit.list(ReadKind.RESULTS_LISTED, "serology", filters, ReadPage.BEFORE, page);
            assertThat(wrapped.body()).isSameAs(page);
            return wrapped;
        });
        inRequest(() -> readAudit.list(ReadKind.RESULTS_LISTED, "serology", ReadFilters.NONE, ReadPage.FIRST, page()));

        assertThat(audited).isNotNull();
        List<Row> rows = rowsOf(reader);
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).action()).isEqualTo("RESULTS_LISTED");
        assertThat(rows.get(0).entityId()).isNull();
        assertThat(rows.get(0).departmentId()).isEqualTo(SEROLOGY);
        JsonNode diff = JSON.readTree(rows.get(0).diff());
        assertThat(diff.get("count").asInt()).isEqualTo(3);
        assertThat(diff.get("test").asString()).isEqualTo("dengue_ns1");
        assertThat(diff.get("status").asString()).isEqualTo("ENTERED");
        assertThat(diff.get("firstDay").asString()).isEqualTo("2026-12-01");
        assertThat(diff.get("lastDay").isNull()).isTrue();
        assertThat(JSON.readTree(rows.get(1).diff()).get("count").asInt())
                .as("an empty page")
                .isZero();
    }

    @Test
    void detailRefusesABodyWithoutAnIdOrOfAnotherKindAndWritesNothing() {
        inRequest(() -> {
            assertThatThrownBy(
                            () -> readAudit.detail(ReadKind.SAMPLE_VIEWED, new PlantedRecord(null, "serology", MARKER)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("an audited record names its id");
            assertThatThrownBy(() -> readAudit.detail(ReadKind.RESULT_VIEWED, Endpoints.planted()))
                    .as("a RESULT_VIEWED of a sample")
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("RESULT_VIEWED audits a RESULT, not a SAMPLE");
            assertThatThrownBy(() -> readAudit.detail(ReadKind.RESULTS_LISTED, Endpoints.planted()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("RESULTS_LISTED audits a page, not one record");
            return null;
        });

        assertThat(rowsOf(reader)).isEmpty();
    }

    @Test
    void anUnknownDepartmentCodeIsTheFixed503AndWritesNothing() {
        inRequest(() -> {
            assertThatThrownBy(() -> readAudit.detail(
                            ReadKind.SAMPLE_VIEWED, new PlantedRecord(UuidV7.next(), "no-such-department", MARKER)))
                    .isInstanceOfSatisfying(ErrorResponseException.class, refused -> {
                        assertThat(refused.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                        assertThat(refused.getBody().getType()).isEqualTo(Problems.AUDIT_UNAVAILABLE_TYPE);
                    });
            assertThatThrownBy(() -> readAudit.list(
                            ReadKind.RESULTS_LISTED, "no-such-department", ReadFilters.NONE, ReadPage.FIRST, page()))
                    .isInstanceOfSatisfying(
                            ErrorResponseException.class,
                            refused ->
                                    assertThat(refused.getBody().getType()).isEqualTo(Problems.AUDIT_UNAVAILABLE_TYPE));
            return null;
        });

        assertThat(rowsOf(reader)).isEmpty();
    }

    @Test
    void listRefusesAnItemOfAnotherDepartmentOrKindAndAParentWhereNoneIsExpected() {
        inRequest(() -> {
            assertThatThrownBy(() -> list(page(result("serology"), result("haem-chem"))))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("a page holds an item of another department than the requested one");
            assertThatThrownBy(() -> list(page(result("serology"), Endpoints.planted())))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("a page of RESULT holds an item of another kind: SAMPLE");
            assertThatThrownBy(() ->
                            list(new PlantedPage(List.of(result("serology")), UuidV7.next(), AuditedEntityType.SAMPLE)))
                    .as("a parent for RESULTS_LISTED")
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("this kind of page has no parent");
            assertThatThrownBy(() -> list(new PlantedPage(List.of(), UuidV7.next(), null)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("this kind of page has no parent");
            assertThatThrownBy(() -> readAudit.list(
                            ReadKind.SAMPLE_VIEWED, "serology", ReadFilters.NONE, ReadPage.FIRST, page()))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("SAMPLE_VIEWED audits one record, not a page");
            return null;
        });

        assertThat(rowsOf(reader)).isEmpty();
    }

    /**
     * No kind of today expects a parent (stage 5's {@code IMPORT_ROWS_VIEWED} will), and an enum cannot have a test-only
     * constant; so the check {@code list} runs, {@link ReadAudit#requirePageShape}, is given a test-only expectation:
     * items {@code RESULT}, parent {@code SAMPLE}.
     */
    @Test
    void aKindThatExpectsAParentRefusesAPageWithoutItOrWithOneOfAnotherKind() {
        ReadAudit.requirePageShape(
                AuditedEntityType.RESULT,
                AuditedEntityType.SAMPLE,
                "serology",
                new PlantedPage(List.of(result("serology")), UuidV7.next(), AuditedEntityType.SAMPLE));

        assertThatThrownBy(() -> ReadAudit.requirePageShape(
                        AuditedEntityType.RESULT, AuditedEntityType.SAMPLE, "serology", page(result("serology"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("this kind of page names its parent");
        assertThatThrownBy(() -> ReadAudit.requirePageShape(
                        AuditedEntityType.RESULT,
                        AuditedEntityType.SAMPLE,
                        "serology",
                        new PlantedPage(List.of(result("serology")), UuidV7.next(), AuditedEntityType.RESULT)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("the parent is a SAMPLE, not a RESULT");
    }

    @Test
    void theEntryPointsRefuseAMissingRequestAndAMissingUserScope() {
        // Spring's ServletTestExecutionListener binds a mock request to the test thread of a web test: unbind it.
        RequestContextHolder.resetRequestAttributes();
        assertThatThrownBy(() -> readAudit.detail(ReadKind.SAMPLE_VIEWED, Endpoints.planted()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("A read is audited only while answering a request (fail closed).");
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        assertThatThrownBy(() ->
                        readAudit.list(ReadKind.RESULTS_LISTED, "serology", ReadFilters.NONE, ReadPage.FIRST, page()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("A read is audited only in a user scope (fail closed).");

        assertThat(rowsOf(reader)).isEmpty();
    }

    @Test
    void aFailedAuditInsertIsTheFixed503AndNoWrapper() {
        try (AuditInsertFailure failing = AuditInsertFailure.install(jdbc)) {
            inRequest(() -> {
                assertThatThrownBy(() -> readAudit.detail(ReadKind.SAMPLE_VIEWED, Endpoints.planted()))
                        .isInstanceOfSatisfying(
                                ErrorResponseException.class,
                                refused -> assertThat(refused.getBody().getType())
                                        .isEqualTo(Problems.AUDIT_UNAVAILABLE_TYPE));
                return null;
            });
        }

        assertThat(rowsOf(reader)).isEmpty();
    }

    // ==== Over HTTP ====

    @Test
    void anAuditedAnswerIsWrittenAsItsBodyAndLeavesOneRow() throws Exception {
        MockHttpServletResponse audited =
                mvc.perform(get(BASE + "/audited").with(signedIn())).andReturn().getResponse();

        assertThat(audited.getStatus()).isEqualTo(200);
        JsonNode body = JSON.readTree(audited.getContentAsString());
        assertThat(body.propertyNames()).containsExactlyInAnyOrder("id", "department", "marker");
        assertThat(body.get("marker").asString()).isEqualTo(MARKER);
        List<Row> rows = rowsOf(reader);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).entityId())
                .isEqualTo(UUID.fromString(body.get("id").asString()));
    }

    @Test
    void aFailedAuditInsertAnswersTheFixed503WithNoIdentifierInTheRawBody() throws Exception {
        MockHttpServletResponse refused;
        try (AuditInsertFailure failing = AuditInsertFailure.install(jdbc)) {
            refused = mvc.perform(get(BASE + "/audited").with(signedIn()))
                    .andReturn()
                    .getResponse();
        }

        assertThat(refused.getStatus()).isEqualTo(503);
        assertThat(refused.getContentType()).startsWith("application/problem+json");
        JsonNode problem = JSON.readTree(refused.getContentAsString());
        assertThat(problem.get("type").asString()).isEqualTo("/problems/audit-unavailable");
        assertThat(problem.get("title").asString()).isEqualTo(Problems.AUDIT_UNAVAILABLE_TITLE);
        assertThat(problem.get("detail").asString()).isEqualTo(Problems.AUDIT_UNAVAILABLE_DETAIL);
        assertThat(refused.getContentAsString()).doesNotContain(MARKER).doesNotContain("serology");
        assertThat(rowsOf(reader)).isEmpty();
    }

    @Test
    void aHandlerThatAuditsOnlyOnAFlagWritesNoBodyWithoutIt() throws Exception {
        MockHttpServletResponse without = mvc.perform(
                        get(BASE + "/conditional").param("audit", "false").with(signedIn()))
                .andReturn()
                .getResponse();
        assertThat(without.getContentAsString()).isEmpty();
        assertThat(rowsOf(reader)).isEmpty();

        MockHttpServletResponse with = mvc.perform(
                        get(BASE + "/conditional").param("audit", "true").with(signedIn()))
                .andReturn()
                .getResponse();
        assertThat(with.getContentAsString()).contains(MARKER);
        assertThat(rowsOf(reader)).hasSize(1);
    }

    @Test
    void anErrorResponseFromTheRecordingCoreReachesTheClientUnchanged() throws Exception {
        MockHttpServletResponse refused = mvc.perform(
                        get(BASE + "/session-ended").with(signedIn()))
                .andReturn()
                .getResponse();

        assertThat(refused.getStatus()).as("not turned into 503").isEqualTo(401);
        assertThat(JSON.readTree(refused.getContentAsString()).get("type").asString())
                .isEqualTo("/problems/session-ended");
        assertThat(refused.getContentAsString()).doesNotContain(MARKER);
        assertThat(rowsOf(reader)).as("the row rolled back with the refusal").isEmpty();
    }

    @Test
    void anAuditedKeptFromOneRequestIsNotWrittenOnASecond() throws Exception {
        MockHttpServletResponse first =
                mvc.perform(get(BASE + "/keep").with(signedIn())).andReturn().getResponse();
        assertThat(first.getStatus()).isEqualTo(200);
        assertThat(first.getContentAsString()).contains(MARKER);
        assertThat(Endpoints.KEPT.get()).isNotNull();

        MockHttpServletResponse second =
                mvc.perform(get(BASE + "/replay").with(signedIn())).andReturn().getResponse();

        assertThat(second.getStatus()).isGreaterThanOrEqualTo(500);
        assertThat(second.getContentAsString()).doesNotContain(MARKER).doesNotContain("serology");
        assertThat(rowsOf(reader)).as("only the first request's row").hasSize(1);
    }

    // ==== The API description ====

    @Test
    void theApiDescriptionOfAnAuditedAnswerIsThatOfItsBody() throws Exception {
        MockHttpServletResponse docs =
                mvc.perform(get("/v3/api-docs").with(signedIn())).andReturn().getResponse();
        assertThat(docs.getStatus()).isEqualTo(200);
        JsonNode paths = JSON.readTree(docs.getContentAsString()).get("paths");

        String bare = responses(paths, "/bare");
        assertThat(bare).contains("PlantedRecord");
        assertThat(responses(paths, "/audited")).isEqualTo(bare);
        assertThat(responses(paths, "/audited-entity")).isEqualTo(responses(paths, "/bare-entity"));
        assertThat(paths.toString()).doesNotContain("Audited");
        assertThat(JSON.readTree(docs.getContentAsString()).get("components").toString())
                .doesNotContain("Audited");
    }

    /**
     * The registration itself. swagger-core (2.2.55, {@code ModelResolver.findJsonValueType}, lines 447-460) also
     * describes a class by the type of its {@code @JsonValue} accessor, so the description above is the body's even
     * without the registration (planted fault P5 left it green). This checks the registration directly: springdoc's
     * list of response wrappers, which only {@code identity.internal.AuditedOpenApi} adds {@code Audited} to.
     */
    @Test
    void auditedIsRegisteredWithSpringdocAsAResponseWrapper() {
        assertThat(ConverterUtils.isResponseTypeWrapper(Audited.class)).isTrue();
    }

    // ==== Helpers ====

    private static String responses(JsonNode paths, String path) {
        JsonNode item = paths.get(BASE + path);
        assertThat(item).as(path).isNotNull();
        return item.get("get").get("responses").toString();
    }

    private RequestPostProcessor signedIn() {
        return jwt().jwt(token -> token.subject(reader.toString()));
    }

    private Audited<PlantedPage> list(PlantedPage page) {
        return readAudit.list(ReadKind.RESULTS_LISTED, "serology", ReadFilters.NONE, ReadPage.FIRST, page);
    }

    private static PlantedPage page(AuditedRecord... items) {
        return new PlantedPage(List.of(items), null, null);
    }

    private static PlantedResult result(String department) {
        return new PlantedResult(UuidV7.next(), department);
    }

    /** Runs {@code call} as {@link #reader}, in a bound request, with no transaction open. */
    private <T> T inRequest(Supplier<T> call) {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
        AccessContext context = AccessContext.forUser(reader, List.of(), accessContexts.catalog());
        try (AccessContextHolder.OpenScope scope = AccessContextHolder.openUserScope(context)) {
            return call.get();
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    private record Row(String action, String entityType, UUID entityId, UUID departmentId, String diff) {}

    private List<Row> rowsOf(UUID actor) {
        return jdbc.sql("""
                        SELECT action, entity_type, entity_id, department_id, diff::text AS diff
                        FROM audit_event
                        WHERE actor_id = :actor
                        ORDER BY occurred_at, id
                        """)
                .param("actor", actor)
                .query((rs, n) -> new Row(
                        rs.getString("action"),
                        rs.getString("entity_type"),
                        rs.getObject("entity_id", UUID.class),
                        rs.getObject("department_id", UUID.class),
                        rs.getString("diff")))
                .list();
    }
}

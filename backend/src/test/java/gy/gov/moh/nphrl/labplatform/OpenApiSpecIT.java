package gy.gov.moh.nphrl.labplatform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import gy.gov.moh.nphrl.labplatform.audit.internal.AuditRowFields;
import gy.gov.moh.nphrl.labplatform.testsupport.LetterRows;
import io.swagger.v3.oas.annotations.Operation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;

/**
 * The OpenAPI description (plan step S1.11) is the contract the typed frontend client is generated from. Pins:
 * every stage-1 endpoint that exists so far (extended as S1.7/S1.8 add endpoints) with its stable operationId,
 * the bearer scheme (applied globally, login exempt), the login body constraints as the endpoint enforces them,
 * and RFC 9457 Problem Details for every error response. Also checks the test profile: description on but not
 * public, Swagger UI off.
 */
class OpenApiSpecIT extends OpenApiSpecTestSupport {

    private static final String PROBLEM = "#/components/schemas/Problem";
    private static final String VALIDATION_PROBLEM = "#/components/schemas/ValidationProblem";

    /**
     * "METHOD path" to operationId, for every endpoint built so far. Add new endpoints here (S1.7, S1.8, ...). S1.13b:
     * the accession lookup moved into a request body (D37: {@code getSampleByAccession} is gone), plus the sample by
     * id and the operation keys.
     */
    private static final Map<String, String> STAGE_1_OPERATIONS = Map.ofEntries(
            Map.entry("POST /api/v1/auth/login", "login"),
            // Main-application plan M3.11: the local session sign-in, the sign-out, the session read and the mode.
            Map.entry("POST /api/v1/auth/local/sign-in", "signInLocal"),
            Map.entry("POST /api/v1/auth/logout", "signOut"),
            Map.entry("GET /api/v1/session", "getSession"),
            Map.entry("GET /api/v1/auth/mode", "getAuthMode"),
            // Main-application plan M3.12e: the forgery-protection token's bootstrap.
            Map.entry("GET /api/v1/auth/csrf", "getCsrfToken"),
            Map.entry("GET /api/v1/me", "getMe"),
            Map.entry("GET /api/v1/departments", "listDepartments"),
            Map.entry("GET /api/v1/departments/{code}/tests", "listDepartmentTests"),
            Map.entry("GET /api/v1/departments/{code}/form-schema", "getFormSchema"),
            Map.entry("POST /api/v1/samples", "createSample"),
            Map.entry("POST /api/v1/samples/lookup", "lookupSample"),
            Map.entry("GET /api/v1/samples/{id}", "getSample"),
            Map.entry("POST /api/v1/results", "createResult"),
            Map.entry("GET /api/v1/results", "listResults"),
            Map.entry("GET /api/v1/results/{id}", "getResult"),
            Map.entry("POST /api/v1/operations", "issueOperation"),
            Map.entry("GET /api/v1/operations", "listOperations"),
            Map.entry("GET /api/v1/operations/{key}", "getOperation"),
            // M1.5a: the heartbeat of the window that holds a save.
            Map.entry("POST /api/v1/operations/{key}/heartbeat", "heartbeatOperation"),
            Map.entry("POST /api/v1/operations/{key}/abandon", "abandonOperation"),
            Map.entry("POST /api/v1/operations/{key}/ack", "acknowledgeOperation"),
            // M1.6a: what was saved since a cancelled save.
            Map.entry("GET /api/v1/operations/{key}/later-saves", "listLaterSaves"),
            Map.entry("GET /api/v1/projections/{eventId}", "getProjectionStatus"),
            Map.entry("GET /api/v1/metrics/{metric}", "getMetric"),
            Map.entry("GET /api/v1/departments/{code}/dashboard", "getDepartmentDashboard"),
            // S2.10a: the Director hub.
            Map.entry("GET /api/v1/hub", "getHub"),
            // S2.6a: QC runs, readings and lots.
            Map.entry("POST /api/v1/qc/runs", "createQcRun"),
            Map.entry("GET /api/v1/qc/runs", "listQcRuns"),
            Map.entry("GET /api/v1/qc/runs/{id}", "getQcRun"),
            Map.entry("POST /api/v1/qc/runs/{id}/readings", "addQcReading"),
            Map.entry("GET /api/v1/qc/lots", "listQcLots"),
            // S2.6b: corrective actions and Levey-Jennings data.
            Map.entry("POST /api/v1/qc/runs/{id}/corrective-actions", "recordQcCorrectiveAction"),
            Map.entry("GET /api/v1/qc/corrective-actions/{id}", "getQcCorrectiveAction"),
            Map.entry("GET /api/v1/qc/levey-jennings", "getLeveyJennings"),
            // S3.1: results exports.
            Map.entry("GET /api/v1/exports/{format}", "exportResults"),
            // S3.3
            Map.entry("GET /api/v1/notifications", "listNotifications"),
            Map.entry("GET /api/v1/notifications/summary", "getNotificationSummary"),
            Map.entry("POST /api/v1/notifications/{id}/acknowledge", "acknowledgeNotification"),
            // S3.5: the audit log page.
            Map.entry("GET /api/v1/audit-events", "listAuditEvents"),
            // S3b.2: facilities.
            Map.entry("GET /api/v1/facilities", "listFacilities"),
            // S3b.9a: the AMR metrics, one operation each at its literal path.
            Map.entry("GET /api/v1/metrics/amr.cultures", "getAmrCultures"),
            Map.entry("GET /api/v1/metrics/amr.positivity", "getAmrPositivity"),
            Map.entry("GET /api/v1/metrics/amr.contamination", "getAmrContamination"),
            Map.entry("GET /api/v1/metrics/amr.priority_resistance", "getAmrPriorityResistance"),
            Map.entry("GET /api/v1/metrics/amr.top_organisms", "getAmrTopOrganisms"),
            // S3b.15: organisms by specimen and by month.
            Map.entry("GET /api/v1/metrics/amr.organisms", "getAmrOrganisms"),
            // S3b.13: the antibiogram.
            Map.entry("GET /api/v1/metrics/amr.antibiogram", "getAmrAntibiogram"),
            // S3b.13 (U2 review): the antibiotic reference list.
            Map.entry("GET /api/v1/config/antibiotics", "listAntibiotics"),
            // Main-application plan, stage 6, M6.9: the organism list and the susceptibility cards.
            Map.entry("GET /api/v1/config/organisms", "listOrganisms"),
            Map.entry("GET /api/v1/config/ast-cards", "listAstCards"),
            // Main-application plan S5.10: the upload of a file.
            Map.entry("POST /api/v1/imports", "uploadImport"),
            // S5.10d: the list of a department's loads.
            Map.entry("GET /api/v1/imports", "listImports"),
            // S5.10l: one load.
            Map.entry("GET /api/v1/imports/{id}", "getImport"));

    /**
     * The operations that need no credential (main-application plan M3.11 adds the local sign-in and the mode, M3.12e the
     * CSRF bootstrap).
     */
    private static final Set<String> PUBLIC_OPERATIONS = Set.of(
            "POST /api/v1/auth/login",
            "POST /api/v1/auth/local/sign-in",
            "GET /api/v1/auth/mode",
            "GET /api/v1/auth/csrf");

    /** The operations on the session cookie's scheme (main-application plan M3.11b, Errata G2; M3.13 adds one). */
    private static final Set<String> SESSION_COOKIE_OPERATIONS =
            Set.of("GET /api/v1/session", "POST /api/v1/auth/logout");

    /** Removed operations: no longer in the description (D37: no identifiers in URL paths). */
    private static final Set<String> REMOVED_OPERATIONS = Set.of("getSampleByAccession");

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping handlerMapping;

    @Test
    void isOpenApi31WithStableInfoAndARelativeServer() throws Exception {
        JsonNode api = apiDocs();

        assertThat(api.get("openapi").asString()).startsWith("3.1");
        assertThat(api.at("/info/title").asString()).isEqualTo("NPHRL Lab Data Platform API");
        assertThat(api.at("/info/version").asString()).isEqualTo("v1");
        assertThat(api.at("/info/description").asString()).contains("synthetic").contains("no real patient data");
        assertThat(api.get("servers")).hasSize(1);
        assertThat(api.at("/servers/0/url").asString()).isEqualTo("/");
    }

    /**
     * S2.15 (D61): every endpoint that takes a preset period documents the same six presets, "This quarter" and "This
     * year" included, so the generated client offers them.
     */
    @Test
    void everyPresetPeriodParameterListsQuarterAndYear() throws Exception {
        JsonNode api = apiDocs();

        for (String path : List.of(
                "/api/v1/metrics/{metric}",
                "/api/v1/departments/{code}/dashboard",
                "/api/v1/hub",
                "/api/v1/exports/{format}")) {
            JsonNode range = null;
            for (JsonNode parameter : api.at("/paths/" + path.replace("/", "~1") + "/get/parameters")) {
                if (parameter.get("name").asString().equals("range")) {
                    range = parameter;
                }
            }
            assertThat(range).as(path).isNotNull();
            assertThat(strings(range.at("/schema/enum")))
                    .as(path)
                    .containsExactly("7d", "30d", "60d", "90d", "quarter", "year");
            assertThat(range.get("description").asString())
                    .as(path)
                    .contains("quarter")
                    .contains("year");
        }
    }

    /**
     * Code review of unit M3-U5c, round 1, suggestion 5: the local sign-in and the sign-out need the forgery-protection
     * token, so both document its header (required) and the 403 without it, and the sign-in the cookie it renews.
     */
    @Test
    void theSignInAndTheSignOutDocumentTheForgeryProtectionTokenAndItsRefusal() throws Exception {
        JsonNode api = apiDocs();
        for (String path : List.of("/api/v1/auth/local/sign-in", "/api/v1/auth/logout")) {
            JsonNode operation = api.at("/paths/" + path.replace("/", "~1") + "/post");
            assertThat(operation.get("parameters")).as(path).hasSize(1);
            JsonNode header = operation.at("/parameters/0");
            assertThat(header.get("name").asString()).as(path).isEqualTo("X-XSRF-TOKEN");
            assertThat(header.get("in").asString()).as(path).isEqualTo("header");
            assertThat(header.get("required").asBoolean()).as(path).isTrue();
            assertThat(operation
                            .at("/responses/403/content/application~1problem+json/schema/$ref")
                            .asString())
                    .as(path + " documents 403")
                    .isEqualTo(PROBLEM);
        }
        assertThat(api.at("/paths/~1api~1v1~1auth~1local~1sign-in/post/description")
                        .asString())
                .contains("new value of the readable CSRF cookie");
    }

    /** S2.13: sample registration and result entry document the 503 record-busy answer with Retry-After. */
    @Test
    void entryCreatesDocumentTheRecordBusyAnswer() throws Exception {
        JsonNode api = apiDocs();

        for (String path : List.of("~1api~1v1~1samples", "~1api~1v1~1results")) {
            JsonNode busy = api.at("/paths/" + path + "/post/responses/503");
            assertThat(busy.get("description").asString()).as(path).contains("/problems/record-busy");
            assertThat(busy.at("/headers/Retry-After/schema/type").asString())
                    .as(path)
                    .isEqualTo("integer");
            assertThat(problemRef(busy)).as(path).isEqualTo(PROBLEM);
        }
    }

    /**
     * Main-application plan S5.10g (Erratum 4, E102; E20 New (2)): the upload takes a {@code text/csv} body, documents
     * only its two query parameters, and names its problem types before the body: the 404's
     * {@code /problems/import-not-offered} and the 411's {@code /problems/length-required}.
     */
    @Test
    void theUploadDocumentsItsBodyAndItsAnswersBeforeTheBody() throws Exception {
        JsonNode upload = apiDocs().at("/paths/~1api~1v1~1imports/post");

        assertThat(upload.at("/requestBody/content").propertyNames()).containsExactly("text/csv");
        assertThat(upload.at("/requestBody/content/text~1csv/schema/format").asString())
                .isEqualTo("binary");
        List<String> parameters = new ArrayList<>();
        upload.get("parameters")
                .forEach(parameter -> parameters.add(parameter.get("name").asString()));
        assertThat(parameters).containsExactly("department", "test");
        assertThat(upload.at("/responses").propertyNames())
                .contains("201", "400", "403", "404", "409", "411", "413", "415");
        assertThat(upload.at("/responses/404/description").asString()).contains("/problems/import-not-offered");
        assertThat(upload.at("/responses/411/description").asString()).contains("/problems/length-required");
        assertThat(upload.at("/responses/409/description").asString()).contains("TEST_RETIRED");
        // S5.10a: the gate's 403, and a refused file is a stored load (201, REFUSED, E90); no interim 400 for it.
        assertThat(upload.at("/responses/403/description").asString()).contains("/problems/imports-not-open");
        assertThat(upload.at("/responses/201/description").asString()).contains("REFUSED", "SAME_FILE");
        assertThat(upload.at("/responses/400/description").asString()).doesNotContain("import-file-refused");
        // S5.10b: the trickle's own 408 (the stall's is the server's, not Problem Details).
        assertThat(upload.at("/responses/408/description").asString()).contains("/problems/upload-too-slow");
        // S5.10i: every upload slot taken; S5.10t: the caller's uploads within the hour.
        assertThat(upload.at("/responses/429/description").asString())
                .contains("/problems/import-busy", "/problems/import-limit-reached");
        // S5.10c: the deadline's 503s, with the reader's code for a file too slow to read.
        assertThat(upload.at("/responses/503/description").asString())
                .contains("/problems/import-too-slow", "FILE_TOO_SLOW_TO_READ", "/problems/import-database-busy");
        // S5.10s: the session's commit guard's two answers, for an upload admitted by its session cookie.
        assertThat(upload.at("/responses/401/description").asString()).contains("/problems/session-ended");
        assertThat(upload.at("/responses/503/description").asString()).contains("/problems/request-too-slow");
        assertThat(problemRef(upload.at("/responses/401"))).isEqualTo(PROBLEM);
        assertThat(problemRef(upload.at("/responses/411"))).isEqualTo(PROBLEM);
        assertThat(problemRef(upload.at("/responses/404"))).isEqualTo(PROBLEM);
    }

    @Test
    void documentsEveryStage1EndpointWithItsOperationId() throws Exception {
        Map<String, String> documented = documentedOperations(apiDocs());

        assertThat(documented).containsAllEntriesOf(STAGE_1_OPERATIONS);
        assertThat(documented.values()).doesNotContainAnyElementsOf(REMOVED_OPERATIONS);
        assertThat(documented.keySet())
                .as("no accession number in any path (D37)")
                .noneMatch(operation -> operation.contains("accession"));
        assertThat(documented.keySet())
                .as("only the API is documented (no actuator, no error controller)")
                .allMatch(operation -> operation.split(" ")[1].startsWith("/api/v1/"));
        assertThat(new TreeSet<>(documented.values()))
                .as("operationIds are unique")
                .hasSize(documented.size());
    }

    /**
     * Every handler method under {@code /api} declares its operationId explicitly, so renaming a Java method
     * cannot silently rename a function of the generated client; and the description contains exactly those.
     */
    @Test
    void everyApiHandlerDeclaresAnExplicitOperationId() throws Exception {
        Map<String, String> declared = new HashMap<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry :
                handlerMapping.getHandlerMethods().entrySet()) {
            for (String pattern : entry.getKey().getPatternValues()) {
                if (!pattern.startsWith("/api/")) {
                    continue;
                }
                Operation operation = AnnotatedElementUtils.findMergedAnnotation(
                        entry.getValue().getMethod(), Operation.class);
                assertThat(operation).as("@Operation on " + entry.getValue()).isNotNull();
                assertThat(operation.operationId())
                        .as("operationId of " + entry.getValue())
                        .isNotBlank()
                        .matches("[a-z][A-Za-z0-9]*");
                entry.getKey().getMethodsCondition().getMethods().forEach(method -> {
                    declared.put(method.name() + " " + pattern, operation.operationId());
                });
            }
        }

        assertThat(declared).containsAllEntriesOf(STAGE_1_OPERATIONS);
        assertThat(documentedOperations(apiDocs())).isEqualTo(declared);
    }

    @Test
    void bearerJwtSchemeAppliesToEverythingExceptLogin() throws Exception {
        JsonNode api = apiDocs();

        JsonNode scheme = api.at("/components/securitySchemes/bearerAuth");
        assertThat(scheme.get("type").asString()).isEqualTo("http");
        assertThat(scheme.get("scheme").asString()).isEqualTo("bearer");
        assertThat(scheme.get("bearerFormat").asString()).isEqualTo("JWT");
        // Main-application plan M3.11b, Errata G2: the session cookie's scheme beside the bearer one (the default until
        // M3.28), an API key in the cookie the sign-in sets.
        assertThat(api.at("/components/securitySchemes").propertyNames())
                .containsExactlyInAnyOrder("bearerAuth", "sessionCookie");
        JsonNode cookieScheme = api.at("/components/securitySchemes/sessionCookie");
        assertThat(cookieScheme.get("type").asString()).isEqualTo("apiKey");
        assertThat(cookieScheme.get("in").asString()).isEqualTo("cookie");
        assertThat(cookieScheme.get("name").asString()).isEqualTo("__Host-nphrl_session");

        JsonNode global = api.get("security");
        assertThat(global).hasSize(1);
        assertThat(global.get(0).propertyNames()).containsExactly("bearerAuth");

        // Main-application plan M3.11: the public operations are the legacy login, the local sign-in and the mode;
        // each overrides the global requirement with an empty one. (The cookie scheme replaces bearerAuth in M3.28.)
        for (String path : List.of(
                "/paths/~1api~1v1~1auth~1login/post/security",
                "/paths/~1api~1v1~1auth~1local~1sign-in/post/security",
                "/paths/~1api~1v1~1auth~1mode/get/security")) {
            JsonNode security = api.at(path);
            assertThat(security.isArray())
                    .as(path + " overrides the global requirement")
                    .isTrue();
            assertThat(security).as(path + " needs no token").isEmpty();
        }

        // Errata G2: the session read and the sign-out carry the session cookie's scheme, and only it.
        for (String path :
                List.of("/paths/~1api~1v1~1session/get/security", "/paths/~1api~1v1~1auth~1logout/post/security")) {
            JsonNode security = api.at(path);
            assertThat(security).as(path).hasSize(1);
            assertThat(security.get(0).propertyNames()).as(path).containsExactly("sessionCookie");
        }

        forEachOperation(api, (key, operation) -> {
            if (SESSION_COOKIE_OPERATIONS.contains(key)) {
                assertThat(operation
                                .at("/responses/401/content/application~1problem+json/schema/$ref")
                                .asString())
                        .as(key + " documents 401")
                        .isEqualTo(PROBLEM);
            } else if (!PUBLIC_OPERATIONS.contains(key)) {
                assertThat(operation.has("security"))
                        .as(key + " inherits the global bearer requirement")
                        .isFalse();
                assertThat(operation
                                .at("/responses/401/content/application~1problem+json/schema/$ref")
                                .asString())
                        .as(key + " documents 401")
                        .isEqualTo(PROBLEM);
            }
        });
    }

    /** Merged from S1.5's LoginOpenApiIT: the login body as {@code LoginRequestReader} enforces it. */
    @Test
    void loginRequestSchemaDeclaresRequiredFieldsAndLengthLimits() throws Exception {
        JsonNode api = apiDocs();

        JsonNode body = api.at("/paths/~1api~1v1~1auth~1login/post/requestBody");
        assertThat(body.get("required").asBoolean()).isTrue();
        assertThat(body.at("/content").propertyNames()).containsExactly("application/json");
        assertThat(body.at("/content/application~1json/schema/$ref").asString())
                .isEqualTo("#/components/schemas/LoginRequest");

        JsonNode schema = api.at("/components/schemas/LoginRequest");
        assertThat(strings(schema.get("required"))).containsExactlyInAnyOrder("username", "password");
        assertThat(schema.at("/properties/username/type").asString()).isEqualTo("string");
        assertThat(schema.at("/properties/username/minLength").asInt()).isEqualTo(1);
        assertThat(schema.at("/properties/username/maxLength").asInt()).isEqualTo(100);
        assertThat(schema.at("/properties/password/type").asString()).isEqualTo("string");
        assertThat(schema.at("/properties/password/minLength").asInt()).isEqualTo(1);
        assertThat(schema.at("/properties/password/maxLength").asInt()).isEqualTo(1024);
        assertThat(schema.at("/properties/password/format").asString()).isEqualTo("password");
    }

    @Test
    void successResponsesAreJsonWithRequiredFields() throws Exception {
        JsonNode api = apiDocs();

        assertThat(api.at("/paths/~1api~1v1~1auth~1login/post/responses/200/content")
                        .propertyNames())
                .containsExactly("application/json");
        assertThat(api.at("/paths/~1api~1v1~1auth~1login/post/responses/200/content/application~1json/schema/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/LoginResponse");
        assertThat(strings(api.at("/components/schemas/LoginResponse/required")))
                .containsExactlyInAnyOrder("accessToken", "expiresAt", "user");
        assertThat(api.at("/components/schemas/LoginResponse/properties/expiresAt/format")
                        .asString())
                .isEqualTo("date-time");
        assertThat(strings(api.at("/components/schemas/SignedInUser/required")))
                .containsExactlyInAnyOrder("username", "displayName");

        assertThat(api.at("/paths/~1api~1v1~1me/get/responses/200/content/application~1json/schema/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/MeResponse");
        assertThat(strings(api.at("/components/schemas/MeResponse/required")))
                .containsExactlyInAnyOrder(
                        "username", "displayName", "role", "permissions", "allDepartments", "departments");
        assertThat(strings(api.at("/components/schemas/MeResponse/properties/role/type")))
                .as("role is null for a user without a grant")
                .containsExactlyInAnyOrder("string", "null");
        assertThat(strings(api.at("/components/schemas/DepartmentSummary/required")))
                .containsExactlyInAnyOrder("code", "name", "permissions");
        assertThat(api.at("/components/schemas/DepartmentSummary/properties/permissions/type")
                        .asString())
                .isEqualTo("array");
    }

    /** S1.7: the config endpoints' schemas and errors, as the generated client and the forms rely on them. */
    @Test
    void configEndpointsDocumentTheirSchemasAndErrors() throws Exception {
        JsonNode api = apiDocs();

        JsonNode departments = api.at("/paths/~1api~1v1~1departments/get/responses");
        assertThat(departments
                        .at("/200/content/application~1json/schema/items/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/Department");
        assertThat(strings(api.at("/components/schemas/Department/required")))
                .as("S3b.2 added facilityRequired, S3.6a qcConfigured")
                .containsExactlyInAnyOrder("code", "name", "facilityRequired", "qcConfigured");
        assertThat(api.at("/components/schemas/Department/properties/qcConfigured/type")
                        .asString())
                .isEqualTo("boolean");

        JsonNode tests = api.at("/paths/~1api~1v1~1departments~1{code}~1tests/get/responses");
        assertThat(tests.propertyNames()).containsExactlyInAnyOrder("200", "401", "403", "404");
        assertThat(tests.at("/200/content/application~1json/schema/items/$ref").asString())
                .isEqualTo("#/components/schemas/TestDefinition");
        JsonNode test = api.at("/components/schemas/TestDefinition");
        assertThat(strings(test.get("required")))
                .containsExactlyInAnyOrder(
                        "code", "name", "resultType", "unit", "displayDecimals", "formSchemaVersion", "retired");
        assertThat(strings(test.at("/properties/resultType/enum"))).containsExactly("numeric", "qualitative");
        // S2.15: whether the test is retired (kept for its stored results, not offered for new ones).
        assertThat(test.at("/properties/retired/type").asString()).isEqualTo("boolean");
        assertThat(strings(test.at("/properties/unit/type"))).containsExactlyInAnyOrder("string", "null");
        assertThat(strings(test.at("/properties/displayDecimals/type"))).containsExactlyInAnyOrder("integer", "null");

        JsonNode formSchema = api.at("/paths/~1api~1v1~1departments~1{code}~1form-schema/get");
        assertThat(formSchema.get("responses").propertyNames())
                .containsExactlyInAnyOrder("200", "400", "401", "403", "404");
        JsonNode testParameter = null;
        for (JsonNode parameter : formSchema.get("parameters")) {
            if (parameter.get("name").asString().equals("test")) {
                testParameter = parameter;
            }
        }
        assertThat(testParameter).isNotNull();
        assertThat(testParameter.get("in").asString()).isEqualTo("query");
        assertThat(testParameter.get("required").asBoolean()).isTrue();
        assertThat(formSchema
                        .at("/responses/200/content/application~1json/schema/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/FormSchema");

        JsonNode form = api.at("/components/schemas/FormSchema");
        assertThat(strings(form.get("required")))
                .containsExactlyInAnyOrder("department", "test", "version", "schema", "ui");
        for (String free : List.of("schema", "ui")) {
            JsonNode property = form.at("/properties/" + free);
            assertThat(property.has("$ref")).as(free + " is a free-form object").isFalse();
            assertThat(property.get("additionalProperties").asBoolean()).isTrue();
        }
        assertThat(api.at("/components/schemas").propertyNames())
                .as("no library types leak into the client")
                .doesNotContain("JsonNode");
    }

    /**
     * S3.1: the export download as the generated client sees it: a binary body in either media type, the attachment
     * header, and every refusal as Problem Details (field errors for 400).
     */
    @Test
    void theExportDocumentsItsFilesAndErrors() throws Exception {
        JsonNode operation = apiDocs().at("/paths/~1api~1v1~1exports~1{format}/get");

        assertThat(operation.get("operationId").asString()).isEqualTo("exportResults");
        assertThat(operation.get("responses").propertyNames())
                .containsExactlyInAnyOrder("200", "400", "401", "403", "404", "422", "500", "503");
        assertThat(operation
                        .at("/responses/503/headers/Retry-After/schema/type")
                        .asString())
                .isEqualTo("integer");
        JsonNode ok = operation.at("/responses/200");
        assertThat(ok.get("content").propertyNames())
                .containsExactlyInAnyOrder(
                        "text/csv",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                        "application/pdf");
        ok.get("content").forEach(media -> {
            assertThat(media.at("/schema/type").asString()).isEqualTo("string");
            assertThat(media.at("/schema/format").asString()).isEqualTo("binary");
        });
        assertThat(ok.at("/headers/Content-Disposition/description").asString()).contains("attachment");
        assertThat(operation
                        .at("/responses/400/content/application~1problem+json/schema/$ref")
                        .asString())
                .isEqualTo(VALIDATION_PROBLEM);
        for (String status : List.of("403", "404", "422", "500", "503")) {
            assertThat(operation
                            .at("/responses/" + status + "/content/application~1problem+json/schema/$ref")
                            .asString())
                    .as(status)
                    .isEqualTo(PROBLEM);
        }
        List<String> parameters = new java.util.ArrayList<>();
        operation
                .get("parameters")
                .forEach(parameter -> parameters.add(parameter.get("name").asString()));
        assertThat(parameters).containsExactly("format", "department", "range", "from", "to", "facility");
        assertThat(strings(operation.at("/parameters/0/schema/enum"))).containsExactly("csv", "xlsx", "pdf");
        // S3.10: no 422 for a PDF (it holds no rows); a results PDF may answer 503 while the statistics are prepared.
        assertThat(operation.at("/responses/422/description").asString()).startsWith("CSV and Excel only");
        assertThat(operation.at("/responses/503/description").asString())
                .contains("Exports are busy")
                .contains("Statistics are being prepared");
        assertThat(operation.get("description").asString()).contains("format=pdf");
        // S3b.12: the Microbiology facility filter is documented, optional and bounded.
        JsonNode facility = operation.at("/parameters/5");
        assertThat(facility.get("in").asString()).isEqualTo("query");
        assertThat(facility.path("required").asBoolean(false)).isFalse();
        assertThat(facility.at("/schema/maxLength").asInt()).isEqualTo(64);
        assertThat(facility.get("description").asString())
                .contains("Microbiology")
                .contains("all facilities");
        assertThat(ok.at("/headers/Content-Disposition/description").asString()).contains("micro-all-facilities");
    }

    /**
     * S3.5: the audit log page. Rows are metadata only: exactly time, actor, action, entity type and department (no
     * diff, no entity or event id); the action filter is the list of audited actions.
     */
    @Test
    void theAuditLogDocumentsMetadataOnlyRows() throws Exception {
        JsonNode api = apiDocs();
        JsonNode operation = api.at("/paths/~1api~1v1~1audit-events/get");

        assertThat(operation.get("operationId").asString()).isEqualTo("listAuditEvents");
        assertThat(operation.get("responses").propertyNames()).contains("200", "400", "401", "403");
        assertThat(operation
                        .at("/responses/400/content/application~1problem+json/schema/$ref")
                        .asString())
                .isEqualTo(VALIDATION_PROBLEM);
        assertThat(operation
                        .at("/responses/403/content/application~1problem+json/schema/$ref")
                        .asString())
                .isEqualTo(PROBLEM);
        assertThat(operation
                        .at("/responses/200/content/application~1json/schema/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/AuditEventPage");
        List<String> parameters = new java.util.ArrayList<>();
        operation.get("parameters").forEach(parameter -> {
            parameters.add(parameter.get("name").asString());
            assertThat(parameter.path("required").asBoolean(false))
                    .as(parameter.get("name").asString())
                    .isFalse();
        });
        // M1.12 added cursor; M1.19 removed the page number.
        assertThat(parameters).containsExactly("department", "action", "from", "to", "cursor");
        JsonNode action = operation.at("/parameters/1/schema");
        JsonNode actionSchema = action.has("$ref")
                ? api.at("/components/schemas/"
                        + action.get("$ref").asString().substring("#/components/schemas/".length()))
                : action;
        assertThat(strings(actionSchema.get("enum")))
                .containsExactlyInAnyOrder(
                        "SAMPLE_REGISTERED",
                        "RESULT_RECORDED",
                        "QC_MEASUREMENT_RECORDED",
                        "QC_RUN_REJECT_RULES_ADDED",
                        "QC_RUN_REOPENED",
                        "QC_RUN_REJECTION_CLEARED",
                        "QC_CORRECTIVE_ACTION_RECORDED",
                        "NOTIFICATION_ACKNOWLEDGED",
                        "EXPORT_CREATED",
                        // Main-application plan S5.10h: an upload recorded as a load.
                        "IMPORT_BATCH_STAGED",
                        // M4.5: the four patient-level reads.
                        "SAMPLE_VIEWED",
                        "SAMPLE_LOOKED_UP",
                        "RESULTS_LISTED",
                        "RESULT_VIEWED",
                        // Main-application plan M3.10: the session store's two actions.
                        "SIGNED_IN",
                        "SIGNED_OUT",
                        // M3.11b: a refused sign-in of a known account.
                        "SIGN_IN_REFUSED",
                        // M4.2: written only by the database's purge function.
                        "AUDIT_PURGED",
                        // M4.16a: the retention job's and the jobs purge's records.
                        "RETENTION_PURGED",
                        // Main-application plan, stage 6, M6.1 (the client follows in M6.1c).
                        "REFERENCE_RELEASE_LOADED");
        assertThat(operation.at("/parameters/2/schema/format").asString()).isEqualTo("date");
        assertThat(operation.at("/parameters/3/schema/format").asString()).isEqualTo("date");

        assertThat(strings(api.at("/components/schemas/AuditEventPage/required")))
                .containsExactlyInAnyOrder(
                        "items", "size", "totalItems", "departments", "nextCursor", "previousCursor");
        // The row's exact fields, one constant shared with AuditEventsApiIT (M3.7a added actorKind).
        assertThat(api.at("/components/schemas/AuditEvent/properties").propertyNames())
                .containsExactlyInAnyOrderElementsOf(AuditRowFields.FIELDS);
        assertThat(strings(api.at("/components/schemas/AuditEvent/required")))
                .containsExactlyInAnyOrderElementsOf(AuditRowFields.FIELDS);
        assertThat(strings(api.at("/components/schemas/AuditEvent/properties/actor/type")))
                .containsExactlyInAnyOrder("string", "null");
        assertThat(strings(api.at("/components/schemas/AuditEvent/properties/actorKind/enum")))
                .as("M3.7a: who acted, in exactly three kinds")
                .containsExactly("USER", "WITHHELD", "SYSTEM");
        assertThat(api.at("/components/schemas/AuditEventDepartment/properties").propertyNames())
                .containsExactlyInAnyOrder("code", "name");
    }

    /**
     * M1.12: the audit log takes an optional cursor, and every page says where the next and the previous page start, as
     * a string or null at that end. The page size stays fixed. M1.19: the page number is gone from the parameters and
     * the answer.
     */
    @Test
    void theAuditLogDocumentsItsCursor() throws Exception {
        JsonNode api = apiDocs();
        JsonNode operation = api.at("/paths/~1api~1v1~1audit-events/get");

        assertThat(operation.get("operationId").asString()).isEqualTo("listAuditEvents");
        Map<String, JsonNode> parameters = new java.util.LinkedHashMap<>();
        operation
                .get("parameters")
                .forEach(parameter -> parameters.put(parameter.get("name").asString(), parameter));
        assertThat(parameters.keySet()).containsExactly("department", "action", "from", "to", "cursor");
        assertCursorParameter(parameters.get("cursor"));
        assertThat(operation.get("description").asString())
                .contains("nextCursor")
                .contains("no page numbers");
        assertThat(operation.at("/responses/400/description").asString()).contains("cursor");
        assertThat(operation
                        .at("/responses/400/content/application~1problem+json/schema/$ref")
                        .asString())
                .isEqualTo(VALIDATION_PROBLEM);

        JsonNode page = api.at("/components/schemas/AuditEventPage");
        for (String field : List.of("nextCursor", "previousCursor")) {
            JsonNode property = page.at("/properties/" + field);
            assertThat(strings(property.get("type"))).as(field).containsExactlyInAnyOrder("string", "null");
            assertThat(property.get("description").asString()).as(field).contains("null on the");
        }
        assertThat(page.get("properties").propertyNames())
                .containsExactlyInAnyOrder(
                        "items", "size", "totalItems", "departments", "nextCursor", "previousCursor");
        assertNoOffsetPaging(parameters, page);
    }

    /**
     * M1.13: the notifications list takes an optional cursor beside the state, and every page says where the next and
     * the previous page start, as a string or null at that end. Both fields are required, so a client always finds
     * them. M1.19: the page number is gone from the parameters and the answer.
     */
    @Test
    void theNotificationsListDocumentsItsCursor() throws Exception {
        JsonNode api = apiDocs();
        JsonNode operation = api.at("/paths/~1api~1v1~1notifications/get");

        assertThat(operation.get("operationId").asString()).isEqualTo("listNotifications");
        Map<String, JsonNode> parameters = new java.util.LinkedHashMap<>();
        operation
                .get("parameters")
                .forEach(parameter -> parameters.put(parameter.get("name").asString(), parameter));
        assertThat(parameters.keySet()).containsExactly("state", "cursor");
        assertCursorParameter(parameters.get("cursor"));
        assertThat(operation.get("description").asString())
                .contains("nextCursor")
                .contains("no page numbers");
        assertThat(operation.at("/responses/400/description").asString()).contains("cursor");
        assertThat(operation
                        .at("/responses/400/content/application~1problem+json/schema/$ref")
                        .asString())
                .isEqualTo(VALIDATION_PROBLEM);

        JsonNode page = api.at("/components/schemas/NotificationPage");
        assertThat(strings(page.get("required")))
                .containsExactlyInAnyOrder("items", "size", "totalItems", "nextCursor", "previousCursor");
        for (String field : List.of("nextCursor", "previousCursor")) {
            JsonNode property = page.at("/properties/" + field);
            assertThat(strings(property.get("type"))).as(field).containsExactlyInAnyOrder("string", "null");
            assertThat(property.get("description").asString()).as(field).contains("null on the");
        }
        assertThat(page.get("properties").propertyNames())
                .containsExactlyInAnyOrder("items", "size", "totalItems", "nextCursor", "previousCursor");
        assertNoOffsetPaging(parameters, page);
    }

    /**
     * M1.10: the results list takes an optional cursor, and every page says where the next and the previous page start,
     * as a string or null at that end. M1.19: the page number is gone from the parameters and the answer.
     */
    @Test
    void theResultsListDocumentsItsCursor() throws Exception {
        JsonNode api = apiDocs();
        JsonNode operation = api.at("/paths/~1api~1v1~1results/get");

        assertThat(operation.get("operationId").asString()).isEqualTo("listResults");
        Map<String, JsonNode> parameters = new java.util.LinkedHashMap<>();
        operation
                .get("parameters")
                .forEach(parameter -> parameters.put(parameter.get("name").asString(), parameter));
        assertThat(parameters.keySet())
                .containsExactly("department", "test", "from", "to", "status", "size", "sort", "cursor");
        assertCursorParameter(parameters.get("cursor"));
        assertThat(operation.get("description").asString()).contains("no page numbers");
        assertThat(operation
                        .at("/responses/400/content/application~1problem+json/schema/$ref")
                        .asString())
                .isEqualTo(VALIDATION_PROBLEM);
        assertThat(operation
                        .at("/responses/200/content/application~1json/schema/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/ResultPage");

        JsonNode page = api.at("/components/schemas/ResultPage");
        assertThat(strings(page.get("required")))
                .containsExactlyInAnyOrder("items", "size", "totalItems", "nextCursor", "previousCursor");
        for (String field : List.of("nextCursor", "previousCursor")) {
            JsonNode property = page.at("/properties/" + field);
            assertThat(strings(property.get("type"))).as(field).containsExactlyInAnyOrder("string", "null");
            assertThat(property.get("description").asString()).as(field).contains("null on the");
        }
        assertThat(page.get("properties").propertyNames())
                .containsExactlyInAnyOrder("items", "size", "totalItems", "nextCursor", "previousCursor");
        assertNoOffsetPaging(parameters, page);
    }

    /**
     * M1.11: the QC runs list takes an optional cursor, and every page says where the next and the previous page start,
     * as a string or null at that end. M1.19: the page number is gone from the parameters and the answer.
     */
    @Test
    void theQcRunsListDocumentsItsCursor() throws Exception {
        JsonNode api = apiDocs();
        JsonNode operation = api.at("/paths/~1api~1v1~1qc~1runs/get");

        assertThat(operation.get("operationId").asString()).isEqualTo("listQcRuns");
        Map<String, JsonNode> parameters = new java.util.LinkedHashMap<>();
        operation
                .get("parameters")
                .forEach(parameter -> parameters.put(parameter.get("name").asString(), parameter));
        assertThat(parameters.keySet()).containsExactly("department", "test", "status", "review", "size", "cursor");
        assertCursorParameter(parameters.get("cursor"));
        assertThat(operation.get("description").asString()).contains("no page numbers");
        assertThat(operation
                        .at("/responses/400/content/application~1problem+json/schema/$ref")
                        .asString())
                .isEqualTo(VALIDATION_PROBLEM);
        assertThat(operation.at("/responses/400/description").asString()).contains("cursor");
        assertThat(operation
                        .at("/responses/200/content/application~1json/schema/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/QcRunPage");

        JsonNode page = api.at("/components/schemas/QcRunPage");
        assertThat(strings(page.get("required")))
                .containsExactlyInAnyOrder("items", "size", "totalItems", "nextCursor", "previousCursor");
        for (String field : List.of("nextCursor", "previousCursor")) {
            JsonNode property = page.at("/properties/" + field);
            assertThat(strings(property.get("type"))).as(field).containsExactlyInAnyOrder("string", "null");
            assertThat(property.get("description").asString()).as(field).contains("null on the");
        }
        assertThat(page.get("properties").propertyNames())
                .containsExactlyInAnyOrder("items", "size", "totalItems", "nextCursor", "previousCursor");
        assertNoOffsetPaging(parameters, page);
    }

    /** The cursor parameter of the four keyset lists: an optional query string, described by the two answer fields. */
    private static void assertCursorParameter(JsonNode cursor) {
        assertThat(cursor.get("in").asString()).isEqualTo("query");
        assertThat(cursor.path("required").asBoolean(false)).isFalse();
        assertThat(cursor.at("/schema/type").asString()).isEqualTo("string");
        assertThat(cursor.get("description").asString())
                .contains("nextCursor")
                .contains("previousCursor")
                .contains("Omit for the first page");
    }

    /**
     * M1.19: a keyset list documents no page number, as a parameter or as a field of its answer (required or not); the
     * removed names come from {@link OffsetPagingRejection}.
     */
    private static void assertNoOffsetPaging(Map<String, JsonNode> parameters, JsonNode page) {
        assertThat(parameters.keySet()).doesNotContain(OffsetPagingRejection.PARAMETER);
        assertThat(page.get("properties").propertyNames())
                .doesNotContain(OffsetPagingRejection.PAGE_FIELD, OffsetPagingRejection.TOTAL_PAGES_FIELD);
        assertThat(strings(page.get("required")))
                .doesNotContain(OffsetPagingRejection.PAGE_FIELD, OffsetPagingRejection.TOTAL_PAGES_FIELD);
    }

    /** S1.13b: the operations contract the frontend's save recovery is generated from. */
    @Test
    void operationsAndSampleReadsDocumentTheirSchemasAndErrors() throws Exception {
        JsonNode api = apiDocs();

        JsonNode operation = api.at("/components/schemas/Operation");
        assertThat(strings(operation.get("required")))
                .containsExactlyInAnyOrder(
                        "key",
                        "kind",
                        "department",
                        "status",
                        "active",
                        "issuedAt",
                        "resolvedAt",
                        "acknowledgedAt",
                        "statusCode",
                        "resource");
        // M1.5a: whether the window holding the save is still trying it; a plain boolean, never null.
        assertThat(operation.at("/properties/active/type").asString()).isEqualTo("boolean");
        assertThat(operation.at("/properties/active/description").asString()).contains("still trying");
        assertThat(strings(operation.at("/properties/status/enum")))
                .containsExactlyInAnyOrder("ISSUED", "COMPLETED", "ABANDONED");
        assertThat(strings(operation.at("/properties/kind/enum")))
                .containsExactlyInAnyOrder("sample", "result", "qc_run", "qc_corrective_action");
        assertThat(strings(operation.at("/properties/statusCode/type"))).containsExactlyInAnyOrder("integer", "null");
        // Codex S1.13b backend round 1: a nullable object is anyOf [$ref, null] (never $ref with a null type, which the
        // referenced schema would still reject and the generated client would type as non-nullable).
        JsonNode resource = operation.at("/properties/resource");
        assertThat(resource.has("$ref")).isFalse();
        assertThat(resource.has("type")).isFalse();
        assertThat(resource.get("anyOf")).hasSize(2);
        assertThat(resource.at("/anyOf/0/$ref").asString()).isEqualTo("#/components/schemas/OperationResource");
        assertThat(resource.at("/anyOf/1/type").asString()).isEqualTo("null");
        assertThat(resource.get("description").asString()).isNotBlank();
        // The list's only filter value: a boolean true, not the string "true".
        JsonNode unacknowledged = null;
        for (JsonNode parameter : api.at("/paths/~1api~1v1~1operations/get/parameters")) {
            if (parameter.get("name").asString().equals("unacknowledged")) {
                unacknowledged = parameter.get("schema");
            }
        }
        assertThat(unacknowledged).isNotNull();
        assertThat(unacknowledged.get("type").asString()).isEqualTo("boolean");
        assertThat(unacknowledged.get("enum")).hasSize(1);
        assertThat(unacknowledged.at("/enum/0").isBoolean()).isTrue();
        assertThat(unacknowledged.at("/enum/0").booleanValue()).isTrue();
        assertThat(unacknowledged.get("default").isBoolean()).isTrue();
        assertThat(strings(api.at("/components/schemas/OperationResource/required")))
                .containsExactlyInAnyOrder("kind", "id", "href");
        assertThat(strings(api.at("/components/schemas/IssueOperationRequest/required")))
                .containsExactlyInAnyOrder("kind", "department");
        assertThat(strings(api.at("/components/schemas/LookupSampleRequest/required")))
                .containsExactly("accessionNo");
        // D40 (S1.13b): the patient code is optional; left empty, a new patient gets a generated code.
        JsonNode register = api.at("/components/schemas/RegisterSampleRequest");
        assertThat(strings(register.get("required")))
                .containsExactlyInAnyOrder("department", "sex", "ageBand", "region", "receivedAt");
        assertThat(register.at("/properties/patientCode/description").asString())
                .contains("Leave empty to create a new patient; a code will be generated");

        Map<String, List<String>> statuses = Map.of(
                "/paths/~1api~1v1~1operations/post/responses",
                List.of("201", "400", "401", "403", "409"),
                "/paths/~1api~1v1~1operations/get/responses",
                List.of("200", "400", "401", "403", "404"),
                "/paths/~1api~1v1~1operations~1{key}/get/responses",
                List.of("200", "401", "403", "404"),
                "/paths/~1api~1v1~1operations~1{key}~1heartbeat/post/responses",
                List.of("204", "401", "403", "404"),
                // M1.5b: the conditional abandon's refused values are a 400 field error.
                "/paths/~1api~1v1~1operations~1{key}~1abandon/post/responses",
                List.of("200", "400", "401", "403", "404"),
                "/paths/~1api~1v1~1operations~1{key}~1ack/post/responses",
                List.of("200", "401", "403", "404", "409"),
                "/paths/~1api~1v1~1samples~1lookup/post/responses",
                List.of("200", "400", "401", "403", "404"),
                "/paths/~1api~1v1~1samples~1{id}/get/responses",
                List.of("200", "401", "403", "404"));
        statuses.forEach((pointer, expected) ->
                assertThat(api.at(pointer).propertyNames()).as(pointer).containsExactlyInAnyOrderElementsOf(expected));
        assertThat(api.at("/paths/~1api~1v1~1operations/post/responses/201/content/application~1json/schema/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/Operation");
        assertThat(api.at("/paths/~1api~1v1~1operations/get/responses/200/content/application~1json/schema/items/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/Operation");
        assertThat(api.at("/paths/~1api~1v1~1samples~1{id}/get/responses/200/content/application~1json/schema/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/Sample");
        // M1.5b: the conditional abandon's one value, a boolean true (not the string "true"), and no default.
        JsonNode ifInactive = null;
        for (JsonNode parameter : api.at("/paths/~1api~1v1~1operations~1{key}~1abandon/post/parameters")) {
            if (parameter.get("name").asString().equals("ifInactive")) {
                ifInactive = parameter;
            }
        }
        assertThat(ifInactive).isNotNull();
        assertThat(ifInactive.get("in").asString()).isEqualTo("query");
        assertThat(ifInactive.has("required") && ifInactive.get("required").asBoolean())
                .as("optional")
                .isFalse();
        assertThat(ifInactive.at("/schema/type").asString()).isEqualTo("boolean");
        assertThat(ifInactive.at("/schema/enum")).hasSize(1);
        assertThat(ifInactive.at("/schema/enum/0").isBoolean()).isTrue();
        assertThat(ifInactive.at("/schema/enum/0").booleanValue()).isTrue();
        assertThat(ifInactive.at("/schema").has("default")).isFalse();
        assertThat(problemRef(api.at("/paths/~1api~1v1~1operations~1{key}~1abandon/post/responses/400")))
                .isEqualTo(VALIDATION_PROBLEM);
        // M1.5a: the heartbeat has no request body and its 204 has no content.
        JsonNode heartbeat = api.at("/paths/~1api~1v1~1operations~1{key}~1heartbeat/post");
        assertThat(heartbeat.has("requestBody")).isFalse();
        assertThat(heartbeat.at("/responses/204").has("content")).isFalse();
    }

    /**
     * M1.6a: the later saves of a cancelled save (its path, its one parameter, its statuses and its two schemas) and
     * the list's second mode ({@code recentlyAbandoned} with a {@code kind}).
     */
    @Test
    void theLaterSavesAndTheRecentlyAbandonedListAreDocumented() throws Exception {
        JsonNode api = apiDocs();

        JsonNode laterSaves = api.at("/paths/~1api~1v1~1operations~1{key}~1later-saves/get");
        assertThat(laterSaves.get("operationId").asString()).isEqualTo("listLaterSaves");
        assertThat(laterSaves.get("responses").propertyNames())
                .containsExactlyInAnyOrder("200", "401", "403", "404", "409");
        assertThat(laterSaves
                        .at("/responses/200/content/application~1json/schema/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/LaterSaves");
        for (String status : List.of("403", "404", "409")) {
            assertThat(problemRef(laterSaves.at("/responses/" + status)))
                    .as(status)
                    .isEqualTo(PROBLEM);
        }
        assertThat(laterSaves.get("parameters"))
                .as("the key only: no query parameter")
                .hasSize(1);
        assertThat(laterSaves.at("/parameters/0/name").asString()).isEqualTo("key");
        assertThat(laterSaves.at("/parameters/0/in").asString()).isEqualTo("path");
        assertThat(laterSaves.at("/parameters/0/schema/format").asString()).isEqualTo("uuid");
        assertThat(laterSaves.has("requestBody")).isFalse();
        assertThat(laterSaves.get("description").asString())
                .contains("at most five")
                .contains("ABANDONED");

        JsonNode answer = api.at("/components/schemas/LaterSaves");
        assertThat(strings(answer.get("required"))).containsExactlyInAnyOrder("saves", "more");
        assertThat(answer.get("properties").propertyNames()).containsExactlyInAnyOrder("saves", "more");
        assertThat(answer.at("/properties/saves/type").asString()).isEqualTo("array");
        assertThat(answer.at("/properties/saves/items/$ref").asString()).isEqualTo("#/components/schemas/LaterSave");
        assertThat(answer.at("/properties/more/type").asString()).isEqualTo("boolean");
        JsonNode save = api.at("/components/schemas/LaterSave");
        assertThat(strings(save.get("required"))).containsExactlyInAnyOrder("savedAt", "resource");
        assertThat(save.get("properties").propertyNames()).containsExactlyInAnyOrder("savedAt", "resource");
        assertThat(save.at("/properties/savedAt/type").asString()).isEqualTo("string");
        assertThat(save.at("/properties/savedAt/format").asString()).isEqualTo("date-time");
        JsonNode resource = save.at("/properties/resource");
        assertThat(resource.has("$ref")).isFalse();
        assertThat(resource.get("anyOf")).hasSize(2);
        assertThat(resource.at("/anyOf/0/$ref").asString()).isEqualTo("#/components/schemas/OperationResource");
        assertThat(resource.at("/anyOf/1/type").asString()).isEqualTo("null");

        // The list: statuses unchanged, two new optional query parameters.
        JsonNode list = api.at("/paths/~1api~1v1~1operations/get");
        assertThat(list.get("responses").propertyNames()).containsExactlyInAnyOrder("200", "400", "401", "403", "404");
        assertThat(problemRef(list.at("/responses/400"))).isEqualTo(VALIDATION_PROBLEM);
        Map<String, JsonNode> parameters = new HashMap<>();
        for (JsonNode parameter : list.get("parameters")) {
            parameters.put(parameter.get("name").asString(), parameter);
        }
        assertThat(parameters.keySet())
                .containsExactlyInAnyOrder("department", "unacknowledged", "recentlyAbandoned", "kind");
        JsonNode recentlyAbandoned = parameters.get("recentlyAbandoned");
        assertThat(recentlyAbandoned.get("in").asString()).isEqualTo("query");
        assertThat(recentlyAbandoned.has("required")
                        && recentlyAbandoned.get("required").asBoolean())
                .as("optional")
                .isFalse();
        assertThat(recentlyAbandoned.at("/schema/type").asString()).isEqualTo("boolean");
        assertThat(recentlyAbandoned.at("/schema/enum")).hasSize(1);
        assertThat(recentlyAbandoned.at("/schema/enum/0").isBoolean()).isTrue();
        assertThat(recentlyAbandoned.at("/schema/enum/0").booleanValue()).isTrue();
        assertThat(recentlyAbandoned.at("/schema").has("default")).isFalse();
        assertThat(recentlyAbandoned.get("description").asString()).contains("30 minutes");
        JsonNode kind = parameters.get("kind");
        assertThat(kind.get("in").asString()).isEqualTo("query");
        assertThat(kind.has("required") && kind.get("required").asBoolean())
                .as("optional")
                .isFalse();
        assertThat(kind.at("/schema/type").asString()).isEqualTo("string");
        assertThat(strings(kind.at("/schema/enum")))
                .containsExactlyInAnyOrder("sample", "result", "qc_run", "qc_corrective_action");
    }

    /**
     * M1.6a: a real answer of the later saves (one save, with its record) and a real recently abandoned list validate
     * against the described schemas. The caller is a synthetic Serology data-entry user of its own.
     */
    @Test
    void realLaterSavesAndRecentlyAbandonedAnswersValidateAgainstTheDescribedSchemas() throws Exception {
        JsonNode api = apiDocs();
        RequestPostProcessor writer = serologyDataEntry("openapi.later.saves" + Long.toString(System.nanoTime(), 36));
        String cancelled = issuedKey(writer, "sample");
        assertThat(mockMvc.perform(post("/api/v1/operations/" + cancelled + "/abandon")
                                .with(writer))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        assertThat(mockMvc.perform(
                                post("/api/v1/operations/" + cancelled + "/ack").with(writer))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        String saved = issuedKey(writer, "sample");
        MvcResult created = mockMvc.perform(post("/api/v1/samples")
                        .with(writer)
                        .header("Idempotency-Key", saved)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"department":"serology","sex":"F","ageBand":"25-34",
                                 "region":4,"receivedAt":"2026-11-16T14:00:00Z"}
                                """))
                .andReturn();
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);

        MvcResult later = mockMvc.perform(
                        get("/api/v1/operations/" + cancelled + "/later-saves").with(writer))
                .andReturn();
        MvcResult recent = mockMvc.perform(
                        get("/api/v1/operations?department=serology&recentlyAbandoned=true&kind=sample")
                                .with(writer))
                .andReturn();

        assertThat(later.getResponse().getStatus()).isEqualTo(200);
        JsonNode answer = jsonMapper.readTree(later.getResponse().getContentAsString());
        assertThat(answer.get("saves")).hasSize(1);
        assertThat(answer.at("/saves/0/resource").isObject()).isTrue();
        assertThat(validate(api, "LaterSaves", answer)).isEmpty();
        tools.jackson.databind.node.ObjectNode withoutRecord =
                (tools.jackson.databind.node.ObjectNode) answer.deepCopy();
        ((tools.jackson.databind.node.ObjectNode) withoutRecord.at("/saves/0")).putNull("resource");
        assertThat(validate(api, "LaterSaves", withoutRecord))
                .as("a save without its record (no read permission)")
                .isEmpty();
        tools.jackson.databind.node.ObjectNode broken = (tools.jackson.databind.node.ObjectNode) answer.deepCopy();
        ((tools.jackson.databind.node.ObjectNode) broken.at("/saves/0")).putNull("savedAt");
        assertThat(validate(api, "LaterSaves", broken))
                .as("the schema is really checked")
                .isNotEmpty();

        assertThat(recent.getResponse().getStatus()).isEqualTo(200);
        JsonNode listed = jsonMapper.readTree(recent.getResponse().getContentAsString());
        assertThat(listed).hasSize(1);
        assertThat(listed.at("/0/key").asString()).isEqualTo(cancelled);
        assertThat(validate(api, "Operation", listed.get(0))).isEmpty();
    }

    /** {@code POST /api/v1/operations} for {@code kind} in Serology as {@code writer}; the new key. */
    private String issuedKey(RequestPostProcessor writer, String kind) throws Exception {
        MvcResult issued = mockMvc.perform(post("/api/v1/operations")
                        .with(writer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"" + kind + "\",\"department\":\"serology\"}"))
                .andReturn();
        assertThat(issued.getResponse().getStatus())
                .as(issued.getResponse().getContentAsString())
                .isEqualTo(201);
        return jsonMapper
                .readTree(issued.getResponse().getContentAsString())
                .get("key")
                .asString();
    }

    /**
     * S3b.13 (U2 review): the antibiotic reference list for any signed-in user (200 and 401 only), with every property
     * required, the AWaRe group an enum, and a description stating a fixed order that ranks nothing.
     */
    @Test
    void theAntibioticReferenceListIsDocumented() throws Exception {
        JsonNode api = apiDocs();

        JsonNode list = api.at("/paths/~1api~1v1~1config~1antibiotics/get");
        assertThat(list.get("operationId").asString()).isEqualTo("listAntibiotics");
        assertThat(list.has("parameters")).as("no parameters").isFalse();
        assertThat(list.get("responses").propertyNames()).containsExactlyInAnyOrder("200", "401");
        assertThat(list.at("/responses/200/content/application~1json/schema/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/AntibioticReferenceList");
        assertThat(list.get("description").asString())
                .contains("fixed order")
                .contains("ranks nothing")
                .doesNotContainIgnoringCase("recommend");

        JsonNode reference = api.at("/components/schemas/AntibioticReferenceList");
        assertThat(strings(reference.get("required"))).containsExactlyInAnyOrder("edition", "antibiotics");
        assertThat(reference.get("properties").propertyNames()).containsExactlyInAnyOrder("edition", "antibiotics");
        assertThat(reference.at("/properties/antibiotics/items/$ref").asString())
                .isEqualTo("#/components/schemas/AntibioticReference");
        JsonNode antibiotic = api.at("/components/schemas/AntibioticReference");
        assertThat(strings(antibiotic.get("required")))
                .containsExactlyInAnyOrder("code", "name", "awareGroup", "active");
        assertThat(antibiotic.get("properties").propertyNames())
                .containsExactlyInAnyOrder("code", "name", "awareGroup", "active");
        assertThat(strings(antibiotic.at("/properties/awareGroup/enum"))).containsExactly("ACCESS", "WATCH", "RESERVE");
        assertThat(antibiotic.at("/properties/active/type").asString()).isEqualTo("boolean");
    }

    /**
     * Main-application plan, stage 6, M6.9 (finding 12): the organism list and the susceptibility cards declare no
     * parameter, so the order is the release's and no caller can ask for another. Read from the contract, so a parameter
     * fails here whatever its default does. Also pinned: 200 and 401 only, each schema's required and declared
     * properties, the release number and {@code confirmed} nullable (null while no release is stored), no property
     * named after a code system of the code maps, and no D51 wording in any description.
     */
    @Test
    void theOrganismAndCardReferenceListsDeclareNoParameters() throws Exception {
        JsonNode api = apiDocs();

        Map<String, String> lists = Map.of(
                "~1api~1v1~1config~1organisms", "OrganismReferenceList",
                "~1api~1v1~1config~1ast-cards", "AstCardReferenceList");
        List<String> descriptions = new ArrayList<>();
        for (Map.Entry<String, String> list : lists.entrySet()) {
            JsonNode operation = api.at("/paths/" + list.getKey() + "/get");
            assertThat(operation.isObject()).as(list.getKey()).isTrue();
            assertThat(operation.has("parameters"))
                    .as("%s: no parameters", list.getKey())
                    .isFalse();
            assertThat(operation.get("responses").propertyNames())
                    .as(list.getKey())
                    .containsExactlyInAnyOrder("200", "401");
            assertThat(operation
                            .at("/responses/200/content/application~1json/schema/$ref")
                            .asString())
                    .isEqualTo("#/components/schemas/" + list.getValue());
            descriptions.add(operation.get("description").asString());
        }
        assertThat(api.at("/paths/~1api~1v1~1config~1organisms/get/operationId").asString())
                .isEqualTo("listOrganisms");
        assertThat(api.at("/paths/~1api~1v1~1config~1ast-cards/get/operationId").asString())
                .isEqualTo("listAstCards");

        Map<String, List<String>> schemas = new java.util.LinkedHashMap<>();
        schemas.put("OrganismReferenceList", List.of("release", "confirmed", "organisms"));
        schemas.put("OrganismReference", List.of("code", "name", "group", "kind", "gram", "active", "replacedBy"));
        schemas.put("OrganismGroupReference", List.of("code", "labelParts", "active"));
        schemas.put("ReferenceLabelPart", List.of("text", "italic"));
        schemas.put("AstCardReferenceList", List.of("release", "confirmed", "cards"));
        schemas.put("AstCardReference", List.of("code", "name", "active", "groups", "entries"));
        schemas.put(
                "AstCardEntryReference", List.of("position", "kind", "antibioticCode", "screenTestCode", "urineOnly"));
        for (Map.Entry<String, List<String>> schema : schemas.entrySet()) {
            JsonNode described = api.at("/components/schemas/" + schema.getKey());
            assertThat(strings(described.get("required")))
                    .as(schema.getKey())
                    .containsExactlyInAnyOrderElementsOf(schema.getValue());
            assertThat(described.get("properties").propertyNames())
                    .as(schema.getKey())
                    .containsExactlyInAnyOrderElementsOf(schema.getValue());
            descriptions.add(described.get("description").asString());
            for (String property : schema.getValue()) {
                JsonNode description = described.at("/properties/" + property + "/description");
                if (description.isString()) {
                    descriptions.add(description.asString());
                }
                String plain = property.toLowerCase(Locale.ROOT);
                assertThat(List.of("whonet", "vitek", "disalab", "glass", "external", "mapped"))
                        .as("%s.%s is not named after a code system", schema.getKey(), property)
                        .noneMatch(plain::contains);
            }
        }
        for (String list : List.of("OrganismReferenceList", "AstCardReferenceList")) {
            assertThat(strings(api.at("/components/schemas/" + list + "/properties/release/type")))
                    .as(list)
                    .containsExactlyInAnyOrder("integer", "null");
            assertThat(strings(api.at("/components/schemas/" + list + "/properties/confirmed/type")))
                    .as(list)
                    .containsExactlyInAnyOrder("boolean", "null");
        }
        assertThat(strings(api.at("/components/schemas/AstCardEntryReference/properties/kind/enum")))
                .containsExactly("ANTIBIOTIC", "SCREEN");
        assertThat(strings(api.at("/components/schemas/OrganismReference/properties/gram/enum")))
                .containsExactly("NEGATIVE", "POSITIVE", "YEAST", "OTHER");

        java.util.regex.Pattern d51 = d51Words();
        assertThat(descriptions).hasSizeGreaterThan(20);
        assertThat(descriptions)
                .as("no description names an antibiotic as a choice, ranks antibiotics or gives advice (D51)")
                .noneMatch(text -> d51.matcher(text).find());
    }

    /** The shared D51 lists ({@code src/test/resources/d51}), one alternative per line, joined, case-insensitive. */
    private static java.util.regex.Pattern d51Words() throws java.io.IOException {
        List<String> alternatives = new ArrayList<>();
        for (String file : List.of("banned-words.txt", "treatment-words.txt")) {
            for (String line :
                    java.nio.file.Files.readAllLines(java.nio.file.Path.of("src/test/resources/d51", file))) {
                String stripped = line.strip();
                if (!stripped.isEmpty() && !stripped.startsWith("#")) {
                    alternatives.add(stripped);
                }
            }
        }
        assertThat(alternatives).isNotEmpty();
        return java.util.regex.Pattern.compile(
                String.join("|", alternatives), java.util.regex.Pattern.CASE_INSENSITIVE);
    }

    /**
     * S3b.2: the facility list, the facility code a registration sends (optional in the schema: the department's config
     * decides), the facility a sample shows (a nullable object) and the department's facilityRequired flag. S3b.14: a
     * result has no facility of its own.
     */
    @Test
    void facilitiesAndTheSampleFacilityAreDocumented() throws Exception {
        JsonNode api = apiDocs();

        JsonNode facility = api.at("/components/schemas/Facility");
        assertThat(strings(facility.get("required"))).containsExactlyInAnyOrder("code", "name", "region", "active");
        JsonNode list = api.at("/paths/~1api~1v1~1facilities/get");
        assertThat(list.at("/responses/200/content/application~1json/schema/items/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/Facility");
        assertThat(list.get("responses").propertyNames()).containsExactlyInAnyOrder("200", "400", "401");
        assertThat(list.at("/parameters/0/name").asString()).isEqualTo("include");
        assertThat(strings(list.at("/parameters/0/schema/enum"))).containsExactly("inactive");

        JsonNode register = api.at("/components/schemas/RegisterSampleRequest");
        assertThat(strings(register.get("required"))).doesNotContain("facilityCode");
        assertThat(strings(register.at("/properties/facilityCode/type"))).containsExactlyInAnyOrder("string", "null");

        JsonNode sample = api.at("/components/schemas/Sample");
        assertThat(strings(sample.get("required"))).contains("facility");
        JsonNode sampleFacility = sample.at("/properties/facility");
        assertThat(sampleFacility.has("$ref")).isFalse();
        assertThat(sampleFacility.at("/anyOf/0/$ref").asString()).isEqualTo("#/components/schemas/SampleFacility");
        assertThat(sampleFacility.at("/anyOf/1/type").asString()).isEqualTo("null");
        assertThat(strings(api.at("/components/schemas/SampleFacility/required")))
                .containsExactlyInAnyOrder("code", "name");

        // S3b.14 (D87): the result page takes the facility from the sample lookup; a result carries none.
        JsonNode resultProperties = api.at("/components/schemas/Result/properties");
        assertThat(resultProperties.isObject())
                .as("the Result schema is documented")
                .isTrue();
        assertThat(resultProperties.propertyNames()).contains("accessionNo").doesNotContain("facility");

        assertThat(strings(api.at("/components/schemas/Department/required")))
                .containsExactlyInAnyOrder("code", "name", "facilityRequired", "qcConfigured");
        assertThat(api.at("/components/schemas/Department/properties/qcConfigured/type")
                        .asString())
                .as("S3.6a")
                .isEqualTo("boolean");
    }

    @Test
    void problemDetailsSchemasFollowRfc9457WithTheFieldErrorsExtension() throws Exception {
        JsonNode api = apiDocs();

        JsonNode problem = api.at("/components/schemas/Problem");
        assertThat(problem.get("type").asString()).isEqualTo("object");
        assertThat(problem.get("properties").propertyNames())
                .containsExactlyInAnyOrder("type", "title", "status", "detail", "instance");
        assertThat(problem.at("/properties/status/type").asString()).isEqualTo("integer");
        assertThat(strings(problem.get("required"))).containsExactlyInAnyOrder("title", "status");
        assertThat(problem.at("/properties/type").has("default"))
                .as("no default: generated clients must keep `type` optional (Spring omits about:blank)")
                .isFalse();
        assertThat(problem.at("/properties/type/description").asString()).contains("about:blank");
        assertThat(problem.get("additionalProperties").asBoolean())
                .as("RFC 9457 allows extension members")
                .isTrue();

        JsonNode validation = api.at("/components/schemas/ValidationProblem/allOf");
        assertThat(validation).hasSize(2);
        assertThat(validation.at("/0/$ref").asString()).isEqualTo(PROBLEM);
        assertThat(strings(validation.at("/1/required"))).containsExactly("errors");
        assertThat(validation.at("/1/properties/errors/type").asString()).isEqualTo("array");
        assertThat(validation.at("/1/properties/errors/items/$ref").asString())
                .isEqualTo("#/components/schemas/ProblemFieldError");

        JsonNode fieldError = api.at("/components/schemas/ProblemFieldError");
        assertThat(fieldError.get("properties").propertyNames()).containsExactlyInAnyOrder("field", "message");
        assertThat(strings(fieldError.get("required"))).containsExactlyInAnyOrder("field", "message");
    }

    @Test
    void loginDocumentsItsErrorResponsesAsProblemDetails() throws Exception {
        JsonNode responses = apiDocs().at("/paths/~1api~1v1~1auth~1login/post/responses");

        assertThat(responses.propertyNames()).containsExactlyInAnyOrder("200", "400", "401", "429", "503");
        assertThat(problemRef(responses.get("400"))).isEqualTo(VALIDATION_PROBLEM);
        for (String status : List.of("401", "429", "503")) {
            assertThat(problemRef(responses.get(status))).as(status).isEqualTo(PROBLEM);
        }
        for (String status : List.of("429", "503")) {
            assertThat(responses
                            .at("/" + status + "/headers/Retry-After/schema/type")
                            .asString())
                    .as(status + " Retry-After")
                    .isEqualTo("integer");
        }
    }

    /**
     * M1.5b: a real answer of the conditional abandon for a save still being tried (ISSUED, active) validates against
     * the described schema. The caller is a synthetic Serology data-entry user of its own.
     */
    @Test
    void aRealConditionalIssuedAnswerValidatesAgainstTheDescribedSchema() throws Exception {
        tools.jackson.databind.node.ObjectNode document = jsonMapper.createObjectNode();
        document.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        document.put("$ref", "#/components/schemas/Operation");
        document.set("components", apiDocs().get("components"));
        com.networknt.schema.Schema operationSchema = com.networknt.schema.SchemaRegistry.withDialect(
                        com.networknt.schema.dialect.Dialects.getDraft202012())
                .getSchema(document);
        RequestPostProcessor writer = serologyDataEntry("openapi.serology.conditional");
        String key = jsonMapper
                .readTree(mockMvc.perform(post("/api/v1/operations")
                                .with(writer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"kind\":\"result\",\"department\":\"serology\"}"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("key")
                .asString();

        MvcResult answered = mockMvc.perform(post("/api/v1/operations/" + key + "/abandon?ifInactive=true")
                        .with(writer))
                .andReturn();

        assertThat(answered.getResponse().getStatus()).isEqualTo(200);
        JsonNode conditional = jsonMapper.readTree(answered.getResponse().getContentAsString());
        assertThat(conditional.get("status").asString()).isEqualTo("ISSUED");
        assertThat(conditional.get("active").booleanValue()).isTrue();
        assertThat(operationSchema.validate(conditional)).isEmpty();
        tools.jackson.databind.node.ObjectNode broken = (tools.jackson.databind.node.ObjectNode) conditional.deepCopy();
        broken.put("active", "yes");
        assertThat(operationSchema.validate(broken))
                .as("the schema is really checked")
                .isNotEmpty();
    }

    /**
     * Codex S1.13b backend round 1: what the API sends validates against the description the client is generated
     * from, including an ISSUED operation whose {@code resource} and outcome fields are null, a COMPLETED one with its
     * resource, and the list. Validated with JSON Schema 2020-12 (the dialect of OpenAPI 3.1). The caller is a
     * synthetic Serology data-entry user (grants from the database, as for every request).
     */
    @Test
    void realOperationsValidateAgainstTheDescribedSchema() throws Exception {
        tools.jackson.databind.node.ObjectNode document = jsonMapper.createObjectNode();
        document.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        document.put("$ref", "#/components/schemas/Operation");
        document.set("components", apiDocs().get("components"));
        com.networknt.schema.Schema operationSchema = com.networknt.schema.SchemaRegistry.withDialect(
                        com.networknt.schema.dialect.Dialects.getDraft202012())
                .getSchema(document);
        RequestPostProcessor writer = serologyDataEntry();

        JsonNode issued = jsonMapper.readTree(mockMvc.perform(post("/api/v1/operations")
                        .with(writer)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kind\":\"sample\",\"department\":\"serology\"}"))
                .andReturn()
                .getResponse()
                .getContentAsString());
        String key = issued.get("key").asString();
        JsonNode listed = jsonMapper.readTree(
                mockMvc.perform(get("/api/v1/operations?department=serology").with(writer))
                        .andReturn()
                        .getResponse()
                        .getContentAsString());
        MvcResult created = mockMvc.perform(post("/api/v1/samples")
                        .with(writer)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"department":"serology","sex":"F","ageBand":"25-34",
                                 "region":4,"receivedAt":"2026-11-16T14:00:00Z"}
                                """))
                .andReturn();
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        JsonNode completed = jsonMapper.readTree(
                mockMvc.perform(get("/api/v1/operations/" + key).with(writer))
                        .andReturn()
                        .getResponse()
                        .getContentAsString());

        assertThat(issued.get("status").asString()).isEqualTo("ISSUED");
        assertThat(issued.get("resource").isNull()).isTrue();
        assertThat(completed.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(completed.get("resource").isObject()).isTrue();
        assertThat(listed).hasSize(1);
        for (JsonNode operation : List.of(issued, listed.get(0), completed)) {
            assertThat(operationSchema.validate(operation))
                    .as("%s operation", operation.get("status").asString())
                    .isEmpty();
        }
        tools.jackson.databind.node.ObjectNode broken = (tools.jackson.databind.node.ObjectNode) issued.deepCopy();
        broken.put("resource", "not an object");
        assertThat(operationSchema.validate(broken))
                .as("the schema is really checked")
                .isNotEmpty();
    }

    /**
     * S2.5: real metric and dashboard answers validate against the described {@code MetricResult} and
     * {@code DepartmentDashboard} schemas (JSON Schema 2020-12), for every metric kind and grouping, and the 503 of a
     * QC metric while QC results are being prepared is documented with {@code Retry-After}.
     */
    @Test
    void realMetricAndDashboardAnswersValidateAgainstTheDescribedSchema() throws Exception {
        JsonNode api = apiDocs();
        com.networknt.schema.Schema metricSchema = componentSchema(api, "MetricResult");
        com.networknt.schema.Schema dashboardSchema = componentSchema(api, "DepartmentDashboard");
        RequestPostProcessor reader = serologyDashboardReader();
        List<String> queries = List.of(
                "results.volume?department=serology&compare=previous",
                "results.volume?department=serology&groupBy=day&range=7d",
                "results.volume?department=serology&groupBy=week&range=quarter&compare=previous",
                "results.volume?department=serology&range=year",
                "results.positivity_rate?department=serology&test=dengue_igm&groupBy=week&compare=previous",
                "results.positivity_rate?department=serology&test=dengue_ns1&groupBy=week&compare=previous",
                "results.abnormal_rate?department=serology&groupBy=region",
                "results.tat_median?department=serology&groupBy=test&compare=previous",
                "results.tat_p90?department=serology",
                "qc.status?department=serology&groupBy=test",
                "qc.violations?department=serology&groupBy=week",
                "qc.precision?department=serology");
        // The rollup and QC preparation at startup run in the background: wait (bounded) until both are done.
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
        while (mockMvc.perform(get("/api/v1/departments/serology/dashboard").with(reader))
                                .andReturn()
                                .getResponse()
                                .getStatus()
                        == 503
                && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        while (mockMvc.perform(get("/api/v1/metrics/qc.status?department=serology")
                                        .with(reader))
                                .andReturn()
                                .getResponse()
                                .getStatus()
                        == 503
                && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        for (String query : queries) {
            MvcResult answer = mockMvc.perform(get("/api/v1/metrics/" + query).with(reader))
                    .andReturn();
            assertThat(answer.getResponse().getStatus()).as(query).isEqualTo(200);
            JsonNode metric = jsonMapper.readTree(answer.getResponse().getContentAsString());
            assertThat(metricSchema.validate(metric)).as(query).isEmpty();
        }
        MvcResult dashboard = mockMvc.perform(
                        get("/api/v1/departments/serology/dashboard").with(reader))
                .andReturn();
        assertThat(dashboard.getResponse().getStatus()).isEqualTo(200);
        JsonNode body = jsonMapper.readTree(dashboard.getResponse().getContentAsString());
        assertThat(dashboardSchema.validate(body)).isEmpty();
        tools.jackson.databind.node.ObjectNode broken = (tools.jackson.databind.node.ObjectNode) body.deepCopy();
        broken.put("kpis", "not a list");
        assertThat(dashboardSchema.validate(broken))
                .as("the schema is really checked")
                .isNotEmpty();

        JsonNode metric = api.at("/paths/~1api~1v1~1metrics~1{metric}/get");
        assertThat(metric.get("operationId").asString()).isEqualTo("getMetric");
        Map<String, String> parameters = new HashMap<>();
        metric.get("parameters")
                .forEach(parameter -> parameters.put(
                        parameter.get("name").asString(),
                        parameter.get("description").asString()));
        assertThat(parameters.get("groupBy"))
                .as("the accepted conventions, as the S2.5 review asked")
                .contains("qc.precision: no grouping")
                .contains("(not region)");
        assertThat(parameters.get("compare")).contains("results.* metrics only");
        assertThat(parameters.get("from")).contains("2000-01-01 to 2099-12-31").contains("at most 366 days");
        assertThat(parameters.get("to")).contains("2000-01-01 to 2099-12-31").contains("counting both");
        assertThat(metric.at("/responses/503/headers").has("Retry-After")).isTrue();
        assertThat(problemRef(metric.at("/responses/503"))).isEqualTo(PROBLEM);
        assertThat(problemRef(metric.at("/responses/400"))).isEqualTo(VALIDATION_PROBLEM);
        JsonNode dashboardOperation = api.at("/paths/~1api~1v1~1departments~1{code}~1dashboard/get");
        assertThat(dashboardOperation.get("operationId").asString()).isEqualTo("getDepartmentDashboard");
        assertThat(strings(api.at("/components/schemas/DashboardQcSection/required")))
                .containsExactlyInAnyOrder("available", "state", "result");
        // S2.16: where the data starts, a required, nullable date on results.* and qc.* answers alike (null on qc.*);
        // the AMR metrics do not have it.
        assertThat(strings(api.at("/components/schemas/MetricResult/required"))).contains("dataFrom");
        JsonNode dataFrom = api.at("/components/schemas/MetricResult/properties/dataFrom");
        assertThat(strings(dataFrom.get("type"))).containsExactlyInAnyOrder("string", "null");
        assertThat(dataFrom.get("format").asString()).isEqualTo("date");
        assertThat(api.at("/components/schemas/AmrMetricResult/properties").has("dataFrom"))
                .isFalse();
    }

    /** S3b.9a: the AMR metric operations, their paths, groupings and errors. */
    private static final Map<String, List<String>> AMR_OPERATIONS = Map.of(
            "getAmrCultures", List.of("amr.cultures", "month", "facility", "specimen"),
            "getAmrPositivity", List.of("amr.positivity", "specimen", "month", "facility"),
            "getAmrContamination", List.of("amr.contamination", "month", "facility"),
            "getAmrPriorityResistance", List.of("amr.priority_resistance", "month", "facility"),
            "getAmrTopOrganisms", List.of("amr.top_organisms", "organism"));

    /**
     * S3b.9a: real AMR metric answers (every metric, without and with each grouping of the metric matrix, nationally
     * and for one facility) and the real Microbiology dashboard validate against the described {@code AmrMetricResult}
     * and {@code DepartmentDashboard} schemas; each AMR operation has its explicit operationId at its literal path, the
     * matrix's groupings as its groupBy enum, a facility parameter and Problem Details for 400, 403 and 404; the
     * dashboard documents its facility parameter. The caller is a synthetic Microbiology data-entry user; the culture
     * is a fresh synthetic row in a far-future month no other test uses.
     */
    @Test
    void realAmrMetricAndMicrobiologyDashboardAnswersValidateAgainstTheDescribedSchemas() throws Exception {
        JsonNode api = apiDocs();
        com.networknt.schema.Schema amrSchema = componentSchema(api, "AmrMetricResult");
        com.networknt.schema.Schema dashboardSchema = componentSchema(api, "DepartmentDashboard");
        UUID micro = gy.gov.moh.nphrl.labplatform.config.SeededDepartments.MICRO_ID;
        RequestPostProcessor reader = microDashboardReader();
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        java.time.Instant receivedAt = java.time.Instant.parse("2094-06-10T13:00:00Z");
        java.security.SecureRandom random = new java.security.SecureRandom();
        StringBuilder patientCode = new StringBuilder("P-");
        for (int i = 0; i < 6; i++) {
            patientCode.append("23456789ABCDEFGHJKMNPQRSTUVWXYZ".charAt(random.nextInt(31)));
        }
        UUID sample = fixtures.sample(
                micro,
                fixtures.patient(patientCode.toString()),
                "NPHRL-940610-%04d".formatted(random.nextInt(10_000)),
                receivedAt);
        UUID test = jdbc.sql("SELECT id FROM test_definition WHERE department_id = :department AND code = 'culture'")
                .param("department", micro)
                .query(UUID.class)
                .single();
        String attributes =
                "{\"specimen\": \"BLOOD\", \"category\": \"ORGANISM_ISOLATED\", \"isolates\": [{\"organism\":"
                        + " \"KLEBSIELLA_PNEUMONIAE\", \"screen_complete\": true, \"phenotypes\": [\"CRE\"]}]}";
        UUID result = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, interpretation, attributes, status, entered_by, entered_at,
                                            released_at)
                        SELECT :id, :sample, :department, t.id, t.current_form_schema_id, :receivedAt,
                               'ORGANISM_ISOLATED', CAST(:attributes AS jsonb), 'ENTERED', :enteredBy, :receivedAt,
                               :receivedAt
                        FROM test_definition t WHERE t.id = :test
                        """)
                .param("enteredBy", fixtures.user("openapi.micro.entry." + Long.toString(System.nanoTime(), 36)))
                .param("id", result)
                .param("sample", sample)
                .param("department", micro)
                .param("test", test)
                .param("receivedAt", SqlFixtures.utc(receivedAt))
                .param("attributes", attributes)
                .update();
        fixtures.resultIsolate(micro, result, 1);
        String period = "department=micro&from=2094-06-01&to=2094-06-30";

        for (Map.Entry<String, List<String>> entry : AMR_OPERATIONS.entrySet()) {
            String metric = entry.getValue().get(0);
            List<String> groupings =
                    entry.getValue().subList(1, entry.getValue().size());
            JsonNode operation = api.at("/paths/~1api~1v1~1metrics~1" + metric + "/get");
            assertThat(operation.get("operationId").asString()).as(metric).isEqualTo(entry.getKey());
            Map<String, JsonNode> parameters = new HashMap<>();
            operation
                    .get("parameters")
                    .forEach(parameter -> parameters.put(parameter.get("name").asString(), parameter));
            assertThat(parameters).as(metric).containsKeys("department", "range", "from", "to", "groupBy", "facility");
            assertThat(strings(parameters.get("groupBy").at("/schema/enum")))
                    .as(metric)
                    .containsExactlyElementsOf(groupings);
            assertThat(problemRef(operation.at("/responses/400"))).isEqualTo(VALIDATION_PROBLEM);
            assertThat(problemRef(operation.at("/responses/403"))).isEqualTo(PROBLEM);
            assertThat(problemRef(operation.at("/responses/404"))).isEqualTo(PROBLEM);
            assertThat(operation
                            .at("/responses/200/content/application~1json/schema/$ref")
                            .asString())
                    .isEqualTo("#/components/schemas/AmrMetricResult");

            List<String> queries = new ArrayList<>();
            queries.add("");
            groupings.forEach(grouping -> queries.add("&groupBy=" + grouping));
            for (String query : queries) {
                for (String facility : List.of("", "&facility=GPH")) {
                    String path = "/api/v1/metrics/" + metric + "?" + period + query + facility;
                    MvcResult answer = mockMvc.perform(get(path).with(reader)).andReturn();
                    assertThat(answer.getResponse().getStatus())
                            .as("%s: %s", path, answer.getResponse().getContentAsString())
                            .isEqualTo(200);
                    JsonNode body = jsonMapper.readTree(answer.getResponse().getContentAsString());
                    assertThat(amrSchema.validate(body)).as(path).isEmpty();
                }
            }
        }
        MvcResult cre = mockMvc.perform(
                        get("/api/v1/metrics/amr.priority_resistance?" + period).with(reader))
                .andReturn();
        assertThat(cre.getResponse().getContentAsString())
                .as("the fixture is counted")
                .contains("\"phenotype\":\"CRE\",\"resistant\":1");

        for (String facility : List.of("", "&facility=GPH")) {
            MvcResult dashboard = mockMvc.perform(
                            get("/api/v1/departments/micro/dashboard?from=2094-06-01&to=2094-06-30" + facility)
                                    .with(reader))
                    .andReturn();
            assertThat(dashboard.getResponse().getStatus())
                    .as(dashboard.getResponse().getContentAsString())
                    .isEqualTo(200);
            JsonNode body = jsonMapper.readTree(dashboard.getResponse().getContentAsString());
            assertThat(dashboardSchema.validate(body)).as(facility).isEmpty();
            assertThat(body.at("/kpis/0/amr/metric").asString()).isEqualTo("amr.cultures");
        }
        JsonNode dashboardOperation = api.at("/paths/~1api~1v1~1departments~1{code}~1dashboard/get");
        List<String> dashboardParameters = new ArrayList<>();
        dashboardOperation
                .get("parameters")
                .forEach(parameter ->
                        dashboardParameters.add(parameter.get("name").asString()));
        assertThat(dashboardParameters).contains("facility");
        assertThat(strings(api.at("/components/schemas/DashboardKpi/required"))).contains("specimen", "amr");
        assertThat(strings(api.at("/components/schemas/AmrPhenotypeShare/required")))
                .contains("notScreened", "tooFewIsolates");
    }

    /**
     * S3b.15: {@code getAmrOrganisms} at its literal path with department, range, from, to and facility (no groupBy),
     * Problem Details for 400, 403 and 404, and {@code AmrOrganismsResult} as its answer; that schema and its nested
     * schemas list every property as required, and each count field's description names its deduplication key. Real
     * answers (nationally and for one facility, one with a culture and one empty) validate against it. The culture is a
     * fresh synthetic row in a far-future month no other test uses.
     */
    @Test
    void theAmrOrganismsOperationAndItsAnswerAreDescribed() throws Exception {
        JsonNode api = apiDocs();
        JsonNode operation = api.at("/paths/~1api~1v1~1metrics~1amr.organisms/get");
        assertThat(operation.get("operationId").asString()).isEqualTo("getAmrOrganisms");
        List<String> parameters = new ArrayList<>();
        operation
                .get("parameters")
                .forEach(parameter -> parameters.add(parameter.get("name").asString()));
        assertThat(parameters).containsExactlyInAnyOrder("department", "range", "from", "to", "facility");
        assertThat(problemRef(operation.at("/responses/400"))).isEqualTo(VALIDATION_PROBLEM);
        assertThat(problemRef(operation.at("/responses/403"))).isEqualTo(PROBLEM);
        assertThat(problemRef(operation.at("/responses/404"))).isEqualTo(PROBLEM);
        assertThat(operation
                        .at("/responses/200/content/application~1json/schema/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/AmrOrganismsResult");

        Map<String, List<String>> required = Map.of(
                "AmrOrganismsResult",
                List.of("metric", "department", "range", "facility", "total", "months", "organisms", "topFive"),
                "AmrSpecimenCounts",
                List.of("all", "blood", "urine", "other"),
                "AmrOrganismMonth",
                List.of("key", "firstDay", "lastDay", "total"),
                "AmrOrganismCounts",
                List.of("code", "name", "total", "byMonth"),
                "AmrTopFive",
                List.of("all", "blood", "urine"));
        for (Map.Entry<String, List<String>> schema : required.entrySet()) {
            JsonNode component = api.at("/components/schemas/" + schema.getKey());
            assertThat(strings(component.get("required")))
                    .as(schema.getKey())
                    .containsExactlyInAnyOrderElementsOf(schema.getValue());
            assertThat(component.get("properties").propertyNames())
                    .as("%s: every property is required", schema.getKey())
                    .containsExactlyInAnyOrderElementsOf(schema.getValue());
        }
        JsonNode counts = api.at("/components/schemas/AmrSpecimenCounts/properties");
        assertThat(counts.at("/all/description").asString()).contains("once per organism");
        assertThat(counts.at("/blood/description").asString()).contains("within blood");
        assertThat(api.at("/components/schemas/AmrOrganismsResult/properties/total/description")
                        .asString())
                .contains("Period keys");
        assertThat(api.at("/components/schemas/AmrOrganismMonth/properties/total/description")
                        .asString())
                .contains("Per-month keys");
        assertThat(api.at("/components/schemas/AmrOrganismCounts/properties/total/description")
                        .asString())
                .contains("Period keys");
        assertThat(api.at("/components/schemas/AmrOrganismCounts/properties/byMonth/description")
                        .asString())
                .contains("Per-month keys");

        com.networknt.schema.Schema organismsSchema = componentSchema(api, "AmrOrganismsResult");
        UUID micro = gy.gov.moh.nphrl.labplatform.config.SeededDepartments.MICRO_ID;
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        java.time.Instant receivedAt = java.time.Instant.parse("2093-03-10T13:00:00Z");
        java.security.SecureRandom random = new java.security.SecureRandom();
        StringBuilder patientCode = new StringBuilder("P-");
        for (int i = 0; i < 6; i++) {
            patientCode.append("23456789ABCDEFGHJKMNPQRSTUVWXYZ".charAt(random.nextInt(31)));
        }
        UUID sample = fixtures.sample(
                micro,
                fixtures.patient(patientCode.toString()),
                "NPHRL-930310-%04d".formatted(random.nextInt(10_000)),
                receivedAt);
        jdbc.sql("UPDATE sample SET facility_id = (SELECT id FROM facility WHERE code = 'GPH') WHERE id = :id")
                .param("id", sample)
                .update();
        UUID result = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, interpretation, attributes, status, entered_by, entered_at,
                                            released_at)
                        SELECT :id, :sample, :department, t.id, t.current_form_schema_id, :receivedAt,
                               'ORGANISM_ISOLATED', CAST(:attributes AS jsonb), 'ENTERED', :enteredBy, :receivedAt,
                               :receivedAt
                        FROM test_definition t WHERE t.department_id = :department AND t.code = 'culture'
                        """)
                .param("enteredBy", fixtures.user("openapi.micro.organisms." + Long.toString(System.nanoTime(), 36)))
                .param("id", result)
                .param("sample", sample)
                .param("department", micro)
                .param("receivedAt", SqlFixtures.utc(receivedAt))
                .param(
                        "attributes",
                        "{\"specimen\": \"BLOOD\", \"category\": \"ORGANISM_ISOLATED\", \"isolates\": [{\"organism\":"
                                + " \"KLEBSIELLA_PNEUMONIAE\", \"screen_complete\": true, \"phenotypes\": [\"CRE\"]}]}")
                .update();
        fixtures.resultIsolate(micro, result, 1);
        RequestPostProcessor reader = microDashboardReader();

        for (String query : List.of(
                "from=2093-02-20&to=2093-04-10",
                "from=2093-02-20&to=2093-04-10&facility=GPH",
                "from=2093-06-01&to=2093-06-30")) {
            String path = "/api/v1/metrics/amr.organisms?department=micro&" + query;
            MvcResult answer = mockMvc.perform(get(path).with(reader)).andReturn();
            assertThat(answer.getResponse().getStatus())
                    .as("%s: %s", path, answer.getResponse().getContentAsString())
                    .isEqualTo(200);
            JsonNode body = jsonMapper.readTree(answer.getResponse().getContentAsString());
            assertThat(organismsSchema.validate(body)).as(path).isEmpty();
            if (query.startsWith("from=2093-02")) {
                assertThat(body.at("/total/all").asLong())
                        .as("the fixture is counted")
                        .isEqualTo(1);
                assertThat(body.at("/organisms/0/byMonth").size()).isEqualTo(3);
            } else {
                assertThat(body.get("organisms")).isEmpty();
            }
        }
    }

    /**
     * S3b.13 (acceptance row 20): {@code getAmrAntibiogram} documents the AMR metrics' parameters (no groupBy, no
     * specimen) and errors, and the six schemas (with {@code AmrAntibiogramLabelPart}) with every property required,
     * the nullable fields typed as such and the cell states as an enum; a real answer, with and without a facility and
     * for a period without isolates, validates against the described {@code AmrAntibiogramResult}. The caller is a
     * synthetic Microbiology reader; the culture is a fresh synthetic row with one susceptibility result in a
     * far-future month no other test uses.
     */
    @Test
    void theAmrAntibiogramOperationAndItsAnswerAreDescribed() throws Exception {
        JsonNode api = apiDocs();
        JsonNode operation = api.at("/paths/~1api~1v1~1metrics~1amr.antibiogram/get");
        assertThat(operation.get("operationId").asString()).isEqualTo("getAmrAntibiogram");
        List<String> parameters = new ArrayList<>();
        operation
                .get("parameters")
                .forEach(parameter -> parameters.add(parameter.get("name").asString()));
        assertThat(parameters).containsExactlyInAnyOrder("department", "range", "from", "to", "facility");
        assertThat(problemRef(operation.at("/responses/400"))).isEqualTo(VALIDATION_PROBLEM);
        assertThat(problemRef(operation.at("/responses/403"))).isEqualTo(PROBLEM);
        assertThat(problemRef(operation.at("/responses/404"))).isEqualTo(PROBLEM);
        assertThat(operation
                        .at("/responses/200/content/application~1json/schema/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/AmrAntibiogramResult");

        Map<String, List<String>> required = Map.of(
                "AmrAntibiogramResult",
                List.of(
                        "metric",
                        "department",
                        "range",
                        "facility",
                        "minimumTested",
                        "breakpoints",
                        "awareEdition",
                        "illustrativePanel",
                        "unpanelledFirstIsolates",
                        "excludedNonUrine",
                        "panels"),
                "AmrAntibiogramPanel",
                List.of("group", "label", "labelParts", "antibiotics", "organisms"),
                "AmrAntibiogramLabelPart",
                List.of("text", "italic"),
                "AmrAntibiogramAntibiotic",
                List.of("code", "name", "awareGroup", "urineOnly"),
                "AmrAntibiogramRow",
                List.of("code", "name", "firstIsolates", "cells"),
                "AmrAntibiogramCell",
                List.of(
                        "antibiotic",
                        "state",
                        "tested",
                        "susceptible",
                        "intermediate",
                        "resistant",
                        "susceptibleShare"));
        for (Map.Entry<String, List<String>> schema : required.entrySet()) {
            JsonNode component = api.at("/components/schemas/" + schema.getKey());
            assertThat(strings(component.get("required")))
                    .as(schema.getKey())
                    .containsExactlyInAnyOrderElementsOf(schema.getValue());
            assertThat(component.get("properties").propertyNames())
                    .as("%s: every property is required", schema.getKey())
                    .containsExactlyInAnyOrderElementsOf(schema.getValue());
        }
        JsonNode result = api.at("/components/schemas/AmrAntibiogramResult/properties");
        assertThat(strings(result.at("/facility/type"))).containsExactlyInAnyOrder("string", "null");
        assertThat(strings(result.at("/breakpoints/type"))).containsExactlyInAnyOrder("string", "null");
        JsonNode cell = api.at("/components/schemas/AmrAntibiogramCell/properties");
        assertThat(strings(cell.at("/state/enum")))
                .containsExactlyInAnyOrder("PERCENT", "TOO_FEW_ISOLATES", "NO_RESULTS", "NOT_ON_PANEL");
        assertThat(strings(cell.at("/susceptibleShare/type"))).containsExactlyInAnyOrder("number", "null");
        assertThat(strings(api.at("/components/schemas/AmrAntibiogramAntibiotic/properties/awareGroup/enum")))
                .containsExactlyInAnyOrder("ACCESS", "WATCH", "RESERVE");

        com.networknt.schema.Schema antibiogramSchema = componentSchema(api, "AmrAntibiogramResult");
        UUID micro = gy.gov.moh.nphrl.labplatform.config.SeededDepartments.MICRO_ID;
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        java.time.Instant receivedAt = java.time.Instant.parse("2096-03-10T13:00:00Z");
        java.security.SecureRandom random = new java.security.SecureRandom();
        StringBuilder patientCode = new StringBuilder("P-");
        for (int i = 0; i < 6; i++) {
            patientCode.append("23456789ABCDEFGHJKMNPQRSTUVWXYZ".charAt(random.nextInt(31)));
        }
        UUID sample = fixtures.sample(
                micro,
                fixtures.patient(patientCode.toString()),
                "NPHRL-960310-%04d".formatted(random.nextInt(10_000)),
                receivedAt);
        jdbc.sql("UPDATE sample SET facility_id = (SELECT id FROM facility WHERE code = 'GPH') WHERE id = :id")
                .param("id", sample)
                .update();
        UUID resultId = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO result (id, sample_id, department_id, test_definition_id, form_schema_id,
                                            received_at, interpretation, attributes, status, entered_by, entered_at,
                                            released_at)
                        SELECT :id, :sample, :department, t.id, t.current_form_schema_id, :receivedAt,
                               'ORGANISM_ISOLATED', CAST(:attributes AS jsonb), 'ENTERED', :enteredBy, :receivedAt,
                               :receivedAt
                        FROM test_definition t WHERE t.department_id = :department AND t.code = 'culture'
                        """)
                .param("enteredBy", fixtures.user("openapi.micro.antibiogram." + Long.toString(System.nanoTime(), 36)))
                .param("id", resultId)
                .param("sample", sample)
                .param("department", micro)
                .param("receivedAt", SqlFixtures.utc(receivedAt))
                .param(
                        "attributes",
                        "{\"specimen\": \"BLOOD\", \"category\": \"ORGANISM_ISOLATED\", \"isolates\": [{\"organism\":"
                                + " \"KLEBSIELLA_PNEUMONIAE\", \"screen_complete\": true, \"phenotypes\": [\"CRE\"],"
                                + " \"susceptibility\": {\"CIP\": \"S\"}}]}")
                .update();
        UUID isolate = fixtures.resultIsolate(micro, resultId, 1);
        // Stage 7, M7.3: in both letters tables, with the same id (LetterRows).
        LetterRows.insert(jdbc, isolate, micro, "CIP", "S", true);
        RequestPostProcessor reader = microDashboardReader();

        for (String query : List.of(
                "from=2096-02-20&to=2096-04-10",
                "from=2096-02-20&to=2096-04-10&facility=GPH",
                "from=2096-06-01&to=2096-06-30")) {
            String path = "/api/v1/metrics/amr.antibiogram?department=micro&" + query;
            MvcResult answer = mockMvc.perform(get(path).with(reader)).andReturn();
            assertThat(answer.getResponse().getStatus())
                    .as("%s: %s", path, answer.getResponse().getContentAsString())
                    .isEqualTo(200);
            JsonNode body = jsonMapper.readTree(answer.getResponse().getContentAsString());
            assertThat(antibiogramSchema.validate(body)).as(path).isEmpty();
            if (query.startsWith("from=2096-02")) {
                assertThat(body.at("/panels/0/organisms/0/code").asString())
                        .as("the fixture is counted")
                        .isEqualTo("KLEBSIELLA_PNEUMONIAE");
                assertThat(body.at("/panels/0/organisms/0/cells/6/tested").asLong())
                        .isEqualTo(1);
                assertThat(body.at("/panels/0/organisms/0/cells/6/susceptibleShare")
                                .isNull())
                        .as("one tested is too few: no share")
                        .isTrue();
            } else {
                assertThat(body.at("/panels/0/organisms")).isEmpty();
            }
        }
    }

    /** A synthetic Microbiology data-entry user (DASHBOARD_READ in the restricted department through its grant). */
    private RequestPostProcessor microDashboardReader() {
        UUID user = new SqlFixtures(jdbc).user("openapi.micro.dashboard." + Long.toString(System.nanoTime(), 36));
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = 'DATA_ENTRY'
                        """)
                .param("id", UUID.randomUUID())
                .param("user", user)
                .param("department", gy.gov.moh.nphrl.labplatform.config.SeededDepartments.MICRO_ID)
                .update();
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(token -> token.subject(user.toString()))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("DASHBOARD_READ"));
    }

    /**
     * S2.10a: a real hub answer (with a QC section that has a last violation, a panel with positivity and one without)
     * validates against the described {@code Hub} schema, the unavailable QC section validates too, and the operation
     * documents 400, 403 and 503 with Retry-After. The caller is a synthetic all-departments Director; the QC rows are
     * fresh synthetic rows in a far-future week no other test uses, written once QC preparation at startup is done.
     */
    @Test
    void aRealHubAnswerValidatesAgainstTheDescribedSchema() throws Exception {
        JsonNode api = apiDocs();
        com.networknt.schema.Schema hubSchema = componentSchema(api, "Hub");
        RequestPostProcessor director = syntheticDirector();
        String week = "from=2099-01-05&to=2099-01-11";
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
        while (!hubQcAvailable(director, week) && System.nanoTime() < deadline) {
            Thread.sleep(100);
        }
        UUID department = gy.gov.moh.nphrl.labplatform.config.SeededDepartments.HAEM_CHEM_ID;
        SqlFixtures fixtures = new SqlFixtures(jdbc);
        String code = "openapihub" + Long.toString(System.nanoTime(), 36);
        UUID test = fixtures.numericTest(department, code, "mmol/L");
        UUID lot =
                fixtures.numericQcLot(department, test, "LOT-" + code, java.time.Instant.parse("2098-12-01T00:00:00Z"));
        java.time.Instant runAt = java.time.Instant.parse("2099-01-06T12:00:00Z");
        UUID run = fixtures.qcRun(department, test, runAt);
        UUID reading = fixtures.numericQcMeasurement(
                department,
                test,
                run,
                lot,
                5.6,
                runAt,
                fixtures.user("openapi.hub.entry." + Long.toString(System.nanoTime(), 36)));
        jdbc.sql("""
                        UPDATE qc_measurement SET evaluated_at = now(), z_score = 4.0, violations = ARRAY['1-2s', '1-3s']
                         WHERE id = :id
                        """).param("id", reading).update();
        jdbc.sql(
                        "UPDATE qc_run SET status = 'REJECTED', review_state = 'OPEN', review_changed_at = now() WHERE id = :id")
                .param("id", run)
                .update();

        MvcResult answer =
                mockMvc.perform(get("/api/v1/hub?" + week).with(director)).andReturn();

        assertThat(answer.getResponse().getStatus())
                .as(answer.getResponse().getContentAsString())
                .isEqualTo(200);
        JsonNode body = jsonMapper.readTree(answer.getResponse().getContentAsString());
        JsonNode haemChem = hubPanel(body, "haem-chem");
        assertThat(haemChem.get("kind").asString()).isEqualTo("RESULTS");
        assertThat(haemChem.get("positivity").isNull()).isTrue();
        assertThat(haemChem.get("amrKpis").isNull()).isTrue();
        assertThat(haemChem.at("/qc/lastViolation/rules/1").asString()).isEqualTo("1-3s");
        assertThat(hubPanel(body, "serology").at("/positivity/result").isObject())
                .isTrue();
        // S3b.10: the Director's answer holds the Microbiology panel (kind AMR, QC NOT_CONFIGURED, five AMR KPIs).
        JsonNode micro = hubPanel(body, "micro");
        assertThat(micro.get("kind").asString()).isEqualTo("AMR");
        assertThat(micro.get("volume").isNull()).isTrue();
        assertThat(micro.get("turnaroundMedian").isNull()).isTrue();
        assertThat(micro.get("positivity").isNull()).isTrue();
        assertThat(micro.at("/qc/state").asString()).isEqualTo("NOT_CONFIGURED");
        assertThat(micro.get("amrKpis")).hasSize(5);
        assertThat(AmrKpiLookup.kpi(micro.get("amrKpis"), "amr.priority_resistance", null)
                        .at("/amr/value/phenotypes")
                        .isArray())
                .isTrue();
        assertThat(hubSchema.validate(body)).isEmpty();
        assertThat(componentSchema(api, "HubDepartment").validate(micro)).isEmpty();
        tools.jackson.databind.node.ObjectNode broken = (tools.jackson.databind.node.ObjectNode) body.deepCopy();
        broken.put("departments", "not a list");
        assertThat(hubSchema.validate(broken))
                .as("the schema is really checked")
                .isNotEmpty();
        tools.jackson.databind.node.ObjectNode badKind = (tools.jackson.databind.node.ObjectNode) micro.deepCopy();
        badKind.put("kind", "OTHER");
        assertThat(componentSchema(api, "HubDepartment").validate(badKind))
                .as("kind is RESULTS or AMR")
                .isNotEmpty();
        tools.jackson.databind.node.ObjectNode noAmrKpis = (tools.jackson.databind.node.ObjectNode) micro.deepCopy();
        noAmrKpis.remove("amrKpis");
        assertThat(componentSchema(api, "HubDepartment").validate(noAmrKpis))
                .as("amrKpis is required (null for a results panel)")
                .isNotEmpty();
        JsonNode unavailable = jsonMapper.readTree("""
                {"available":false,"state":"PREPARING","openRejectedRuns":null,"runs":null,"lastViolation":null}
                """);
        assertThat(componentSchema(api, "HubQcSection").validate(unavailable)).isEmpty();
        JsonNode notConfigured = jsonMapper.readTree("""
                {"available":false,"state":"NOT_CONFIGURED","openRejectedRuns":null,"runs":null,"lastViolation":null}
                """);
        assertThat(componentSchema(api, "HubQcSection").validate(notConfigured)).isEmpty();
        assertThat(strings(api.at("/components/schemas/HubDepartment/required")))
                .containsExactlyInAnyOrder(
                        "department",
                        "departmentName",
                        "kind",
                        "volume",
                        "positivity",
                        "turnaroundMedian",
                        "qc",
                        "amrKpis");
        assertThat(strings(api.at("/components/schemas/HubDepartment/properties/kind/enum")))
                .containsExactlyInAnyOrder("RESULTS", "AMR");
        assertThat(strings(api.at("/components/schemas/HubQcSection/properties/state/enum")))
                .contains("NOT_CONFIGURED", "NOT_PERMITTED", "READY");

        JsonNode operation = api.at("/paths/~1api~1v1~1hub/get");
        assertThat(operation.get("operationId").asString()).isEqualTo("getHub");
        assertThat(operation.at("/responses/503/headers").has("Retry-After")).isTrue();
        assertThat(problemRef(operation.at("/responses/503"))).isEqualTo(PROBLEM);
        assertThat(problemRef(operation.at("/responses/403"))).isEqualTo(PROBLEM);
        assertThat(problemRef(operation.at("/responses/400"))).isEqualTo(VALIDATION_PROBLEM);
        assertThat(strings(api.at("/components/schemas/HubQcSection/required")))
                .containsExactlyInAnyOrder("available", "state", "openRejectedRuns", "runs", "lastViolation");
    }

    /** Whether the hub answers 200 with an evaluated Haem/Chem QC section (startup preparation done). */
    private boolean hubQcAvailable(RequestPostProcessor director, String query) throws Exception {
        MvcResult result =
                mockMvc.perform(get("/api/v1/hub?" + query).with(director)).andReturn();
        return result.getResponse().getStatus() == 200
                && hubPanel(jsonMapper.readTree(result.getResponse().getContentAsString()), "haem-chem")
                        .at("/qc/available")
                        .asBoolean();
    }

    /** The hub panel of department {@code code}, found by code (S3b.10: never by position). */
    private static JsonNode hubPanel(JsonNode hub, String code) {
        for (JsonNode panel : hub.get("departments")) {
            if (panel.get("department").asString().equals(code)) {
                return panel;
            }
        }
        throw new AssertionError("no panel " + code + " in the hub");
    }

    /** A synthetic user with the all-departments Director role, signed in with a mock token. */
    private RequestPostProcessor syntheticDirector() {
        UUID user = jdbc.sql("SELECT id FROM app_user WHERE username = 'openapi.hub.director'")
                .query(UUID.class)
                .optional()
                .orElseGet(() -> {
                    UUID created = new SqlFixtures(jdbc).user("openapi.hub.director");
                    jdbc.sql("""
                                    INSERT INTO user_department_role
                                           (id, user_id, department_id, role_id, role_all_departments)
                                    SELECT :id, :user, NULL, r.id, r.all_departments FROM role r
                                     WHERE r.code = 'DIRECTOR'
                                    """)
                            .param("id", UUID.randomUUID())
                            .param("user", created)
                            .update();
                    return created;
                });
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(token -> token.subject(user.toString()))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("HUB_READ"));
    }

    private com.networknt.schema.Schema componentSchema(JsonNode api, String name) {
        tools.jackson.databind.node.ObjectNode document = jsonMapper.createObjectNode();
        document.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        document.put("$ref", "#/components/schemas/" + name);
        document.set("components", api.get("components"));
        return com.networknt.schema.SchemaRegistry.withDialect(com.networknt.schema.dialect.Dialects.getDraft202012())
                .getSchema(document);
    }

    /** A synthetic user with Data entry in Serology (which includes DASHBOARD_READ), signed in with a mock token. */
    private RequestPostProcessor serologyDashboardReader() {
        UUID user = new SqlFixtures(jdbc).user("openapi.serology.dashboard");
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = 'DATA_ENTRY'
                        """)
                .param("id", UUID.randomUUID())
                .param("user", user)
                .param("department", gy.gov.moh.nphrl.labplatform.config.SeededDepartments.SEROLOGY_ID)
                .update();
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(token -> token.subject(user.toString()))
                .authorities(new org.springframework.security.core.authority.SimpleGrantedAuthority("DASHBOARD_READ"));
    }

    /**
     * S2.6a: a real QC run, a page of runs and the lots validate against the described schemas (JSON Schema 2020-12),
     * the reading value is a number or a string, and every QC read documents 503 with Retry-After (QC readiness). The
     * caller is a synthetic Haem/Chem data-entry user; the test and lots are fresh synthetic rows.
     */
    @Test
    void realQcResponsesValidateAgainstTheDescribedSchemas() throws Exception {
        JsonNode api = apiDocs();
        UUID department = gy.gov.moh.nphrl.labplatform.config.SeededDepartments.HAEM_CHEM_ID;
        RequestPostProcessor entry = haemChemDataEntry();
        String testCode = "openapiqc" + Long.toString(System.nanoTime(), 36);
        UUID test = new SqlFixtures(jdbc).numericTest(department, testCode, "mmol/L");
        UUID level1 = qcLot(department, test, 1);
        UUID level2 = qcLot(department, test, 2);
        String key = jsonMapper
                .readTree(mockMvc.perform(post("/api/v1/operations")
                                .with(entry)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"kind\":\"qc_run\",\"department\":\"haem-chem\"}"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("key")
                .asString();
        MvcResult created = mockMvc.perform(post("/api/v1/qc/runs")
                        .with(entry)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"department":"haem-chem","testCode":"%s","runAt":"2026-10-01T12:00:00Z",
                                 "readings":[{"lotId":"%s","value":103.5},{"lotId":"%s","value":200}]}
                                """.formatted(testCode, level1, level2)))
                .andReturn();
        assertThat(created.getResponse().getStatus())
                .as(created.getResponse().getContentAsString())
                .isEqualTo(201);
        JsonNode run = jsonMapper.readTree(created.getResponse().getContentAsString());
        String runs = "/api/v1/qc/runs?department=haem-chem&test=" + testCode;
        org.awaitility.Awaitility.await()
                .atMost(java.time.Duration.ofSeconds(60))
                .until(() -> mockMvc.perform(get(runs).with(entry))
                                .andReturn()
                                .getResponse()
                                .getStatus()
                        == 200);
        JsonNode page = jsonMapper.readTree(
                mockMvc.perform(get(runs).with(entry)).andReturn().getResponse().getContentAsString());
        JsonNode lots = jsonMapper.readTree(mockMvc.perform(get("/api/v1/qc/lots?department=haem-chem&test=" + testCode)
                        .with(entry))
                .andReturn()
                .getResponse()
                .getContentAsString());

        assertThat(validate(api, "QcRun", run)).isEmpty();
        assertThat(validate(api, "QcRunPage", page)).isEmpty();
        assertThat(page.get("items")).hasSize(1);
        assertThat(lots)
                .hasSize(2)
                .allSatisfy(lot -> assertThat(validate(api, "QcLot", lot)).isEmpty());
        tools.jackson.databind.node.ObjectNode broken = (tools.jackson.databind.node.ObjectNode) run.deepCopy();
        ((tools.jackson.databind.node.ObjectNode) broken.get("readings").get(0)).put("zScore", "high");
        assertThat(validate(api, "QcRun", broken))
                .as("the schema is really checked")
                .isNotEmpty();

        assertThat(strings(api.at("/components/schemas/QcReadingRequest/properties/value/type")))
                .containsExactlyInAnyOrder("number", "string");
        // S3.13 U4a5 (D107): the third control type, limit controls, through the API.
        assertThat(strings(api.at("/components/schemas/QcLot/properties/controlType/enum")))
                .containsExactly("numeric", "categorical", "limit");
        assertThat(strings(api.at("/components/schemas/QcReading/properties/controlType/enum")))
                .containsExactly("numeric", "categorical", "limit");
        assertThat(strings(api.at("/components/schemas/QcLot/required")))
                .contains("limitSide", "limitValue", "unit", "displayDecimals");
        // A nullable enum refers to its own schema with anyOf [$ref, null], so null is valid and the client types it.
        JsonNode limitSide = api.at("/components/schemas/QcLot/properties/limitSide");
        assertThat(limitSide.has("$ref")).isFalse();
        assertThat(limitSide.at("/anyOf/0/$ref").asString()).isEqualTo("#/components/schemas/QcLimitSide");
        assertThat(limitSide.at("/anyOf/1/type").asString()).isEqualTo("null");
        assertThat(strings(api.at("/components/schemas/QcLimitSide/enum"))).containsExactly("below", "above");
        assertThat(strings(api.at("/components/schemas/QcLot/properties/limitValue/type")))
                .containsExactlyInAnyOrder("number", "null");
        assertThat(strings(api.at("/components/schemas/QcLot/properties/unit/type")))
                .containsExactlyInAnyOrder("string", "null");
        assertThat(strings(api.at("/components/schemas/QcLot/properties/displayDecimals/type")))
                .containsExactlyInAnyOrder("integer", "null");
        assertThat(strings(api.at("/components/schemas/QcLeveyJenningsPoint/properties/zScore/type")))
                .containsExactlyInAnyOrder("number", "null");
        assertThat(strings(api.at("/components/schemas/QcLeveyJennings/required")))
                .contains("limits", "kitLimit");
        for (String nullable : List.of("limits", "kitLimit")) {
            JsonNode property = api.at("/components/schemas/QcLeveyJennings/properties/" + nullable);
            assertThat(property.has("$ref")).as(nullable).isFalse();
            assertThat(property.get("anyOf")).as(nullable).hasSize(2);
            assertThat(property.at("/anyOf/1/type").asString()).as(nullable).isEqualTo("null");
        }
        assertThat(api.at("/components/schemas/QcLeveyJennings/properties/kitLimit/anyOf/0/$ref")
                        .asString())
                .isEqualTo("#/components/schemas/QcKitLimit");
        assertThat(api.at("/components/schemas/QcKitLimit/properties/side/$ref").asString())
                .isEqualTo("#/components/schemas/QcLimitSide");
        assertThat(strings(api.at("/components/schemas/QcKitLimit/required")))
                .containsExactlyInAnyOrder("side", "value");
        assertThat(strings(api.at("/components/schemas/CreateQcRunRequest/required")))
                .containsExactlyInAnyOrder("department", "testCode", "runAt", "readings");
        for (String read : List.of(
                "~1api~1v1~1qc~1runs",
                "~1api~1v1~1qc~1runs~1{id}",
                "~1api~1v1~1qc~1lots",
                "~1api~1v1~1qc~1levey-jennings",
                "~1api~1v1~1qc~1corrective-actions~1{id}")) {
            assertThat(api.at("/paths/" + read + "/get/responses/503/headers/Retry-After/schema/type")
                            .asString())
                    .as(read)
                    .isEqualTo("integer");
        }

        // S2.6b: a corrective action on that rejected run and the Levey-Jennings data of its level 1.
        RequestPostProcessor head = haemChemUser("openapi.qc.head", "LAB_HEAD", "QC_CORRECTIVE_ACTION", "QC_READ");
        String actionKey = jsonMapper
                .readTree(mockMvc.perform(post("/api/v1/operations")
                                .with(head)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"kind\":\"qc_corrective_action\",\"department\":\"haem-chem\"}"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("key")
                .asString();
        MvcResult recorded = mockMvc.perform(
                        post("/api/v1/qc/runs/" + run.get("id").asString() + "/corrective-actions")
                                .with(head)
                                .header("Idempotency-Key", actionKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"action\":\"Re-ran the controls (test only).\"}"))
                .andReturn();
        assertThat(recorded.getResponse().getStatus())
                .as(recorded.getResponse().getContentAsString())
                .isEqualTo(201);
        JsonNode action = jsonMapper.readTree(recorded.getResponse().getContentAsString());
        JsonNode chart = jsonMapper.readTree(
                mockMvc.perform(get("/api/v1/qc/levey-jennings?lot=" + level1).with(entry))
                        .andReturn()
                        .getResponse()
                        .getContentAsString());

        assertThat(validate(api, "QcCorrectiveAction", action)).isEmpty();
        assertThat(validate(api, "QcLeveyJennings", chart)).isEmpty();
        assertThat(chart.get("points")).hasSize(1);
        assertThat(chart.at("/points/0/correctiveActions")).hasSize(1);
        // S3.13 U4a5: the same chart shaped as a limit lot's (no target lines, a kit limit, no z-scores) is valid, and
        // so is the limit lot itself; an unknown side is not.
        tools.jackson.databind.node.ObjectNode limitChart = (tools.jackson.databind.node.ObjectNode) chart.deepCopy();
        limitChart.putNull("limits");
        limitChart.putObject("kitLimit").put("side", "above").put("value", new java.math.BigDecimal("0.900"));
        ((tools.jackson.databind.node.ObjectNode) limitChart.get("points").get(0)).putNull("zScore");
        tools.jackson.databind.node.ObjectNode limitLot =
                (tools.jackson.databind.node.ObjectNode) limitChart.get("lot");
        limitLot.put("controlType", "limit")
                .put("controlName", "Antigen positive control")
                .put("limitSide", "above")
                .put("limitValue", new java.math.BigDecimal("0.900"))
                .put("unit", "OD")
                .put("displayDecimals", 3);
        limitLot.putNull("targetMean");
        limitLot.putNull("targetSd");
        assertThat(validate(api, "QcLeveyJennings", limitChart)).isEmpty();
        assertThat(chart.at("/lot/limitSide").isNull())
                .as("a numeric lot has no limit side")
                .isTrue();
        assertThat(chart.get("kitLimit").isNull())
                .as("a numeric chart has no kit limit")
                .isTrue();
        limitLot.put("limitSide", "beside");
        assertThat(validate(api, "QcLot", limitLot)).as("only below or above").isNotEmpty();
        tools.jackson.databind.node.ObjectNode brokenChart = (tools.jackson.databind.node.ObjectNode) chart.deepCopy();
        brokenChart.put("boundaries", "none");
        assertThat(validate(api, "QcLeveyJennings", brokenChart))
                .as("the schema is really checked")
                .isNotEmpty();
        assertThat(strings(api.at("/components/schemas/QcCorrectiveActionRequest/required")))
                .containsExactly("action");
        assertThat(api.at("/components/schemas/QcCorrectiveActionRequest/properties/action/maxLength")
                        .asInt())
                .isEqualTo(1000);
        // Privacy review of S2.6b: the generated client carries the warning to the form.
        assertThat(api.at("/components/schemas/QcCorrectiveActionRequest/properties/action/description")
                        .asString())
                .contains("QC information only. Do not enter patient names, contact details, patient codes or"
                        + " accession numbers.");
    }

    /** A fresh synthetic user with {@code role} in Haem/Chem, signed in with a mock token (grants from the database). */
    private RequestPostProcessor haemChemUser(String prefix, String role, String... authorities) {
        UUID user = new SqlFixtures(jdbc).user(prefix + Long.toString(System.nanoTime(), 36));
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = :role
                        """)
                .param("id", UUID.randomUUID())
                .param("user", user)
                .param("department", gy.gov.moh.nphrl.labplatform.config.SeededDepartments.HAEM_CHEM_ID)
                .param("role", role)
                .update();
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(token -> token.subject(user.toString()))
                .authorities(java.util.Arrays.stream(authorities)
                        .map(org.springframework.security.core.authority.SimpleGrantedAuthority::new)
                        .toArray(org.springframework.security.core.GrantedAuthority[]::new));
    }

    private List<String> validate(JsonNode api, String schemaName, JsonNode instance) {
        tools.jackson.databind.node.ObjectNode document = jsonMapper.createObjectNode();
        document.put("$schema", "https://json-schema.org/draft/2020-12/schema");
        document.put("$ref", "#/components/schemas/" + schemaName);
        document.set("components", api.get("components"));
        return com.networknt.schema.SchemaRegistry.withDialect(com.networknt.schema.dialect.Dialects.getDraft202012())
                .getSchema(document)
                .validate(instance)
                .stream()
                .map(Object::toString)
                .toList();
    }

    /** A synthetic numeric QC lot (mean 100 x level, SD 1) in use from 1 Sep 2026. */
    private UUID qcLot(UUID department, UUID test, int level) {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO qc_lot (id, department_id, test_definition_id, control_type, level, lot_no,
                                            target_mean, target_sd, valid_from)
                        VALUES (:id, :department, :test, 'NUMERIC', :level, :lotNo, :mean, 1,
                                TIMESTAMPTZ '2026-09-01 00:00:00+00')
                        """)
                .param("id", id)
                .param("department", department)
                .param("test", test)
                .param("level", level)
                .param("lotNo", "OPENAPI-L" + level + "-" + id.toString().substring(0, 8))
                .param("mean", new java.math.BigDecimal(100 * level))
                .update();
        return id;
    }

    /** A fresh synthetic user with Data entry in Haem/Chem, signed in with a mock token (grants from the database). */
    private RequestPostProcessor haemChemDataEntry() {
        UUID user = new SqlFixtures(jdbc).user("openapi.qc.entry" + Long.toString(System.nanoTime(), 36));
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = 'DATA_ENTRY'
                        """)
                .param("id", UUID.randomUUID())
                .param("user", user)
                .param("department", gy.gov.moh.nphrl.labplatform.config.SeededDepartments.HAEM_CHEM_ID)
                .update();
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(token -> token.subject(user.toString()))
                .authorities(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("QC_ENTER"),
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("QC_READ"));
    }

    /** A synthetic user with Data entry in Serology, signed in with a mock token (grants come from the database). */
    private RequestPostProcessor serologyDataEntry() {
        UUID user = new SqlFixtures(jdbc).user("openapi.serology.entry");
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = 'DATA_ENTRY'
                        """)
                .param("id", UUID.randomUUID())
                .param("user", user)
                .param("department", gy.gov.moh.nphrl.labplatform.config.SeededDepartments.SEROLOGY_ID)
                .update();
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(token -> token.subject(user.toString()))
                .authorities(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("SAMPLE_REGISTER"),
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("RESULT_READ"));
    }

    /**
     * M1.5b: like {@link #serologyDataEntry()}, for a user of its own ({@code username} must be new in this database).
     */
    private RequestPostProcessor serologyDataEntry(String username) {
        UUID user = new SqlFixtures(jdbc).user(username);
        jdbc.sql("""
                        INSERT INTO user_department_role (id, user_id, department_id, role_id, role_all_departments)
                        SELECT :id, :user, :department, r.id, r.all_departments FROM role r WHERE r.code = 'DATA_ENTRY'
                        """)
                .param("id", UUID.randomUUID())
                .param("user", user)
                .param("department", gy.gov.moh.nphrl.labplatform.config.SeededDepartments.SEROLOGY_ID)
                .update();
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                .jwt(token -> token.subject(user.toString()))
                .authorities(
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("SAMPLE_REGISTER"),
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("RESULT_ENTER"));
    }

    /**
     * Everywhere in the description: a {@code $ref} stands alone (a description at most), and every boolean schema's
     * enum holds booleans. Catches the two shapes Codex found in S1.13b backend round 1 on any future endpoint.
     */
    @Test
    void referencesStandAloneAndBooleanEnumsHoldBooleans() throws Exception {
        List<String> problems = new ArrayList<>();
        walk(apiDocs(), "", problems);

        assertThat(problems).isEmpty();
    }

    private static void walk(JsonNode node, String pointer, List<String> problems) {
        if (node.isObject()) {
            if (node.has("$ref")) {
                for (String member : node.propertyNames()) {
                    if (!member.equals("$ref") && !member.equals("description")) {
                        problems.add(pointer + ": $ref next to " + member);
                    }
                }
            }
            JsonNode type = node.get("type");
            // A schema's "type" is a string or an array of strings; under "properties", "type" is a property name
            // (e.g. a dashboard chart's type), whose value is a schema object, not a type.
            boolean isBoolean = type != null
                    && (type.isString()
                            ? type.asString().equals("boolean")
                            : type.isArray() && strings(type).contains("boolean"));
            if (isBoolean && node.has("enum")) {
                node.get("enum").forEach(value -> {
                    if (!value.isBoolean()) {
                        problems.add(pointer + ": boolean enum value " + value);
                    }
                });
            }
            node.properties().forEach(entry -> walk(entry.getValue(), pointer + "/" + entry.getKey(), problems));
        } else if (node.isArray()) {
            int index = 0;
            for (JsonNode item : node) {
                walk(item, pointer + "/" + index++, problems);
            }
        }
    }

    /** Convention for every endpoint: errors are application/problem+json only; 400s carry the field errors. */
    @Test
    void everyErrorResponseInTheDescriptionIsProblemDetails() throws Exception {
        forEachOperation(
                apiDocs(),
                (key, operation) -> operation.get("responses").properties().forEach(entry -> {
                    String status = entry.getKey();
                    if (status.startsWith("4") || status.startsWith("5")) {
                        assertThat(entry.getValue().get("content").propertyNames())
                                .as(key + " " + status)
                                .containsExactly("application/problem+json");
                        assertThat(problemRef(entry.getValue()))
                                .as(key + " " + status)
                                .isEqualTo(status.equals("400") ? VALIDATION_PROBLEM : PROBLEM);
                    }
                }));
    }

    /** What the description promises is what the API sends: the required members are present. */
    @Test
    void realErrorResponsesMatchTheDocumentedSchemas() throws Exception {
        JsonNode api = apiDocs();
        List<String> problemRequired = strings(api.at("/components/schemas/Problem/required"));

        MvcResult invalid = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"\",\"password\":\"\"}"))
                .andReturn();
        assertThat(invalid.getResponse().getStatus()).isEqualTo(400);
        assertThat(invalid.getResponse().getContentType()).startsWith("application/problem+json");
        JsonNode invalidBody = jsonMapper.readTree(invalid.getResponse().getContentAsString());
        assertThat(invalidBody.propertyNames()).containsAll(problemRequired).contains("errors");
        invalidBody
                .get("errors")
                .forEach(error -> assertThat(error.propertyNames()).containsExactlyInAnyOrder("field", "message"));
        assertThat(invalidBody.get("errors")).isNotEmpty();

        // Unknown user (the test profile seeds none): the documented 401 Problem.
        MvcResult failed = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"nobody.here\",\"password\":\"synthetic-wrong\"}"))
                .andReturn();
        assertThat(failed.getResponse().getStatus()).isEqualTo(401);
        assertThat(failed.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(jsonMapper
                        .readTree(failed.getResponse().getContentAsString())
                        .propertyNames())
                .containsAll(problemRequired);

        MvcResult noToken = mockMvc.perform(get("/api/v1/me")).andReturn();
        assertThat(noToken.getResponse().getStatus()).isEqualTo(401);
        assertThat(noToken.getResponse().getContentType()).startsWith("application/problem+json");
        assertThat(jsonMapper
                        .readTree(noToken.getResponse().getContentAsString())
                        .propertyNames())
                .containsAll(problemRequired);
    }

    /** In the test profile (as everywhere outside dev) the description needs a token. */
    @Test
    void descriptionIsNotPublicInTheTestProfile() throws Exception {
        assertThat(mockMvc.perform(get(API_DOCS)).andReturn().getResponse().getStatus())
                .isEqualTo(401);
    }

    /** Swagger UI is a dev-only tool: off in the test profile, even for a signed-in user. */
    @ParameterizedTest
    @ValueSource(strings = {"/swagger-ui/index.html", "/swagger-ui.html"})
    void swaggerUiIsOffInTheTestProfile(String path) throws Exception {
        assertThat(mockMvc.perform(get(path).with(signedIn()))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(404);
        assertThat(mockMvc.perform(get(path)).andReturn().getResponse().getStatus())
                .isEqualTo(401);
    }

    private static String problemRef(JsonNode response) {
        return response.at("/content/application~1problem+json/schema/$ref").asString();
    }

    /** "METHOD path" to operationId for every operation in the description. */
    private static Map<String, String> documentedOperations(JsonNode api) {
        Map<String, String> operations = new HashMap<>();
        forEachOperation(api, (key, operation) -> {
            assertThat(operation.has("operationId")).as(key).isTrue();
            operations.put(key, operation.get("operationId").asString());
        });
        return operations;
    }

    private static void forEachOperation(JsonNode api, java.util.function.BiConsumer<String, JsonNode> action) {
        Set<String> methods = Set.of("get", "put", "post", "delete", "options", "head", "patch", "trace");
        api.get("paths")
                .properties()
                .forEach(path -> path.getValue().properties().forEach(operation -> {
                    if (methods.contains(operation.getKey())) {
                        action.accept(
                                operation.getKey().toUpperCase(Locale.ROOT) + " " + path.getKey(),
                                operation.getValue());
                    }
                }));
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(node -> values.add(node.asString()));
        return values;
    }
}

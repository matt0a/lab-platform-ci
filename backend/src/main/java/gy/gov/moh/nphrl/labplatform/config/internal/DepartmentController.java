package gy.gov.moh.nphrl.labplatform.config.internal;

import gy.gov.moh.nphrl.labplatform.config.Facilities;
import gy.gov.moh.nphrl.labplatform.config.internal.ConfigCatalog.TestView;
import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Locale;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * Departments, their tests and the current result form of a test (plan §2.4, step S1.7). {@code @PreAuthorize} is
 * only a coarse gate (the permission in at least one department); {@link DepartmentConfigService} checks the
 * department itself. A department the caller cannot see is 404, exactly like one that does not exist.
 */
@RestController
@RequestMapping("/api/v1/departments")
@Tag(name = "config", description = "Departments, their tests and result forms")
class DepartmentController {

    private static final String DEPARTMENT_NOT_FOUND =
            "The department does not exist or is not one of yours (the same answer in both cases)";

    private static final String NOT_FOUND = DEPARTMENT_NOT_FOUND + ", or the test is not one of the department's tests";

    private final DepartmentConfigService service;
    private final Facilities facilities;
    private final DepartmentDashboardsAdapter dashboards;

    DepartmentController(
            DepartmentConfigService service, Facilities facilities, DepartmentDashboardsAdapter dashboards) {
        this.service = service;
        this.facilities = facilities;
        this.dashboards = dashboards;
    }

    @GetMapping
    @PreAuthorize("isAuthenticated()")
    @Operation(
            operationId = "listDepartments",
            summary = "Your departments",
            description = "The departments the signed-in user works in, ordered by code: their own department(s),"
                    + " or every department for the Director and Admin (the Admin not Microbiology, a restricted"
                    + " department). facilityRequired says whether a sample registered there must name a facility."
                    + " qcConfigured says whether the department has QC configured.")
    @ApiResponse(responseCode = "200", description = "The caller's departments")
    List<DepartmentResponse> listDepartments() {
        return service.visibleDepartments().stream()
                .map(department -> new DepartmentResponse(
                        department.getCode(),
                        department.getName(),
                        facilities.requiredFor(department.getCode()),
                        dashboards.qcConfiguredFor(department.getCode())))
                .toList();
    }

    @GetMapping("/{code}/tests")
    @PreAuthorize("hasAuthority('RESULT_READ')")
    @Operation(
            operationId = "listDepartmentTests",
            summary = "Tests of a department",
            description = "The tests the department offers for new results, ordered by code, with the current result"
                    + " form version. Retired tests (kept for their stored results) are left out. Needs RESULT_READ in"
                    + " the department.")
    @ApiResponse(responseCode = "200", description = "The department's tests offered for new results")
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read results in the department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = DEPARTMENT_NOT_FOUND,
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    List<TestResponse> listDepartmentTests(
            @Parameter(description = "Department code, e.g. haem-chem") @PathVariable String code) {
        return service.department(code).activeTests().stream()
                .map(TestResponse::of)
                .toList();
    }

    @GetMapping("/{code}/form-schema")
    @PreAuthorize("hasAuthority('RESULT_READ')")
    @Operation(
            operationId = "getFormSchema",
            summary = "Current result form of a test",
            description = "The current version of the test's result form: its JSON Schema (draft 2020-12, with the"
                    + " x-unit, x-decimals, x-reference-range, x-critical-range, x-enum-labels and x-illustrative"
                    + " annotations, and for repeatable groups such as a culture's isolates the x-item-label,"
                    + " x-enum-groups and x-eligible-groups hints) and its UI layout. Send the version back when entering a result. Needs"
                    + " RESULT_READ in the department. A retired test's form is still answered (test.retired is"
                    + " true), so stored results can show their labels; a retired test takes no new results.")
    @ApiResponse(responseCode = "200", description = "The current form")
    @ApiResponse(
            responseCode = "400",
            description = "The test query parameter is missing or empty",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read results in the department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = NOT_FOUND,
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    FormSchemaResponse getFormSchema(
            @Parameter(description = "Department code, e.g. haem-chem") @PathVariable String code,
            @Parameter(description = "Test code, e.g. glucose", required = true)
                    @RequestParam(name = "test", required = false)
                    String test) {
        TestView view = service.test(code, test);
        return new FormSchemaResponse(
                code,
                TestResponse.of(view),
                view.formSchemaVersion(),
                view.schema().deepCopy(),
                view.ui().deepCopy());
    }

    /**
     * A department.
     *
     * @param code stable code, e.g. {@code haem-chem}
     * @param name display name, e.g. {@code Haematology/Chemistry}
     * @param facilityRequired true if a sample registered in the department must name a facility (S3b.2)
     * @param qcConfigured true if the department has QC configured (S3.6a; the same rule as the hub's
     *     {@code NOT_CONFIGURED})
     */
    @Schema(
            name = "Department",
            description = "A department",
            requiredProperties = {"code", "name", "facilityRequired", "qcConfigured"})
    record DepartmentResponse(
            String code,
            String name,

            @Schema(description = "true: a sample registered here must name an active facility (Microbiology)")
            boolean facilityRequired,

            @Schema(
                    description = "true: the department has QC configured (at least one QC test in its"
                            + " configuration); false for Microbiology")
            boolean qcConfigured) {}

    /**
     * A configured test.
     *
     * @param resultType {@code numeric} (a measured value) or {@code qualitative} (a coded result)
     * @param unit display unit of a numeric test; null for qualitative tests
     * @param displayDecimals display precision of a numeric test; null for qualitative tests
     * @param formSchemaVersion the current result form version
     * @param retired true for a retired test (S2.15): kept for its stored results, not offered for new ones
     */
    @Schema(
            name = "TestDefinition",
            description = "A test of a department",
            requiredProperties = {
                "code",
                "name",
                "resultType",
                "unit",
                "displayDecimals",
                "formSchemaVersion",
                "retired"
            })
    record TestResponse(
            @Schema(description = "Test code, e.g. glucose") String code,
            @Schema(description = "Display name") String name,

            @Schema(
                    allowableValues = {"numeric", "qualitative"},
                    description = "numeric: a measured value; qualitative: a coded result")
            String resultType,

            @Schema(
                    types = {"string", "null"},
                    description = "Display unit of a numeric test, e.g. mmol/L; null for qualitative tests")
            String unit,

            @Schema(
                    types = {"integer", "null"},
                    format = "int32",
                    description = "Decimals shown for a numeric test; null for qualitative tests")
            Integer displayDecimals,

            @Schema(description = "Current result form version", minimum = "1")
            int formSchemaVersion,

            @Schema(
                    description = "true for a retired test: kept for its stored results, not offered for new results"
                            + " or QC runs (never true in the department's test list)")
            boolean retired) {

        static TestResponse of(TestView test) {
            return new TestResponse(
                    test.code(),
                    test.name(),
                    test.resultType().name().toLowerCase(Locale.ROOT),
                    test.unit(),
                    test.displayDecimals(),
                    test.formSchemaVersion(),
                    test.retired());
        }
    }

    /**
     * The current result form of a test.
     *
     * @param department department code
     * @param version form version (to send back with a result)
     * @param schema JSON Schema draft 2020-12 of the result attributes
     * @param ui UI layout: sections with their fields, and widgets
     */
    @Schema(
            name = "FormSchema",
            description = "The current result form of a test",
            requiredProperties = {"department", "test", "version", "schema", "ui"})
    record FormSchemaResponse(
            @Schema(description = "Department code") String department,
            TestResponse test,

            @Schema(description = "Form version: send it back when entering a result", minimum = "1")
            int version,

            @Schema(
                    implementation = Object.class,
                    types = {"object"},
                    additionalProperties = Schema.AdditionalPropertiesValue.TRUE,
                    description = "JSON Schema (draft 2020-12) of the result attributes")
            JsonNode schema,

            @Schema(
                    implementation = Object.class,
                    types = {"object"},
                    additionalProperties = Schema.AdditionalPropertiesValue.TRUE,
                    description = "UI layout: {version, layout: [{type, title, fields}], widgets}")
            JsonNode ui) {}
}

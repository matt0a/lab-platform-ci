package gy.gov.moh.nphrl.labplatform.results.internal;

import gy.gov.moh.nphrl.labplatform.identity.Audited;
import gy.gov.moh.nphrl.labplatform.identity.IdempotentCreates;
import gy.gov.moh.nphrl.labplatform.identity.ReadAudit;
import gy.gov.moh.nphrl.labplatform.identity.ReadAuditExempt;
import gy.gov.moh.nphrl.labplatform.identity.ReadFilters;
import gy.gov.moh.nphrl.labplatform.identity.ReadKind;
import gy.gov.moh.nphrl.labplatform.identity.ReadPage;
import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import gy.gov.moh.nphrl.labplatform.shared.JsonRequestReader;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.InputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Result entry and the results list (plan §2.4, step S1.8). {@code @PreAuthorize} is only a coarse gate (the
 * permission in at least one department); {@link ResultService} checks the department itself. Bodies are read by
 * {@link JsonRequestReader} and query parameters as text, so no submitted value reaches a log or an exception.
 *
 * <p>The list and the detail answer an audited answer (main-application plan, section 5d, step M4.6): each obtains it
 * from {@link ReadAudit} after the service's transaction has ended, so the audit row has committed before any byte of
 * a result is written. The create is not read-audited ({@link ReadAuditExempt}).
 */
@RestController
@RequestMapping("/api/v1/results")
@Tag(name = "results", description = "Result entry and the results list")
class ResultController {

    /**
     * Why the create is not read-audited; the same text is on {@code ReadAuditArchitectureTest}'s
     * {@code READ_AUDIT_EXEMPT_ALLOW_LIST}.
     */
    static final String CREATE_EXEMPT =
            "a create answers the record its caller has just saved, and a replay returns the"
                    + " stored answer only to the caller who made it (IdempotentCreates); it reads no record of anyone else";

    /** The days of a list row are Guyana dates. */
    static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    private final JsonRequestReader reader;
    private final ResultService service;
    private final ReadAudit readAudit;

    ResultController(JsonRequestReader reader, ResultService service, ReadAudit readAudit) {
        this.reader = reader;
        this.service = service;
        this.readAudit = readAudit;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('RESULT_ENTER')")
    @ReadAuditExempt(CREATE_EXEMPT)
    @Operation(
            operationId = "createResult",
            summary = "Enter a result",
            description = "Enters the result of one test for a registered sample of the department. The attributes"
                    + " are validated against the test's current form (send the version you rendered). Flags come"
                    + " from the form's reference and critical ranges. Entry is release in the MVP. Needs"
                    + " RESULT_ENTER in the department. Idempotent: send a key issued for this save"
                    + " (POST /api/v1/operations, kind result) as the Idempotency-Key, and the same key when retrying"
                    + " it; a retry gets the original response and never enters a second result.")
    @ApiResponse(
            responseCode = "201",
            description = "Entered (or the stored response of an earlier request with the same key)")
    @ApiResponse(
            responseCode = "400",
            description = "Missing or invalid fields, attributes that do not match the form (field"
                    + " attributes/<field>), a form version the test never had, a missing or malformed"
                    + " Idempotency-Key, a key not issued to you (or issued for another kind of save or department),"
                    + " or a body that is not a JSON object",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to enter results in the department (or no such department)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "The test or the sample is not one of the department's, a key that is someone else's, or a"
                    + " save no longer available to you",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "409",
            description = "The test is retired (\"This test is no longer offered.\"), the form version is no longer"
                    + " current (reload the form), the sample already has a result for the test, the Idempotency-Key"
                    + " was used for a different request, or the save was cancelled (abandoned)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description = ApiDocs.RECORD_BUSY,
            headers =
                    @Header(
                            name = "Retry-After",
                            description = "Seconds to wait before trying again",
                            schema = @Schema(type = "integer", minimum = "1")),
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = EnterResultRequest.class)))
    ResponseEntity<ResultResponse> createResult(
            @Parameter(
                            in = ParameterIn.HEADER,
                            name = IdempotentCreates.HEADER,
                            required = true,
                            description = "The operation key issued for this save (POST /api/v1/operations); the"
                                    + " same one on every retry of it",
                            schema = @Schema(type = "string", format = "uuid"))
                    @RequestHeader(name = IdempotentCreates.HEADER, required = false)
                    String idempotencyKey,
            InputStream body) {
        JsonRequestReader.Body<EnterResultRequest> request = reader.read(body, EnterResultRequest.class);
        IdempotentCreates.Request idempotency =
                IdempotentCreates.Request.of(idempotencyKey, "POST", "/api/v1/results", request.tree());
        IdempotentCreates.Created<ResultResponse> created = service.enter(idempotency, request.value());
        return ResponseEntity.status(created.status()).body(created.body());
    }

    @GetMapping
    @PreAuthorize("hasAuthority('RESULT_READ')")
    @Operation(
            operationId = "listResults",
            summary = "Results of a department",
            description = "One page of the department's results, filtered by test, received time and status. Needs"
                    + " RESULT_READ in the department. Page through the list with nextCursor and previousCursor"
                    + " (keyset paging, the same cost at any depth); there are no page numbers. A cursor is only a"
                    + " position: the filters and your department apply on every page.")
    @ApiResponse(responseCode = "200", description = "One page of results")
    @ApiResponse(
            responseCode = "400",
            description = "An invalid query parameter, a cursor that is malformed or out of date (start again from"
                    + " the first page), or the removed page number (page through the list with cursor)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read results in the department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "The department does not exist or is not one of yours (the same answer in both cases), or"
                    + " the test is not one of the department's tests",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    Audited<ResultPageResponse> listResults(
            @Parameter(description = "Department code, e.g. serology", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(description = "Test code, e.g. dengue_igm") @RequestParam(name = "test", required = false)
                    String test,
            @Parameter(
                            description = "Received at or after (ISO-8601 with offset)",
                            schema = @Schema(type = "string", format = "date-time"))
                    @RequestParam(name = "from", required = false)
                    String from,
            @Parameter(
                            description = "Received before (ISO-8601 with offset)",
                            schema = @Schema(type = "string", format = "date-time"))
                    @RequestParam(name = "to", required = false)
                    String to,
            @Parameter(
                            description = "Result status",
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"ENTERED", "VERIFIED"}))
                    @RequestParam(name = "status", required = false)
                    String status,
            // Removed (M1.19): received only to be refused, and left out of the API description.
            @Parameter(hidden = true) @RequestParam(name = KeysetCursor.OFFSET_PAGE, required = false) String page,
            @Parameter(
                            description = "Page size, at most 200",
                            schema = @Schema(type = "integer", minimum = "1", maximum = "200", defaultValue = "50"))
                    @RequestParam(name = "size", required = false)
                    String size,
            @Parameter(
                            description = "Sort order by received time",
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"receivedAt,desc", "receivedAt,asc"},
                                            defaultValue = "receivedAt,desc"))
                    @RequestParam(name = "sort", required = false)
                    String sort,
            @Parameter(
                            description = "A position from nextCursor or previousCursor of an earlier page, sent with"
                                    + " the same filters, sort and size. Omit for the first page")
                    @RequestParam(name = "cursor", required = false)
                    String cursor) {
        ResultListQuery query = ResultListQuery.parse(department, test, from, to, status, page, size, sort, cursor);
        ResultPageResponse answer = service.list(query);
        return readAudit.list(ReadKind.RESULTS_LISTED, query.department(), filters(query), page(query), answer);
    }

    /**
     * The list row's filters, from the parsed query the service was given (section 5d, (a), "The days of a list row"):
     * the test and status codes, the Guyana date of {@code from}, and the Guyana date of the instant just before
     * {@code to} ({@code to} is exclusive, so a {@code to} at Guyana midnight names the day before); each null when not
     * sent.
     */
    static ReadFilters filters(ResultListQuery query) {
        return new ReadFilters(
                query.test(),
                query.status() == null ? null : query.status().name(),
                query.from() == null ? null : LocalDate.ofInstant(query.from(), GUYANA),
                query.to() == null ? null : LocalDate.ofInstant(query.to().minusNanos(1), GUYANA));
    }

    /** Which page was served: the first (no cursor), or the page after or before the cursor's position. */
    static ReadPage page(ResultListQuery query) {
        if (query.cursor() == null) {
            return ReadPage.FIRST;
        }
        return switch (query.cursor().direction()) {
            case AFTER -> ReadPage.AFTER;
            case BEFORE -> ReadPage.BEFORE;
        };
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('RESULT_READ')")
    @Operation(
            operationId = "getResult",
            summary = "One result",
            description = "One result of one of your departments. Needs RESULT_READ in its department.")
    @ApiResponse(responseCode = "200", description = "The result")
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read results in any department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such result in a department where you may read results (the same answer whether or not"
                    + " it exists elsewhere)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    Audited<ResultResponse> getResult(
            @Parameter(description = "Result id", schema = @Schema(type = "string", format = "uuid")) @PathVariable
                    String id) {
        return readAudit.detail(ReadKind.RESULT_VIEWED, service.get(id));
    }
}

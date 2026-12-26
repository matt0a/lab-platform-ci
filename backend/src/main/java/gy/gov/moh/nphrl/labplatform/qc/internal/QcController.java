package gy.gov.moh.nphrl.labplatform.qc.internal;

import gy.gov.moh.nphrl.labplatform.identity.IdempotentCreates;
import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import gy.gov.moh.nphrl.labplatform.shared.JsonRequestReader;
import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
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
 * QC runs and readings (plan S2.6a), corrective actions and Levey-Jennings data (S2.6b). {@code @PreAuthorize} is only
 * a coarse gate (the permission in at least one department); {@link QcEntryService} and {@link QcReviewService} check
 * the department itself. Bodies are read by {@link JsonRequestReader} and
 * query parameters as text, so no submitted value reaches a log or an exception.
 */
@RestController
@RequestMapping("/api/v1/qc")
@Tag(name = "qc", description = "QC runs, control readings, lots, corrective actions and Levey-Jennings data")
class QcController {

    private static final String RUNS = "/api/v1/qc/runs";
    private static final String PREPARING =
            "QC results are being prepared (after a restart or a data load); try again" + " after Retry-After seconds";

    private final JsonRequestReader reader;
    private final QcEntryService service;
    private final QcReviewService review;

    QcController(JsonRequestReader reader, QcEntryService service, QcReviewService review) {
        this.reader = reader;
        this.service = service;
        this.review = review;
    }

    @PostMapping("/runs")
    @PreAuthorize("hasAuthority('QC_ENTER')")
    @Operation(
            operationId = "createQcRun",
            summary = "Enter a QC run",
            description = "Enters one QC run of a test with its control readings (every control level, every kit"
                    + " control, or every limit control such as the HIV Ag/Ab ELISA's four optical densities),"
                    + " and evaluates them against the lot targets and the test's earlier readings (Westgard rules,"
                    + " kit controls, and each limit control against its kit limit) in the same transaction. Needs"
                    + " QC_ENTER in the department. Idempotent: send a"
                    + " key issued for this save (POST /api/v1/operations, kind qc_run) as the Idempotency-Key, and the"
                    + " same key when retrying it; a retry gets the original response and never enters a second run. That"
                    + " response shows the run as it was first saved: later readings or re-evaluation can change its"
                    + " status and review state, so read the current verdict with GET /api/v1/qc/runs/{id}.")
    @ApiResponse(
            responseCode = "201",
            description = "Entered and evaluated (or the stored response of an earlier request with the same key)")
    @ApiResponse(
            responseCode = "400",
            description = "Missing or invalid fields: a lot that is not a control lot of the test, not in use on runAt"
                    + " or repeating a level of the run (field readings[i].lotId), a value of the wrong kind"
                    + " (readings[i].value), a runAt in the future; only when all of those pass, a numeric or limit"
                    + " control value outside the test's plausible range, the minimum and maximum of the value field"
                    + " of its current form, both included (readings[i].value, e.g. \"Enter a glucose value between"
                    + " 0.5 and 60.0 mmol/L.\"); a missing or malformed Idempotency-Key, a key not"
                    + " issued to you (or issued for another kind of save or department), or a body that is not a"
                    + " JSON object",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to enter QC in the department (or no such department)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "The test is not one of the department's, a lot is not in a department where you may read or"
                    + " enter QC (the same answer whether or not it exists elsewhere), a key that is someone else's,"
                    + " or a save no longer available to you",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "409",
            description = "The test is retired (\"This test is no longer offered.\"), the test's QC data was changed"
                    + " at the same time (reload and try again), a lot is misconfigured, the Idempotency-Key was used"
                    + " for a different request, or the save was cancelled (abandoned)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description = "The test's QC data is busy (a lock wait timed out); try again",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = CreateQcRunRequest.class)))
    ResponseEntity<QcRunResponse> createQcRun(
            @Parameter(
                            in = ParameterIn.HEADER,
                            name = IdempotentCreates.HEADER,
                            required = true,
                            description = "The operation key issued for this save (POST /api/v1/operations, kind"
                                    + " qc_run); the same one on every retry of it",
                            schema = @Schema(type = "string", format = "uuid"))
                    @RequestHeader(name = IdempotentCreates.HEADER, required = false)
                    String idempotencyKey,
            InputStream body) {
        JsonRequestReader.Body<CreateQcRunRequest> request = reader.read(body, CreateQcRunRequest.class);
        IdempotentCreates.Request idempotency =
                IdempotentCreates.Request.of(idempotencyKey, "POST", RUNS, request.tree());
        IdempotentCreates.Created<QcRunResponse> created = service.createRun(idempotency, request.value());
        return ResponseEntity.status(created.status()).body(created.body());
    }

    @PostMapping("/runs/{id}/readings")
    @PreAuthorize("hasAuthority('QC_ENTER')")
    @Operation(
            operationId = "addQcReading",
            summary = "Add a missing level to a QC run",
            description = "Adds one control reading (a numeric or limit control level, or a kit control, the run does"
                    + " not have yet) to a run, and"
                    + " re-evaluates the test's readings in the same transaction. Answers the whole run. Needs"
                    + " QC_ENTER in the run's department. Idempotent like createQcRun (key kind qc_run): a retry gets the"
                    + " response as first saved; the current verdict is GET /api/v1/qc/runs/{id}.")
    @ApiResponse(
            responseCode = "201",
            description = "Added and evaluated (or the stored response of an earlier request with the same key)")
    @ApiResponse(
            responseCode = "400",
            description = "Missing or invalid fields: a lot that is not a control lot of the run's test, not in use on"
                    + " the run's date or repeating a level of the run (field lotId), a value of the wrong kind"
                    + " (value); only when all of those pass, a numeric or limit control value outside the test's"
                    + " plausible range (value,"
                    + " as for createQcRun); a missing, malformed or unusable Idempotency-Key, or a body that is not a"
                    + " JSON object",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to enter QC in the run's department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such run or lot in a department where you may read or enter QC (the same answer whether"
                    + " or not it exists elsewhere), a key that is someone else's, or a save no longer available to"
                    + " you",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "409",
            description = "The test is retired (\"This test is no longer offered.\"), the test's QC data was changed"
                    + " at the same time (reload and try again), a lot is misconfigured, the Idempotency-Key was used"
                    + " for a different request, or the save was cancelled (abandoned)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description = "The test's QC data is busy (a lock wait timed out); try again",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = QcReadingRequest.class)))
    ResponseEntity<QcRunResponse> addQcReading(
            @Parameter(description = "QC run id", schema = @Schema(type = "string", format = "uuid")) @PathVariable
                    String id,
            @Parameter(
                            in = ParameterIn.HEADER,
                            name = IdempotentCreates.HEADER,
                            required = true,
                            description = "The operation key issued for this save (POST /api/v1/operations, kind"
                                    + " qc_run); the same one on every retry of it",
                            schema = @Schema(type = "string", format = "uuid"))
                    @RequestHeader(name = IdempotentCreates.HEADER, required = false)
                    String idempotencyKey,
            InputStream body) {
        UUID runId = QcEntryService.parseId(id).orElseThrow(() -> Problems.notFound(QcEvaluationService.RUN_NOT_FOUND));
        JsonRequestReader.Body<QcReadingRequest> request = reader.read(body, QcReadingRequest.class);
        IdempotentCreates.Request idempotency =
                IdempotentCreates.Request.of(idempotencyKey, "POST", RUNS + "/" + runId + "/readings", request.tree());
        IdempotentCreates.Created<QcRunResponse> created = service.addReading(idempotency, runId, request.value());
        return ResponseEntity.status(created.status()).body(created.body());
    }

    @GetMapping("/runs")
    @PreAuthorize("hasAuthority('QC_READ')")
    @Operation(
            operationId = "listQcRuns",
            summary = "QC runs of a department",
            description = "One page of the department's QC runs, newest first, with their readings and evaluation,"
                    + " filtered by test, derived status and review state. Needs QC_READ in the department. Page"
                    + " through the list with nextCursor and previousCursor (keyset paging, the same cost at any"
                    + " depth); there are no page numbers. A cursor is only a position: the filters and your"
                    + " department apply on every page.")
    @ApiResponse(responseCode = "200", description = "One page of runs")
    @ApiResponse(
            responseCode = "400",
            description = "An invalid query parameter, a cursor that is malformed or out of date (start again from"
                    + " the first page), or the removed page number (page through the list with cursor)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read QC in the department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "The department does not exist or is not one of yours (the same answer in both cases), or"
                    + " the test is not one of the department's tests",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description = PREPARING,
            headers =
                    @Header(
                            name = "Retry-After",
                            description = "Seconds to wait before asking again",
                            schema = @Schema(type = "integer", minimum = "1")),
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    QcRunPageResponse listQcRuns(
            @Parameter(description = "Department code, e.g. haem-chem", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(description = "Test code, e.g. glucose") @RequestParam(name = "test", required = false)
                    String test,
            @Parameter(
                            description = "Derived status",
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"ACCEPTED", "WARNING", "REJECTED"}))
                    @RequestParam(name = "status", required = false)
                    String status,
            @Parameter(
                            description = "Review state",
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"NONE", "OPEN", "CLOSED"}))
                    @RequestParam(name = "review", required = false)
                    String review,
            // Removed (M1.19): received only to be refused, and left out of the API description.
            @Parameter(hidden = true) @RequestParam(name = KeysetCursor.OFFSET_PAGE, required = false) String page,
            @Parameter(
                            description = "Page size, at most 200",
                            schema = @Schema(type = "integer", minimum = "1", maximum = "200", defaultValue = "50"))
                    @RequestParam(name = "size", required = false)
                    String size,
            @Parameter(
                            description = "A position from nextCursor or previousCursor of an earlier page, sent with"
                                    + " the same filters and size. Omit for the first page")
                    @RequestParam(name = "cursor", required = false)
                    String cursor) {
        return service.listRuns(QcRunListQuery.parse(department, test, status, review, page, size, cursor));
    }

    @GetMapping("/runs/{id}")
    @PreAuthorize("hasAuthority('QC_READ')")
    @Operation(
            operationId = "getQcRun",
            summary = "One QC run",
            description = "One QC run of one of your departments, with its readings and evaluation (also the record"
                    + " linked from a completed qc_run save). Needs QC_READ in its department.")
    @ApiResponse(responseCode = "200", description = "The run")
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read QC in any department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such run in a department where you may read QC (the same answer whether or not it"
                    + " exists elsewhere)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description = PREPARING,
            headers =
                    @Header(
                            name = "Retry-After",
                            description = "Seconds to wait before asking again",
                            schema = @Schema(type = "integer", minimum = "1")),
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    QcRunResponse getQcRun(
            @Parameter(description = "QC run id", schema = @Schema(type = "string", format = "uuid")) @PathVariable
                    String id) {
        return service.getRun(id);
    }

    @GetMapping("/lots")
    @PreAuthorize("hasAuthority('QC_READ')")
    @Operation(
            operationId = "listQcLots",
            summary = "QC lots of a department",
            description = "The department's control lots (numeric levels with their targets, kit controls with their"
                    + " expected readings, limit controls with their kit limit, unit and decimals), optionally of one"
                    + " test, including lots no longer in use. Without a test,"
                    + " the lots of retired tests are left out (they take no new runs); naming a retired test lists"
                    + " its lots. Needs QC_READ in the department.")
    @ApiResponse(responseCode = "200", description = "The lots, by test, level or kit control, then start of use")
    @ApiResponse(
            responseCode = "400",
            description = "An invalid query parameter",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read QC in the department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "The department does not exist or is not one of yours (the same answer in both cases), or"
                    + " the test is not one of the department's tests",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description = PREPARING,
            headers =
                    @Header(
                            name = "Retry-After",
                            description = "Seconds to wait before asking again",
                            schema = @Schema(type = "integer", minimum = "1")),
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    List<QcLotResponse> listQcLots(
            @Parameter(description = "Department code, e.g. haem-chem", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(description = "Test code, e.g. glucose") @RequestParam(name = "test", required = false)
                    String test) {
        List<Problems.FieldError> errors = new ArrayList<>();
        if (department == null || department.isBlank()) {
            errors.add(new Problems.FieldError("department", "is required"));
        } else if (department.length() > 64) {
            errors.add(new Problems.FieldError("department", "is too long"));
        }
        if (test != null && test.length() > 64) {
            errors.add(new Problems.FieldError("test", "is too long"));
        }
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        return service.listLots(department, test == null || test.isBlank() ? null : test);
    }

    // ---- S2.6b: corrective actions and Levey-Jennings data ----

    @PostMapping("/runs/{id}/corrective-actions")
    @PreAuthorize("hasAuthority('QC_CORRECTIVE_ACTION')")
    @Operation(
            operationId = "recordQcCorrectiveAction",
            summary = "Record a corrective action on a rejected QC run",
            description = "Records what was done about a rejected run whose review is OPEN, and closes the review"
                    + " (CLOSED) in the same transaction. If a later reading adds a reject rule, the review reopens and"
                    + " this action stays in the run's history. Needs QC_CORRECTIVE_ACTION in the run's department (lab"
                    + " heads). Idempotent: send a key issued for this save (POST /api/v1/operations, kind"
                    + " qc_corrective_action) as the Idempotency-Key, and the same key when retrying it; a retry gets"
                    + " the original response and never records a second action.")
    @ApiResponse(
            responseCode = "201",
            description = "Recorded, and the run's review closed (or the stored response of an earlier request with the"
                    + " same key)")
    @ApiResponse(
            responseCode = "400",
            description = "A missing, too long or invalid action (field action); a missing, malformed or unusable"
                    + " Idempotency-Key, or a body that is not a JSON object",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to record corrective actions in the run's department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such run in a department where you may read QC or record corrective actions (the same"
                    + " answer whether or not it exists elsewhere), a key that is someone else's, or a save no longer"
                    + " available to you",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "409",
            description = "The run's review is not OPEN (it is not rejected, or already closed), the test's QC data was"
                    + " changed at the same time (reload and try again), the Idempotency-Key was used for a different"
                    + " request, or the save was cancelled (abandoned)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description = "The test's QC data is busy (a lock wait timed out); try again",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = QcCorrectiveActionRequest.class)))
    ResponseEntity<QcCorrectiveActionResponse> recordQcCorrectiveAction(
            @Parameter(description = "QC run id", schema = @Schema(type = "string", format = "uuid")) @PathVariable
                    String id,
            @Parameter(
                            in = ParameterIn.HEADER,
                            name = IdempotentCreates.HEADER,
                            required = true,
                            description = "The operation key issued for this save (POST /api/v1/operations, kind"
                                    + " qc_corrective_action); the same one on every retry of it",
                            schema = @Schema(type = "string", format = "uuid"))
                    @RequestHeader(name = IdempotentCreates.HEADER, required = false)
                    String idempotencyKey,
            InputStream body) {
        UUID runId = QcEntryService.parseId(id).orElseThrow(() -> Problems.notFound(QcEvaluationService.RUN_NOT_FOUND));
        JsonRequestReader.Body<QcCorrectiveActionRequest> request = reader.read(body, QcCorrectiveActionRequest.class);
        IdempotentCreates.Request idempotency = IdempotentCreates.Request.of(
                idempotencyKey, "POST", RUNS + "/" + runId + "/corrective-actions", request.tree());
        IdempotentCreates.Created<QcCorrectiveActionResponse> created =
                review.recordCorrectiveAction(idempotency, runId, request.value());
        return ResponseEntity.status(created.status()).body(created.body());
    }

    @GetMapping("/corrective-actions/{id}")
    @PreAuthorize("hasAuthority('QC_READ')")
    @Operation(
            operationId = "getQcCorrectiveAction",
            summary = "One QC corrective action",
            description = "One corrective action of one of your departments (also the record linked from a completed"
                    + " qc_corrective_action save). Needs QC_READ in its department.")
    @ApiResponse(responseCode = "200", description = "The corrective action")
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read QC in any department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such corrective action in a department where you may read QC (the same answer whether"
                    + " or not it exists elsewhere)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description = PREPARING,
            headers =
                    @Header(
                            name = "Retry-After",
                            description = "Seconds to wait before asking again",
                            schema = @Schema(type = "integer", minimum = "1")),
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    QcCorrectiveActionResponse getQcCorrectiveAction(
            @Parameter(description = "Corrective action id", schema = @Schema(type = "string", format = "uuid"))
                    @PathVariable
                    String id) {
        return review.getCorrectiveAction(id);
    }

    @GetMapping("/levey-jennings")
    @PreAuthorize("hasAuthority('QC_READ')")
    @Operation(
            operationId = "getLeveyJennings",
            summary = "Levey-Jennings data of a QC lot",
            description = "The readings of one numeric or limit control lot (one level of one test; lots and levels"
                    + " are never pooled) in a time range, each with the rules it broke and its run's status, review"
                    + " state and corrective actions, and where the lot starts and ends. A numeric lot (Levey-Jennings"
                    + " chart): each reading's z-score against the lot's targets, the target mean and the lines at 1,"
                    + " 2 and 3 target SD (limits; kitLimit null). A limit lot (kit limit chart): no z-scores and no"
                    + " SD lines (limits null), the lot's kit limit (kitLimit). Full precision: round for display."
                    + " Needs QC_READ in the lot's department.")
    @ApiResponse(responseCode = "200", description = "The chart data")
    @ApiResponse(
            responseCode = "400",
            description = "A missing or invalid query parameter, or a kit-control lot (field lot)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read QC in any department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such lot in a department where you may read QC (the same answer whether or not it"
                    + " exists elsewhere)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description = PREPARING,
            headers =
                    @Header(
                            name = "Retry-After",
                            description = "Seconds to wait before asking again",
                            schema = @Schema(type = "integer", minimum = "1")),
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    QcLeveyJenningsResponse getLeveyJennings(
            @Parameter(
                            description = "QC lot id (a numeric or limit control level, from GET /api/v1/qc/lots)",
                            required = true,
                            schema = @Schema(type = "string", format = "uuid"))
                    @RequestParam(name = "lot", required = false)
                    String lot,
            @Parameter(
                            description = "Measured at or after (inclusive), a date and time with an offset, e.g."
                                    + " 2026-11-01T00:00:00-04:00; omit for the lot's first reading",
                            schema = @Schema(type = "string", format = "date-time"))
                    @RequestParam(name = "from", required = false)
                    String from,
            @Parameter(
                            description = "Measured before (exclusive), a date and time with an offset; omit for the"
                                    + " lot's last reading",
                            schema = @Schema(type = "string", format = "date-time"))
                    @RequestParam(name = "to", required = false)
                    String to) {
        return review.leveyJennings(QcLeveyJenningsQuery.parse(lot, from, to));
    }
}

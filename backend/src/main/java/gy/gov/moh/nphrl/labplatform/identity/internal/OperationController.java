package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.OperationKind;
import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import gy.gov.moh.nphrl.labplatform.shared.JsonRequestReader;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.Problems.FieldError;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Server-issued operation keys for creates (plan step S1.13b), and the later saves of a cancelled save and the recently
 * cancelled saves (main-application plan M1.6a); see {@link OperationService} for the rules. No handler logs a key.
 * {@code @PreAuthorize} is only a coarse gate (a create permission in at least one department); the service checks
 * the operation's department and kind.
 */
@RestController
@RequestMapping("/api/v1/operations")
@Tag(name = "operations", description = "Keys and outcomes of saves")
class OperationController {

    private static final String GATE =
            "hasAnyAuthority('SAMPLE_REGISTER', 'RESULT_ENTER', 'QC_ENTER', 'QC_CORRECTIVE_ACTION')";

    private final JsonRequestReader reader;
    private final OperationService service;

    OperationController(JsonRequestReader reader, OperationService service) {
        this.reader = reader;
        this.service = service;
    }

    @PostMapping
    @PreAuthorize(GATE)
    @Operation(
            operationId = "issueOperation",
            summary = "Get a key for the next save",
            description = "Issues a key for one save (a sample registration, a result entry, a QC run entry or a QC"
                    + " corrective action) in the department; send it as the Idempotency-Key of the create and of every"
                    + " retry of it. Needs the create permission (SAMPLE_REGISTER, RESULT_ENTER, QC_ENTER or"
                    + " QC_CORRECTIVE_ACTION) in the department. Refused while an"
                    + " earlier save of yours of the same kind in the department has no outcome yet or its outcome has"
                    + " not been acknowledged: recover it first (list, then retry, abandon or acknowledge).")
    @ApiResponse(responseCode = "201", description = "The new key (status ISSUED)")
    @ApiResponse(
            responseCode = "400",
            description = "Missing or invalid fields, or a body that is not a JSON object",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to create this kind of record in the department (or no such department)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "409",
            description = "An earlier save of the same kind in the department is unresolved: finish or check it first",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = IssueOperationRequest.class)))
    ResponseEntity<OperationView> issueOperation(InputStream body) {
        IssueOperationRequest request =
                reader.read(body, IssueOperationRequest.class).value();
        OperationKind kind = OperationKind.fromCode(request.kind())
                .orElseThrow(() -> Problems.invalid("kind", "must be sample, result, qc_corrective_action or qc_run"));
        return ResponseEntity.status(HttpStatus.CREATED).body(service.issue(kind, request.department()));
    }

    @GetMapping
    @PreAuthorize(GATE)
    @Operation(
            operationId = "listOperations",
            summary = "Your unresolved or recently cancelled saves in a department",
            description = "Two lists, metadata only. By default (or with unacknowledged=true): your saves in the"
                    + " department that have no outcome yet (ISSUED) or whose outcome you have not acknowledged"
                    + " (COMPLETED or ABANDONED), oldest first, however old; saves of a kind you can no longer create"
                    + " in the department are left out. With recentlyAbandoned=true and a kind: your saves of that"
                    + " kind in the department that were cancelled (ABANDONED, acknowledged or not) in the last 30"
                    + " minutes on the server's clock, oldest first, at most 20; a kind you may not create in the"
                    + " department answers 404, as a department that is not yours.")
    @ApiResponse(responseCode = "200", description = "The saves of the requested list (possibly none)")
    @ApiResponse(
            responseCode = "400",
            description = "A missing or invalid query parameter, or both lists asked for at once",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to create records in any department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "The department does not exist or is not one of yours, or (with recentlyAbandoned) you may"
                    + " not create this kind of record there (the same answer in every case)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    List<OperationView> listOperations(
            @Parameter(description = "Department code, e.g. serology", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(
                            description = "Only unacknowledged saves (the default list): only true is accepted (any"
                                    + " other value is a 400 field error); not together with recentlyAbandoned",
                            schema =
                                    @Schema(
                                            implementation = Boolean.class,
                                            allowableValues = "true",
                                            defaultValue = "true"))
                    @RequestParam(name = "unacknowledged", required = false)
                    String unacknowledged,
            @Parameter(
                            description = "Your saves of one kind cancelled in the last 30 minutes, acknowledged or"
                                    + " not, instead of the default list: only true is accepted (any other value is a"
                                    + " 400 field error); needs kind",
                            schema = @Schema(implementation = Boolean.class, allowableValues = "true"))
                    @RequestParam(name = "recentlyAbandoned", required = false)
                    String recentlyAbandoned,
            @Parameter(
                            description = "The kind of save, with recentlyAbandoned only (required there)",
                            schema = @Schema(allowableValues = {"sample", "result", "qc_run", "qc_corrective_action"}))
                    @RequestParam(name = "kind", required = false)
                    String kind) {
        List<FieldError> errors = new ArrayList<>();
        if (department == null || department.isBlank()) {
            errors.add(new FieldError("department", "is required"));
        } else if (department.length() > 64) {
            errors.add(new FieldError("department", "is too long"));
        }
        if (unacknowledged != null && !unacknowledged.equals("true")) {
            errors.add(new FieldError("unacknowledged", "must be true"));
        }
        if (recentlyAbandoned != null) {
            if (!recentlyAbandoned.equals("true")) {
                errors.add(new FieldError("recentlyAbandoned", "must be true"));
            } else if (unacknowledged != null) {
                errors.add(new FieldError("recentlyAbandoned", "cannot be combined with unacknowledged"));
            }
        }
        OperationKind operationKind = null;
        if (kind != null) {
            operationKind = OperationKind.fromCode(kind).orElse(null);
            if (operationKind == null) {
                errors.add(new FieldError("kind", "must be sample, result, qc_corrective_action or qc_run"));
            } else if (recentlyAbandoned == null) {
                errors.add(new FieldError("kind", "is only used with recentlyAbandoned=true"));
            }
        } else if ("true".equals(recentlyAbandoned)) {
            errors.add(new FieldError("kind", "is required with recentlyAbandoned=true"));
        }
        if (!errors.isEmpty()) {
            throw Problems.invalid(errors);
        }
        if (recentlyAbandoned != null) {
            return service.listRecentlyAbandoned(department, operationKind);
        }
        return service.listUnresolved(department);
    }

    @GetMapping("/{key}/later-saves")
    @PreAuthorize(GATE)
    @Operation(
            operationId = "listLaterSaves",
            summary = "Your saves since a cancelled save",
            description = "For one of your saves that was cancelled (ABANDONED, acknowledged or not): your saves of"
                    + " the same kind in the same department that were made since it was started, oldest first, at"
                    + " most five, and whether there are more. Each is the time it was saved and the record it"
                    + " created, which is given only if you may read that kind of record there. Read-only. Needs the"
                    + " create permission of its kind in its department. Unrelated saves can be among them and the"
                    + " one that matters can be beyond the fifth: it is evidence to compare with, not a verdict.")
    @ApiResponse(responseCode = "200", description = "The later saves (possibly none)")
    @ApiResponse(
            responseCode = "403",
            description = "No permission to create records in any department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such save available to you (unknown, someone else's, or you may no longer create its"
                    + " kind of record in its department; the same answer in every case)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "409",
            description = "The save was not cancelled (ISSUED or COMPLETED); nothing changed",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    LaterSaves listLaterSaves(
            @Parameter(description = "Operation key", schema = @Schema(type = "string", format = "uuid")) @PathVariable
                    String key) {
        return service.laterSaves(key);
    }

    @GetMapping("/{key}")
    @PreAuthorize(GATE)
    @Operation(
            operationId = "getOperation",
            summary = "One of your saves",
            description = "The status of one of your saves, with the stored HTTP status and a link to the created"
                    + " record once completed. Needs the create permission of its kind in its department.")
    @ApiResponse(responseCode = "200", description = "The save")
    @ApiResponse(
            responseCode = "403",
            description = "No permission to create records in any department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such save available to you (unknown, someone else's, or you may no longer create its"
                    + " kind of record in its department; the same answer in every case)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    OperationView getOperation(
            @Parameter(description = "Operation key", schema = @Schema(type = "string", format = "uuid")) @PathVariable
                    String key) {
        return service.get(key);
    }

    @PostMapping("/{key}/heartbeat")
    @PreAuthorize(GATE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(
            operationId = "heartbeatOperation",
            summary = "Say a save is still being tried",
            description = "Sent by the window that holds the save while it is trying it (a request in flight or a"
                    + " retry scheduled). Keeps the save shown as active, on the server's clock, for 20 seconds from"
                    + " now, never less than before, so another window waits for it instead of cancelling it. Renews"
                    + " only a save that has no outcome yet (ISSUED); for a COMPLETED or ABANDONED save nothing"
                    + " changes. No request body and no response body. Needs the create permission of its kind in its"
                    + " department.")
    @ApiResponse(responseCode = "204", description = "Received (renewed if the save is still ISSUED)")
    @ApiResponse(
            responseCode = "403",
            description = "No permission to create records in any department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such save available to you (the same answer in every case); nothing changed",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    void heartbeatOperation(
            @Parameter(description = "Operation key", schema = @Schema(type = "string", format = "uuid")) @PathVariable
                    String key) {
        service.heartbeat(key);
    }

    @PostMapping("/{key}/abandon")
    @PreAuthorize(GATE)
    @Operation(
            operationId = "abandonOperation",
            summary = "Cancel a save that did not go through",
            description = "If no create has committed under this key, the save becomes ABANDONED (final: a create"
                    + " with this key is then refused). If one has, it stays COMPLETED. Waits for a create still in"
                    + " progress on the key. Idempotent; answers the resulting save. With ifInactive=true, a save that"
                    + " has no outcome yet and is still being tried by the window holding it (active, on the server's"
                    + " clock) is left as it is and answered ISSUED with active true.")
    @ApiResponse(
            responseCode = "200",
            description = "The save after the call: ABANDONED or COMPLETED; with ifInactive=true also ISSUED (active)"
                    + " when it is still being tried")
    @ApiResponse(
            responseCode = "400",
            description = "An invalid query parameter; nothing changed",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to create records in any department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such save available to you (the same answer in every case); nothing changed",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    OperationView abandonOperation(
            @Parameter(description = "Operation key", schema = @Schema(type = "string", format = "uuid")) @PathVariable
                    String key,
            @Parameter(
                            description = "Abandon only if the save is not being tried any more (its lease has lapsed);"
                                    + " only true is accepted (any other value is a 400 field error). Leave it out to"
                                    + " abandon in any case.",
                            schema = @Schema(implementation = Boolean.class, allowableValues = "true"))
                    @RequestParam(name = "ifInactive", required = false)
                    String ifInactive) {
        if (ifInactive != null && !ifInactive.equals("true")) {
            throw Problems.invalid("ifInactive", "must be true");
        }
        return service.abandon(key, ifInactive != null);
    }

    @PostMapping("/{key}/ack")
    @PreAuthorize(GATE)
    @Operation(
            operationId = "acknowledgeOperation",
            summary = "Confirm the outcome of a save was shown",
            description = "Marks a COMPLETED or ABANDONED save as acknowledged, so a new key of its kind can be"
                    + " issued in its department. Idempotent.")
    @ApiResponse(responseCode = "200", description = "The acknowledged save")
    @ApiResponse(
            responseCode = "403",
            description = "No permission to create records in any department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such save available to you (the same answer in every case); nothing changed",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "409",
            description = "The save has no outcome yet (ISSUED): retry it or abandon it first",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    OperationView acknowledgeOperation(
            @Parameter(description = "Operation key", schema = @Schema(type = "string", format = "uuid")) @PathVariable
                    String key) {
        return service.acknowledge(key);
    }
}

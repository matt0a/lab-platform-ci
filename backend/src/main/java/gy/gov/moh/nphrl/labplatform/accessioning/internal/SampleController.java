package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Audited;
import gy.gov.moh.nphrl.labplatform.identity.IdempotentCreates;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.ReadAudit;
import gy.gov.moh.nphrl.labplatform.identity.ReadAuditExempt;
import gy.gov.moh.nphrl.labplatform.identity.ReadKind;
import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import gy.gov.moh.nphrl.labplatform.shared.JsonRequestReader;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.InputStream;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sample registration and lookup (plan §2.4, steps S1.8 and S1.13b). The accession lookup takes the number in the
 * body ({@code POST /samples/lookup}, D37); {@code GET /samples/{id}} takes the internal id. The coarse gate (the
 * permission in at least one department) is {@code @PreAuthorize} on the create and on {@code getSample}, and the same
 * check made first inside the lookup; {@link SampleService} checks the department itself.
 *
 * <p>The two reads answer an audited sample (main-application plan, section 5d, step M4.6): each obtains its answer from
 * {@link ReadAudit} after the service's transaction has ended, so the audit row has committed before any byte of the
 * sample is written. The lookup also records its refusals ({@code found: false}), so its coarse check is made inside
 * the method, where the refusal can be recorded. The create is not read-audited ({@link ReadAuditExempt}).
 *
 * <p>The body is read as a raw stream by {@link JsonRequestReader}, not bound with {@code @Valid @RequestBody}:
 * Spring MVC logs bound arguments and binding errors at DEBUG, and those would quote patient codes and accession
 * numbers.
 */
@RestController
@RequestMapping("/api/v1/samples")
@Tag(name = "accessioning", description = "Sample registration")
class SampleController {

    /**
     * Why the create is not read-audited; the same text is on {@code ReadAuditArchitectureTest}'s
     * {@code READ_AUDIT_EXEMPT_ALLOW_LIST}.
     */
    static final String CREATE_EXEMPT =
            "a create answers the record its caller has just saved, and a replay returns the"
                    + " stored answer only to the caller who made it (IdempotentCreates); it reads no record of anyone else";

    /** The message of the coarse refusal (the 403 problem body is fixed and does not show it). */
    private static final String NOT_PERMITTED = "Not permitted.";

    private final JsonRequestReader reader;
    private final SampleService service;
    private final ReadAudit readAudit;

    SampleController(JsonRequestReader reader, SampleService service, ReadAudit readAudit) {
        this.reader = reader;
        this.service = service;
        this.readAudit = readAudit;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SAMPLE_REGISTER')")
    @ReadAuditExempt(CREATE_EXEMPT)
    @Operation(
            operationId = "createSample",
            summary = "Register a sample",
            description = "Registers a sample of the department with its coded patient (created on first use)."
                    + " Without an accession number one is generated for the Guyana day the sample was received."
                    + " Needs SAMPLE_REGISTER in the department. Idempotent: send a key issued for this save"
                    + " (POST /api/v1/operations, kind sample) as the Idempotency-Key, and the same key when retrying"
                    + " it; a retry gets the original response and never registers a second sample.")
    @ApiResponse(
            responseCode = "201",
            description = "Registered (or the stored response of an earlier request with" + " the same key)")
    @ApiResponse(
            responseCode = "400",
            description = "Missing or invalid fields, a missing or malformed Idempotency-Key, a key not issued to you"
                    + " (or issued for another kind of save or department), or a body that is not a JSON object",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to register samples in the department (or no such department)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "A key that is someone else's, or a save no longer available to you (e.g. your access to"
                    + " the department was removed); nothing about it is returned",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "409",
            description = "The accession number is already registered (in any department), the patient code is"
                    + " registered with different details, the Idempotency-Key was used for a different request, or"
                    + " the save was cancelled (abandoned)",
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
                            schema = @Schema(implementation = RegisterSampleRequest.class)))
    ResponseEntity<SampleResponse> createSample(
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
        JsonRequestReader.Body<RegisterSampleRequest> request = reader.read(body, RegisterSampleRequest.class);
        IdempotentCreates.Request idempotency =
                IdempotentCreates.Request.of(idempotencyKey, "POST", "/api/v1/samples", request.tree());
        IdempotentCreates.Created<SampleResponse> created = service.register(idempotency, request.value());
        return ResponseEntity.status(created.status()).body(created.body());
    }

    // No @PreAuthorize here (plan M4.6): the same coarse check runs first inside the method, so that its refusal is
    // recorded (found: false) before the 403 is answered. Spring would refuse before the method ran.
    @PostMapping("/lookup")
    @Operation(
            operationId = "lookupSample",
            summary = "Find a sample by accession number",
            description = "The sample with this accession number, if it belongs to one of your departments. Needs"
                    + " RESULT_READ in its department. The number is sent in the body, never in the URL (D37). Reads"
                    + " only: no Idempotency-Key.")
    @ApiResponse(responseCode = "200", description = "The sample")
    @ApiResponse(
            responseCode = "400",
            description = "A missing or malformed accession number, or a body that is not a JSON object",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read results in the sample's department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such sample in your departments (the same answer whether or not another department"
                    + " has it)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = LookupSampleRequest.class)))
    Audited<SampleResponse> lookupSample(InputStream body) {
        // 1. The coarse check, before the body is read: without RESULT_READ anywhere, a recorded 403 whatever the body.
        if (!AccessContextHolder.require().hasPermission(Permission.RESULT_READ)) {
            readAudit.denied(ReadKind.SAMPLE_LOOKED_UP);
            throw new AccessDeniedException(NOT_PERMITTED);
        }
        // 2. A malformed body is a 400 and no row.
        LookupSampleRequest request =
                reader.read(body, LookupSampleRequest.class).value();
        // 3. The service's two refusals are recorded and rethrown as the same object; anything else passes, no row.
        SampleResponse sample;
        try {
            sample = service.findByAccessionNo(request.accessionNo());
        } catch (AccessDeniedException refused) {
            readAudit.denied(ReadKind.SAMPLE_LOOKED_UP);
            throw refused;
        } catch (ErrorResponseException failed) {
            if (failed.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                readAudit.denied(ReadKind.SAMPLE_LOOKED_UP);
            }
            throw failed;
        }
        // 4. Found: recorded with the sample's own id and department, then answered.
        return readAudit.detail(ReadKind.SAMPLE_LOOKED_UP, sample);
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('RESULT_READ')")
    @Operation(
            operationId = "getSample",
            summary = "One sample",
            description = "One sample of one of your departments, by its internal id (the resource of a completed"
                    + " sample save; never an accession number). Needs RESULT_READ in its department.")
    @ApiResponse(responseCode = "200", description = "The sample")
    @ApiResponse(
            responseCode = "403",
            description = "No permission to read results in the sample's department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such sample in your departments (the same answer whether or not it exists elsewhere)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    Audited<SampleResponse> getSample(
            @Parameter(description = "Sample id", schema = @Schema(type = "string", format = "uuid")) @PathVariable
                    String id) {
        return readAudit.detail(ReadKind.SAMPLE_VIEWED, service.findById(id));
    }
}

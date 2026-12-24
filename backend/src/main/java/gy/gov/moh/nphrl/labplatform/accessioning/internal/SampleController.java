package gy.gov.moh.nphrl.labplatform.accessioning.internal;

import gy.gov.moh.nphrl.labplatform.identity.IdempotentCreates;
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
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Sample registration and lookup (plan §2.4, steps S1.8 and S1.13b). The accession lookup takes the number in the
 * body ({@code POST /samples/lookup}, D37); {@code GET /samples/{id}} takes the internal id. {@code @PreAuthorize} is only a coarse gate (the
 * permission in at least one department); {@link SampleService} checks the department itself.
 *
 * <p>The body is read as a raw stream by {@link JsonRequestReader}, not bound with {@code @Valid @RequestBody}:
 * Spring MVC logs bound arguments and binding errors at DEBUG, and those would quote patient codes and accession
 * numbers.
 */
@RestController
@RequestMapping("/api/v1/samples")
@Tag(name = "accessioning", description = "Sample registration")
class SampleController {

    private final JsonRequestReader reader;
    private final SampleService service;

    SampleController(JsonRequestReader reader, SampleService service) {
        this.reader = reader;
        this.service = service;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SAMPLE_REGISTER')")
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

    @PostMapping("/lookup")
    @PreAuthorize("hasAuthority('RESULT_READ')")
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
            description = "No permission to read results in any department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such sample in a department where you may read results (the same answer whether or not"
                    + " another department has it)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content =
                    @Content(
                            mediaType = MediaType.APPLICATION_JSON_VALUE,
                            schema = @Schema(implementation = LookupSampleRequest.class)))
    SampleResponse lookupSample(InputStream body) {
        LookupSampleRequest request =
                reader.read(body, LookupSampleRequest.class).value();
        return service.findByAccessionNo(request.accessionNo());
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
            description = "No permission to read results in any department",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "No such sample in a department where you may read results (the same answer whether or not"
                    + " it exists elsewhere)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    SampleResponse getSample(
            @Parameter(description = "Sample id", schema = @Schema(type = "string", format = "uuid")) @PathVariable
                    String id) {
        return service.findById(id);
    }
}

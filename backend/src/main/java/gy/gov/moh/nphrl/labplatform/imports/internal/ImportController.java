package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.io.IOException;
import java.io.InputStream;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Loading results from a file (main-application plan 5c (c), step S5.10). The upload takes the CSV file as the raw
 * body ({@code text/csv}), one of the four parameter forms of plan M2.17 ({@code WebArchitectureTest}): the body as an
 * {@link InputStream} and text query parameters. Any other content type is answered 415 by Spring before the handler
 * is chosen. No mapping of {@code /api/v1/imports} declares a {@code params} condition (E2).
 *
 * <p>No coarse gate is declared ({@code @PreAuthorize}): {@link ImportService} checks the department's permissions
 * itself, before the body is read. The handler names no Tomcat type and catches no read failure (E3, E35).
 *
 * <p>The list of loads (S5.10d) declares none either: {@link ImportLoadsService} answers in the upload's order. Nor does
 * any endpoint that takes a load's id (E88): the 404 of a caller who may not see the load is {@link ImportLoadLookup}'s,
 * and a gate would answer 403 before it. Each of their services asks that lookup first.
 */
@RestController
@RequestMapping("/api/v1/imports")
@Tag(name = "imports", description = "Loading results from a file")
class ImportController {

    static final String TEXT_CSV = "text/csv";

    private final ImportService service;
    private final ImportLoadsService loads;

    ImportController(ImportService service, ImportLoadsService loads) {
        this.service = service;
        this.loads = loads;
    }

    @PostMapping(consumes = TEXT_CSV)
    @Operation(
            operationId = "uploadImport",
            summary = "Upload a filled template",
            description = "Reads a filled CSV template of one test, validates and classifies its rows against the"
                    + " department's samples and results, and stages them as a load to preview and accept. Nothing"
                    + " is inserted into the results. Send the file as the body with Content-Type text/csv and its"
                    + " length. Needs IMPORT_LOAD and RESULT_READ in the department. The file's name is not sent."
                    + " Of the file, only the template's valid values are kept, with the file's size and a SHA-256"
                    + " fingerprint used to refuse the same file again; for a refused file, only its size and"
                    + " fingerprint.")
    @ApiResponse(
            responseCode = "201",
            description = "Recorded as a load: staged (STAGED), staged with nothing new to load (NOTHING_TO_LOAD), or"
                    + " refused (REFUSED, with its outcomeCode: a code of the reader, or SAME_FILE for a file already"
                    + " uploaded, and no rows)")
    @ApiResponse(
            responseCode = "400",
            description = "The department or the test is not named",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "401",
            description = "Not signed in, or the sign-in has ended. An upload sent with the session cookie is also"
                    + " answered so when its session ended or changed before the load was saved; nothing was loaded"
                    + " (problem type /problems/session-ended)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to load files in this department, or loading files is not open on this"
                    + " system (problem type /problems/imports-not-open)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "The department is not found, or the test cannot be loaded from a file in this department"
                    + " (problem type /problems/import-not-offered)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "408",
            description = "The upload was too slow and nothing was loaded: bytes kept coming past the receive deadline"
                    + " (problem type /problems/upload-too-slow), or none came for the upload read timeout (the"
                    + " server's own answer, not Problem Details)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "429",
            description =
                    "Other files are being uploaded on this server, or the caller has another upload running there;"
                            + " nothing was read or loaded, and the upload may be tried again (problem type"
                            + " /problems/import-busy). Or the caller has uploaded the most files allowed in one hour;"
                            + " nothing was read or loaded (problem type /problems/import-limit-reached)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "409",
            description = "The test is no longer in use (problem type /problems/test-retired, code TEST_RETIRED)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "411",
            description = "The request declares no length (problem type /problems/length-required)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "413",
            description = "The file is larger than one upload can take (problem type /problems/file-too-large)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "415",
            description = "The body is not text/csv",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description = "The upload was stopped before anything was saved, so nothing was loaded: it took too long"
                    + " (problem type /problems/import-too-slow; with code FILE_TOO_SLOW_TO_READ when reading the file"
                    + " took too long), the database was too busy (problem type /problems/import-database-busy), or,"
                    + " for an upload sent with the session cookie, the request passed its time limit or its session"
                    + " could not be checked at the save (problem type /problems/request-too-slow)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @io.swagger.v3.oas.annotations.parameters.RequestBody(
            required = true,
            content = @Content(mediaType = TEXT_CSV, schema = @Schema(type = "string", format = "binary")))
    ResponseEntity<ImportUploadResponse> uploadImport(
            @Parameter(description = "Department code, e.g. haem-chem", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(description = "Test code, e.g. glucose", required = true)
                    @RequestParam(name = "test", required = false)
                    String test,
            InputStream body)
            throws IOException {
        ImportUploadResponse recorded = service.upload(department, test, declaredLength(), body);
        return ResponseEntity.status(HttpStatus.CREATED).body(recorded);
    }

    // ==== the loads ====

    @GetMapping
    @Operation(
            operationId = "listImports",
            summary = "Loads of a department",
            description = "The department's loads, newest first, whoever uploaded them: each one's number, test, state,"
                    + " counts and times, and whether you uploaded it (uploadedByYou). Nothing of a file's rows and no"
                    + " other person's name. Send nextCursor as cursor for the next page. Also gives the largest file"
                    + " one upload can take (uploadLimitBytes). Needs IMPORT_LOAD or IMPORT_ACCEPT in the department.")
    @ApiResponse(responseCode = "200", description = "One page of loads (empty when the department has none)")
    @ApiResponse(
            responseCode = "400",
            description = "The department is not named, or the cursor is not a position in this list",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to load files in this department, or loading files is not open on this"
                    + " system (problem type /problems/imports-not-open)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "The department is not found",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    ImportLoadsPage listImports(
            @Parameter(description = "Department code, e.g. haem-chem", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(description = "The nextCursor of the page before; none for the first page")
                    @RequestParam(name = "cursor", required = false)
                    String cursor) {
        return loads.list(department, cursor);
    }

    @GetMapping("/{id}")
    @Operation(
            operationId = "getImport",
            summary = "One load",
            description =
                    "One load of a department where you hold IMPORT_LOAD or IMPORT_ACCEPT, whoever uploaded it, as"
                            + " the list shows it. Any other load is answered as one that does not exist.")
    @ApiResponse(responseCode = "200", description = "The load")
    @ApiResponse(
            responseCode = "403",
            description = "Loading files is not open on this system (problem type /problems/imports-not-open)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description =
                    "The load is not found, or is not one of a department where you may load files (the same answer)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    ImportLoadResponse getImport(@Parameter(description = "The load's id") @PathVariable("id") String id) {
        return loads.get(id);
    }

    /**
     * The body's length as the request declares it, read from the servlet request and never from the body: -1 when
     * none is declared (Tomcat reports -1 for a chunked body, and for one sent with both headers, E2). Read through the
     * request attributes, so that the handler keeps M2.17's four parameter forms.
     */
    private static long declaredLength() {
        return ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes())
                .getRequest()
                .getContentLengthLong();
    }
}

package gy.gov.moh.nphrl.labplatform.exports.internal;

import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.shared.ApiDocs;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Results exports (plan S3.1), Microbiology's culture export with its optional facility filter (plan S3b.12), and the
 * PDF summary of either ({@code format=pdf}, plan S3.10). {@code @PreAuthorize} refuses callers without {@code EXPORT}
 * anywhere (Data entry);
 * {@link ExportService} checks it again in the requested department. {@link ExportSlots} caps the exports being
 * generated (in all, and one per user); the slot is given back once the file is complete, and the file is then written
 * straight from its generation buffer to the response.
 */
@RestController
@Tag(
        name = "exports",
        description = "De-identified CSV and Excel exports of a department's results, and its PDF summary")
class ExportController {

    static final String RANGE_DESCRIPTION = "A preset period ending today in Guyana: the last 7, 30, 60 or 90 days"
            + " (7d, 30d, 60d, 90d), this quarter (quarter: from the first day of the current calendar quarter) or this"
            + " year (year: from 1 January). Use either range or from and to; with neither, the last 30 days.";
    static final String FROM_DESCRIPTION = "First Guyana calendar day of a custom period (inclusive), with to.";
    static final String TO_DESCRIPTION =
            "Last Guyana calendar day of a custom period (inclusive), with from; at most 366 days.";
    static final String FACILITY_DESCRIPTION =
            "Microbiology exports only (plan S3b.12): the code of an active facility,"
                    + " e.g. NARH, to export the cultures of the samples it sent; omitted or blank for all facilities. At most"
                    + " 64 characters. Any other department answers 400 (field facility); an unknown or inactive facility 404.";

    private final ExportService exports;
    private final ExportSlots slots;

    ExportController(ExportService exports, ExportSlots slots) {
        this.exports = exports;
        this.slots = slots;
    }

    @GetMapping("/api/v1/exports/{format}")
    @PreAuthorize("hasAuthority('EXPORT')")
    @Operation(
            operationId = "exportResults",
            summary = "Export a department's results",
            description = "Every result of one department received in a period of Guyana calendar days, released or"
                    + " not: the results the dashboard counts (a result belongs to the day of its received time; the"
                    + " released time and turnaround are empty while it is not released), as a CSV file (UTF-8"
                    + " with byte order mark, RFC 4180, a header row and one record per result) or an Excel workbook"
                    + " (sheets Summary, Data and Columns; the summary's figures are computed from the exported rows)."
                    + " De-identified: a row number replaces the accession number; no patient code, accession number,"
                    + " user or free text is ever included. Synchronous download (Content-Disposition attachment,"
                    + " Cache-Control no-store); every export is recorded in the audit log. More rows than the"
                    + " configured limit (default 100,000) gives 422; more exports at once than the configured cap"
                    + " (default 2) gives 503 with Retry-After. Needs EXPORT in the department (Admin, Director,"
                    + " Lab head). Microbiology (plan S3b.12) has its own layout: one row per culture received in the"
                    + " period with up to three isolates (organism name, screen complete, phenotype codes), the facility"
                    + " code and name, specimen group, culture result, received and entered times, sex and the synthetic"
                    + " marker; no age band, region or other-specimen site. Its Excel summary gives the Microbiology"
                    + " dashboard's own figures for the same period and facility. The optional facility parameter"
                    + " filters it to one facility. format=pdf (plan S3.10) gives the PDF summary instead: the"
                    + " dashboard's own key figures for the period (and for Microbiology the facility) with the tables"
                    + " behind them, on two A4 pages, without rows (no patient-level data), audited like every export;"
                    + " never 422, and for Haem/Chem and Serology 503 Statistics are being prepared while the"
                    + " figures are brought up to date.")
    @ApiResponse(
            responseCode = "200",
            description = "The file",
            headers =
                    @Header(
                            name = "Content-Disposition",
                            description = "attachment; filename=<department>-<first day>-<last day>.<format>;"
                                    + " Microbiology: micro-all-facilities-<first day>-<last day>.<format>, or"
                                    + " micro-<FACILITY CODE>-<first day>-<last day>.<format> for one facility",
                            schema = @Schema(type = "string")),
            content = {
                @Content(mediaType = ExportFormat.CSV_MEDIA_TYPE, schema = @Schema(type = "string", format = "binary")),
                @Content(
                        mediaType = ExportFormat.XLSX_MEDIA_TYPE,
                        schema = @Schema(type = "string", format = "binary")),
                @Content(mediaType = SummaryPdf.MEDIA_TYPE, schema = @Schema(type = "string", format = "binary"))
            })
    @ApiResponse(
            responseCode = "400",
            description = "An invalid department, period or facility (field errors), or a facility on an export other"
                    + " than Microbiology's (field facility)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.VALIDATION_PROBLEM)))
    @ApiResponse(
            responseCode = "403",
            description = "No permission to export this department's results",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "404",
            description = "Unknown format or department; for Microbiology, an unknown or inactive facility (Facility"
                    + " not found.)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "422",
            description = "CSV and Excel only: too many rows, choose a shorter time range (maxRows says the limit)",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "500",
            description = "The file could not be generated; nothing was exported",
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    @ApiResponse(
            responseCode = "503",
            description =
                    "Exports are busy: another export is being prepared (at most labplatform.exports.max-concurrent"
                            + " generated at a time, default 2, and one per user); or, for the PDF summary of Haem/Chem"
                            + " or Serology, Statistics are being prepared (the figures are being brought up to date)."
                            + " Try again after Retry-After seconds.",
            headers =
                    @Header(name = "Retry-After", description = "Seconds to wait", schema = @Schema(type = "integer")),
            content = @Content(mediaType = ApiDocs.PROBLEM_JSON, schema = @Schema(ref = ApiDocs.PROBLEM)))
    void exportResults(
            @Parameter(
                            description = "csv, xlsx or pdf (the PDF summary, plan S3.10)",
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"csv", "xlsx", "pdf"}))
                    @PathVariable("format")
                    String format,
            @Parameter(description = "Department code, e.g. haem-chem", required = true)
                    @RequestParam(name = "department", required = false)
                    String department,
            @Parameter(
                            description = RANGE_DESCRIPTION,
                            schema =
                                    @Schema(
                                            type = "string",
                                            allowableValues = {"7d", "30d", "60d", "90d", "quarter", "year"}))
                    @RequestParam(name = "range", required = false)
                    String range,
            @Parameter(description = FROM_DESCRIPTION, schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "from", required = false)
                    String from,
            @Parameter(description = TO_DESCRIPTION, schema = @Schema(type = "string", format = "date"))
                    @RequestParam(name = "to", required = false)
                    String to,
            @Parameter(description = FACILITY_DESCRIPTION, schema = @Schema(type = "string", maxLength = 64))
                    @RequestParam(name = "facility", required = false)
                    String facility,
            HttpServletResponse response)
            throws IOException {
        // The slot is held from before anything is read until the file is complete (its transaction committed), and
        // released on every failure; it is given back before the response is written, so a slow reader holds none
        // (privacy and security reviews S3.1). It is taken first, so over a cap every request gets 503 at once.
        UUID user = AccessContextHolder.require()
                .userId()
                .orElseThrow(() -> new IllegalStateException("Exports are made by a user."));
        ExportFile file;
        try (ExportSlots.Permit permit = slots.acquire(user)) {
            // The PDF summary has its own entry: the same checks, in a transaction with a time limit (plan S3.10).
            file = SummaryPdf.FORMAT.equals(format)
                    ? exports.exportPdf(department, range, from, to, facility)
                    : exports.export(format, department, range, from, to, facility);
        }
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType(file.contentType());
        response.setHeader(
                HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment()
                        .filename(file.fileName())
                        .build()
                        .toString());
        response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue());
        response.setContentLength(file.size());
        file.writeTo(response.getOutputStream());
        response.flushBuffer();
    }
}

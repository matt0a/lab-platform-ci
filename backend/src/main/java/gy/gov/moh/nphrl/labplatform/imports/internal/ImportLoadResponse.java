package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.imports.internal.ImportBatchJdbc.BatchRow;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One load as the list and the load's own answer show it (main-application plan 5c, S5.10d and S5.10l): ids, its
 * number, codes, its state, counts, days, times, and {@code uploadedByYou}, computed on the server from the access
 * context (the load's {@code created_by} equals the caller). No other person's name, login or id; nothing of a row;
 * never the file's hash (E64) or its size.
 *
 * @param id the load's id
 * @param batchNo its number in the department ("Load 42")
 * @param department the department's code
 * @param test the test's code
 * @param profileVersion the version of the profile (the template) the file was read with
 * @param status its state, a {@link BatchStatus}
 * @param outcomeCode the code of a refusal or another outcome; null if none
 * @param newRows rows classified {@code NEW}
 * @param sameRows rows classified {@code SAME}
 * @param differentRows rows classified {@code DIFFERENT}
 * @param invalidRows rows classified {@code INVALID}
 * @param periodFrom the first Guyana day of receipt among the rows that named a sample; null if none
 * @param periodTo the last such day; null if none
 * @param classificationVersion the preview's version, which an accept request names (S5.13)
 * @param version the load's version, which a discard names in {@code If-Match} (S5.10m)
 * @param createdAt when the load was recorded
 * @param finishedAt when it was accepted or reached a final state; null while staged or being accepted
 * @param uploadedByYou whether the caller uploaded it
 */
@Schema(
        name = "ImportLoad",
        description = "One load of a file: its number, state, counts and times; nothing of the file's rows",
        requiredProperties = {
            "id",
            "batchNo",
            "department",
            "test",
            "profileVersion",
            "status",
            "outcomeCode",
            "newRows",
            "sameRows",
            "differentRows",
            "invalidRows",
            "periodFrom",
            "periodTo",
            "classificationVersion",
            "version",
            "createdAt",
            "finishedAt",
            "uploadedByYou"
        })
record ImportLoadResponse(
        UUID id,
        int batchNo,
        String department,
        String test,
        int profileVersion,

        @Schema(
                allowableValues = {
                    "STAGED",
                    "ACCEPTING",
                    "ACCEPTED",
                    "REVERSING",
                    "REVERSED",
                    "DISCARDED",
                    "REFUSED",
                    "NOTHING_TO_LOAD"
                })
        String status,

        @Schema(types = {"string", "null"}) String outcomeCode,

        int newRows,
        int sameRows,
        int differentRows,
        int invalidRows,

        @Schema(
                types = {"string", "null"},
                format = "date")
        LocalDate periodFrom,

        @Schema(
                types = {"string", "null"},
                format = "date")
        LocalDate periodTo,

        int classificationVersion,
        int version,
        Instant createdAt,

        @Schema(
                types = {"string", "null"},
                format = "date-time")
        Instant finishedAt,

        boolean uploadedByYou) {

    /** The answer for {@code row}, a load of the department {@code departmentCode}, as {@code caller} sees it. */
    static ImportLoadResponse of(BatchRow row, String departmentCode, UUID caller) {
        return new ImportLoadResponse(
                row.id(),
                row.batchNo(),
                departmentCode,
                row.testCode(),
                row.profileVersion(),
                row.status().name(),
                row.outcomeCode(),
                row.newRows(),
                row.sameRows(),
                row.differentRows(),
                row.invalidRows(),
                row.periodFrom(),
                row.periodTo(),
                row.classificationVersion(),
                row.version(),
                row.createdAt(),
                row.finishedAt(),
                row.createdBy().equals(caller));
    }
}

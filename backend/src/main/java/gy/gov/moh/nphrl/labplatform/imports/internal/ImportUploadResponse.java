package gy.gov.moh.nphrl.labplatform.imports.internal;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * The answer to an upload that was recorded (201; main-application plan 5c (c), (k)): the load as it was created.
 * Ids, codes, counts, days and times only: never a cell, a header, the file's name or its hash (E64), an accession
 * number or a patient code. The staged rows are the preview's (S5.11), not this answer's.
 *
 * <p>The plan does not write out this answer's fields (a builder's choice, S5.10's evidence): they are the columns of
 * (d) that the reconciliation and the preview's summary need.
 *
 * @param id the load's id
 * @param batchNo the load's number in its department ("Load 42")
 * @param department the department's code
 * @param test the test's code
 * @param profileVersion the version of the profile (the template) the file was read with
 * @param status {@code STAGED}, {@code NOTHING_TO_LOAD} or {@code REFUSED}
 * @param outcomeCode for {@code REFUSED}, the refusal's code; else null
 * @param sentence the fixed sentence for a {@code REFUSED} or {@code NOTHING_TO_LOAD} load; else null
 * @param newRows rows classified {@code NEW}
 * @param sameRows rows classified {@code SAME}
 * @param differentRows rows classified {@code DIFFERENT}
 * @param invalidRows rows classified {@code INVALID}
 * @param periodFrom the first Guyana day of receipt among the rows that named a sample; null if none
 * @param periodTo the last such day; null if none
 * @param classificationVersion the preview's version, which an accept request names (S5.13)
 * @param version the load's version
 * @param createdAt when the load was recorded
 */
@Schema(name = "ImportUpload")
record ImportUploadResponse(
        UUID id,
        int batchNo,
        String department,
        String test,
        int profileVersion,
        String status,
        String outcomeCode,
        String sentence,
        int newRows,
        int sameRows,
        int differentRows,
        int invalidRows,
        LocalDate periodFrom,
        LocalDate periodTo,
        int classificationVersion,
        int version,
        Instant createdAt) {}

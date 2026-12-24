package gy.gov.moh.nphrl.labplatform.results;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/**
 * The results side of a file's load (main-application plan 5c (e), step S5.8): how each row of a file stands against the
 * department's live results. Part of the results module's public API, called by the imports module inside its own
 * transaction.
 *
 * <p>A row carries a sample, values and a release time, never a person. Who entered a loaded result comes from the
 * load's {@link ImportBatchContext} (S5.9b, D272): the accepting person as {@code entered_by}, the person who loaded
 * the file as every manifest row's {@code loaded_by}.
 */
public interface ImportedResults {

    /**
     * Classifies {@code rows} against the live results of test {@code testCode} in the department, read in <b>one</b>
     * statement inside the caller's transaction (which it requires).
     *
     * <ul>
     *   <li>{@link RowClass#DUPLICATE_IN_FILE}: the row's sample (the identity, with the test) appears in more than one
     *       row; every such row, whatever the live results;
     *   <li>{@link RowClass#NEW}: no live result with the identity;
     *   <li>{@link RowClass#SAME}: a live result with the identity whose values equal the row's: every field of the
     *       form's importable projection equal as canonical JSON, a field absent on both sides equal. Not compared: the
     *       release time, the flags, the form version and anything outside the projection (the comment);
     *   <li>{@link RowClass#DIFFERENT}: a live result with the identity and at least one field not equal, named (never
     *       {@code released_at}).
     * </ul>
     *
     * @param rows the rows that name a sample of the department (each with its sample's id), in any order
     * @return one classification per row, in the order of {@code rows}
     * @throws org.springframework.security.access.AccessDeniedException when the current scope cannot see the department
     * @throws org.springframework.web.ErrorResponseException for a test the department does not offer (404, or 409 when
     *     retired), as typed entry answers
     * @throws org.springframework.transaction.IllegalTransactionStateException outside a transaction
     */
    List<Classified> classify(UUID departmentId, String testCode, List<Row> rows);

    /**
     * Inserts the {@code NEW} rows of an accepted load (main-application plan 5c (g), S5.9b): each result built exactly
     * as typed entry builds it (the same columns, status {@code ENTERED}), with {@code entered_by} the context's actor,
     * {@code released_at} the row's and {@code is_synthetic} the context's; and one {@code INSERTED} manifest row per
     * result ({@code import_write}), with the context's load, generation, {@code loaded_by} and flag. No event is
     * published here (the accept publishes its own).
     *
     * @param rows the rows to insert, each naming a sample of the load's department, already re-validated by the caller;
     *     their row numbers are not used
     * @return the ids of the inserted results, in the order of {@code rows}
     * @throws org.springframework.security.access.AccessDeniedException outside a department task scope of exactly the
     *     context's department, before any statement
     * @throws org.springframework.transaction.IllegalTransactionStateException outside a transaction
     */
    List<UUID> insertNew(ImportBatchContext context, List<Row> rows);

    /**
     * Deletes the results the load inserted, all or nothing (plan 5c (g), S5.9b). If every one still exists at the
     * version the load wrote and no {@code alert_event} or {@code result_isolate} row refers to it, they are deleted
     * with their components and one {@code DELETED} manifest row per result is written (the {@code INSERTED} rows stay:
     * the manifest is only added to). Otherwise nothing is written, and the answer counts why.
     *
     * @throws org.springframework.security.access.AccessDeniedException outside a department task scope of exactly the
     *     context's department, before any statement
     * @throws org.springframework.transaction.IllegalTransactionStateException outside a transaction
     * @throws IllegalStateException when the load inserted no result
     */
    Reversal deleteInserted(ImportBatchContext context);

    /**
     * What a reverse found and did.
     *
     * @param deleted the results deleted (0 when refused)
     * @param changed results whose version moved since the load wrote them (a verification included)
     * @param missing results the load inserted that no longer exist
     * @param referenced results an {@code alert_event} or {@code result_isolate} row refers to
     */
    record Reversal(int deleted, int changed, int missing, int referenced) {

        /** True when the reverse was refused and wrote nothing ({@code CHANGED_SINCE_LOAD}, plan 5c (g)). */
        public boolean refused() {
            return changed > 0 || missing > 0 || referenced > 0;
        }
    }

    /** The four classes of a row that names a sample of the department. */
    enum RowClass {
        NEW,
        SAME,
        DIFFERENT,
        DUPLICATE_IN_FILE
    }

    /**
     * One row of a file as validated (S5.7).
     *
     * @param rowNo the row a spreadsheet shows for the record (D292: the header is row 1, so a data row is 2 or later),
     *     as the reader gives it; carried through to the answer, never computed here
     * @param attributes the row's values of the form's fields (without {@code released_at})
     * @param releasedAt the release time the file gives, or null; never compared
     */
    record Row(int rowNo, UUID sampleId, JsonNode attributes, Instant releasedAt) {

        public Row {
            Objects.requireNonNull(sampleId, "sampleId");
            Objects.requireNonNull(attributes, "attributes");
            if (!attributes.isObject()) {
                throw new IllegalArgumentException("attributes must be a JSON object");
            }
            attributes = attributes.deepCopy();
        }

        /** A copy: the row itself never changes. */
        @Override
        public JsonNode attributes() {
            return attributes.deepCopy();
        }

        /** Prints no value. */
        @Override
        public String toString() {
            return "Row[rowNo=" + rowNo + "]";
        }
    }

    /**
     * How one row stands.
     *
     * @param rowNo the row's {@link Row#rowNo}, unchanged (D292)
     * @param matchedResultId the live result with the identity, for {@code SAME} and {@code DIFFERENT}; else null
     * @param matchedResultVersion its {@code @Version}, read in the same statement; else null
     * @param differentFields for {@code DIFFERENT}: the fields whose values differ, in the form's order; else empty
     */
    record Classified(
            int rowNo,
            RowClass rowClass,
            UUID matchedResultId,
            Long matchedResultVersion,
            List<String> differentFields) {

        public Classified {
            Objects.requireNonNull(rowClass, "rowClass");
            differentFields = List.copyOf(differentFields);
        }
    }
}

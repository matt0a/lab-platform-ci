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
 * <p>Nothing here records or decides who entered a result: a row carries a sample, values and a release time, never a
 * person (deferred item 83, D272: built later, at S5.9b and S5.13).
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

package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/**
 * The SQL of {@code import_row}, a load's staged rows (main-application plan 5c (d), S5.3). Allow-listed for native SQL
 * in {@code DataAccessArchitectureTest}; scoped as {@link ImportBatchJdbc} is: a transaction, a scope that covers the
 * department, and {@code department_id = :department AND department_id = ANY(:allowed)} in every statement. A row is
 * written only into a load of the same department (the composite key to {@code import_batch}).
 *
 * <p>A row holds an accession number only when it named a sample of the department; this class never logs a row.
 */
@Component
class ImportRowJdbc {

    private static final String INSERT = """
            INSERT INTO import_row (batch_id, department_id, row_no, sample_id, accession_no, "values", class,
                                    problems, different_fields, matched_result_id, matched_result_version)
            SELECT :batch, :department, :rowNo, CAST(:sample AS uuid), CAST(:accessionNo AS text),
                   CAST(:values AS jsonb), :rowClass, CAST(:problems AS jsonb), CAST(:differentFields AS text[]),
                   CAST(:matchedResult AS uuid), CAST(:matchedVersion AS integer)
             WHERE CAST(:department AS uuid) = ANY(:allowed)
            """;

    private static final String ROWS = """
            SELECT row_no, sample_id, accession_no, CAST("values" AS text) AS values_json, class,
                   CAST(problems AS text) AS problems_json, different_fields, matched_result_id, matched_result_version
              FROM import_row
             WHERE batch_id = :batch AND department_id = :department AND department_id = ANY(:allowed)
             ORDER BY row_no
            """;

    private final JdbcClient jdbc;

    ImportRowJdbc(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts the staged rows of load {@code batchId} of {@code departmentId}.
     *
     * @return how many rows were inserted
     * @throws AccessDeniedException if the scope does not cover the department
     */
    int insert(UUID departmentId, UUID batchId, List<StagedRow> rows) {
        UUID[] allowed = ImportScope.requireDepartment(departmentId);
        Objects.requireNonNull(batchId, "batchId");
        int inserted = 0;
        for (StagedRow row : rows) {
            inserted += jdbc.sql(INSERT)
                    .param("batch", batchId)
                    .param("department", departmentId)
                    .param("rowNo", row.rowNo())
                    .param("sample", row.sampleId())
                    .param("accessionNo", row.accessionNo())
                    .param("values", row.valuesJson())
                    .param("rowClass", row.rowClass().name())
                    .param("problems", row.problemsJson())
                    .param("differentFields", row.differentFields().toArray(String[]::new))
                    .param("matchedResult", row.matchedResultId())
                    .param("matchedVersion", row.matchedResultVersion())
                    .param("allowed", allowed)
                    .update();
        }
        return inserted;
    }

    /** The staged rows of load {@code batchId} in {@code departmentId}, by row number; none for another department's. */
    List<StagedRow> rows(UUID departmentId, UUID batchId) {
        UUID[] allowed = ImportScope.requireDepartment(departmentId);
        Objects.requireNonNull(batchId, "batchId");
        return jdbc.sql(ROWS)
                .param("batch", batchId)
                .param("department", departmentId)
                .param("allowed", allowed)
                .query((rs, rowNum) -> new StagedRow(
                        rs.getInt("row_no"),
                        rs.getObject("sample_id", UUID.class),
                        rs.getString("accession_no"),
                        rs.getString("values_json"),
                        RowClass.valueOf(rs.getString("class")),
                        rs.getString("problems_json"),
                        List.of((String[]) rs.getArray("different_fields").getArray()),
                        rs.getObject("matched_result_id", UUID.class),
                        (Integer) rs.getObject("matched_result_version")))
                .list();
    }

    /** The four classes of plan 5c (e). */
    enum RowClass {
        NEW,
        SAME,
        DIFFERENT,
        INVALID
    }

    /**
     * One staged row: its number, the sample it named (with its accession number) or neither, its valid values and its
     * problems as JSON texts built by the application, its class and, for {@code DIFFERENT}, the differing fields.
     */
    record StagedRow(
            int rowNo,
            UUID sampleId,
            String accessionNo,
            String valuesJson,
            RowClass rowClass,
            String problemsJson,
            List<String> differentFields,
            UUID matchedResultId,
            Integer matchedResultVersion) {

        StagedRow {
            Objects.requireNonNull(valuesJson, "valuesJson");
            Objects.requireNonNull(rowClass, "rowClass");
            Objects.requireNonNull(problemsJson, "problemsJson");
            differentFields = List.copyOf(differentFields);
        }

        /** Never prints the accession number or the values. */
        @Override
        public String toString() {
            return "StagedRow[rowNo=" + rowNo + ", class=" + rowClass + "]";
        }
    }
}

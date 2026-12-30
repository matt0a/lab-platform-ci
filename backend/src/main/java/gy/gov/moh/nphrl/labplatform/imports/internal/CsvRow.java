package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One data row as the CSV reader hands it out (main-application plan 5c (c), S5.5): its number (the row a spreadsheet
 * shows for the record, D292: the header is row 1, blank records count, a quoted line break stays one row), the cells
 * that passed their column's grammar, typed, by profile field ({@code BigDecimal} for a number or an integer,
 * {@code Instant} for a date-time, {@code LocalDate} for a date, {@code Boolean}, or the text of an accession number,
 * an enum cell or a code), and its problems. A cell that failed, a cell over the cell limit and a cell beyond the last
 * column are not in it.
 *
 * <p>{@link #toString()} never prints a value.
 */
record CsvRow(int rowNo, Map<String, Object> values, List<Problem> problems) {

    CsvRow {
        values = Collections.unmodifiableMap(new LinkedHashMap<>(values));
        problems = List.copyOf(problems);
    }

    /**
     * One problem of a row: the profile field it concerns ({@code null} for {@link ReadCode#EXTRA_CELL}) and its code;
     * never the value.
     */
    record Problem(String field, ReadCode code) {

        Problem {
            Objects.requireNonNull(code, "code");
        }
    }

    @Override
    public String toString() {
        return "CsvRow[rowNo=" + rowNo + ", fields=" + values.keySet() + ", problems=" + problems + "]";
    }
}

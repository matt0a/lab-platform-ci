package gy.gov.moh.nphrl.labplatform.imports.corpus;

import java.util.List;

/** Writes rows as CSV text (RFC 4180 quoting) for the corpus. Corpus-internal. */
final class CsvText {

    static final String CRLF = "\r\n";
    static final String LF = "\n";

    private CsvText() {}

    /**
     * The records joined with {@code separator}, each record ended by {@code lineEnding} (the last one too when
     * {@code endsWithLineEnding}). A cell is quoted when {@code quoteAll}, or when it holds the separator, a quote, a
     * carriage return or a line feed; a quote inside is doubled.
     */
    static String write(
            List<List<String>> records,
            char separator,
            String lineEnding,
            boolean endsWithLineEnding,
            boolean quoteAll) {
        StringBuilder text = new StringBuilder();
        for (int r = 0; r < records.size(); r++) {
            List<String> record = records.get(r);
            for (int c = 0; c < record.size(); c++) {
                if (c > 0) {
                    text.append(separator);
                }
                text.append(cell(record.get(c), separator, quoteAll));
            }
            if (r < records.size() - 1 || endsWithLineEnding) {
                text.append(lineEnding);
            }
        }
        return text.toString();
    }

    /** The template form: commas, CRLF after every record, quoting only where RFC 4180 needs it. */
    static String write(List<List<String>> records) {
        return write(records, ',', CRLF, true, false);
    }

    private static String cell(String value, char separator, boolean quoteAll) {
        boolean needsQuotes = value.indexOf(separator) >= 0
                || value.indexOf('"') >= 0
                || value.indexOf('\r') >= 0
                || value.indexOf('\n') >= 0;
        if (!quoteAll && !needsQuotes) {
            return value;
        }
        return '"' + value.replace("\"", "\"\"") + '"';
    }

    /** {@code n} copies of {@code c}. */
    static String repeat(char c, int n) {
        return String.valueOf(c).repeat(Math.max(0, n));
    }

    /** {@code value} with leading zeros to {@code width} digits (no locale involved). */
    static String zeroPadded(int value, int width) {
        String digits = Integer.toString(value);
        return repeat('0', width - digits.length()) + digits;
    }
}

package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.Column;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.ImportProfile;
import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;

/**
 * Reads an uploaded CSV file from its in-memory buffer against one import profile (main-application plan 5c (a), (c),
 * S5.5, with Erratum 1's E5, E6, E7 and E19, and Erratum 2's E52, E55 and E60). It touches no database and logs
 * nothing.
 *
 * <ol>
 *   <li><b>Decode the whole buffer first</b>, with a UTF-8 decoder that reports malformed and unmappable input
 *       (E6): a bad byte anywhere, a truncated sequence at the very end included, refuses the file with
 *       {@link ReadCode#ENCODING_NOT_UTF8} before any row is handed out. The decoder's exception carries no content.
 *       <b>The decoded buffer is the only copy of the text</b> (E55): a byte order mark is skipped by moving the
 *       buffer's position, and the NUL check and the counting reader read the buffer itself; nothing makes a whole
 *       copy of it (no {@code toString()}, no {@code substring}; {@code CsvReaderRulesTest}).
 *   <li>Skip a byte order mark (neither the JDK nor Commons CSV does); a NUL character refuses the file.
 *   <li>Commons CSV ({@code RFC4180}: comma, double quotes, {@code ignoreEmptyLines} false) reads the decoded buffer
 *       through a {@linkplain CountingReader counting reader}. Its header settings and {@code setMaxRows} are never
 *       used ({@code CsvReaderRulesTest}).
 *   <li><b>The header row is read as an ordinary record</b> and checked by this class (E7, plan 5c (a), E52), before
 *       any data row is handed out. First every raw header cell, trailing ones included, is measured against the cell
 *       limit in UTF-16 code units: one over it refuses the file with {@link ReadCode#HEADER_NOT_THE_TEMPLATE}. Then
 *       the separator: a header that Commons CSV gives as <b>one</b> cell (counted before any trailing empty cell is set
 *       aside) holding {@code ;} and no {@code ,} is {@link ReadCode#WRONG_SEPARATOR}. Then the comparison: the cells
 *       trimmed of white space at their ends ({@link String#strip}), empty trailing cells ignored, exactly the profile's
 *       headers in the same order; anything else is {@link ReadCode#HEADER_NOT_THE_TEMPLATE}.
 *   <li><b>Every record's length is measured exactly</b> (E5): from its first character up to and including its line
 *       ending, quotes and separators and quoted line breaks included; the last record up to the end of the text. A
 *       record's start is {@code CSVRecord.getCharacterPosition()}, so its length is the next record's start minus its
 *       own: a record is judged when the next one is read (or at the end), one behind the parser. A record over the
 *       limit refuses the file ({@link ReadCode#RECORD_TOO_LONG}). <b>The allocation guard</b>, separate from the
 *       limit: the counting reader never serves more than {@code 2 × limit + 64 KiB} characters past the start of
 *       the last record received, so no record under construction grows beyond about twice the limit; reaching it is
 *       {@link ReadCode#RECORD_TOO_LONG} too.
 *   <li><b>Rows</b>: wholly empty records (every cell empty: no character at all) are ignored and not counted; a row
 *       of spaces is a data row. The reader counts data rows itself and refuses the row after the limit
 *       ({@link ReadCode#TOO_MANY_ROWS}). The deadline is asked before each data row and also after every 1,000th
 *       record measured, wholly empty records included (E60); once it has passed the file is refused
 *       ({@link ReadCode#FILE_TOO_SLOW_TO_READ}).
 *   <li><b>Cells</b> are used exactly as Commons CSV gives them: nothing is trimmed (E52). An empty cell is absent.
 *       Every cell in the profile's columns is measured in UTF-16 code units (D269) before anything else: over the
 *       cell limit it is {@link ReadCode#CELL_TOO_LONG} and is never kept. A cell beyond the profile's columns that is
 *       not empty (spaces included) makes the row's {@link ReadCode#EXTRA_CELL} problem, whatever its length, and is
 *       never kept. A cell of a number, integer, date-time, date, boolean or code column is typed by its
 *       {@link CellGrammar}; a cell that fails (one with spaces at its ends included) is a problem of its field and is
 *       never kept. An accession number and an enum cell are handed on as they are: the row validation (S5.7) checks
 *       the format and matches the enum after normalising case and spaces.
 * </ol>
 *
 * A refusal after rows were handed out (a long record, too many rows, the deadline, unreadable CSV) refuses the whole
 * file: the caller discards the rows it was handed ({@link Result#refusal()}). Nothing of a cell, a header or the file
 * reaches an exception, a log line or a result: refusals and problems are {@link ReadCode}s, problems name a profile
 * field or none.
 *
 * <p><b>The body's hard bound.</b> The constructor refuses a body over {@link Limits#MAX_BODY_BYTES} (10 MiB), with a
 * fixed message. E55's proof that the decoded buffer is the only copy rests on it: the decoder sizes its buffer as
 * {@code (int)(bytes × 1.0f)}, exact only up to 2^24 bytes, and E6's memory bound counts at most the hard bound.
 */
final class CsvRowSource {

    /** The format: RFC 4180 (comma, double quote), empty lines kept as records so that no line is skipped between two starts. */
    private static final CSVFormat FORMAT =
            CSVFormat.RFC4180.builder().setIgnoreEmptyLines(false).get();

    /** The longest single read Commons CSV's buffered reader may ask of the counting reader, for the guard's bound. */
    static final int READ_AHEAD = 64 * 1024;

    /** The deadline is also asked after every this many records measured, wholly empty ones included (E60). */
    static final int DEADLINE_EVERY_RECORDS = 1_000;

    private final byte[] body;
    private final ImportProfile profile;
    private final Limits limits;
    private final Probe probe;

    CsvRowSource(byte[] body, ImportProfile profile, Limits limits) {
        this(body, profile, limits, Probe.NONE);
    }

    /** With a test seam that observes the measurements (record lengths, reads, the count at a refusal). */
    CsvRowSource(byte[] body, ImportProfile profile, Limits limits, Probe probe) {
        this.body = Objects.requireNonNull(body, "body");
        // Fail closed (privacy review of S5-U2, N3): E55's one-copy proof and E6's memory bound hold only for a body
        // within the hard bound. The endpoint refuses a larger body first (413, S5.10); this is the reader's own guard.
        if (body.length > Limits.MAX_BODY_BYTES) {
            throw new IllegalArgumentException("the body is over the hard bound of the body limit");
        }
        this.profile = Objects.requireNonNull(profile, "profile");
        this.limits = Objects.requireNonNull(limits, "limits");
        this.probe = Objects.requireNonNull(probe, "probe");
    }

    /**
     * Reads the file, handing each data row to {@code rows} in order, one at a time.
     *
     * @param deadlinePassed asked before each data row and after every {@value #DEADLINE_EVERY_RECORDS}th record
     *     measured, wholly empty ones included (E60); true refuses the file with {@link ReadCode#FILE_TOO_SLOW_TO_READ}
     */
    Result read(Consumer<CsvRow> rows, BooleanSupplier deadlinePassed) {
        Objects.requireNonNull(rows, "rows");
        Objects.requireNonNull(deadlinePassed, "deadlinePassed");
        CharBuffer text;
        try {
            text = decode(body);
        } catch (CharacterCodingException e) {
            return Result.refused(ReadCode.ENCODING_NOT_UTF8, 0);
        }
        probe.onDecoded(text);
        // E55: the mark is skipped by moving the buffer's position; no copy of the text is made.
        if (text.hasRemaining() && text.get(text.position()) == '\uFEFF') {
            text.position(text.position() + 1);
        }
        for (int i = text.position(); i < text.limit(); i++) {
            if (text.get(i) == '\u0000') {
                return Result.refused(ReadCode.NUL_BYTE, 0);
            }
        }
        return new Walk(text, rows, deadlinePassed).run();
    }

    /**
     * The whole buffer, decoded strictly (E6): malformed and unmappable input reported, never replaced. The answer is
     * the decoder's own buffer, the only copy of the text (E55); it never has more characters than the body has bytes.
     */
    static CharBuffer decode(byte[] bytes) throws CharacterCodingException {
        return StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes));
    }

    /** One pass over the decoded buffer. */
    private final class Walk {

        /** The characters handed to Commons CSV: the buffer's remaining characters when the walk starts. */
        private final int textLength;

        private final Consumer<CsvRow> rows;
        private final BooleanSupplier deadlinePassed;
        private final CountingReader counting;
        private final List<Column> columns = profile.columns();
        private final Map<String, Pattern> patterns = new HashMap<>();
        private int dataRows;
        private int handedOut;
        private long recordIndex;

        Walk(CharBuffer text, Consumer<CsvRow> rows, BooleanSupplier deadlinePassed) {
            this.textLength = text.remaining();
            this.rows = rows;
            this.deadlinePassed = deadlinePassed;
            this.counting = new CountingReader(text, 2L * limits.maxRecordChars() + READ_AHEAD, probe);
            for (Column column : columns) {
                if (column.pattern() != null) {
                    patterns.put(column.field(), Pattern.compile(column.pattern()));
                }
            }
        }

        Result run() {
            try (CSVParser parser = FORMAT.parse(counting)) {
                Iterator<CSVRecord> records = parser.iterator();
                CSVRecord pending = null;
                while (true) {
                    CSVRecord next = nextRecord(records);
                    if (next == null) {
                        break;
                    }
                    counting.recordReceived(next.getCharacterPosition());
                    if (pending != null) {
                        Optional<ReadCode> refusal = judge(pending, next.getCharacterPosition());
                        if (refusal.isPresent()) {
                            return Result.refused(refusal.get(), handedOut);
                        }
                    }
                    pending = next;
                }
                if (pending == null) {
                    return Result.refused(ReadCode.HEADER_NOT_THE_TEMPLATE, 0);
                }
                Optional<ReadCode> refusal = judge(pending, textLength);
                return refusal.map(code -> Result.refused(code, handedOut)).orElseGet(() -> Result.read(handedOut));
            } catch (RecordTooLong e) {
                probe.onRefusal(counting.served());
                return Result.refused(ReadCode.RECORD_TOO_LONG, handedOut);
            } catch (NotReadable e) {
                return Result.refused(ReadCode.NOT_READABLE_CSV, handedOut);
            } catch (IOException e) {
                // Closing a parser over the in-memory buffer; nothing of the file is in it.
                return Result.refused(ReadCode.NOT_READABLE_CSV, handedOut);
            }
        }

        /**
         * The next record from Commons CSV. Its failures come wrapped in an {@link UncheckedIOException}; the counting
         * reader's own type is recognised in the cause, and only it, as the guard (E5).
         */
        private CSVRecord nextRecord(Iterator<CSVRecord> records) throws RecordTooLong, NotReadable {
            try {
                return records.hasNext() ? records.next() : null;
            } catch (UncheckedIOException e) {
                if (e.getCause() instanceof GuardReached) {
                    throw new RecordTooLong();
                }
                throw new NotReadable();
            }
        }

        /**
         * Measures {@code record} as ending where {@code end} begins, then handles it: the header check for the first
         * record, otherwise a data row.
         */
        private Optional<ReadCode> judge(CSVRecord record, long end) throws RecordTooLong {
            long length = end - record.getCharacterPosition();
            probe.onRecordLength(recordIndex, length);
            if (length > limits.maxRecordChars()) {
                throw new RecordTooLong();
            }
            long index = recordIndex++;
            // E60: every 1,000th record measured, wholly empty ones included, so a file of empty lines is bounded too.
            if (recordIndex % DEADLINE_EVERY_RECORDS == 0 && deadlinePassed.getAsBoolean()) {
                return Optional.of(ReadCode.FILE_TOO_SLOW_TO_READ);
            }
            if (index == 0) {
                return header(record);
            }
            List<String> cells = cells(record);
            // "Empty" means no character at all (E52): a row of spaces is a data row.
            if (cells.stream().allMatch(String::isEmpty)) {
                return Optional.empty();
            }
            if (++dataRows > limits.maxRows()) {
                return Optional.of(ReadCode.TOO_MANY_ROWS);
            }
            if (deadlinePassed.getAsBoolean()) {
                return Optional.of(ReadCode.FILE_TOO_SLOW_TO_READ);
            }
            // The row a spreadsheet shows for this record (D292): the header is row 1 and blank records count. The
            // row limit above still counts data rows.
            rows.accept(row(Math.toIntExact(index + 1), cells));
            handedOut++;
            return Optional.empty();
        }

        /**
         * The exact header check (plan 5c (a), E7, E52), in this order: every raw cell, trailing ones included, within
         * the cell limit (UTF-16 code units); the separator, on the raw record (one cell holding {@code ;} and no
         * {@code ,}); then the cells trimmed of white space, trailing empty ones dropped, compared in order.
         */
        private Optional<ReadCode> header(CSVRecord record) {
            List<String> raw = cells(record);
            for (String cell : raw) {
                if (cell.length() > limits.maxCellChars()) {
                    return Optional.of(ReadCode.HEADER_NOT_THE_TEMPLATE);
                }
            }
            if (raw.size() == 1
                    && raw.getFirst().indexOf(';') >= 0
                    && raw.getFirst().indexOf(',') < 0) {
                return Optional.of(ReadCode.WRONG_SEPARATOR);
            }
            List<String> cells = new ArrayList<>(raw.size());
            for (String cell : raw) {
                cells.add(cell.strip());
            }
            while (!cells.isEmpty() && cells.getLast().isEmpty()) {
                cells.removeLast();
            }
            if (!cells.equals(profile.headers())) {
                return Optional.of(ReadCode.HEADER_NOT_THE_TEMPLATE);
            }
            return Optional.empty();
        }

        /**
         * A data row from its raw cells: each profile column's cell measured, then typed or handed on as it is (an
         * accession number or enum cell); its problems; nothing of a bad or extra cell.
         */
        private CsvRow row(int number, List<String> cells) {
            Map<String, Object> values = new LinkedHashMap<>();
            List<CsvRow.Problem> problems = new ArrayList<>();
            for (int i = 0; i < columns.size(); i++) {
                Column column = columns.get(i);
                String cell = i < cells.size() ? cells.get(i) : "";
                if (cell.isEmpty()) {
                    continue;
                }
                if (cell.length() > limits.maxCellChars()) {
                    problems.add(new CsvRow.Problem(column.field(), ReadCode.CELL_TOO_LONG));
                    continue;
                }
                CellGrammar.Parsed parsed = switch (column.type()) {
                    case NUMBER -> CellGrammar.number(cell);
                    case INTEGER -> CellGrammar.number(cell);
                    case DATE_TIME -> CellGrammar.dateTime(cell);
                    case DATE -> CellGrammar.date(cell);
                    case BOOLEAN -> CellGrammar.bool(cell);
                    case CODE -> CellGrammar.code(cell, patterns.get(column.field()));
                    case ACCESSION_NO, ENUM -> CellGrammar.Parsed.of(cell);
                };
                if (parsed.ok()) {
                    values.put(column.field(), parsed.value());
                } else {
                    problems.add(new CsvRow.Problem(column.field(), parsed.problem()));
                }
            }
            for (int i = columns.size(); i < cells.size(); i++) {
                if (!cells.get(i).isEmpty()) {
                    problems.add(new CsvRow.Problem(null, ReadCode.EXTRA_CELL));
                    break;
                }
            }
            return new CsvRow(number, values, problems);
        }

        /** The record's cells exactly as Commons CSV gives them: quotes removed, nothing trimmed (E52). */
        private List<String> cells(CSVRecord record) {
            List<String> cells = new ArrayList<>(record.size());
            for (int i = 0; i < record.size(); i++) {
                cells.add(record.get(i));
            }
            return cells;
        }
    }

    /**
     * The limits of plan 5c (c)'s table: data rows (default 10,000, at most 20,000), one cell (default 1,000
     * characters, at most 32,767) and one record (default 64 KiB = 65,536 characters, at most 1 MiB); and the body's
     * hard bound (10 MiB, the table's; its default of 5 MiB is the endpoint's, S5.10), which the reader's constructor
     * enforces.
     */
    record Limits(int maxRows, int maxCellChars, int maxRecordChars) {

        static final Limits DEFAULTS = new Limits(10_000, 1_000, 65_536);

        /** The body's hard bound in bytes (plan 5c (c), the limits table: 10 MiB). */
        static final int MAX_BODY_BYTES = 10 * 1024 * 1024;

        static final int MAX_ROWS = 20_000;
        static final int MAX_CELL_CHARS = 32_767;
        static final int MAX_RECORD_CHARS = 1024 * 1024;

        Limits {
            if (maxRows < 1 || maxRows > MAX_ROWS) {
                throw new IllegalArgumentException("the row limit is 1 to " + MAX_ROWS);
            }
            if (maxCellChars < 1 || maxCellChars > MAX_CELL_CHARS) {
                throw new IllegalArgumentException("the cell limit is 1 to " + MAX_CELL_CHARS);
            }
            if (maxRecordChars < 1 || maxRecordChars > MAX_RECORD_CHARS) {
                throw new IllegalArgumentException("the record limit is 1 to " + MAX_RECORD_CHARS);
            }
        }
    }

    /**
     * What a read ended with.
     *
     * @param refusal the code that refused the whole file; empty when the file was read
     * @param rows the data rows handed out (to be discarded when refused)
     */
    record Result(Optional<ReadCode> refusal, int rows) {

        static Result read(int rows) {
            return new Result(Optional.empty(), rows);
        }

        static Result refused(ReadCode code, int rows) {
            return new Result(Optional.of(code), rows);
        }
    }

    /** A test seam over the measurements; does nothing in production. */
    interface Probe {

        Probe NONE = new Probe() {};

        /** The buffer the decode returned (E55), before the byte order mark is skipped. */
        default void onDecoded(CharBuffer decoded) {}

        /** The object the counting reader is given to read, at the position it is handed over (E55). */
        default void onSource(CharBuffer source) {}

        /** Record {@code index} (0 = the header row) measured {@code length} characters (E5). */
        default void onRecordLength(long index, long length) {}

        /** The counting reader served one read of {@code chars} characters. */
        default void onRead(int chars) {}

        /** A {@link ReadCode#RECORD_TOO_LONG} refusal, when the counting reader had served {@code served} characters. */
        default void onRefusal(long served) {}
    }

    /**
     * Between the decoded buffer and Commons CSV: reads the buffer itself (E55: no copy), counts the characters it
     * serves and never serves more than {@code bound} past the start of the last record received (E5's allocation
     * guard). Reaching the bound throws {@link GuardReached}, which Commons CSV passes up wrapped in an
     * {@link UncheckedIOException}.
     */
    static final class CountingReader extends Reader {

        private final CharBuffer in;
        private final long bound;
        private final Probe probe;
        private long served;
        private long lastStart;

        CountingReader(CharBuffer in, long bound, Probe probe) {
            this.in = in;
            this.bound = bound;
            this.probe = probe;
            // E55's test seam: the very object this reader reads, at the position it is handed over.
            probe.onSource(in);
        }

        void recordReceived(long start) {
            lastStart = start;
        }

        long served() {
            return served;
        }

        @Override
        public int read(char[] buffer, int offset, int length) throws IOException {
            long allowed = lastStart + bound - served;
            if (allowed <= 0) {
                throw new GuardReached();
            }
            if (length == 0) {
                return 0;
            }
            if (!in.hasRemaining()) {
                return -1;
            }
            int n = (int) Math.min(Math.min(length, allowed), in.remaining());
            in.get(buffer, offset, n);
            served += n;
            probe.onRead(n);
            return n;
        }

        @Override
        public void close() {
            // Nothing to release: the buffer belongs to the reader's caller.
        }
    }

    /** The counting reader's own refusal: carries no message and no content. */
    static final class GuardReached extends IOException {

        GuardReached() {
            super((String) null);
        }
    }

    /** A record over the limit (exact) or the guard reached. */
    private static final class RecordTooLong extends Exception {

        RecordTooLong() {
            super(null, null, false, false);
        }
    }

    /** Commons CSV could not read the text. */
    private static final class NotReadable extends Exception {

        NotReadable() {
            super(null, null, false, false);
        }
    }
}

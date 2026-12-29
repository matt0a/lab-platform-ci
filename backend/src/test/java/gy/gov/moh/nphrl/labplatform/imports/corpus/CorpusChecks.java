package gy.gov.moh.nphrl.labplatform.imports.corpus;

import gy.gov.moh.nphrl.labplatform.shared.JsonRequestReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The independent checks {@code SyntheticFilesTest} proves the corpus with. None of them is the platform's CSV reader
 * (which S5.5 builds): each is the smallest reading that decides one claim, written here from the plan's words.
 *
 * <ul>
 *   <li>{@link #firstInvalidUtf8}: UTF-8 validity by the byte rules of RFC 3629, by hand (cross-checked with the JDK's
 *       strict decoder by the test).
 *   <li>{@link #parse}: RFC 4180 records with their character offsets, so a record's length is measured exactly as
 *       Erratum 1, E5 defines it (the next record's start minus its own; the last one to the end of the text).
 *   <li>{@link #specs()} and {@link #problems}: each test's importable projection derived from its form's schema as
 *       plan section 5c, (b) states it, and every row checked against it as (a), (c) and (e) describe.
 *   <li>{@link #realismFindings}: the "no realistic name anywhere" check (a closed vocabulary).
 *   <li>{@link #parseHead}: a raw HTTP/1.1 request head.
 * </ul>
 */
public final class CorpusChecks {

    private CorpusChecks() {}

    // ==== UTF-8 ====

    /**
     * The offset of the first byte at which {@code bytes} stops being well-formed UTF-8 (RFC 3629: no overlong form,
     * no surrogate, nothing above U+10FFFF, no truncated sequence at the end), or -1 if every byte is well-formed.
     */
    static int firstInvalidUtf8(byte[] bytes) {
        int i = 0;
        while (i < bytes.length) {
            int b = bytes[i] & 0xFF;
            int length;
            int minimum;
            if (b < 0x80) {
                i++;
                continue;
            } else if (b >= 0xC2 && b <= 0xDF) {
                length = 2;
                minimum = 0x80;
            } else if (b >= 0xE0 && b <= 0xEF) {
                length = 3;
                minimum = 0x800;
            } else if (b >= 0xF0 && b <= 0xF4) {
                length = 4;
                minimum = 0x10000;
            } else {
                return i;
            }
            if (i + length > bytes.length) {
                return i;
            }
            int codePoint = b & (0xFF >> (length + 1));
            for (int k = 1; k < length; k++) {
                int next = bytes[i + k] & 0xFF;
                if ((next & 0xC0) != 0x80) {
                    return i;
                }
                codePoint = (codePoint << 6) | (next & 0x3F);
            }
            if (codePoint < minimum || codePoint > 0x10FFFF || (codePoint >= 0xD800 && codePoint <= 0xDFFF)) {
                return i;
            }
            i += length;
        }
        return -1;
    }

    /** The JDK's strict decoder's answer to the same question (the offset at which it reports an error), or -1. */
    static int firstInvalidUtf8ByTheJdk(byte[] bytes) {
        CharsetDecoder decoder = StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer in = ByteBuffer.wrap(bytes);
        CharBuffer out = CharBuffer.allocate(bytes.length + 1);
        CoderResult result = decoder.decode(in, out, true);
        if (result.isError()) {
            return in.position();
        }
        return in.hasRemaining() ? in.position() : -1;
    }

    // ==== CSV (RFC 4180) ====

    /** One record: its cells (unquoted), which cells were quoted, and its span in the text. */
    record Rec(List<String> cells, List<Boolean> quoted, int start, int end) {

        /** Its length as Erratum 1, E5 counts it: from its first character up to and including its line ending. */
        int length() {
            return end - start;
        }
    }

    /** Thrown for text that is not RFC 4180 (a stray quote, an unclosed quote), with the offset only. */
    static final class NotCsv extends RuntimeException {
        NotCsv(int at) {
            super("not RFC 4180 at character " + at);
        }
    }

    /**
     * The records of {@code text}: a record ends at CRLF, LF or a lone CR outside quotes, or at the end of the text; a
     * line ending at the very end starts no further record; an empty line is a record of one empty cell.
     */
    static List<Rec> parse(String text, char separator) {
        List<Rec> records = new ArrayList<>();
        int n = text.length();
        int i = 0;
        while (i < n) {
            int start = i;
            List<String> cells = new ArrayList<>();
            List<Boolean> quoted = new ArrayList<>();
            boolean recordEnded = false;
            while (!recordEnded) {
                StringBuilder cell = new StringBuilder();
                boolean isQuoted = i < n && text.charAt(i) == '"';
                if (isQuoted) {
                    i++;
                    while (true) {
                        if (i >= n) {
                            throw new NotCsv(start);
                        }
                        char c = text.charAt(i);
                        if (c == '"') {
                            if (i + 1 < n && text.charAt(i + 1) == '"') {
                                cell.append('"');
                                i += 2;
                                continue;
                            }
                            i++;
                            break;
                        }
                        cell.append(c);
                        i++;
                    }
                    if (i < n && text.charAt(i) != separator && text.charAt(i) != '\r' && text.charAt(i) != '\n') {
                        throw new NotCsv(i);
                    }
                } else {
                    while (i < n && text.charAt(i) != separator && text.charAt(i) != '\r' && text.charAt(i) != '\n') {
                        if (text.charAt(i) == '"') {
                            throw new NotCsv(i);
                        }
                        cell.append(text.charAt(i));
                        i++;
                    }
                }
                cells.add(cell.toString());
                quoted.add(isQuoted);
                if (i >= n) {
                    recordEnded = true;
                } else if (text.charAt(i) == separator) {
                    i++;
                } else {
                    i += text.charAt(i) == '\r' && i + 1 < n && text.charAt(i + 1) == '\n' ? 2 : 1;
                    recordEnded = true;
                }
            }
            records.add(new Rec(List.copyOf(cells), List.copyOf(quoted), start, i));
        }
        return records;
    }

    /** The text of a file that is valid UTF-8, its byte order mark dropped. */
    static String text(byte[] bytes) {
        String text = new String(bytes, StandardCharsets.UTF_8);
        return text.startsWith("\uFEFF") ? text.substring(1) : text;
    }

    // ==== The forms' importable projections (plan section 5c, (b)) ====

    enum Kind {
        NUMBER,
        INTEGER,
        ENUM,
        CODE,
        DATE,
        BOOLEAN
    }

    /** One field of a projection. {@code labels} maps each enum code to its label (or to itself without one). */
    record FieldSpec(
            String name,
            Kind kind,
            BigDecimal minimum,
            BigDecimal maximum,
            Map<String, String> labels,
            String pattern,
            Integer maxLength) {}

    /** A rule of a form's {@code allOf}: when {@code ifField} holds {@code code}, {@code field} is required or forbidden. */
    record Rule(String ifField, String code, String field, boolean required) {}

    /** A test as its department file and form say. */
    record TestSpec(
            String code,
            String department,
            String form,
            boolean retired,
            boolean importable,
            boolean hasAllOf,
            List<FieldSpec> fields,
            Set<String> required,
            List<Rule> rules) {

        /** The template header this projection gives (plan section 5c, (a)). */
        List<String> header() {
            List<String> header = new ArrayList<>();
            header.add("accession_no");
            fields.forEach(field -> header.add(code + "." + field.name()));
            header.add(code + ".released_at");
            return header;
        }
    }

    /** The reviewed code-pattern list of (b): today one entry, the kit lot's. */
    static final Set<String> CODE_PATTERNS = Set.of("^[A-Z0-9-]{3,20}$");

    /**
     * The conditional rules of the two forms that have them, written from their {@code allOf} (read by the author;
     * {@code SyntheticFilesTest} asserts that exactly these two importable forms have an {@code allOf}).
     */
    static final Map<String, List<Rule>> RULES = Map.of(
            "syphilis_rpr",
            List.of(new Rule("result", "REACTIVE", "titre", true), new Rule("result", "NON_REACTIVE", "titre", false)),
            "dengue_ns1",
            List.of(new Rule("method", "ELISA", "index_value", true), new Rule("method", "RDT", "index_value", false)));

    static final List<String> DEPARTMENTS = List.of("haem-chem", "serology", "micro");

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static Map<String, TestSpec> specs;

    /** Every configured test of the three departments, read from the configuration on the class path. */
    static synchronized Map<String, TestSpec> specs() {
        if (specs == null) {
            Map<String, TestSpec> read = new LinkedHashMap<>();
            for (String department : DEPARTMENTS) {
                JsonNode file = json("/config/departments/" + department + ".json");
                for (JsonNode test : file.get("tests")) {
                    String code = test.get("code").asString();
                    String form = test.get("formSchema").asString();
                    boolean retired = test.has("retired") && test.get("retired").asBoolean();
                    read.put(code, spec(code, department, form, retired, json("/config/" + form + ".schema.json")));
                }
            }
            read.put(SyntheticFiles.BOOLEAN_PROBE, booleanProbe());
            specs = Map.copyOf(read);
        }
        return specs;
    }

    private static TestSpec spec(String code, String department, String form, boolean retired, JsonNode schema) {
        Set<String> required = new LinkedHashSet<>();
        if (schema.has("required")) {
            schema.get("required").forEach(name -> required.add(name.asString()));
        }
        JsonNode properties = schema.get("properties");
        List<FieldSpec> fields = new ArrayList<>();
        Set<String> inProjection = new TreeSet<>();
        boolean hasArrayOrObject = false;
        for (String name : properties.propertyNames()) {
            JsonNode property = properties.get(name);
            String type = property.path("type").asString("");
            FieldSpec field = null;
            if (property.has("enum")) {
                Map<String, String> labels = new LinkedHashMap<>();
                for (JsonNode value : property.get("enum")) {
                    String enumCode = value.asString();
                    labels.put(
                            enumCode,
                            property.path("x-enum-labels").path(enumCode).asString(enumCode));
                }
                field = new FieldSpec(name, Kind.ENUM, null, null, labels, null, null);
            } else if (type.equals("number") || type.equals("integer")) {
                field = new FieldSpec(
                        name,
                        type.equals("number") ? Kind.NUMBER : Kind.INTEGER,
                        decimal(property, "minimum"),
                        decimal(property, "maximum"),
                        Map.of(),
                        null,
                        null);
            } else if (type.equals("string")
                    && CODE_PATTERNS.contains(property.path("pattern").asString(""))
                    && property.has("maxLength")
                    && property.get("maxLength").asInt() <= 32) {
                field = new FieldSpec(
                        name,
                        Kind.CODE,
                        null,
                        null,
                        Map.of(),
                        property.get("pattern").asString(),
                        property.get("maxLength").asInt());
            } else if (type.equals("string")
                    && (property.path("format").asString("").equals("date")
                            || property.path("format").asString("").equals("date-time"))) {
                field = new FieldSpec(name, Kind.DATE, null, null, Map.of(), null, null);
            } else if (type.equals("boolean")) {
                field = new FieldSpec(name, Kind.BOOLEAN, null, null, Map.of(), null, null);
            } else if (type.equals("array") || type.equals("object")) {
                hasArrayOrObject = true;
            }
            if (field != null) {
                fields.add(field);
                inProjection.add(name);
            }
        }
        boolean importable = !hasArrayOrObject && inProjection.containsAll(required);
        return new TestSpec(
                code,
                department,
                form,
                retired,
                importable,
                schema.has("allOf"),
                List.copyOf(fields),
                Set.copyOf(required),
                RULES.getOrDefault(code, List.of()));
    }

    private static TestSpec booleanProbe() {
        return new TestSpec(
                SyntheticFiles.BOOLEAN_PROBE,
                SyntheticFiles.HAEM_CHEM,
                "(test-only)",
                false,
                true,
                false,
                List.of(new FieldSpec("control_passed", Kind.BOOLEAN, null, null, Map.of(), null, null)),
                Set.of("control_passed"),
                List.of());
    }

    private static BigDecimal decimal(JsonNode property, String name) {
        return property.has(name) ? new BigDecimal(property.get(name).toString()) : null;
    }

    static JsonNode json(String resource) {
        try (InputStream in = CorpusChecks.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("not on the class path: " + resource);
            }
            return JSON.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ==== Row problems ====

    /** The request body's number bounds (deferred item 51), read from {@code JsonRequestReader}. */
    static int maxNumberLength() {
        try {
            Field field = JsonRequestReader.class.getDeclaredField("MAX_NUMBER_LENGTH");
            field.setAccessible(true);
            return field.getInt(null);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static final Pattern ACCESSION = Pattern.compile("NPHRL-[0-9]{6}-[0-9]{4}");
    private static final Pattern PLAIN_DECIMAL = Pattern.compile("-?[0-9]+(\\.[0-9]+)?");
    private static final Pattern PLAIN_INTEGER = Pattern.compile("-?[0-9]+");
    private static final Pattern ISO_DATE_TIME =
            Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}(:[0-9]{2})?");
    private static final Pattern ISO_DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");

    /**
     * The default limits of plan section 5c, (c), "Limits", written here from the plan's table (the corpus's generators
     * have constants of their own; none is read here): the body (5 MiB, in bytes of the file), the data rows (records),
     * one record (64 KiB) and one cell.
     *
     * <p><b>The unit of a record's and a cell's length: UTF-16 code units</b>, as Erratum 1, E5 counts a record (the
     * characters of the decoded text as a Java {@code Reader} hands them out; a character outside the basic plane, such
     * as U+1F600, counts 2), so a cell is never longer than its record. This is the main session's decision D269 (23 Dec
     * 2026, code review of S5-U1, round 3); the plan's own sentence is owed to the next erratum to section 5c, under the
     * limits table. Every length below is {@code String.length()}; the body alone is counted in bytes.
     */
    static final int BODY_LIMIT_BYTES = 5_242_880;

    static final int DATA_ROW_LIMIT = 10_000;
    static final int RECORD_LIMIT_CHARACTERS = 65_536;
    static final int CELL_LIMIT_CHARACTERS = 1_000;

    /**
     * What is wrong with {@code file} as an upload for its test, as short fixed texts (never a cell's value), in this
     * order:
     *
     * <ol>
     *   <li>the structural limits of (c), measured on the file as it is, before any trailing cell or empty record is
     *       set aside: the body's size in bytes ({@code file: TOO_LARGE}); the bytes ({@code file: NOT_UTF8},
     *       {@code file: NUL}, {@code file: NOT_CSV}); each record's length by E5, empty trailing cells and empty
     *       records included ({@code file: RECORD_TOO_LONG});
     *   <li>the header (the first record, blank or not: a blank first record is {@code header: NOT_THE_TEMPLATE},
     *       DEFERRED 88; the byte order mark was dropped with the text): each
     *       raw cell's length, before any trimming ({@code header: CELL_TOO_LONG}); then the comparison
     *       ({@code header: NOT_THE_TEMPLATE}), after header cells are trimmed and the trailing ones that trim to
     *       nothing are ignored; after either, nothing more is checked;
     *   <li>the number of data rows ({@code file: TOO_MANY_ROWS}); a wholly empty row (every cell empty, not merely
     *       spaces) is not a data row, because (c) ignores it (its length still counted in 1);
     *   <li>each data row by its number from 1, its cells as the parser gives them (quotes removed, never trimmed):
     *       each cell's length ({@code CELL_TOO_LONG}, in place of that cell's other checks), the accession number,
     *       each field, the form's rules, the release time, a cell beyond the last column (its length, then
     *       {@code EXTRA_CELL}), and a duplicate identity.
     * </ol>
     *
     * Every record and cell length is counted in UTF-16 code units (D269, above); the body in bytes. Empty when the file
     * is a valid upload under the default limits.
     */
    public static List<String> problems(CorpusFile file) {
        return problemsOf(file);
    }

    /**
     * The data rows these checks number {@code row 1}, {@code row 2} and so on in {@link #problems}, each given as the
     * row a spreadsheet shows for its record (plan decision D292: the header is row 1, blank records count, a quoted
     * cell with a line break stays one row): so the n-th entry is the spreadsheet row of {@code row n}. Read with these
     * checks' own parser, never the reader's. For a file whose bytes and header pass ({@link #problems} gives no
     * {@code file:} or {@code header:} check).
     */
    public static List<Integer> dataRowNumbers(CorpusFile file) {
        List<Rec> records = parse(text(file.bytes()), ',');
        List<Integer> numbers = new ArrayList<>();
        for (int index = 1; index < records.size(); index++) {
            if (records.get(index).cells().stream().anyMatch(cell -> !cell.isEmpty())) {
                numbers.add(index + 1);
            }
        }
        return numbers;
    }

    private static List<String> problemsOf(CorpusFile file) {
        TestSpec spec = specs().get(file.test());
        if (spec == null) {
            throw new IllegalStateException("no test " + file.test());
        }
        byte[] bytes = file.bytes();
        if (bytes.length > BODY_LIMIT_BYTES) {
            return List.of("file: TOO_LARGE");
        }
        if (firstInvalidUtf8(bytes) >= 0) {
            return List.of("file: NOT_UTF8");
        }
        String text = text(bytes);
        if (text.indexOf('\0') >= 0) {
            return List.of("file: NUL");
        }
        List<Rec> records;
        try {
            records = parse(text, ',');
        } catch (NotCsv notCsv) {
            return List.of("file: NOT_CSV");
        }
        for (Rec record : records) {
            if (record.length() > RECORD_LIMIT_CHARACTERS) {
                return List.of("file: RECORD_TOO_LONG");
            }
        }
        // The header is the first record, blank or not: approved (a), "a blank header row" refuses the file.
        // These checks used to skip blank records before choosing the header (DEFERRED 88; Erratum 2 to
        // section 5c, E53).
        if (!records.isEmpty() && records.getFirst().cells().stream().allMatch(String::isEmpty)) {
            return List.of("header: NOT_THE_TEMPLATE");
        }
        List<List<String>> rows = new ArrayList<>();
        for (Rec record : records) {
            List<String> cells = new ArrayList<>(record.cells());
            while (!cells.isEmpty() && cells.getLast().isEmpty()) {
                cells.removeLast();
            }
            if (!cells.isEmpty()) {
                rows.add(cells);
            }
        }
        if (rows.isEmpty()) {
            return List.of("file: EMPTY");
        }
        // The header is an ordinary record (E7): each cell is measured as read, before (a)'s trimming and before a
        // trailing cell that trims to nothing is set aside (code review of S5-U1, round 2).
        for (String headerCell : rows.getFirst()) {
            if (headerCell.length() > CELL_LIMIT_CHARACTERS) {
                return List.of("header: CELL_TOO_LONG");
            }
        }
        List<String> header =
                new ArrayList<>(rows.getFirst().stream().map(String::strip).toList());
        while (!header.isEmpty() && header.getLast().isEmpty()) {
            header.removeLast();
        }
        if (!header.equals(spec.header())) {
            return List.of("header: NOT_THE_TEMPLATE");
        }
        if (rows.size() - 1 > DATA_ROW_LIMIT) {
            return List.of("file: TOO_MANY_ROWS");
        }
        List<String> problems = new ArrayList<>();
        Map<String, List<Integer>> rowsByAccession = new HashMap<>();
        List<List<String>> rowProblems = new ArrayList<>();
        for (int r = 1; r < rows.size(); r++) {
            List<String> found = new ArrayList<>();
            rowProblems.add(found);
            List<String> cells = rows.get(r);
            String at = "row " + r;
            String accession = cell(cells, 0);
            CorpusSamples.Sample sample = null;
            if (accession.length() > CELL_LIMIT_CHARACTERS) {
                found.add(at + " accession_no: CELL_TOO_LONG");
            } else if (!ACCESSION.matcher(accession).matches()) {
                found.add(at + ": ACCESSION_FORMAT");
            } else {
                rowsByAccession
                        .computeIfAbsent(accession, key -> new ArrayList<>())
                        .add(r);
                sample = CorpusSamples.find(spec.department(), accession).orElse(null);
                if (sample == null) {
                    found.add(at + ": SAMPLE_UNKNOWN");
                }
            }
            Map<String, String> values = new HashMap<>();
            for (int f = 0; f < spec.fields().size(); f++) {
                FieldSpec field = spec.fields().get(f);
                String value = cell(cells, f + 1);
                values.put(field.name(), value);
                String problem = value.length() > CELL_LIMIT_CHARACTERS
                        ? "CELL_TOO_LONG"
                        : fieldProblem(field, value, spec.required().contains(field.name()));
                if (problem != null) {
                    found.add(at + " " + spec.code() + "." + field.name() + ": " + problem);
                }
            }
            for (Rule rule : spec.rules()) {
                FieldSpec ifField = field(spec, rule.ifField());
                if (!rule.code().equals(enumCode(ifField, values.get(rule.ifField())))) {
                    continue;
                }
                boolean empty = values.get(rule.field()).isEmpty();
                if (rule.required() && empty) {
                    found.add(at + " " + spec.code() + "." + rule.field() + ": REQUIRED_BY_RULE");
                } else if (!rule.required() && !empty) {
                    found.add(at + " " + spec.code() + "." + rule.field() + ": FORBIDDEN_BY_RULE");
                }
            }
            String released = cell(cells, spec.fields().size() + 1);
            String releasedProblem =
                    released.length() > CELL_LIMIT_CHARACTERS ? "CELL_TOO_LONG" : releasedProblem(released, sample);
            if (releasedProblem != null) {
                found.add(at + " " + spec.code() + ".released_at: " + releasedProblem);
            }
            if (cells.size() > header.size()) {
                // A cell beyond the last column is measured too (the limit is per cell); then the row's EXTRA_CELL.
                boolean longBeyond = cells.subList(header.size(), cells.size()).stream()
                        .anyMatch(beyond -> beyond.length() > CELL_LIMIT_CHARACTERS);
                if (longBeyond) {
                    found.add(at + ": CELL_TOO_LONG");
                }
                found.add(at + ": EXTRA_CELL");
            }
        }
        for (List<Integer> same : rowsByAccession.values()) {
            if (same.size() > 1) {
                same.forEach(r -> rowProblems.get(r - 1).add("row " + r + ": DUPLICATE_IDENTITY"));
            }
        }
        rowProblems.forEach(problems::addAll);
        return problems;
    }

    private static String cell(List<String> cells, int index) {
        return index < cells.size() ? cells.get(index) : "";
    }

    private static FieldSpec field(TestSpec spec, String name) {
        return spec.fields().stream()
                .filter(field -> field.name().equals(name))
                .findFirst()
                .orElseThrow();
    }

    /** The enum code a cell names (its code or its label, case and spaces normalised), or null. */
    static String enumCode(FieldSpec field, String value) {
        String normalised = normalise(value);
        for (Map.Entry<String, String> entry : field.labels().entrySet()) {
            if (normalise(entry.getKey()).equals(normalised)
                    || normalise(entry.getValue()).equals(normalised)) {
                return entry.getKey();
            }
        }
        return null;
    }

    private static String normalise(String value) {
        return value.strip().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
    }

    private static String fieldProblem(FieldSpec field, String value, boolean required) {
        if (value.isEmpty()) {
            return required ? "REQUIRED" : null;
        }
        return switch (field.kind()) {
            case NUMBER -> numberProblem(field, value, PLAIN_DECIMAL, "NOT_A_NUMBER");
            case INTEGER -> numberProblem(field, value, PLAIN_INTEGER, "NOT_AN_INTEGER");
            case ENUM -> enumCode(field, value) == null ? "NOT_AN_ALLOWED_VALUE" : null;
            case CODE ->
                value.length() > field.maxLength()
                                || !Pattern.compile(field.pattern())
                                        .matcher(value)
                                        .find()
                        ? "PATTERN"
                        : null;
            case DATE -> ISO_DATE.matcher(value).matches() ? null : "NOT_ISO_DATE";
            case BOOLEAN -> Set.of("TRUE", "FALSE", "true", "false").contains(value) ? null : "NOT_TRUE_OR_FALSE";
        };
    }

    private static String numberProblem(FieldSpec field, String value, Pattern grammar, String notOne) {
        if (!grammar.matcher(value).matches()) {
            return notOne;
        }
        if (!withinNumberBounds(value)) {
            return "NUMBER_BOUND";
        }
        BigDecimal number = new BigDecimal(value);
        if (field.minimum() != null && number.compareTo(field.minimum()) < 0) {
            return "BELOW_MINIMUM";
        }
        if (field.maximum() != null && number.compareTo(field.maximum()) > 0) {
            return "ABOVE_MAXIMUM";
        }
        return null;
    }

    /** Within the request body's number bounds (deferred item 51): length, scale, digits before the point, precision. */
    static boolean withinNumberBounds(String token) {
        BigDecimal number = new BigDecimal(token);
        return token.length() <= maxNumberLength()
                && Math.abs(number.scale()) <= JsonRequestReader.MAX_NUMBER_SCALE
                && integerDigits(number) <= JsonRequestReader.MAX_INTEGER_DIGITS
                && number.precision() <= JsonRequestReader.MAX_NUMBER_PRECISION;
    }

    /** Digits before the decimal point of {@code number} (0 for a number below 1). */
    static int integerDigits(BigDecimal number) {
        return Math.max(0, number.precision() - number.scale());
    }

    private static String releasedProblem(String value, CorpusSamples.Sample sample) {
        if (value.isEmpty()) {
            return "REQUIRED";
        }
        if (!ISO_DATE_TIME.matcher(value).matches()) {
            return "NOT_ISO_DATE_TIME";
        }
        LocalDateTime released;
        try {
            released = LocalDateTime.parse(value.replace(' ', 'T'));
        } catch (DateTimeParseException e) {
            return "NOT_ISO_DATE_TIME";
        }
        if (sample != null && released.isBefore(sample.receivedAt())) {
            return "BEFORE_RECEIPT";
        }
        if (released.isAfter(CorpusSamples.LATEST_RELEASE)) {
            return "AFTER_LATEST";
        }
        return null;
    }

    // ==== No realistic name, address, phone number or e-mail address ====

    /**
     * Words the files may hold, compared without regard to case. The rest of the vocabulary is read from the
     * configuration ({@link #vocabulary()}): test and department codes, form field names, enum codes and labels.
     */
    static final Set<String> FIXED_WORDS = Set.of(
            // The profile's own columns, and the test-only profile.
            "accession",
            "no",
            "released",
            "at",
            "boolean",
            "probe",
            "control",
            "passed",
            // The accession number's prefix; the synthetic kit lots (KL-261101, -AB1).
            "NPHRL",
            "KL",
            "AB",
            // Excel's booleans, and the refused one.
            "TRUE",
            "FALSE",
            "YES",
            // The marker tokens of plan section 5c, (k).
            "XNAME",
            "XADDR",
            "XPHONE",
            "XNOTE",
            "XDOB",
            "XDOCTOR",
            "XSTAFF",
            // The ZIP signature of the binary file.
            "PK",
            // The request recipes' heads and bodies.
            "POST",
            "HTTP",
            "api",
            "imports",
            "department",
            "test",
            "Host",
            "localhost",
            "Content",
            "Type",
            "Length",
            "Transfer",
            "Encoding",
            "chunked",
            "Expect",
            "continue",
            "text",
            "csv",
            "multipart",
            "form",
            "data",
            "boundary",
            "Disposition",
            "name",
            "filename",
            "file",
            "application",
            "www",
            "urlencoded",
            "corpus");

    private static Set<String> vocabulary;

    /** {@link #FIXED_WORDS} and the words of the configured tests' codes, fields, enum codes and labels, upper case. */
    static synchronized Set<String> vocabulary() {
        if (vocabulary == null) {
            Set<String> words = new TreeSet<>();
            FIXED_WORDS.forEach(word -> words.add(word.toUpperCase(Locale.ROOT)));
            for (TestSpec spec : specs().values()) {
                addWords(words, spec.code());
                addWords(words, spec.department());
                for (FieldSpec field : spec.fields()) {
                    addWords(words, field.name());
                    field.labels().forEach((code, label) -> {
                        addWords(words, code);
                        addWords(words, label);
                    });
                }
            }
            vocabulary = Set.copyOf(words);
        }
        return vocabulary;
    }

    private static void addWords(Set<String> words, String text) {
        Matcher word = WORD.matcher(text);
        while (word.find()) {
            words.add(word.group().toUpperCase(Locale.ROOT));
        }
    }

    private static final Pattern WORD = Pattern.compile("\\p{L}+");
    private static final Pattern PERCENT_ESCAPE = Pattern.compile("%([0-9A-Fa-f]{2})");
    private static final Pattern MONTH_DATE =
            Pattern.compile("\\b[0-9]{1,2}-(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\\b(-[0-9]{2})?");
    private static final Pattern ACCESSION_ANYWHERE = Pattern.compile("NPHRL-[0-9]{6}-[0-9]{4}");
    private static final Pattern DATE_ANYWHERE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final Pattern PHONE = Pattern.compile("\\+[0-9]{3}|\\([0-9]{3}\\)|\\b[0-9]{3}[ -][0-9]{4}\\b");
    private static final Pattern EMAIL_LOCAL_CHARACTER = Pattern.compile("[\\w.%+-]");
    private static final Pattern EMAIL_DOMAIN = Pattern.compile("@[\\w-]+(\\.[\\w-]+)*\\.[A-Za-z]{2,}");
    private static final Pattern PATIENT_CODE = Pattern.compile("\\bP-[2-9A-HJKMNP-Z]{6}\\b");

    /**
     * What makes {@code bytes} hold something that could be a real person's details, as fixed texts with offsets
     * (never the word itself). The bytes are read as UTF-8 when valid, as UTF-16LE after its byte order mark, and
     * otherwise as ISO-8859-1 (every byte one character); percent escapes are decoded. Then: a word of two or more
     * letters that is not in {@link #vocabulary()} (an English month abbreviation counts only inside a date written
     * {@code 04-Jan-27} or {@code 12-Mar}); a phone-number shape after accession numbers and dates are removed; an
     * e-mail address shape; a patient code (no file holds one).
     */
    static List<String> realismFindings(byte[] bytes) {
        String text;
        if (firstInvalidUtf8(bytes) < 0) {
            text = new String(bytes, StandardCharsets.UTF_8);
        } else if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xFE) {
            text = new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16LE);
        } else {
            text = new String(bytes, StandardCharsets.ISO_8859_1);
        }
        text = PERCENT_ESCAPE
                .matcher(text)
                .replaceAll(
                        match -> Matcher.quoteReplacement(String.valueOf((char) Integer.parseInt(match.group(1), 16))));
        List<String> findings = new ArrayList<>();
        Matcher patientCode = PATIENT_CODE.matcher(text);
        while (patientCode.find()) {
            findings.add("a patient code at " + patientCode.start());
        }
        String withoutDates = MONTH_DATE.matcher(text).replaceAll(" ");
        Set<String> known = vocabulary();
        Matcher word = WORD.matcher(withoutDates);
        while (word.find()) {
            if (word.group().length() >= 2 && !known.contains(word.group().toUpperCase(Locale.ROOT))) {
                findings.add(
                        "a word outside the vocabulary (" + word.group().length() + " letters) at " + word.start());
            }
        }
        String withoutShapes = DATE_ANYWHERE
                .matcher(ACCESSION_ANYWHERE.matcher(withoutDates).replaceAll(" "))
                .replaceAll(" ");
        Matcher phone = PHONE.matcher(withoutShapes);
        while (phone.find()) {
            findings.add("a phone-number shape at " + phone.start());
        }
        // From each '@' only (a pattern that starts with the local part backtracks over long runs of digits).
        Matcher domain = EMAIL_DOMAIN.matcher(text);
        for (int at = text.indexOf('@'); at >= 0; at = text.indexOf('@', at + 1)) {
            boolean localPart = at > 0
                    && EMAIL_LOCAL_CHARACTER.matcher(text.substring(at - 1, at)).matches();
            if (localPart && domain.region(at, text.length()).lookingAt()) {
                findings.add("an e-mail address shape at " + at);
            }
        }
        return findings;
    }

    // ==== HTTP ====

    /** A request head: the request line's parts and the headers by lower-case name (each name once). */
    record Head(String method, String target, String version, Map<String, String> headers) {}

    /**
     * {@code head} read as an HTTP/1.1 request head: ASCII, lines ended by CRLF only, ending with exactly one empty
     * line, a request line of three parts, then {@code Name: value} lines with no name twice.
     */
    static Head parseHead(byte[] head) {
        for (byte b : head) {
            if (b < 0) {
                throw new IllegalArgumentException("a byte that is not ASCII");
            }
        }
        String text = new String(head, StandardCharsets.US_ASCII);
        if (!text.endsWith("\r\n\r\n") || text.indexOf("\r\n\r\n") != text.length() - 4) {
            throw new IllegalArgumentException("the head does not end with its one empty line");
        }
        if (text.replace("\r\n", "").indexOf('\n') >= 0
                || text.replace("\r\n", "").indexOf('\r') >= 0) {
            throw new IllegalArgumentException("a line ending that is not CRLF");
        }
        String[] lines = text.substring(0, text.length() - 4).split("\r\n", -1);
        String[] requestLine = lines[0].split(" ", -1);
        if (requestLine.length != 3) {
            throw new IllegalArgumentException("the request line has not three parts");
        }
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException("line " + i + " is not a header");
            }
            String name = lines[i].substring(0, colon).toLowerCase(Locale.ROOT);
            if (headers.put(name, lines[i].substring(colon + 1).strip()) != null) {
                throw new IllegalArgumentException("a header twice");
            }
        }
        return new Head(requestLine[0], requestLine[1], requestLine[2], headers);
    }
}

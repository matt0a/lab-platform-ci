package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.accessioning.AccessionNumbers;
import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup;
import gy.gov.moh.nphrl.labplatform.accessioning.SampleLookup.SampleRef;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.Column;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.ColumnType;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.ImportProfile;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.AttributeError;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Row validation (main-application plan 5c (c), (d), (e), step S5.7): what the reader handed out becomes a row that may
 * be stored, in two parts.
 *
 * <ol>
 *   <li><b>Without a database</b> (phase 2, {@link #read} and {@link #candidate}): the accession number's format; each
 *       enum cell matched to a code by its code or its label (case and spaces normalised); a cell that is neither gets
 *       {@link RowCode#CHANGED_TO_A_TIME} when it is in clock-time form in an enum of integer codes (the titre), and
 *       {@link RowCode#NOT_AN_ALLOWED_VALUE} otherwise; each typed cell turned into the JSON value typed entry would
 *       send (an integral number for an integer field); the release time required and not after the upload's time.
 *       The reader's own grammars and the number bounds of item 51 ran before ({@link CellGrammar}).
 *   <li><b>In phase 3's transaction</b> ({@link #validate}): the file's samples looked up in <b>one</b> statement
 *       ({@link SampleLookup#findAllInDepartment}); {@link RowCode#SAMPLE_NOT_FOUND} for an unknown number and for
 *       another department's alike; the release time not before the sample's receipt; and the attributes validated
 *       with the form, as typed entry validates them ({@link ResultForms#validate}).
 * </ol>
 *
 * <p><b>The only thing a later step may store is a {@link ValidatedRow}</b> (plan (d); privacy review of S5-U2, B7):
 * it holds only values that passed their field's checks, typed and normalised, and a sample (with its accession number)
 * only when it is one of the department's. Nothing of an invalid cell, of a cell beyond the last column, of a malformed
 * or unknown accession number, or of a refused file passes: {@link #read} gives no candidate at all for a refused
 * file. A {@link CsvRow}'s values never leave this class. No {@code toString()} here prints a value.
 *
 * <p>Nothing here decides who entered a result (deferred item 83, D272): a row carries values, its sample and its
 * problems, never a person.
 */
@Component
class RowValidator {

    static final String ACCESSION_NO = "accession_no";
    static final String RELEASED_AT = "released_at";

    /** A cell in clock-time form: what Excel writes for a titre label it read as a time ({@code 1:08}, {@code 01:08:00}). */
    static final Pattern CLOCK_TIME = Pattern.compile("[0-9]{1,2}:[0-9]{2}(?::[0-9]{2})?");

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private final ResultForms forms;
    private final SampleLookup samples;

    RowValidator(ResultForms forms, SampleLookup samples) {
        this.forms = forms;
        this.samples = samples;
    }

    // ==== phase 2: no database ====

    /**
     * Reads {@code source} and turns each row into a {@link Candidate}. When the reader refuses the file, the rows it
     * had handed out are dropped here and the answer holds the refusal and <b>no</b> candidate.
     *
     * @param now the upload's time: a release time after it is {@link RowCode#IN_THE_FUTURE}
     */
    Candidates read(CsvRowSource source, ImportProfile profile, Instant now, BooleanSupplier deadlinePassed) {
        List<Candidate> candidates = new ArrayList<>();
        CsvRowSource.Result result = source.read(row -> candidates.add(candidate(profile, row, now)), deadlinePassed);
        if (result.refusal().isPresent()) {
            return new Candidates(result.refusal(), List.of());
        }
        return new Candidates(Optional.empty(), candidates);
    }

    /** One row's checks that need no database; see the class description. */
    Candidate candidate(ImportProfile profile, CsvRow row, Instant now) {
        Objects.requireNonNull(now, "now");
        List<RowProblem> problems = new ArrayList<>();
        for (CsvRow.Problem problem : row.problems()) {
            problems.add(new RowProblem(problem.field(), problem.code()));
        }
        Set<String> settled = fieldsOf(problems);
        Map<String, Object> values = row.values();
        String accessionNo = null;
        Instant releasedAt = null;
        ObjectNode attributes = NODES.objectNode();
        for (Column column : profile.columns()) {
            String field = column.field();
            Object value = values.get(field);
            if (settled.contains(field)) {
                continue;
            }
            if (column.type() == ColumnType.ACCESSION_NO) {
                if (value == null) {
                    problems.add(new RowProblem(field, RowCode.REQUIRED));
                } else if (value instanceof String text && AccessionNumbers.isWellFormed(text)) {
                    accessionNo = text;
                } else {
                    problems.add(new RowProblem(field, RowCode.PATTERN));
                }
                continue;
            }
            if (field.equals(RELEASED_AT) && column.type() == ColumnType.DATE_TIME) {
                if (value == null) {
                    problems.add(new RowProblem(field, RowCode.REQUIRED));
                } else if (((Instant) value).isAfter(now)) {
                    problems.add(new RowProblem(field, RowCode.IN_THE_FUTURE));
                } else {
                    releasedAt = (Instant) value;
                }
                continue;
            }
            if (value == null) {
                continue; // a missing value: the form says whether it is required (validate)
            }
            Typed typed = typed(column, value);
            if (typed.problem() != null) {
                problems.add(new RowProblem(field, typed.problem()));
            } else {
                attributes.set(field, typed.node());
            }
        }
        return new Candidate(row.rowNo(), accessionNo, attributes, releasedAt, problems);
    }

    /** The JSON value of one typed cell, as typed entry would send it, or the problem of an enum cell. */
    private static Typed typed(Column column, Object value) {
        return switch (column.type()) {
            case ENUM -> enumValue(column, (String) value);
            case NUMBER, INTEGER -> new Typed(number(column, (BigDecimal) value), null);
            case CODE -> new Typed(NODES.stringNode((String) value), null);
            case BOOLEAN -> new Typed(NODES.booleanNode((Boolean) value), null);
            case DATE -> new Typed(NODES.stringNode(((LocalDate) value).toString()), null);
            case DATE_TIME -> new Typed(NODES.stringNode(((Instant) value).toString()), null);
            case ACCESSION_NO -> throw new IllegalStateException("the accession number is not an attribute");
        };
    }

    /** An integral JSON number for a whole value of an integer field; the decimal as written otherwise. */
    private static JsonNode number(Column column, BigDecimal value) {
        if (column.integer() && value.signum() == 0) {
            return NODES.numberNode(BigInteger.ZERO);
        }
        if (column.integer() && value.stripTrailingZeros().scale() <= 0) {
            return NODES.numberNode(value.toBigIntegerExact());
        }
        return NODES.numberNode(value);
    }

    /** An enum cell: its code by the code or the label (case and spaces normalised). */
    private static Typed enumValue(Column column, String cell) {
        String wanted = normalised(cell);
        for (String code : column.enumCodes()) {
            String label = column.enumLabels().getOrDefault(code, code);
            if (normalised(code).equals(wanted) || normalised(label).equals(wanted)) {
                JsonNode node = column.integer() ? NODES.numberNode(new BigInteger(code)) : NODES.stringNode(code);
                return new Typed(node, null);
            }
        }
        // Only an enum of integer codes (the titre) is what Excel turns into a time; CHANGED_TO_A_TIME's sentence names
        // the titre column, so a clock time in any other enum is just a value not allowed (code review of S5-U3, 7a).
        if (column.integer() && CLOCK_TIME.matcher(cell).matches()) {
            return new Typed(null, RowCode.CHANGED_TO_A_TIME);
        }
        return new Typed(null, RowCode.NOT_AN_ALLOWED_VALUE);
    }

    private static String normalised(String text) {
        return SPACES.matcher(text.strip()).replaceAll(" ").toUpperCase(Locale.ROOT);
    }

    private record Typed(JsonNode node, RowCode problem) {

        @Override
        public String toString() {
            return problem == null ? "Typed[ok]" : "Typed[" + problem + "]";
        }
    }

    // ==== phase 3: in the caller's transaction ====

    /**
     * The checks that need the database, for the whole file; inside the caller's transaction (after its bounds are set,
     * plan 5c (c) phase 3). One sample lookup for every row, then each row's release time against its sample's receipt
     * and its attributes against {@code form}.
     *
     * @param form the test's form version the profile was made from
     * @return one validated row per candidate, in order
     */
    List<ValidatedRow> validate(ImportProfile profile, ResultForm form, List<Candidate> candidates) {
        if (!form.testDefinitionId().equals(profile.testDefinitionId()) || form.version() != profile.formVersion()) {
            throw new IllegalArgumentException("the form is not the profile's");
        }
        Set<String> numbers = new LinkedHashSet<>();
        for (Candidate candidate : candidates) {
            if (candidate.accessionNo() != null) {
                numbers.add(candidate.accessionNo());
            }
        }
        Map<String, SampleRef> found = samples.findAllInDepartment(profile.departmentId(), numbers);
        List<ValidatedRow> rows = new ArrayList<>(candidates.size());
        for (Candidate candidate : candidates) {
            rows.add(validated(form, candidate, found));
        }
        return rows;
    }

    private ValidatedRow validated(ResultForm form, Candidate candidate, Map<String, SampleRef> found) {
        List<RowProblem> problems = new ArrayList<>(candidate.problems());
        SampleRef sample = null;
        if (candidate.accessionNo() != null) {
            sample = found.get(candidate.accessionNo());
            if (sample == null) {
                problems.add(new RowProblem(ACCESSION_NO, RowCode.SAMPLE_NOT_FOUND));
            }
        }
        Instant releasedAt = candidate.releasedAt();
        if (releasedAt != null && sample != null && releasedAt.isBefore(sample.receivedAt())) {
            problems.add(new RowProblem(RELEASED_AT, RowCode.BEFORE_RECEIPT));
            releasedAt = null;
        }
        ObjectNode attributes = candidate.attributes();
        Set<String> settled = fieldsOf(problems);
        Set<String> invalid = new HashSet<>();
        boolean wholeObject = false;
        for (AttributeError error : forms.validate(form, attributes)) {
            String field = fieldOf(error.pointer());
            if (field != null && settled.contains(field)) {
                // The cell already has its problem (a reader's, an enum's or the sample's): not reported twice, but
                // still taken out of the attributes, so that nothing the form refuses can stay (code review of S5-U3,
                // 7b; the planted fault P1 showed a leaked key surviving this skip).
                invalid.add(field);
                continue;
            }
            RowProblem problem = new RowProblem(field, RowCode.ofKeyword(error.keyword()));
            if (!problems.contains(problem)) {
                problems.add(problem);
            }
            if (field == null) {
                wholeObject = true;
            } else {
                invalid.add(field);
            }
        }
        if (wholeObject) {
            attributes.removeAll();
        } else {
            invalid.forEach(attributes::remove);
        }
        return new ValidatedRow(candidate.rowNo(), sample, attributes, releasedAt, problems);
    }

    /** The field a pointer names (its first segment), or null for the attributes object itself. */
    private static String fieldOf(String pointer) {
        if (pointer == null || pointer.length() < 2 || pointer.charAt(0) != '/') {
            return null;
        }
        int end = pointer.indexOf('/', 1);
        return end < 0 ? pointer.substring(1) : pointer.substring(1, end);
    }

    private static Set<String> fieldsOf(List<RowProblem> problems) {
        Set<String> fields = new HashSet<>();
        for (RowProblem problem : problems) {
            if (problem.field() != null) {
                fields.add(problem.field());
            }
        }
        return fields;
    }

    // ==== the types ====

    /**
     * One problem of a row: the profile field it concerns ({@code null} for {@link ReadCode#EXTRA_CELL}, or a problem
     * of the whole form) and its code; never the value.
     */
    record RowProblem(String field, ProblemCode code) {

        RowProblem {
            Objects.requireNonNull(code, "code");
        }

        @Override
        public String toString() {
            return field + ": " + code.code();
        }
    }

    /**
     * What phase 2 gives: the reader's refusal of the whole file, or the candidates. When refused, there is no
     * candidate (the rows handed out before the refusal are dropped).
     */
    record Candidates(Optional<ReadCode> refusal, List<Candidate> rows) {

        Candidates {
            rows = List.copyOf(rows);
            if (refusal.isPresent() && !rows.isEmpty()) {
                throw new IllegalArgumentException("a refused file has no rows");
            }
        }

        @Override
        public String toString() {
            return "Candidates[refusal=" + refusal + ", rows=" + rows.size() + "]";
        }
    }

    /**
     * A row after phase 2: its number, its accession number when well formed (not yet looked up), its attributes (each
     * the typed value of a cell that passed its checks so far), its release time when present and not in the future,
     * and its problems so far.
     */
    record Candidate(
            int rowNo, String accessionNo, ObjectNode attributes, Instant releasedAt, List<RowProblem> problems) {

        Candidate {
            attributes = attributes.deepCopy();
            problems = List.copyOf(problems);
        }

        /** A copy: the candidate itself never changes. */
        @Override
        public ObjectNode attributes() {
            return attributes.deepCopy();
        }

        @Override
        public String toString() {
            return "Candidate[rowNo=" + rowNo + ", fields=" + names(attributes) + ", problems=" + problems + "]";
        }
    }

    /**
     * A validated row: the only thing a later step may store (plan (d)). {@link #sample()} is set only for a sample of
     * the department, and with it the accession number; the attributes hold only values that passed every check, the
     * form's included; the release time only when present, not in the future and not before the receipt.
     */
    record ValidatedRow(
            int rowNo, SampleRef sample, ObjectNode attributes, Instant releasedAt, List<RowProblem> problems) {

        ValidatedRow {
            attributes = attributes.deepCopy();
            problems = List.copyOf(problems);
        }

        /** A copy: the row itself never changes. */
        @Override
        public ObjectNode attributes() {
            return attributes.deepCopy();
        }

        /** True when the row has no problem. */
        boolean valid() {
            return problems.isEmpty();
        }

        /** The sample's id when it is one of the department's; else null. */
        java.util.UUID sampleId() {
            return sample == null ? null : sample.id();
        }

        /** The accession number only when it named a sample of the department; else null (plan (d)). */
        String accessionNo() {
            return sample == null ? null : sample.accessionNo();
        }

        /**
         * The row's {@code import_row.values}: its attributes and, when valid, {@code released_at} as an ISO-8601
         * instant. Nothing else.
         */
        ObjectNode storedValues() {
            ObjectNode values = attributes.deepCopy();
            if (releasedAt != null) {
                values.put(RELEASED_AT, releasedAt.toString());
            }
            return values;
        }

        @Override
        public String toString() {
            return "ValidatedRow[rowNo=" + rowNo + ", sampleFound=" + (sample != null) + ", fields=" + names(attributes)
                    + ", problems=" + problems + "]";
        }
    }

    private static List<String> names(ObjectNode node) {
        List<String> names = new ArrayList<>();
        node.propertyNames().forEach(names::add);
        return names;
    }
}

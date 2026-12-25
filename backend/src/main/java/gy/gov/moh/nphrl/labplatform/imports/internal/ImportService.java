package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.config.ImportProfiles;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.ImportProfile;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportRowJdbc.RowClass;
import gy.gov.moh.nphrl.labplatform.imports.internal.ImportRowJdbc.StagedRow;
import gy.gov.moh.nphrl.labplatform.imports.internal.RowValidator.Candidates;
import gy.gov.moh.nphrl.labplatform.imports.internal.RowValidator.RowProblem;
import gy.gov.moh.nphrl.labplatform.imports.internal.RowValidator.ValidatedRow;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults;
import gy.gov.moh.nphrl.labplatform.results.ImportedResults.Classified;
import gy.gov.moh.nphrl.labplatform.shared.CanonicalJson;
import gy.gov.moh.nphrl.labplatform.shared.Problems;
import gy.gov.moh.nphrl.labplatform.shared.SyntheticProfiles;
import gy.gov.moh.nphrl.labplatform.shared.UuidV7;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * The upload and staging of one CSV file (main-application plan 5c (c), (d), (e), (o); step S5.10, with Erratum 1's
 * E2 and E13, Erratum 2's E61, E65 and E69, and Erratum 4's E102 and E114). One request, in three phases:
 *
 * <ol>
 *   <li><b>Checks before reading</b> (memory only, no database: {@link ImportProfiles} is a start-time snapshot), in
 *       E93's order with D326's answers (S5.10g): the department's id ({@link ImportProfiles#departmentIdOf}) and
 *       whether the caller's context knows it (else the unknown department's 404); the caller's {@code IMPORT_LOAD}
 *       and {@code RESULT_READ} there (403, before any import SQL is called, E61, E102 New (3)); the test offered
 *       there (a retired test 409 {@code TEST_RETIRED}; any other test with no profile 404
 *       {@code import-not-offered}); the declared length present (411) and within the limit (413).
 *   <li><b>Receive</b> the whole body into one bounded buffer (at most the body limit; a longer body is refused at the
 *       limit with 413), then <b>parse</b> it from that buffer ({@link CsvRowSource} and {@link RowValidator}'s first
 *       part): no transaction, no database. A failed read is left to propagate (E3: Tomcat answers it).
 *   <li><b>Validate, classify and write</b> in one transaction: the file's samples in one lookup and the form's
 *       validation ({@link RowValidator#validate}), the classification of every row whose sample was found, valid or
 *       invalid, in one read ({@link ImportedResults#classify}; E102 New (3), E114), the department's staging lock, the
 *       next load number, and the load in {@code STAGED} or {@code NOTHING_TO_LOAD} with its rows.
 * </ol>
 *
 * <p><b>What is stored</b> ((d), E65): only {@link ValidatedRow}s, never a {@link CsvRow}: a row's valid typed values,
 * its {@code {field, code}} problems, and a sample (with its accession number) only when it is one of the department's.
 * Nothing of a cell, a header, the file's name or its hash reaches a log line, an exception or an answer; this class
 * logs nothing. {@code is_synthetic} is the application's one synthetic-profiles rule ({@link SyntheticProfiles#allow},
 * E69: called, never copied).
 */
@Service
class ImportService {

    /** The Guyana day of a receipt: a rollup key's day, as (d)'s {@code period_from} and {@code period_to}. */
    static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    /** (g): the sentence of a load with no {@code NEW} row. */
    static final String NOTHING_TO_LOAD_SENTENCE = "Nothing new to load.";

    /** The body limit of (c)'s table (its default, 5 MiB), until S5.10j makes it a setting. */
    static final int BODY_LIMIT_BYTES = 5 * 1024 * 1024;

    static final String DEPARTMENT_MISSING = "Name the department.";
    static final String TEST_MISSING = "Name the test.";

    /**
     * The unknown department's answer (E93 (i)): the detail every other department-code endpoint gives an unknown code
     * ({@code Problems.notFound}, as the exports and the metric API answer it).
     */
    static final String DEPARTMENT_NOT_FOUND = "Department not found.";

    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private static final int READ_CHUNK = 64 * 1024;

    private final ImportProfiles profiles;
    private final ResultForms forms;
    private final RowValidator validator;
    private final ImportedResults results;
    private final ImportBatchJdbc batches;
    private final ImportRowJdbc rows;
    private final ImportTransactionSql transactionSql;
    private final TransactionTemplate transactions;
    private final Environment environment;
    private final Clock clock = Clock.systemUTC();

    ImportService(
            ImportProfiles profiles,
            ResultForms forms,
            RowValidator validator,
            ImportedResults results,
            ImportBatchJdbc batches,
            ImportRowJdbc rows,
            ImportTransactionSql transactionSql,
            PlatformTransactionManager transactionManager,
            Environment environment) {
        this.profiles = profiles;
        this.forms = forms;
        this.validator = validator;
        this.results = results;
        this.batches = batches;
        this.rows = rows;
        this.transactionSql = transactionSql;
        this.transactions = new TransactionTemplate(transactionManager);
        this.environment = environment;
    }

    /**
     * Uploads and stages one file; see the class description.
     *
     * @param contentLength the body's length as the request declares it ({@code getContentLengthLong()}); -1 when none
     *     is declared (a chunked body)
     * @param body the request's body, read only after the checks of phase 1
     * @throws IOException a failed read of the body, unchanged (Tomcat answers it)
     */
    ImportUploadResponse upload(String departmentCode, String testCode, long contentLength, InputStream body)
            throws IOException {
        Instant started = clock.instant();
        Admitted admitted = admit(departmentCode, testCode, contentLength);
        byte[] bytes = receive(body);
        // (c) phase 2. The parse deadline is S5.10c's; until then the reader is never told that time has run out.
        Candidates candidates = validator.read(
                new CsvRowSource(bytes, admitted.profile(), CsvRowSource.Limits.DEFAULTS),
                admitted.profile(),
                started,
                () -> false);
        if (candidates.refusal().isPresent()) {
            // S5.10's interim answer; S5.10a records the refusal as a REFUSED load (E90).
            throw ImportProblems.fileRefused(candidates.refusal().get());
        }
        return transactions.execute(status -> stage(admitted, candidates, bytes));
    }

    // ==== phase 1: the checks before reading (memory only) ====

    /** The caller and the profile, once every check before reading has passed. */
    private record Admitted(UUID userId, ImportProfile profile) {}

    private Admitted admit(String departmentCode, String testCode, long contentLength) {
        if (departmentCode == null || departmentCode.isBlank()) {
            throw Problems.invalid("department", DEPARTMENT_MISSING);
        }
        if (testCode == null || testCode.isBlank()) {
            throw Problems.invalid("test", TEST_MISSING);
        }
        AccessContext access = AccessContextHolder.require();
        // E93 New (1), D326: (1) the department's id from memory; (2) a code with no id, or a department the caller's
        // context does not know (a sealed department it is outside among them, once unit M3-U3 is merged), is the
        // unknown department's 404; (3) the import permissions there, else 403; (4) the test offered there.
        UUID departmentId = profiles.departmentIdOf(departmentCode)
                .filter(access::knowsDepartment)
                .orElseThrow(() -> Problems.notFound(DEPARTMENT_NOT_FOUND));
        // E61, E102 New (3): the import permission in the department before anything else of this module is asked;
        // (o) step 1 adds RESULT_READ, since the staged rows are a view the uploader may open (R8).
        access.requireDepartment(departmentId, Permission.IMPORT_LOAD);
        access.requireDepartment(departmentId, Permission.RESULT_READ);
        ImportProfiles.Lookup lookup = profiles.find(departmentCode, testCode);
        ImportProfile profile = switch (lookup.availability()) {
            case TEST_RETIRED -> throw ImportProblems.testRetired();
            case NOT_OFFERED -> throw ImportProblems.notOffered();
            case OFFERED -> lookup.profile().orElseThrow();
        };
        // E20 New (1), E102 New (16), E13: the length, before the first read (-1: none declared, as a chunked body).
        if (contentLength < 0) {
            throw ImportProblems.lengthRequired();
        }
        if (contentLength > BODY_LIMIT_BYTES) {
            throw ImportProblems.fileTooLarge();
        }
        UUID userId = access.userId().orElseThrow(() -> new IllegalStateException("An upload runs in a user scope."));
        return new Admitted(userId, profile);
    }

    // ==== phase 1: receive ====

    /**
     * The whole body, into one buffer of at most the body limit: a body longer than the limit is refused (413) as soon
     * as its first byte past the limit is read, so no more than the limit plus one read is ever held. A failed read (a
     * stall, a cut-off body, a reset) propagates unchanged and Tomcat answers it (E3).
     */
    private static byte[] receive(InputStream body) throws IOException {
        byte[] buffer = new byte[Math.min(READ_CHUNK, BODY_LIMIT_BYTES + 1)];
        int filled = 0;
        while (true) {
            if (filled == buffer.length) {
                if (buffer.length > BODY_LIMIT_BYTES) {
                    throw ImportProblems.fileTooLarge();
                }
                buffer = Arrays.copyOf(buffer, Math.min(buffer.length * 2, BODY_LIMIT_BYTES + 1));
            }
            int read = body.read(buffer, filled, buffer.length - filled);
            if (read < 0) {
                break;
            }
            filled += read;
        }
        if (filled > BODY_LIMIT_BYTES) {
            throw ImportProblems.fileTooLarge();
        }
        return Arrays.copyOf(buffer, filled);
    }

    // ==== phase 3: validate, classify and write, in one transaction ====

    private ImportUploadResponse stage(Admitted admitted, Candidates candidates, byte[] bytes) {
        ImportProfile profile = admitted.profile();
        UUID departmentId = profile.departmentId();
        ResultForm form = forms.currentForm(departmentId, profile.testCode())
                .orElseThrow(() -> new IllegalStateException("A profile's test has no form."));
        List<ValidatedRow> validated = validator.validate(profile, form, candidates.rows());
        Map<Integer, Classified> classified = classify(departmentId, profile.testCode(), validated);

        transactionSql.takeStagingLock(departmentId);
        int batchNo = batches.nextBatchNo(departmentId);
        Stored stored = stored(validated, classified);
        UUID batchId = UuidV7.next();
        Instant createdAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        BatchStatus status = stored.newRows() > 0 ? BatchStatus.STAGED : BatchStatus.NOTHING_TO_LOAD;
        batches.insert(new ImportBatchJdbc.NewBatch(
                batchId,
                departmentId,
                batchNo,
                profile.testCode(),
                profile.version(),
                status,
                null,
                sha256(bytes),
                bytes.length,
                stored.newRows(),
                stored.sameRows(),
                stored.differentRows(),
                stored.invalidRows(),
                stored.periodFrom(),
                stored.periodTo(),
                admitted.userId(),
                createdAt,
                SyntheticProfiles.allow(environment)));
        rows.insert(departmentId, batchId, stored.rows());
        return new ImportUploadResponse(
                batchId,
                batchNo,
                profile.departmentCode(),
                profile.testCode(),
                profile.version(),
                status.name(),
                null,
                status == BatchStatus.NOTHING_TO_LOAD ? NOTHING_TO_LOAD_SENTENCE : null,
                stored.newRows(),
                stored.sameRows(),
                stored.differentRows(),
                stored.invalidRows(),
                stored.periodFrom(),
                stored.periodTo(),
                1,
                0,
                createdAt);
    }

    /**
     * Every row whose sample was found in the department, valid or not, classified in one read (S5.8; E102 New (3),
     * E114): so a duplicate is found even when the other row is invalid ((e): "every row with it"). A row whose sample
     * was not found is not passed ({@link ImportedResults.Row} names a sample). By row number.
     */
    private Map<Integer, Classified> classify(UUID departmentId, String testCode, List<ValidatedRow> validated) {
        List<ImportedResults.Row> named = new ArrayList<>();
        for (ValidatedRow row : validated) {
            if (row.sample() != null) {
                named.add(new ImportedResults.Row(row.rowNo(), row.sampleId(), row.attributes(), row.releasedAt()));
            }
        }
        Map<Integer, Classified> byRow = new HashMap<>();
        if (!named.isEmpty()) {
            for (Classified one : results.classify(departmentId, testCode, named)) {
                byRow.put(one.rowNo(), one);
            }
        }
        return byRow;
    }

    /** The rows in the stored form of (d), with the counts and the period. */
    private record Stored(
            List<StagedRow> rows,
            int newRows,
            int sameRows,
            int differentRows,
            int invalidRows,
            LocalDate periodFrom,
            LocalDate periodTo) {}

    private static Stored stored(List<ValidatedRow> validated, Map<Integer, Classified> classified) {
        List<StagedRow> staged = new ArrayList<>(validated.size());
        int newRows = 0;
        int sameRows = 0;
        int differentRows = 0;
        int invalidRows = 0;
        LocalDate from = null;
        LocalDate to = null;
        for (ValidatedRow row : validated) {
            Classified one = classified.get(row.rowNo());
            List<RowProblem> problems = new ArrayList<>(row.problems());
            if (one != null && one.rowClass() == ImportedResults.RowClass.DUPLICATE_IN_FILE) {
                problems.add(new RowProblem(RowValidator.ACCESSION_NO, RowCode.DUPLICATE_IN_FILE));
            }
            RowClass rowClass;
            UUID matched = null;
            Integer matchedVersion = null;
            List<String> differentFields = List.of();
            if (!problems.isEmpty()) {
                rowClass = RowClass.INVALID;
                invalidRows++;
            } else {
                Objects.requireNonNull(one, "a valid row named a sample and was classified");
                switch (one.rowClass()) {
                    case NEW -> {
                        rowClass = RowClass.NEW;
                        newRows++;
                    }
                    case SAME -> {
                        rowClass = RowClass.SAME;
                        sameRows++;
                    }
                    case DIFFERENT -> {
                        rowClass = RowClass.DIFFERENT;
                        differentRows++;
                        differentFields = one.differentFields();
                    }
                    default -> throw new IllegalStateException("a duplicate has its problem");
                }
                if (one.matchedResultId() != null) {
                    matched = one.matchedResultId();
                    matchedVersion = Math.toIntExact(one.matchedResultVersion());
                }
            }
            if (row.sample() != null) {
                LocalDate day = row.sample().receivedAt().atZone(GUYANA).toLocalDate();
                from = from == null || day.isBefore(from) ? day : from;
                to = to == null || day.isAfter(to) ? day : to;
            }
            staged.add(new StagedRow(
                    row.rowNo(),
                    row.sampleId(),
                    row.accessionNo(),
                    CanonicalJson.write(row.storedValues()),
                    rowClass,
                    problemsJson(problems),
                    differentFields,
                    matched,
                    matchedVersion));
        }
        return new Stored(staged, newRows, sameRows, differentRows, invalidRows, from, to);
    }

    /** {@code [{"field": …, "code": …}]}: a profile field name (or null) and a fixed code; never a value. */
    private static String problemsJson(List<RowProblem> problems) {
        ArrayNode array = NODES.arrayNode();
        for (RowProblem problem : problems) {
            ObjectNode entry = array.addObject();
            if (problem.field() == null) {
                entry.putNull("field");
            } else {
                entry.put("field", problem.field());
            }
            entry.put("code", problem.code().code());
        }
        return CanonicalJson.write(array);
    }

    /** The file's SHA-256 in lower-case hex: stored for {@code SAME_FILE}, never answered or logged (E64). */
    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is not available", missing);
        }
    }
}

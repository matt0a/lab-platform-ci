package gy.gov.moh.nphrl.labplatform.imports.internal;

import gy.gov.moh.nphrl.labplatform.config.ImportProfiles;
import gy.gov.moh.nphrl.labplatform.config.ImportProfiles.ImportProfile;
import gy.gov.moh.nphrl.labplatform.config.ResultForms;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import gy.gov.moh.nphrl.labplatform.identity.AccessContext;
import gy.gov.moh.nphrl.labplatform.identity.AccessContextHolder;
import gy.gov.moh.nphrl.labplatform.identity.Permission;
import gy.gov.moh.nphrl.labplatform.identity.RequestAdmission;
import gy.gov.moh.nphrl.labplatform.imports.ImportBatchStaged;
import gy.gov.moh.nphrl.labplatform.imports.ImportStageOutcome;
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
import java.time.Duration;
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
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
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
 *       and {@code RESULT_READ} there (403, before any import SQL is called, E61, E102 New (3)); the gate for real
 *       data ({@link ImportGate}: 403 {@code imports-not-open} outside the synthetic profiles unless opened, S5.10a);
 *       the test offered there (a retired test 409 {@code TEST_RETIRED}; any other test with no profile 404
 *       {@code import-not-offered}); the declared length present (411) and within the limit (413).
 *   <li><b>Receive</b> the whole body into one bounded buffer (at most the body limit; a longer body is refused at the
 *       limit with 413) by the receive deadline {@code R = T0 + receive-deadline}, checked after every read (408
 *       {@code upload-too-slow}; S5.10b), then <b>parse</b> it from that buffer ({@link CsvRowSource} and {@link RowValidator}'s first
 *       part): no transaction, no database. A failed read is left to propagate (E3: Tomcat answers it).
 *   <li><b>Validate, classify and write</b> in one transaction: the file's samples in one lookup and the form's
 *       validation ({@link RowValidator#validate}), the classification of every row whose sample was found, valid or
 *       invalid, in one read ({@link ImportedResults#classify}; E102 New (3), E114), the department's staging lock, the
 *       next load number, then {@code SAME_FILE} under the lock (a {@code REFUSED} load, S5.10a) or the load in
 *       {@code STAGED} or {@code NOTHING_TO_LOAD} with its rows; either way its {@link ImportBatchStaged} (S5.10h),
 *       whose audit row commits with the load or not at all. A file the reader refused skips the validation: its
 *       transaction takes the lock and the number and records a {@code REFUSED} load with no rows (S5.10a, E90: every
 *       refusal is answered 201 with the load).
 * </ol>
 *
 * <p><b>What is stored</b> ((d), E65): only {@link ValidatedRow}s, never a {@link CsvRow}: a row's valid typed values,
 * its {@code {field, code}} problems, and a sample (with its accession number) only when it is one of the department's.
 * Nothing of a cell, a header, the file's name or its hash reaches a log line, an exception or an answer; this class
 * logs nothing. {@code is_synthetic} is the application's one synthetic-profiles rule
 * ({@link SyntheticProfiles#provenance}, E69: called, never copied).
 */
@Service
class ImportService {

    /** The Guyana day of a receipt: a rollup key's day, as (d)'s {@code period_from} and {@code period_to}. */
    static final ZoneId GUYANA = ZoneId.of("America/Guyana");

    /** (g): the sentence of a load with no {@code NEW} row. */
    static final String NOTHING_TO_LOAD_SENTENCE = "Nothing new to load.";

    /** (c) phase 3: less time than this left before {@code D} when the transaction starts rolls it back at once. */
    static final Duration LEAST_LEFT_AT_THE_START = Duration.ofSeconds(2);

    static final String DEPARTMENT_MISSING = "Name the department.";
    static final String TEST_MISSING = "Name the test.";

    /**
     * The unknown department's answer (E93 (i)): the detail every other department-code endpoint gives an unknown code
     * ({@code Problems.notFound}, as the exports and the metric API answer it).
     */
    static final String DEPARTMENT_NOT_FOUND = "Department not found.";

    /**
     * (e), S5.10a: the refusal of a file whose SHA-256 equals that of a load of the same department and test in
     * {@code STAGED}, {@code ACCEPTING} or {@code ACCEPTED}.
     */
    static final String SAME_FILE = "SAME_FILE";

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
    private final ApplicationEventPublisher events;
    private final ImportGate gate;
    private final ImportsProperties properties;
    private final UploadSlots slots;
    private final UploadCounts counts;
    private final List<UploadHooks> hooks;
    private final RequestAdmission admission;

    /** The wall clock: only for the times the upload records ({@code created_at}, the "in the future" check). */
    private final Clock clock = Clock.systemUTC();

    /** The monotonic source every deadline is read against ({@link Deadline}; code review round 1, finding 1). */
    private final java.util.function.LongSupplier nanos = Deadline.SYSTEM;

    ImportService(
            ImportProfiles profiles,
            ResultForms forms,
            RowValidator validator,
            ImportedResults results,
            ImportBatchJdbc batches,
            ImportRowJdbc rows,
            ImportTransactionSql transactionSql,
            PlatformTransactionManager transactionManager,
            Environment environment,
            ApplicationEventPublisher events,
            ImportGate gate,
            ImportsProperties properties,
            UploadSlots slots,
            UploadCounts counts,
            List<UploadHooks> hooks,
            RequestAdmission admission) {
        this.profiles = profiles;
        this.forms = forms;
        this.validator = validator;
        this.results = results;
        this.batches = batches;
        this.rows = rows;
        this.transactionSql = transactionSql;
        this.transactions = new TransactionTemplate(transactionManager);
        this.environment = environment;
        this.events = events;
        this.gate = gate;
        this.properties = properties;
        this.slots = slots;
        this.counts = counts;
        this.hooks = List.copyOf(hooks);
        this.admission = admission;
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
        // T0 ((c), S5.10p, Erratum 6's E177): the request's admission by its session cookie, converted once, here, into
        // the monotonic clock's units; for a bearer token's request (compatibility C1, until M3.28), which has no
        // admission instant, this first line. The time since the admission is measured on the session's clock, a wall
        // clock: a step of it since the admission moves T0 by at most that step. A step back gives at the least zero
        // (T0 is this line); a large step forward makes the deadlines passed, so the upload ends before it writes.
        long t0 = nanos.getAsLong()
                - admission.sinceAdmission().map(Duration::toNanos).orElse(0L);
        Instant started = clock.instant();
        // (c), S5.10c: the request deadline D. Everything up to the start of the commit ends by it.
        Deadline deadline = Deadline.after(t0, properties.requestDeadline(), nanos);
        Admitted admitted = admit(departmentCode, testCode, contentLength);
        // (c)'s limits table, (o) steps 1 and 2, S5.10i: the slot is taken after every check before reading, the
        // length's last, and after the hourly question below; it is never waited for, and is given back in the finally
        // whatever ends the request. S5.10q: one slot for each person, the access context's user; a second upload of
        // theirs meanwhile is answered as a full set is.
        UUID person = admitted.userId();
        // The hourly question (register item 166): a person at the limit is answered before any slot is taken, so their
        // repeated tries never keep a slot from anyone else. A read only: nothing is counted here, and an answer gone
        // stale by the time the slot is taken is caught by the count below. Not asked of a person who holds a slot:
        // their second upload is busy (S5.10q), and tryTake refuses it without taking one.
        if (!slots.holds(person) && counts.atLimit(person)) {
            throw ImportProblems.limitReached();
        }
        if (!slots.tryTake(person)) {
            throw ImportProblems.busy();
        }
        try {
            // S5.10t (Erratum 8, E218): every upload that took a slot and is under the limit counts, whatever it ends
            // in. One whose answer to the question before the slot had gone stale gives the slot back at once (the
            // finally) and is answered before the first read. The count's check and addition are one step per person,
            // so the limit holds whatever that question answered.
            if (!counts.tryCount(person)) {
                throw ImportProblems.limitReached();
            }
            byte[] bytes = receive(body, Deadline.after(t0, properties.receiveDeadline(), nanos));
            hooks.forEach(UploadHooks::beforeParse);
            // (c) phase 2, S5.10c (E60, E83): the reader asks D - write-allowance before each data row and after every
            // 1,000th record it measures.
            Deadline parseBy = deadline.minus(properties.writeAllowance());
            Candidates candidates = validator.read(
                    new CsvRowSource(bytes, admitted.profile(), properties.readerLimits()),
                    admitted.profile(),
                    started,
                    () -> {
                        hooks.forEach(UploadHooks::beforeDeadlineAsked);
                        return parseBy.passed();
                    });
            // (c) phase 3 starts only if at least write-allowance remains before D. A file too slow to read is answered
            // 503 with its code before any transaction, so nothing is written, not even a REFUSED load (E91).
            if (candidates
                            .refusal()
                            .filter(code -> code == ReadCode.FILE_TOO_SLOW_TO_READ)
                            .isPresent()
                    || parseBy.passed()) {
                throw ImportProblems.tooSlowToRead();
            }
            return write(admitted, candidates, bytes, deadline);
        } finally {
            slots.giveBack(person);
        }
    }

    // ==== phase 3's bounds that need no database timer (S5.10c) ====

    /**
     * Phase 3 in one transaction ((c), E104): for a file the reader refused, the refusal transaction, which is phase 3's
     * transaction for it (E147); otherwise the staging one. Its first work is {@link #bound}. The pool's own wait for a
     * connection failing is 503 {@code import-database-busy}, nothing written. Phase 3 sets no database timer until
     * S5.10k (unit S5-U4f): a statement blocked in the database is not ended by {@code D} before then (E107).
     */
    private ImportUploadResponse write(Admitted admitted, Candidates candidates, byte[] bytes, Deadline deadline) {
        try {
            return transactions.execute(status -> {
                bound(deadline);
                if (candidates.refusal().isPresent()) {
                    // (o) upload step 4, S5.10a, E90: a refused file is recorded as a REFUSED load with no rows (none
                    // of the rows handed out before the refusal is kept, E65 New (3)), and answered 201 like the other
                    // stored outcomes.
                    ReadCode refusal = candidates.refusal().get();
                    return refuse(admitted, refusal.code(), refusal.sentence(), bytes);
                }
                return stage(admitted, candidates, bytes);
            });
        } catch (CannotCreateTransactionException noConnection) {
            throw ImportProblems.databaseBusy();
        }
    }

    /**
     * The first work of phase 3's transaction, before any statement ((c) phase 3): the connection has been acquired by
     * then, so the time left before {@code D} measures that wait; less than 2 s left rolls the transaction back before
     * any statement (503 {@code import-too-slow}). Then the deadline guard, the check of {@code D} before the commit, is
     * registered.
     */
    private void bound(Deadline deadline) {
        if (deadline.left().compareTo(LEAST_LEFT_AT_THE_START) < 0) {
            throw ImportProblems.tooSlow();
        }
        TransactionSynchronizationManager.registerSynchronization(new DeadlineGuard(deadline));
    }

    /**
     * The check before the commit ((c), E10's deadline guard): registered at the transaction's start with the default
     * order, so it runs before S5.10e's commit-started flag, which is registered last, and after the session's commit
     * guard, registered when the transaction begins (Erratum 6, E169). If {@code D} has passed, the commit does not
     * start: 503 {@code import-too-slow}, the transaction rolled back, nothing written, not even the audit row. Its
     * check is in Java and runs no statement.
     */
    private static final class DeadlineGuard implements TransactionSynchronization {

        private final Deadline deadline;

        DeadlineGuard(Deadline deadline) {
            this.deadline = deadline;
        }

        @Override
        public void beforeCommit(boolean readOnly) {
            if (deadline.passed()) {
                throw ImportProblems.tooSlow();
            }
        }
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
        // context does not know (a sealed department it is outside among them), is the unknown department's 404; (3)
        // the import permissions there, else 403; (4) the test offered there.
        UUID departmentId = profiles.departmentIdOf(departmentCode)
                .filter(access::knowsDepartment)
                .orElseThrow(() -> Problems.notFound(DEPARTMENT_NOT_FOUND));
        // E61, E102 New (3): the import permission in the department before anything else of this module is asked;
        // (o) step 1 adds RESULT_READ, since the staged rows are a view the uploader may open (R8).
        access.requireDepartment(departmentId, Permission.IMPORT_LOAD);
        access.requireDepartment(departmentId, Permission.RESULT_READ);
        // (i), (o) step 1, S5.10a: the gate for real data, after the department checks (E102 New (15)), so it tells a
        // caller nothing about a department its context does not know.
        if (!gate.open()) {
            throw ImportProblems.notOpen();
        }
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
        if (contentLength > properties.bodyLimitBytes()) {
            throw ImportProblems.fileTooLarge();
        }
        UUID userId = access.userId().orElseThrow(() -> new IllegalStateException("An upload runs in a user scope."));
        return new Admitted(userId, profile);
    }

    // ==== phase 1: receive ====

    /**
     * The whole body, into one buffer of at most the body limit, by {@code receiveBy} ({@code R}; (c) phase 1, S5.10b): a
     * body longer than the limit is refused (413) as soon as its first byte past the limit is read, so no more than the
     * limit plus one read is ever held. Each read waits at most the connector's upload read timeout for a byte
     * ({@link UploadConnectorCustomizer}); after every read that returns, {@code R} is checked, so a sender that trickles
     * cannot hold the request beyond {@code R} plus one read timeout (408 {@code upload-too-slow}). A failed read (a
     * stall, a cut-off body, a reset) propagates unchanged and Tomcat answers it (E3).
     */
    private byte[] receive(InputStream body, Deadline receiveBy) throws IOException {
        int limit = properties.bodyLimitBytes();
        byte[] buffer = new byte[Math.min(READ_CHUNK, limit + 1)];
        int filled = 0;
        while (true) {
            if (filled == buffer.length) {
                if (buffer.length > limit) {
                    throw ImportProblems.fileTooLarge();
                }
                buffer = Arrays.copyOf(buffer, Math.min(buffer.length * 2, limit + 1));
            }
            int read = body.read(buffer, filled, buffer.length - filled);
            if (receiveBy.passed()) {
                throw ImportProblems.uploadTooSlow();
            }
            if (read < 0) {
                break;
            }
            filled += read;
        }
        if (filled > limit) {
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
        hooks.forEach(UploadHooks::afterStagingLock);
        int batchNo = batches.nextBatchNo(departmentId);
        String sha256 = sha256(bytes);
        // (e), S5.10a: the same file again, read under the department's staging lock, so of two identical uploads at
        // once the second sees the first's committed load and is refused.
        Optional<Integer> earlier = batches.earlierLoadOfTheSameFile(departmentId, profile.testCode(), sha256);
        if (earlier.isPresent()) {
            return recordRefusal(admitted, batchNo, SAME_FILE, sameFileSentence(earlier.get()), sha256, bytes.length);
        }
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
                sha256,
                bytes.length,
                stored.newRows(),
                stored.sameRows(),
                stored.differentRows(),
                stored.invalidRows(),
                stored.periodFrom(),
                stored.periodTo(),
                admitted.userId(),
                createdAt,
                SyntheticProfiles.provenance(environment)));
        rows.insert(departmentId, batchId, stored.rows());
        // (j), S5.10h: in this transaction, so the load and its audit row commit together. Ids, codes and counts only.
        events.publishEvent(new ImportBatchStaged(
                UuidV7.next(),
                createdAt,
                admitted.userId(),
                batchId,
                departmentId,
                profile.testCode(),
                status == BatchStatus.STAGED ? ImportStageOutcome.STAGED : ImportStageOutcome.NOTHING_TO_LOAD,
                null,
                stored.newRows(),
                stored.sameRows(),
                stored.differentRows(),
                stored.invalidRows()));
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

    /** (o) upload step 4 for a file the reader refused: the staging lock, the next number, the {@code REFUSED} load. */
    private ImportUploadResponse refuse(Admitted admitted, String code, String sentence, byte[] bytes) {
        UUID departmentId = admitted.profile().departmentId();
        transactionSql.takeStagingLock(departmentId);
        hooks.forEach(UploadHooks::afterStagingLock);
        int batchNo = batches.nextBatchNo(departmentId);
        return recordRefusal(admitted, batchNo, code, sentence, sha256(bytes), bytes.length);
    }

    /**
     * The refusal transaction's write (S5.10a, E90; the caller holds the staging lock and took {@code batchNo}): a
     * {@code REFUSED} load with its number, its code and no rows, created final, and its {@link ImportBatchStaged}
     * ({@code REFUSED}, the code); answered as a stored load with the code and its sentence.
     */
    private ImportUploadResponse recordRefusal(
            Admitted admitted, int batchNo, String code, String sentence, String sha256, int fileBytes) {
        ImportProfile profile = admitted.profile();
        UUID departmentId = profile.departmentId();
        UUID batchId = UuidV7.next();
        Instant createdAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
        batches.insert(new ImportBatchJdbc.NewBatch(
                batchId,
                departmentId,
                batchNo,
                profile.testCode(),
                profile.version(),
                BatchStatus.REFUSED,
                code,
                sha256,
                fileBytes,
                0,
                0,
                0,
                0,
                null,
                null,
                admitted.userId(),
                createdAt,
                SyntheticProfiles.provenance(environment)));
        // (j), S5.10a: the refusal transaction's publication. Ids, codes and counts only.
        events.publishEvent(new ImportBatchStaged(
                UuidV7.next(),
                createdAt,
                admitted.userId(),
                batchId,
                departmentId,
                profile.testCode(),
                ImportStageOutcome.REFUSED,
                code,
                0,
                0,
                0,
                0));
        return new ImportUploadResponse(
                batchId,
                batchNo,
                profile.departmentCode(),
                profile.testCode(),
                profile.version(),
                BatchStatus.REFUSED.name(),
                code,
                sentence,
                0,
                0,
                0,
                0,
                null,
                null,
                1,
                0,
                createdAt);
    }

    /** (e): the sentence of {@code SAME_FILE}, naming the earlier load by its number only. */
    static String sameFileSentence(int earlierBatchNo) {
        return "This file was already uploaded as Load " + earlierBatchNo
                + ". To load rows that were not loaded, upload a file with only those rows.";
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

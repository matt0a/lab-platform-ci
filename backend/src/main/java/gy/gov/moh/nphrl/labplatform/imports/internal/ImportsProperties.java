package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The settings of the file import (main-application plan 5c (c) and (i); steps S5.10a, S5.10b, S5.10i, S5.10j,
 * S5.10c and S5.10r): the gate, the three deadlines, the upload slots, the four limits of (c)'s table, the request's lock
 * wait and one person's uploads per hour.
 * Each refusal at start is one of the fixed texts below, which name the setting
 * and its limits and never the value.
 *
 * @param openOutsideSyntheticProfiles {@code labplatform.imports.open-outside-synthetic-profiles}: whether loading files
 *     is open outside the synthetic profiles ({@code true} or {@code false}, default {@code false}). Bound as text and
 *     read by {@link ImportGate}, so a value that is neither stops the start with a fixed message that does not repeat it
 *     (the binder's conversion error would). It never makes a load synthetic. It may be set to {@code true} only by a
 *     reviewed change made once every opening condition of plan 5c (i) is met (Erratum 5 to section 5c, E136, the one
 *     full list, as changed by Erratum 6, E179, and Erratum 7, E192): {@code docs/DEFERRED.md} item 54 (a) to (c) with
 *     its second condition, item 139; item 67 (a correction path for saved results, D245); item 149 (the working
 *     copies' purge, or the DPIA's statement); items 166 (a limit on how many files one person uploads and on how many
 *     upload slots one person holds at once, each per instance and in memory; for the count only, or a written accepted
 *     risk) and 167 (a keyed fingerprint, or none usable); item 71 (one failing rollup key); item 176 (a real deployment
 *     tied to the {@code prod} profile); item 95 (c) and (d) (the databases' terse error verbosity, no heap dump on an
 *     unencrypted disk); items 185 (every record typed into the application carries the flag its
 *     installation states, never one set in code, D359), 187 (the decision on the refusals of stage 7's migrations on
 *     real data) and 193 (the fixed texts that say "synthetic" follow the installation's statement, or are true of both
 *     kinds), conditions of any real data; sign-in, audit and privacy finished (D238); and the Director's DPIA decision (D45)
 * @param requestDeadline {@code labplatform.imports.request-deadline}, default {@value #DEFAULT_REQUEST_DEADLINE} ((c)):
 *     the time from the upload's admission (T0) by which everything up to the start of its commit has ended. T0 is the
 *     session's admission, measured on the session's clock and converted once to the monotonic clock (S5.10p; a step of
 *     the session's clock in between moves T0 by at most that step, and a large one ends the upload before it writes);
 *     for a bearer token's request, the handler's first line, until M3.28. More than zero, at most 55 s (S5.10c) and
 *     below {@code labplatform.session.request-budget} ({@link ImportBudgetCheck}, S5.10s)
 * @param receiveDeadline {@code labplatform.imports.receive-deadline}, default {@value #DEFAULT_RECEIVE_DEADLINE} ((c)
 *     phase 1, S5.10b): the time from T0 by which the whole body has been received ({@code R}); a read that returns
 *     after it ends the upload with 408 {@code upload-too-slow}. More than zero and at most {@code request-deadline}
 *     minus {@code write-allowance} minus 5 s, so parsing always has at least 5 s
 * @param writeAllowance {@code labplatform.imports.write-allowance}, default {@value #DEFAULT_WRITE_ALLOWANCE} ((c)
 *     phase 2): the time kept for phase 3 before the request deadline. At least 2 s and less than
 *     {@code request-deadline}
 * @param uploadsAtOnce {@code labplatform.imports.uploads-at-once}, default {@value #DEFAULT_UPLOADS_AT_ONCE} ((c)'s
 *     limits table, S5.10i): uploads received, parsed or written at once on this instance ({@link UploadSlots}), at
 *     most one of them per person (S5.10q); one more is answered 429 {@code import-busy}. From 1 to
 *     {@value #MOST_UPLOADS_AT_ONCE}
 * @param bodyLimitBytes {@code labplatform.imports.body-limit-bytes}, default {@value #DEFAULT_BODY_LIMIT_BYTES} (5 MiB)
 *     ((c)'s limits table, S5.10j): a declared length above it is answered 413 {@code file-too-large} before the first
 *     read, and the buffer stops at it. From 1 to 10,485,760 (the reader's hard bound, {@code Limits.MAX_BODY_BYTES})
 * @param maxRows {@code labplatform.imports.max-rows}, default {@value #DEFAULT_MAX_ROWS}: the data rows the reader
 *     takes ({@code TOO_MANY_ROWS} beyond). From 1 to 20,000
 * @param maxCellChars {@code labplatform.imports.max-cell-chars}, default {@value #DEFAULT_MAX_CELL_CHARS}: one cell,
 *     in UTF-16 code units of the decoded text (D269; {@code CELL_TOO_LONG}). From 1 to 32,767
 * @param maxRecordChars {@code labplatform.imports.max-record-chars}, default {@value #DEFAULT_MAX_RECORD_CHARS}: one
 *     record, counted as (c) counts it (E5; {@code RECORD_TOO_LONG}). From 1 to 1,048,576
 * @param requestLockTimeout {@code labplatform.imports.request-lock-timeout}, default
 *     {@value #DEFAULT_REQUEST_LOCK_TIMEOUT} ((o); Erratum 4, E94): a request's bounded wait for a load's row (the
 *     discard, the accept and the reverse read it, S5.10m, S5.13, S5.14). From 1 ms to 55 s, and below
 *     {@code request-deadline}
 * @param uploadsPerPersonPerHour {@code labplatform.imports.uploads-per-person-per-hour}, default
 *     {@value #DEFAULT_UPLOADS_PER_PERSON_PER_HOUR} (S5.10r, Erratum 6, E176; register item 166): the uploads one person
 *     may make within an hour on this instance ({@link UploadCounts}). The figure rests on nothing measured; it is a
 *     setting so that it can be changed without a release. From 1 to {@value #MOST_UPLOADS_PER_PERSON_PER_HOUR}
 */
@ConfigurationProperties("labplatform.imports")
record ImportsProperties(
        @DefaultValue("false") String openOutsideSyntheticProfiles,

        @DefaultValue(ImportsProperties.DEFAULT_REQUEST_DEADLINE)
        Duration requestDeadline,

        @DefaultValue(ImportsProperties.DEFAULT_RECEIVE_DEADLINE)
        Duration receiveDeadline,

        @DefaultValue(ImportsProperties.DEFAULT_WRITE_ALLOWANCE)
        Duration writeAllowance,

        @DefaultValue(ImportsProperties.DEFAULT_UPLOADS_AT_ONCE)
        int uploadsAtOnce,

        @DefaultValue(ImportsProperties.DEFAULT_BODY_LIMIT_BYTES)
        int bodyLimitBytes,

        @DefaultValue(ImportsProperties.DEFAULT_MAX_ROWS) int maxRows,

        @DefaultValue(ImportsProperties.DEFAULT_MAX_CELL_CHARS)
        int maxCellChars,

        @DefaultValue(ImportsProperties.DEFAULT_MAX_RECORD_CHARS)
        int maxRecordChars,

        @DefaultValue(ImportsProperties.DEFAULT_REQUEST_LOCK_TIMEOUT)
        Duration requestLockTimeout,

        @DefaultValue(ImportsProperties.DEFAULT_UPLOADS_PER_PERSON_PER_HOUR)
        int uploadsPerPersonPerHour) {

    static final String DEFAULT_REQUEST_DEADLINE = "PT50S";
    static final String DEFAULT_RECEIVE_DEADLINE = "PT20S";
    static final String DEFAULT_WRITE_ALLOWANCE = "PT20S";
    static final String DEFAULT_UPLOADS_AT_ONCE = "2";

    /** (c)'s limits table, its defaults (S5.10j, E92): 5 MiB, 10,000 rows, 1,000 characters, 64 KiB of characters. */
    static final String DEFAULT_BODY_LIMIT_BYTES = "5242880";

    static final String DEFAULT_MAX_ROWS = "10000";
    static final String DEFAULT_MAX_CELL_CHARS = "1000";
    static final String DEFAULT_MAX_RECORD_CHARS = "65536";

    /** (o), E94: the request's bounded lock wait. */
    static final String DEFAULT_REQUEST_LOCK_TIMEOUT = "PT5S";

    /** S5.10r, E176: one person's uploads per hour. */
    static final String DEFAULT_UPLOADS_PER_PERSON_PER_HOUR = "30";

    static final int MOST_UPLOADS_PER_PERSON_PER_HOUR = 600;

    static final String INVALID_UPLOADS_PER_PERSON_PER_HOUR =
            "labplatform.imports.uploads-per-person-per-hour must be from 1 to 600.";

    static final Duration SHORTEST_LOCK_TIMEOUT = Duration.ofMillis(1);
    static final Duration LONGEST_LOCK_TIMEOUT = Duration.ofSeconds(55);

    static final String INVALID_BODY_LIMIT = "labplatform.imports.body-limit-bytes must be from 1 to 10485760.";
    static final String INVALID_MAX_ROWS = "labplatform.imports.max-rows must be from 1 to 20000.";
    static final String INVALID_MAX_CELL_CHARS = "labplatform.imports.max-cell-chars must be from 1 to 32767.";
    static final String INVALID_MAX_RECORD_CHARS = "labplatform.imports.max-record-chars must be from 1 to 1048576.";

    static final String INVALID_REQUEST_LOCK_TIMEOUT =
            "labplatform.imports.request-lock-timeout must be from 1 millisecond to 55 seconds.";
    static final String REQUEST_LOCK_TIMEOUT_NOT_BELOW_DEADLINE =
            "labplatform.imports.request-lock-timeout must be below labplatform.imports.request-deadline.";

    /** The hard bound of the upload slots ((c)'s limits table). */
    static final int MOST_UPLOADS_AT_ONCE = 4;

    /** Parsing always has at least this long ((c) phase 1). */
    static final Duration PARSE_AT_LEAST = Duration.ofSeconds(5);

    /** (c), S5.10c: the request deadline stays inside stage M3's 60-second request budget. */
    static final Duration LONGEST_REQUEST_DEADLINE = Duration.ofSeconds(55);

    static final String INVALID_REQUEST_DEADLINE =
            "labplatform.imports.request-deadline must be more than zero and at most 55 seconds.";

    /**
     * Code review round 1, finding 6: the write allowance is at least what phase 3 needs at its start
     * ({@link ImportService#LEAST_LEFT_AT_THE_START}), or every file read near its parse deadline would be refused.
     */
    static final String WRITE_ALLOWANCE_BELOW_PHASE_3 =
            "labplatform.imports.write-allowance must be at least 2 seconds, the time phase 3 needs at its start.";

    static final String INVALID_WRITE_ALLOWANCE = "labplatform.imports.write-allowance must be more than zero and less"
            + " than labplatform.imports.request-deadline.";

    static final String INVALID_RECEIVE_DEADLINE = "labplatform.imports.receive-deadline must be more than zero and at"
            + " most labplatform.imports.request-deadline minus labplatform.imports.write-allowance minus 5 seconds.";

    static final String INVALID_UPLOADS_AT_ONCE = "labplatform.imports.uploads-at-once must be from 1 to 4.";

    ImportsProperties {
        if (requestDeadline == null) {
            requestDeadline = Duration.parse(DEFAULT_REQUEST_DEADLINE);
        }
        if (receiveDeadline == null) {
            receiveDeadline = Duration.parse(DEFAULT_RECEIVE_DEADLINE);
        }
        if (writeAllowance == null) {
            writeAllowance = Duration.parse(DEFAULT_WRITE_ALLOWANCE);
        }
        if (!requestDeadline.isPositive() || requestDeadline.compareTo(LONGEST_REQUEST_DEADLINE) > 0) {
            throw new IllegalArgumentException(INVALID_REQUEST_DEADLINE);
        }
        if (writeAllowance.compareTo(ImportService.LEAST_LEFT_AT_THE_START) < 0) {
            throw new IllegalArgumentException(WRITE_ALLOWANCE_BELOW_PHASE_3);
        }
        if (writeAllowance.compareTo(requestDeadline) >= 0) {
            throw new IllegalArgumentException(INVALID_WRITE_ALLOWANCE);
        }
        Duration latestReceive = requestDeadline.minus(writeAllowance).minus(PARSE_AT_LEAST);
        if (!receiveDeadline.isPositive() || receiveDeadline.compareTo(latestReceive) > 0) {
            throw new IllegalArgumentException(INVALID_RECEIVE_DEADLINE);
        }
        if (uploadsAtOnce < 1 || uploadsAtOnce > MOST_UPLOADS_AT_ONCE) {
            throw new IllegalArgumentException(INVALID_UPLOADS_AT_ONCE);
        }
        if (bodyLimitBytes < 1 || bodyLimitBytes > CsvRowSource.Limits.MAX_BODY_BYTES) {
            throw new IllegalArgumentException(INVALID_BODY_LIMIT);
        }
        if (maxRows < 1 || maxRows > CsvRowSource.Limits.MAX_ROWS) {
            throw new IllegalArgumentException(INVALID_MAX_ROWS);
        }
        if (maxCellChars < 1 || maxCellChars > CsvRowSource.Limits.MAX_CELL_CHARS) {
            throw new IllegalArgumentException(INVALID_MAX_CELL_CHARS);
        }
        if (maxRecordChars < 1 || maxRecordChars > CsvRowSource.Limits.MAX_RECORD_CHARS) {
            throw new IllegalArgumentException(INVALID_MAX_RECORD_CHARS);
        }
        if (requestLockTimeout == null) {
            requestLockTimeout = Duration.parse(DEFAULT_REQUEST_LOCK_TIMEOUT);
        }
        if (requestLockTimeout.compareTo(SHORTEST_LOCK_TIMEOUT) < 0
                || requestLockTimeout.compareTo(LONGEST_LOCK_TIMEOUT) > 0) {
            throw new IllegalArgumentException(INVALID_REQUEST_LOCK_TIMEOUT);
        }
        if (requestLockTimeout.compareTo(requestDeadline) >= 0) {
            throw new IllegalArgumentException(REQUEST_LOCK_TIMEOUT_NOT_BELOW_DEADLINE);
        }
        if (uploadsPerPersonPerHour < 1 || uploadsPerPersonPerHour > MOST_UPLOADS_PER_PERSON_PER_HOUR) {
            throw new IllegalArgumentException(INVALID_UPLOADS_PER_PERSON_PER_HOUR);
        }
    }

    /** The reader's limits in force: rows, one cell, one record ((c)'s table, counted as E5 and D269 say). */
    CsvRowSource.Limits readerLimits() {
        return new CsvRowSource.Limits(maxRows, maxCellChars, maxRecordChars);
    }
}

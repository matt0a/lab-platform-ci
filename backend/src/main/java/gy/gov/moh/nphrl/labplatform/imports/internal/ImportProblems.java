package gy.gov.moh.nphrl.labplatform.imports.internal;

import java.net.URI;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;

/**
 * The upload's own answers (main-application plan 5c (c), (o), Erratum 1's E3 and E13), as RFC 9457 Problem Details.
 * Every text is fixed: no cell, header, file name, hash, accession number, department or user, and no cause (Spring MVC
 * logs resolved exceptions at DEBUG). The {@code type} is a relative URI under {@code /problems/}; the {@code instance}
 * is the fixed {@code /}.
 */
final class ImportProblems {

    static final URI INSTANCE = URI.create("/");

    static final URI FILE_TOO_LARGE = URI.create("/problems/file-too-large");
    static final String FILE_TOO_LARGE_TITLE = "File too large";
    static final String FILE_TOO_LARGE_DETAIL = "This file is larger than one upload can take. Split it into smaller"
            + " files, for example one month each, and load them one by one.";

    /** (i), S5.10a: imports closed outside the synthetic profiles ({@link ImportGate}). */
    static final URI NOT_OPEN = URI.create("/problems/imports-not-open");

    static final String NOT_OPEN_TITLE = "Loading files not open";
    static final String NOT_OPEN_DETAIL = "Loading files is not open on this system yet.";

    static final URI LENGTH_REQUIRED = URI.create("/problems/length-required");
    static final String LENGTH_REQUIRED_TITLE = "Length required";
    static final String LENGTH_REQUIRED_DETAIL =
            "Send the file with its length. The upload was refused before it was read; nothing was loaded.";

    /** (b): the plan's code and sentence for a retired test, at upload (409, before the body is read). */
    static final URI TEST_RETIRED = URI.create("/problems/test-retired");

    static final String TEST_RETIRED_CODE = "TEST_RETIRED";
    static final String TEST_RETIRED_TITLE = "Test no longer in use";
    static final String TEST_RETIRED_DETAIL = "This test is no longer in use. Its results cannot be loaded.";

    /**
     * E93 (iii): a test with no import profile in the department (an unknown test code, a test not importable there,
     * and every test of a department no profile names), one 404 with one body.
     */
    static final URI NOT_OFFERED = URI.create("/problems/import-not-offered");

    static final String NOT_OFFERED_TITLE = "Test not offered for loading";
    static final String NOT_OFFERED_DETAIL = "This test cannot be loaded from a file in this department.";

    /**
     * (c) phase 1, S5.10b: bytes kept coming, but the receive deadline {@code R} passed (the handler's own 408; a sender
     * that stops gets Tomcat's 408, E3).
     */
    static final URI UPLOAD_TOO_SLOW = URI.create("/problems/upload-too-slow");

    static final String UPLOAD_TOO_SLOW_TITLE = "Upload too slow";
    static final String UPLOAD_TOO_SLOW_DETAIL =
            "The upload was too slow and was stopped. Nothing was loaded. Check your connection, then try again.";

    /**
     * (c)'s limits table, S5.10i: every upload slot of this instance is taken, or, S5.10q, the caller holds one already;
     * one answer for both.
     */
    static final URI BUSY = URI.create("/problems/import-busy");

    static final String BUSY_TITLE = "Uploads busy";
    static final String BUSY_DETAIL = "Other files are being uploaded. Nothing was loaded. Try again in a minute.";

    /**
     * S5.10t (Erratum 6, E176a): the caller has made the most uploads allowed within an hour ({@link UploadCounts}). A type
     * and a sentence of its own, since trying again in a minute would not help; it concerns the caller's own uploads only.
     */
    static final URI LIMIT_REACHED = URI.create("/problems/import-limit-reached");

    static final String LIMIT_REACHED_TITLE = "Upload limit reached";
    static final String LIMIT_REACHED_DETAIL =
            "You have uploaded the most files allowed in one hour. Nothing was loaded. Try again later.";

    /**
     * (c) phases 2 and 3, S5.10c: the upload's deadline ended it before its commit started; nothing was written (E3:
     * "503 {@code import-too-slow}: no").
     */
    static final URI TOO_SLOW = URI.create("/problems/import-too-slow");

    static final String TOO_SLOW_TITLE = "Upload too slow to save";
    static final String TOO_SLOW_DETAIL = "The upload took too long and was stopped before anything was saved. Nothing"
            + " was loaded. Try again later.";

    /** (c) phase 3, S5.10c: the pool gave no connection within its own wait; nothing was written. */
    static final URI DATABASE_BUSY = URI.create("/problems/import-database-busy");

    static final String DATABASE_BUSY_TITLE = "Database busy";
    static final String DATABASE_BUSY_DETAIL =
            "The database was too busy to save the upload. Nothing was loaded. Try again in a minute.";

    private ImportProblems() {}

    /** 503 {@code import-too-slow}: ended by the deadline before the commit started; nothing written. */
    static ErrorResponseException tooSlow() {
        return answer(HttpStatus.SERVICE_UNAVAILABLE, TOO_SLOW, TOO_SLOW_TITLE, TOO_SLOW_DETAIL);
    }

    /**
     * 503 {@code import-too-slow} with the reader's code {@code FILE_TOO_SLOW_TO_READ} and its sentence ((c) phase 2,
     * E91): parsing passed {@code D - write-allowance}, so phase 3 does not start and nothing is written.
     */
    static ErrorResponseException tooSlowToRead() {
        ErrorResponseException answer = answer(
                HttpStatus.SERVICE_UNAVAILABLE, TOO_SLOW, TOO_SLOW_TITLE, ReadCode.FILE_TOO_SLOW_TO_READ.sentence());
        // One of the two property call sites of this class, each with a fixed code (code review round 1, finding 5).
        answer.getBody().setProperty("code", ReadCode.FILE_TOO_SLOW_TO_READ.code());
        return answer;
    }

    /** 503 {@code import-database-busy}: the pool's own wait for a connection failed; nothing written. */
    static ErrorResponseException databaseBusy() {
        return answer(HttpStatus.SERVICE_UNAVAILABLE, DATABASE_BUSY, DATABASE_BUSY_TITLE, DATABASE_BUSY_DETAIL);
    }

    /** 429 {@code import-busy}: no slot is free, or the caller holds one; before the first read, nothing written. */
    static ErrorResponseException busy() {
        return answer(HttpStatus.TOO_MANY_REQUESTS, BUSY, BUSY_TITLE, BUSY_DETAIL);
    }

    /** 429 {@code import-limit-reached}: the caller's uploads within the hour; before the first read, nothing written. */
    static ErrorResponseException limitReached() {
        return answer(HttpStatus.TOO_MANY_REQUESTS, LIMIT_REACHED, LIMIT_REACHED_TITLE, LIMIT_REACHED_DETAIL);
    }

    /** 408 {@code upload-too-slow}: a read of the body returned after the receive deadline {@code R}; nothing written. */
    static ErrorResponseException uploadTooSlow() {
        return answer(HttpStatus.REQUEST_TIMEOUT, UPLOAD_TOO_SLOW, UPLOAD_TOO_SLOW_TITLE, UPLOAD_TOO_SLOW_DETAIL);
    }

    /** 411 {@code length-required}: no declared length (a chunked body), answered before the first read (E2). */
    static ErrorResponseException lengthRequired() {
        return answer(HttpStatus.LENGTH_REQUIRED, LENGTH_REQUIRED, LENGTH_REQUIRED_TITLE, LENGTH_REQUIRED_DETAIL);
    }

    /** 409 {@code TEST_RETIRED}: a retired test is never offered ((b)), answered before the body is read. */
    static ErrorResponseException testRetired() {
        ErrorResponseException answer =
                answer(HttpStatus.CONFLICT, TEST_RETIRED, TEST_RETIRED_TITLE, TEST_RETIRED_DETAIL);
        // The other property call site, with its fixed code.
        answer.getBody().setProperty("code", TEST_RETIRED_CODE);
        return answer;
    }

    /** 404 {@code import-not-offered}: the test cannot be loaded from a file in this department (E93 (iii)). */
    static ErrorResponseException notOffered() {
        return answer(HttpStatus.NOT_FOUND, NOT_OFFERED, NOT_OFFERED_TITLE, NOT_OFFERED_DETAIL);
    }

    /** 413 {@code file-too-large}: the body is over the limit; nothing written. */
    static ErrorResponseException fileTooLarge() {
        return answer(HttpStatus.CONTENT_TOO_LARGE, FILE_TOO_LARGE, FILE_TOO_LARGE_TITLE, FILE_TOO_LARGE_DETAIL);
    }

    /** 403 {@code imports-not-open}, before anything is read or written (S5.10a; S5.10's interim 400 is gone, E90). */
    static ErrorResponseException notOpen() {
        return answer(HttpStatus.FORBIDDEN, NOT_OPEN, NOT_OPEN_TITLE, NOT_OPEN_DETAIL);
    }

    private static ErrorResponseException answer(HttpStatus status, URI type, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(type);
        problem.setTitle(title);
        problem.setInstance(INSTANCE);
        return new ErrorResponseException(status, problem, null);
    }
}

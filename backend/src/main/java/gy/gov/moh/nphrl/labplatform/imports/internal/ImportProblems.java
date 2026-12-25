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

    /**
     * A file the reader refused, answered without storing anything: S5.10's interim answer only. From S5.10a, in the
     * same review unit and never merged apart from it, such a file is a {@code REFUSED} load answered 201 (E90).
     */
    static final URI FILE_REFUSED = URI.create("/problems/import-file-refused");

    static final String FILE_REFUSED_TITLE = "File refused";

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

    private ImportProblems() {}

    /** 411 {@code length-required}: no declared length (a chunked body), answered before the first read (E2). */
    static ErrorResponseException lengthRequired() {
        return answer(HttpStatus.LENGTH_REQUIRED, LENGTH_REQUIRED, LENGTH_REQUIRED_TITLE, LENGTH_REQUIRED_DETAIL);
    }

    /** 409 {@code TEST_RETIRED}: a retired test is never offered ((b)), answered before the body is read. */
    static ErrorResponseException testRetired() {
        ErrorResponseException answer =
                answer(HttpStatus.CONFLICT, TEST_RETIRED, TEST_RETIRED_TITLE, TEST_RETIRED_DETAIL);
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

    /** 400 with the reader's code and its fixed sentence (S5.10's interim answer to a refused file; see above). */
    static ErrorResponseException fileRefused(ReadCode code) {
        ErrorResponseException answer =
                answer(HttpStatus.BAD_REQUEST, FILE_REFUSED, FILE_REFUSED_TITLE, code.sentence());
        answer.getBody().setProperty("code", code.code());
        return answer;
    }

    private static ErrorResponseException answer(HttpStatus status, URI type, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(type);
        problem.setTitle(title);
        problem.setInstance(INSTANCE);
        return new ErrorResponseException(status, problem, null);
    }
}

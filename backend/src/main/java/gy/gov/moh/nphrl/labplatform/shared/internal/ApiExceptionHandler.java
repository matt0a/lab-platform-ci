package gy.gov.moh.nphrl.labplatform.shared.internal;

import java.net.URI;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * The application's Problem Details handler for Spring MVC exceptions (replaces Spring Boot's default one, which
 * backs off when this bean exists; everything else is inherited unchanged).
 *
 * <p>Problem Details never carry the request path. A request for a path that matches no endpoint is 404 with a
 * fixed detail and a fixed {@code instance}, and every other answer without an {@code instance} gets the same fixed
 * one ({@link #handleExceptionInternal}). By default Spring would repeat the request path, and a path can contain an
 * accession number (a by-accession lookup, also with a wrong method, a wrong {@code Accept}, a trailing slash or an
 * extra segment), which must never be echoed or logged.
 */
@RestControllerAdvice
class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    static final String NOT_FOUND_DETAIL = "No such endpoint.";

    /** The {@code instance} of every Problem Details answer that has none of its own: never the request path. */
    static final URI NOT_FOUND_INSTANCE = URI.create("/");

    @Override
    protected ResponseEntity<Object> handleNoResourceFoundException(
            NoResourceFoundException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return handleExceptionInternal(ex, notFound(), headers, HttpStatus.NOT_FOUND, request);
    }

    @Override
    protected ResponseEntity<Object> handleNoHandlerFoundException(
            NoHandlerFoundException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        return handleExceptionInternal(ex, notFound(), headers, HttpStatus.NOT_FOUND, request);
    }

    /**
     * Every Problem Details answer of this handler (Spring MVC's own refusals such as 405 and 406, and the
     * application's {@code ErrorResponseException}s) gets a fixed, path-free {@code instance} unless one was set:
     * otherwise Spring would fill in the request path when writing the body, and both the body and the DEBUG log line
     * of the writer would repeat it. An {@code instance} a service set itself (always path-free) is kept.
     */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        ResponseEntity<Object> response = super.handleExceptionInternal(ex, body, headers, statusCode, request);
        if (response != null && response.getBody() instanceof ProblemDetail problem && problem.getInstance() == null) {
            problem.setInstance(NOT_FOUND_INSTANCE);
        }
        return response;
    }

    private static ProblemDetail notFound() {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, NOT_FOUND_DETAIL);
        problem.setInstance(NOT_FOUND_INSTANCE);
        return problem;
    }
}

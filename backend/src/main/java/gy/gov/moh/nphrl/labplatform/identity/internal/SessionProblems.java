package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.shared.SessionEndedAtCommitException;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

/**
 * The two 401 answers about a session (main-application plan section 5a (h)): {@code /problems/session-ended} (the
 * session's cookie is not admitted, or its user is no longer active) and {@code /problems/session-changed} (the tab's
 * binding is not the lifetime's, M3.12). Fixed bodies that name no one.
 *
 * <p>What {@link #write} puts on the answer, and nothing else: the status 401, {@code Content-Type:
 * application/problem+json;charset=UTF-8} and the fixed body. No {@code Set-Cookie} is added and none is removed (the
 * response-cookie contract of (h)), and no {@code WWW-Authenticate: Bearer} challenge, since the credential refused is
 * the session cookie, not a bearer token (section 5a's inventory, {@code AccessContextFilterIT} at M3.28).
 *
 * <p>From M3.11a the {@code session-ended} body is built from {@code shared.SessionEndedAtCommitException}'s type,
 * title and detail, with the same {@code instance} {@code /}, so the filter's answer and the commit guard's answer
 * (written by {@code ApiExceptionHandler}) are the same document, and neither carries the request's path.
 */
final class SessionProblems {

    static final String SESSION_ENDED_TYPE = SessionEndedAtCommitException.TYPE.toString();

    static final String SESSION_CHANGED_TYPE = "/problems/session-changed";

    static final String SESSION_ENDED_BODY = "{\"type\":\"" + SESSION_ENDED_TYPE + "\",\"title\":\""
            + SessionEndedAtCommitException.TITLE + "\",\"status\":401,\"detail\":\""
            + SessionEndedAtCommitException.DETAIL + "\",\"instance\":\"/\"}";

    static final String SESSION_CHANGED_BODY = "{\"type\":\"" + SESSION_CHANGED_TYPE
            + "\",\"title\":\"Session changed\",\"status\":401,"
            + "\"detail\":\"This page belongs to a session that is no longer the current one. Sign in again.\","
            + "\"instance\":\"/\"}";

    private SessionProblems() {}

    /** Writes one of the two fixed bodies as a 401, unless the answer is already committed. */
    static void write(HttpServletResponse response, String body) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(body);
    }
}

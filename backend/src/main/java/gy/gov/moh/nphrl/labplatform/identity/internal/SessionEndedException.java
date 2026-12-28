package gy.gov.moh.nphrl.labplatform.identity.internal;

import org.springframework.security.core.AuthenticationException;

/**
 * A session-admitted request whose user is no longer known or active (main-application plan M3.11, Amendment 23 (g)).
 * Thrown by {@link AccessContextFilter} (after the exception translation, so the entry point answers it) and answered
 * by {@link ProblemDetailsAuthenticationEntryPoint} with the 401 {@code /problems/session-ended}. A fixed message that
 * names no one.
 */
final class SessionEndedException extends AuthenticationException {

    private static final long serialVersionUID = 1L;

    static final String MESSAGE = "The session has ended.";

    SessionEndedException() {
        super(MESSAGE);
    }
}

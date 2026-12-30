package gy.gov.moh.nphrl.labplatform.identity.internal;

import org.springframework.security.core.AuthenticationException;

/**
 * {@code SessionService.start} refused to start a session (main-application plan M3.10, as Amendment 23 restates it):
 * the user is unknown or not active. An {@link AuthenticationException}, so the sign-in paths of later steps hand it to
 * their failure handler (M3.16: the disabled race). A fixed message that names no one.
 */
public final class SessionStartRefusedException extends AuthenticationException {

    static final String MESSAGE = "The session was not started: the account is not active.";

    SessionStartRefusedException() {
        super(MESSAGE);
    }
}

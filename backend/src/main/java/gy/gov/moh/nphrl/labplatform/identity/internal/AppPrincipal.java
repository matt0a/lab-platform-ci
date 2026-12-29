package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.Objects;
import java.util.UUID;

/**
 * Who a session-admitted request acts for (main-application plan M3.11, section 5a (c)): the user and the session
 * lifetime, ids only. The record's {@code toString()} prints the two ids and nothing else; no token, binding, username
 * or permission is held here.
 *
 * @param userId the session's user ({@code app_user.id})
 * @param sessionId the lifetime's id (the session row's id, also the audit rows' entity id)
 */
record AppPrincipal(UUID userId, UUID sessionId) {

    AppPrincipal {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(sessionId, "sessionId");
    }
}

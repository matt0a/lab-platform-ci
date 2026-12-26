package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.internal.SessionResults.AdmittedSession;
import java.util.Objects;

/**
 * The admitted session of the request on this thread (main-application plan M3.11a, section 5a (c), "Requests already
 * admitted"): set by {@link AccessContextFilter}'s session branch together with the user scope, cleared in
 * {@code finally}. {@link AdmittedRequestCommitGuard} reads it when a transaction begins. A plain {@link ThreadLocal}:
 * async tasks, pooled and virtual threads start without one, as they start without a scope. It holds ids, the binding
 * and the admission time; nothing here is logged.
 */
final class AdmittedRequests {

    private static final ThreadLocal<AdmittedSession> CURRENT = new ThreadLocal<>();

    private AdmittedRequests() {}

    /** The admitted session of this thread's request, or null (no session request, a token of C1, a task). */
    static AdmittedSession current() {
        return CURRENT.get();
    }

    /**
     * Records {@code session} for this thread until the returned handle is closed. Refuses when one is already set (a
     * leak elsewhere), as {@code AccessContextHolder} refuses a second scope.
     */
    static Open open(AdmittedSession session) {
        Objects.requireNonNull(session, "session");
        if (CURRENT.get() != null) {
            throw new IllegalStateException("An admitted session is already recorded on this thread.");
        }
        CURRENT.set(session);
        return new Open();
    }

    /** Clears the thread's admitted session. */
    static final class Open implements AutoCloseable {

        private Open() {}

        @Override
        public void close() {
            CURRENT.remove();
        }
    }
}

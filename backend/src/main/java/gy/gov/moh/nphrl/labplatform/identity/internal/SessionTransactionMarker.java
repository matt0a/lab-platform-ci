package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.function.Supplier;

/**
 * Marks the session service's own transactions on this thread (main-application plan M3.11a, section 5a (c), "Exempt
 * (the recursion rule)"): {@code start}, {@code end}, {@code recordActivity}, an expiry found by {@code admit} and
 * {@code reap} manage a lifetime under the row lock and carry their own checks, so {@link AdmittedRequestCommitGuard}
 * does not check them (a sign-out's own end is one of them). {@code endAllFor} joins its caller's transaction and
 * begins none. Nested calls are counted, so an inner call does not clear an outer mark.
 */
final class SessionTransactionMarker {

    private static final ThreadLocal<int[]> DEPTH = ThreadLocal.withInitial(() -> new int[1]);

    private SessionTransactionMarker() {}

    /** Runs {@code work} marked as the session service's own. */
    static <T> T exempt(Supplier<T> work) {
        int[] depth = DEPTH.get();
        depth[0]++;
        try {
            return work.get();
        } finally {
            depth[0]--;
            if (depth[0] == 0) {
                DEPTH.remove();
            }
        }
    }

    /** True while the session service's own work runs on this thread. */
    static boolean active() {
        int[] depth = DEPTH.get();
        boolean marked = depth[0] > 0;
        if (!marked) {
            DEPTH.remove();
        }
        return marked;
    }
}

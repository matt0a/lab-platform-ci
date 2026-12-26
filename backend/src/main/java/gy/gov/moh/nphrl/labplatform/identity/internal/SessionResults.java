package gy.gov.moh.nphrl.labplatform.identity.internal;

import gy.gov.moh.nphrl.labplatform.identity.SessionMethod;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * What the session service answers (main-application plan M3.10). Each record that holds a token or a binding masks it
 * in {@code toString()}, so neither can reach a log or an assertion message through the record.
 */
final class SessionResults {

    private SessionResults() {}

    /**
     * A session just started.
     *
     * @param token the cookie's value (only its hash is stored); handed once to the sign-in that set the cookie
     * @param binding the tab binding (section 5a (h))
     */
    record StartedSession(
            UUID sessionId, String token, String binding, Instant idleDeadline, Instant absoluteDeadline) {

        StartedSession {
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(token, "token");
            Objects.requireNonNull(binding, "binding");
            Objects.requireNonNull(idleDeadline, "idleDeadline");
            Objects.requireNonNull(absoluteDeadline, "absoluteDeadline");
        }

        @Override
        public String toString() {
            return "StartedSession[sessionId=" + sessionId + ", token=******, binding=******, idleDeadline="
                    + idleDeadline + ", absoluteDeadline=" + absoluteDeadline + "]";
        }
    }

    /** How an admission ended. */
    enum AdmissionOutcome {
        /** A live session of an active user, within both deadlines. */
        ADMITTED,
        /** No live session has this token (never issued, ended, or not a token at all). */
        UNKNOWN,
        /** The session was past a deadline: it has been ended (by this request or another). */
        ENDED,
        /** A live session whose user is not active: refused, nothing written (the disable ends it). */
        USER_NOT_ACTIVE
    }

    /**
     * The answer of {@code admit}.
     *
     * @param session the admitted session; null for every other outcome
     */
    record Admission(AdmissionOutcome outcome, AdmittedSession session) {

        Admission {
            Objects.requireNonNull(outcome, "outcome");
            if ((outcome == AdmissionOutcome.ADMITTED) != (session != null)) {
                throw new IllegalArgumentException("Only an admission carries a session.");
            }
        }

        static Admission refused(AdmissionOutcome outcome) {
            return new Admission(outcome, null);
        }
    }

    /**
     * An admitted session (M3.11a records it on the request thread).
     *
     * @param binding the tab binding of the lifetime
     * @param admittedAt the admission time, from which the request budget is measured (M3.11a)
     */
    record AdmittedSession(
            UUID sessionId,
            UUID userId,
            SessionMethod method,
            String binding,
            Instant admittedAt,
            Instant idleDeadline,
            Instant absoluteDeadline) {

        AdmittedSession {
            Objects.requireNonNull(sessionId, "sessionId");
            Objects.requireNonNull(userId, "userId");
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(binding, "binding");
            Objects.requireNonNull(admittedAt, "admittedAt");
        }

        @Override
        public String toString() {
            return "AdmittedSession[sessionId=" + sessionId + ", userId=" + userId + ", method=" + method
                    + ", binding=******, admittedAt=" + admittedAt + "]";
        }
    }

    /** How an activity call ended. */
    enum ActivityOutcome {
        /** The activity was recorded; the deadlines are the new ones. */
        RENEWED,
        /** The session is ended (it was already, or it was past a deadline and has been ended now). */
        ENDED,
        /** The binding differs from the lifetime's: nothing written (section 5a (h), {@code session-changed}). */
        CHANGED,
        /** No such session. */
        UNKNOWN
    }

    /**
     * The answer of {@code recordActivity}.
     *
     * @param idleDeadline the new idle deadline when renewed; null otherwise
     * @param absoluteDeadline the absolute deadline when renewed; null otherwise
     */
    record Activity(ActivityOutcome outcome, Instant idleDeadline, Instant absoluteDeadline) {

        Activity {
            Objects.requireNonNull(outcome, "outcome");
        }

        static Activity of(ActivityOutcome outcome) {
            return new Activity(outcome, null, null);
        }
    }

    /**
     * What one pass of the reaper did.
     *
     * @param ended live sessions found past a deadline and ended
     * @param deleted ended rows past their retention, deleted
     */
    record Reaped(int ended, int deleted) {}
}

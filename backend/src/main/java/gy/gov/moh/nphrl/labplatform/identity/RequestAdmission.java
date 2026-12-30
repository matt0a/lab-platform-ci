package gy.gov.moh.nphrl.labplatform.identity;

import java.time.Duration;
import java.util.Optional;

/**
 * How long ago the request on this thread was admitted, and how long after its admission a request may still save
 * (main-application plan 5c, step S5.10p, Erratum 6's E177). For a module that counts a deadline of its own from the
 * request's admission, as the file import does, so that its deadline and the request budget start at the same instant.
 *
 * <p><b>Durations only.</b> The admitted session, its id, its tab binding and the admission time itself stay inside this
 * module. The admission time is on the session's own clock, which a caller neither has nor needs; a duration measured on
 * that clock is what the caller can carry over to its own.
 */
public interface RequestAdmission {

    /**
     * The time since this thread's request was admitted by its session cookie, measured on the session's clock.
     *
     * @return the time since the admission, never below zero; empty for a request admitted by a bearer token
     *     (compatibility C1, until step M3.28), outside a user scope (a task or a system scope opened on the request
     *     thread), and with no request
     */
    Optional<Duration> sinceAdmission();

    /**
     * How long after its admission a request admitted by its session cookie may still commit a write
     * ({@code labplatform.session.request-budget}).
     */
    Duration requestBudget();
}

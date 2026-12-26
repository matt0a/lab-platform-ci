package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.UUID;

/**
 * Points inside the session service where a test can hold a thread (main-application plan M3.10: "fixed clock,
 * latches"), of the existing kind ({@code CreateHooks}, {@code QcBackfillHookProbe}): the main bean does nothing, and a
 * test context replaces it. No method receives a token, a binding or anything but ids.
 */
public class SessionHooks {

    /** In {@code admit}, after the plain read found the session past a deadline, before it calls {@code end}. */
    public void afterAdmitFoundExpired(UUID sessionId) {}

    /** In {@code recordActivity}, after the row is locked and reloaded, before anything is decided or written. */
    public void afterActivityLocked(UUID sessionId) {}

    /** In {@code reap}, after a row is locked, before it is ended. */
    public void beforeReapEnds(UUID sessionId) {}

    /** In {@code start}, after the session of the browser's old cookie was dealt with, before the new row is inserted. */
    public void beforeStartInserts(UUID userId) {}
}

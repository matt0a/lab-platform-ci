package gy.gov.moh.nphrl.labplatform.identity;

/**
 * Why a session lifetime ended (main-application plan M3.10, section 5a (c), with Amendment 23's sixth reason;
 * {@code user_session.end_reason} and the {@code reason} of the {@code SIGNED_OUT} audit row).
 */
public enum SessionEndReason {
    /** The person signed out. */
    SIGNED_OUT,
    /** No use for the idle limit (15 minutes by default). */
    IDLE,
    /** The absolute lifetime (8 hours by default) ran out. */
    EXPIRED,
    /** The account was disabled. */
    DISABLED,
    /** A newer sign-in in the same browser replaced it. */
    REPLACED,
    /** A sign-in was refused after its session had been created; the session was never delivered (Amendment 23). */
    SIGN_IN_FAILED
}

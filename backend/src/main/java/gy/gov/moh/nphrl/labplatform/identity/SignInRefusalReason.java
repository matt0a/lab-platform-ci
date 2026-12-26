package gy.gov.moh.nphrl.labplatform.identity;

/**
 * Why a sign-in of a known person was refused (main-application plan section 5a (g), {@code SIGN_IN_REFUSED}). M3.11
 * adds the two reasons of the local sign-in; the OIDC reasons ({@code UNKNOWN_ACCOUNT}, {@code NOT_FRESH},
 * {@code NO_MFA}, {@code BINDING_TAKEN}, {@code BINDING_EXPIRED}) join in the steps that refuse for them (M3.16, M3.17,
 * M3.19). A typed username that matches no account is never recorded.
 */
public enum SignInRefusalReason {
    /** The account exists and the password did not match. */
    WRONG_PASSWORD,
    /** The account exists and is not active (also when a disable won the race against the session's start). */
    DISABLED
}

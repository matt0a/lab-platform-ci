package gy.gov.moh.nphrl.labplatform.identity;

/** How a session was started (main-application plan M3.10, section 5a (c); {@code user_session.method}). */
public enum SessionMethod {
    /** The application checked a password: the {@code local} identity mode (dev, demo, ci and test only). */
    LOCAL,
    /** The identity provider signed the person in (OpenID Connect, with a second factor). */
    OIDC
}

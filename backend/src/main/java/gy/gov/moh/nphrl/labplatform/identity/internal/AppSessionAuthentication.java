package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.List;
import java.util.Objects;
import org.springframework.security.authentication.AbstractAuthenticationToken;

/**
 * The authentication {@link AppSecurityContextRepository} loads from an admitted session cookie (main-application plan
 * M3.11, section 5a (c)): principal {@link AppPrincipal}; no credentials, no details and no authorities (permissions
 * come from the database per request: {@link AccessContextFilter} replaces this, for the request only, by an
 * {@link AppRequestAuthentication} carrying them, Amendment 23 (g)). The only type the repository treats as a stored
 * session ((s): nothing is written for it, because the session row already exists).
 *
 * <p>{@link #toString()} prints the two ids only.
 */
final class AppSessionAuthentication extends AbstractAuthenticationToken {

    private static final long serialVersionUID = 1L;

    private final AppPrincipal principal;

    AppSessionAuthentication(AppPrincipal principal) {
        super(List.of());
        this.principal = Objects.requireNonNull(principal, "principal");
        super.setAuthenticated(true);
    }

    @Override
    public Object getCredentials() {
        return null;
    }

    @Override
    public AppPrincipal getPrincipal() {
        return principal;
    }

    /** The user id, as text (Spring's {@code getName()}). */
    @Override
    public String getName() {
        return principal.userId().toString();
    }

    /** Once built, it stays authenticated; nothing may turn an admitted session into another state. */
    @Override
    public void setAuthenticated(boolean authenticated) {
        if (!authenticated) {
            throw new IllegalArgumentException("An admitted session cannot be marked unauthenticated.");
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof AppSessionAuthentication that && principal.equals(that.principal);
    }

    @Override
    public int hashCode() {
        return principal.hashCode();
    }

    @Override
    public String toString() {
        return "AppSessionAuthentication[userId=" + principal.userId() + ", sessionId=" + principal.sessionId() + "]";
    }
}

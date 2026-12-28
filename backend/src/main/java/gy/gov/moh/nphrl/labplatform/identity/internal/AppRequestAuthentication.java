package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.Collection;
import java.util.Objects;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;

/**
 * A session-admitted request after {@link AccessContextFilter} has loaded the user's access (main-application plan
 * M3.11, Amendment 23 (g)): the same {@link AppPrincipal}, now with the permission authorities of the access context
 * (plain names such as {@code RESULT_READ}), so {@code @PreAuthorize} works. It lives for the request only and is never
 * stored: {@link AppSecurityContextRepository#saveContext} ignores it with one fixed warning ((s)).
 *
 * <p>{@link #toString()} prints the two ids and the number of authorities, never their names.
 */
final class AppRequestAuthentication extends AbstractAuthenticationToken {

    private static final long serialVersionUID = 1L;

    private final AppPrincipal principal;

    AppRequestAuthentication(AppPrincipal principal, Collection<? extends GrantedAuthority> authorities) {
        super(authorities);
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

    @Override
    public String getName() {
        return principal.userId().toString();
    }

    @Override
    public void setAuthenticated(boolean authenticated) {
        if (!authenticated) {
            throw new IllegalArgumentException("An admitted request cannot be marked unauthenticated.");
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof AppRequestAuthentication that
                && principal.equals(that.principal)
                && getAuthorities().equals(that.getAuthorities());
    }

    @Override
    public int hashCode() {
        return principal.hashCode();
    }

    @Override
    public String toString() {
        return "AppRequestAuthentication[userId=" + principal.userId() + ", sessionId=" + principal.sessionId()
                + ", authorities=" + getAuthorities().size() + "]";
    }
}

package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.util.List;
import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * Turns a validated access token into an authentication whose name is the subject (the user id). A subject that
 * is not a UUID fails authentication (401).
 *
 * <p>The user's grants are not read here: {@link AccessContextFilter} loads them right after authentication
 * (through {@link IdentityLookup}, cached 60 s), rejects an unknown or disabled user with the same 401, adds the
 * permission authorities and opens the user scope (plan step S1.6). That keeps {@code IdentityLookup.loadGrants}
 * to one bootstrap caller (plus {@code /me}), as the architecture test requires.
 */
final class GrantsJwtAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private static final String INVALID = "The access token is not valid.";

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        UUID userId = subjectOf(jwt);
        return new JwtAuthenticationToken(jwt, List.of(), userId.toString());
    }

    static UUID subjectOf(Jwt jwt) {
        try {
            return UUID.fromString(jwt.getSubject());
        } catch (IllegalArgumentException | NullPointerException notAUuid) {
            throw new InvalidBearerTokenException(INVALID);
        }
    }
}

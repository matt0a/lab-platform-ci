package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Settings for the login tokens issued by the identity module (plan §2.5, step S1.5).
 *
 * <p>{@code labplatform.security.jwt-secret} is bound from {@code ${JWT_SECRET}} (repo-root {@code .env} in
 * the dev and demo profiles, a fake value in the test profile). It is deliberately bound <em>without</em>
 * Bean Validation: Spring Boot's binding failure reports print the rejected value. {@link #requireValidSecret()}
 * checks it at startup instead (called by {@link IdentityConfiguration}) and fails with
 * {@link InvalidJwtSecretException}, whose messages never contain the value. {@link #toString()} masks it.
 *
 * @param jwtSecret HMAC key for signing tokens; at least {@value #MIN_SECRET_LENGTH} characters (256 bits for
 *     HS256)
 * @param accessTokenTtl lifetime of an access token ({@code exp - iat}); 8 hours by default (Decision D13)
 */
@ConfigurationProperties("labplatform.security")
public record JwtProperties(
        String jwtSecret, @DefaultValue("PT8H") Duration accessTokenTtl) {

    static final int MIN_SECRET_LENGTH = 32;

    /** Longest accepted token lifetime; D13 uses 8 hours. */
    static final Duration MAX_TOKEN_TTL = Duration.ofHours(12);

    /** Text in the {@code env.example} placeholders: a copied example value is not a secret. */
    static final List<String> PLACEHOLDER_MARKERS = List.of("change-me", "replace-with");

    /**
     * Fails startup if the secret is missing, blank, a copied placeholder or shorter than {@value #MIN_SECRET_LENGTH} characters.
     *
     * @throws InvalidJwtSecretException with a fixed message that never includes the configured value
     */
    void requireValidSecret() {
        if (jwtSecret == null || jwtSecret.isBlank()) {
            throw InvalidJwtSecretException.missing();
        }
        String lower = jwtSecret.toLowerCase(Locale.ROOT);
        if (PLACEHOLDER_MARKERS.stream().anyMatch(lower::contains)) {
            throw InvalidJwtSecretException.placeholder();
        }
        if (jwtSecret.length() < MIN_SECRET_LENGTH) {
            throw InvalidJwtSecretException.tooShort();
        }
    }

    /** Fails startup if the token lifetime is missing, zero, negative or longer than 12 hours. */
    void requireValidTokenLifetime() {
        if (accessTokenTtl == null
                || accessTokenTtl.isZero()
                || accessTokenTtl.isNegative()
                || accessTokenTtl.compareTo(MAX_TOKEN_TTL) > 0) {
            throw new IllegalStateException("labplatform.security.access-token-ttl must be a positive duration of"
                    + " at most 12 hours, for example PT8H.");
        }
    }

    @Override
    public String toString() {
        return "JwtProperties[jwtSecret=******, accessTokenTtl=" + accessTokenTtl + "]";
    }
}

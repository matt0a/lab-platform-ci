package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.nio.charset.StandardCharsets;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings for the dev/demo/ci user seeder ({@link DevUserSeeder}).
 *
 * <p>{@code labplatform.seed.user-password} is bound from {@code ${SEED_USER_PASSWORD}} (repo-root {@code .env}
 * in dev/demo). Like the JWT secret it is bound without Bean Validation (binding failure reports print the
 * rejected value) and checked by {@link #requireUsablePassword()} only when a user has to be created or a
 * password has to be checked (S1.5b: whenever a value is supplied), with fixed messages that never contain the
 * value. {@link #toString()} masks it.
 *
 * @param userPassword local-only demo password shared by the seeded role logins
 */
@ConfigurationProperties("labplatform.seed")
public record SeedProperties(String userPassword) {

    static final int MIN_PASSWORD_LENGTH = 12;

    /** BCrypt refuses to hash longer passwords. */
    static final int MAX_PASSWORD_BYTES = 72;

    /**
     * @return whether a password was supplied at all (not null, not blank); says nothing about whether it is
     *     usable, see {@link #requireUsablePassword()}
     */
    boolean isPasswordSet() {
        return userPassword != null && !userPassword.isBlank();
    }

    /**
     * @return the password, if present and between {@value #MIN_PASSWORD_LENGTH} characters and
     *     {@value #MAX_PASSWORD_BYTES} bytes long
     * @throws InvalidSeedPasswordException with a fixed message that never includes the configured value
     */
    String requireUsablePassword() {
        if (userPassword == null || userPassword.isBlank()) {
            throw InvalidSeedPasswordException.missing();
        }
        if (userPassword.length() < MIN_PASSWORD_LENGTH) {
            throw InvalidSeedPasswordException.tooShort();
        }
        if (userPassword.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw InvalidSeedPasswordException.tooLong();
        }
        return userPassword;
    }

    @Override
    public String toString() {
        return "SeedProperties[userPassword=******]";
    }
}

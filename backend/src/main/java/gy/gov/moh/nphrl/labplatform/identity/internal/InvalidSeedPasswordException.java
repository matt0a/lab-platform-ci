package gy.gov.moh.nphrl.labplatform.identity.internal;

/**
 * Startup failure for a missing or unusable {@code SEED_USER_PASSWORD} when the dev seeder has to create users.
 * Messages are fixed texts: the rejected value is never part of the message, the cause or any field.
 */
public final class InvalidSeedPasswordException extends IllegalStateException {

    static final String ACTION = "Set SEED_USER_PASSWORD in .env at the repository root (see env.example) to a"
            + " random local-only value of " + SeedProperties.MIN_PASSWORD_LENGTH + " to "
            + SeedProperties.MAX_PASSWORD_BYTES + " characters, for example the output of: openssl rand -hex 16";

    private InvalidSeedPasswordException(String reason) {
        super(reason + " " + ACTION);
    }

    static InvalidSeedPasswordException missing() {
        return new InvalidSeedPasswordException("SEED_USER_PASSWORD is not set, but seed users have to be created.");
    }

    static InvalidSeedPasswordException tooShort() {
        return new InvalidSeedPasswordException("SEED_USER_PASSWORD is too short: it must be at least "
                + SeedProperties.MIN_PASSWORD_LENGTH + " characters.");
    }

    static InvalidSeedPasswordException tooLong() {
        return new InvalidSeedPasswordException("SEED_USER_PASSWORD is too long: BCrypt accepts at most "
                + SeedProperties.MAX_PASSWORD_BYTES + " bytes.");
    }
}

package gy.gov.moh.nphrl.labplatform.identity.internal;

/**
 * Startup failure for a missing or unusable {@code JWT_SECRET}. Messages are fixed texts: the rejected value
 * is never part of the message, the cause or any field, so it cannot reach logs or failure reports.
 */
public final class InvalidJwtSecretException extends IllegalStateException {

    static final String ACTION = "Copy env.example to .env at the repository root and set JWT_SECRET to a random"
            + " value of at least " + JwtProperties.MIN_SECRET_LENGTH
            + " characters, for example the output of: openssl rand -base64 48";

    private InvalidJwtSecretException(String reason) {
        super(reason + " " + ACTION);
    }

    static InvalidJwtSecretException missing() {
        return new InvalidJwtSecretException("JWT_SECRET is not set.");
    }

    /** The value still contains placeholder text from {@code env.example} ("change-me", "replace-with"). */
    static InvalidJwtSecretException placeholder() {
        return new InvalidJwtSecretException(
                "JWT_SECRET is still a placeholder value from env.example: replace it with a random secret.");
    }

    static InvalidJwtSecretException tooShort() {
        return new InvalidJwtSecretException("JWT_SECRET is too short: it must be at least "
                + JwtProperties.MIN_SECRET_LENGTH + " characters (256 bits for HS256).");
    }
}

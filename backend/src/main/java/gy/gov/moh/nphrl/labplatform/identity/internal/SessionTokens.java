package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;

/**
 * The session's random values (main-application plan M3.10, section 5a (c) and (h)): the cookie token and the tab
 * binding are each 32 bytes from {@link SecureRandom}, base64url without padding (43 characters). Only the SHA-256 of
 * the token's bytes is stored. A value that is not exactly such a token is never hashed: it matches nothing. Nothing
 * here logs, and no value appears in an exception.
 */
final class SessionTokens {

    static final int BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private SessionTokens() {}

    /** A new random value: 32 bytes, base64url without padding. */
    static String newValue() {
        byte[] bytes = new byte[BYTES];
        RANDOM.nextBytes(bytes);
        return ENCODER.encodeToString(bytes);
    }

    /**
     * The SHA-256 of the token's 32 bytes, or empty for anything that is not a token (null, the wrong length, not
     * base64url, padding).
     */
    static Optional<byte[]> hash(String token) {
        if (token == null || token.length() != 43) {
            return Optional.empty();
        }
        byte[] bytes;
        try {
            bytes = DECODER.decode(token);
        } catch (IllegalArgumentException notBase64Url) {
            return Optional.empty();
        }
        if (bytes.length != BYTES || !ENCODER.encodeToString(bytes).equals(token)) {
            return Optional.empty();
        }
        return Optional.of(sha256(bytes));
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is not available.");
        }
    }
}

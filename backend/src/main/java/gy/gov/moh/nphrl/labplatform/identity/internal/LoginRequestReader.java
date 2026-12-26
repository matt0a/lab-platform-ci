package gy.gov.moh.nphrl.labplatform.identity.internal;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Reads and validates the login body without ever putting a submitted value into an exception, a log line or
 * the response.
 *
 * <p>Why not {@code @Valid @RequestBody}: Spring MVC logs every resolved exception at DEBUG with its message
 * ("Resolved [...]"), and both Bean Validation errors ("rejected value [...]") and JSON parse errors
 * ("Unrecognized token '...'") quote the submitted text, so a password typed into the username field, or a
 * broken body, would reach the log. Here the raw body is parsed into a tree, parse exceptions are dropped
 * without their message or cause, and failures are reported as fixed texts per field ({@link LoginProblems}).
 */
@Component
@ConditionalOnLocalIdentityMode
class LoginRequestReader {

    static final int MAX_USERNAME_LENGTH = 100;

    /** Long enough for any passphrase; BCrypt itself only looks at the first 72 bytes. */
    static final int MAX_PASSWORD_LENGTH = 1024;

    /** Two maximal fields plus JSON overhead fit easily. */
    static final int MAX_BODY_BYTES = 16 * 1024;

    private final JsonMapper jsonMapper;

    LoginRequestReader(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    /**
     * @throws ErrorResponseException 400 with {@code errors: [{field, message}]} (fixed messages, never values)
     */
    Credentials read(InputStream body) {
        JsonNode root = parse(body);
        List<LoginProblems.FieldError> errors = new ArrayList<>();
        String username = text(root, "username", MAX_USERNAME_LENGTH, errors);
        String password = text(root, "password", MAX_PASSWORD_LENGTH, errors);
        if (!errors.isEmpty()) {
            throw LoginProblems.invalid(errors);
        }
        return new Credentials(username, password);
    }

    private JsonNode parse(InputStream body) {
        byte[] bytes;
        try {
            bytes = body.readNBytes(MAX_BODY_BYTES + 1);
        } catch (IOException unreadable) {
            throw LoginProblems.malformed();
        }
        if (bytes.length > MAX_BODY_BYTES) {
            throw LoginProblems.malformed();
        }
        try {
            JsonNode root = jsonMapper.readTree(bytes);
            if (root == null || !root.isObject()) {
                throw LoginProblems.malformed();
            }
            return root;
        } catch (RuntimeException parseFailure) {
            if (parseFailure instanceof ErrorResponseException ours) {
                throw ours;
            }
            // Deliberately dropped: Jackson's message can quote the submitted text.
            throw LoginProblems.malformed();
        }
    }

    private static String text(JsonNode root, String field, int maxLength, List<LoginProblems.FieldError> errors) {
        JsonNode node = root.get(field);
        if (node == null || node.isNull() || node.isMissingNode()) {
            errors.add(new LoginProblems.FieldError(field, "is required"));
            return null;
        }
        if (!node.isString()) {
            errors.add(new LoginProblems.FieldError(field, "must be text"));
            return null;
        }
        String value = node.stringValue();
        if (value.isBlank()) {
            errors.add(new LoginProblems.FieldError(field, "must not be blank"));
            return null;
        }
        if (value.length() > maxLength) {
            errors.add(new LoginProblems.FieldError(field, "is too long (at most " + maxLength + " characters)"));
            return null;
        }
        return value;
    }

    /** Validated login input. {@link #toString()} includes neither field. */
    record Credentials(String username, String password) {

        @Override
        public String toString() {
            return "Credentials[username=******, password=******]";
        }
    }
}

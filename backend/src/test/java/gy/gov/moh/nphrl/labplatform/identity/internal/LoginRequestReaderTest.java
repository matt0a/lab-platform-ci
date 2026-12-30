package gy.gov.moh.nphrl.labplatform.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Login body validation: per-field errors with fixed messages, and no submitted value in any message, problem
 * or exception (sentinel values).
 */
class LoginRequestReaderTest {

    private static final String SENTINEL = "SENTINEL-credential-9";

    private final LoginRequestReader reader =
            new LoginRequestReader(JsonMapper.builder().build());

    @Test
    void readsValidCredentials() {
        LoginRequestReader.Credentials credentials = read("{\"username\":\"haemchem.entry\",\"password\":\"pw\"}");

        assertThat(credentials.username()).isEqualTo("haemchem.entry");
        assertThat(credentials.password()).isEqualTo("pw");
        assertThat(credentials.toString()).doesNotContain("haemchem.entry").doesNotContain("pw]");
    }

    @Test
    void missingFieldsAreRequired() {
        assertThat(fieldErrors("{}"))
                .containsExactly(
                        new LoginProblems.FieldError("username", "is required"),
                        new LoginProblems.FieldError("password", "is required"));
        assertThat(fieldErrors("{\"username\":null,\"password\":null}"))
                .extracting(LoginProblems.FieldError::message)
                .containsExactly("is required", "is required");
    }

    @Test
    void blankFieldsAreRejected() {
        assertThat(fieldErrors("{\"username\":\"  \",\"password\":\"\"}"))
                .containsExactly(
                        new LoginProblems.FieldError("username", "must not be blank"),
                        new LoginProblems.FieldError("password", "must not be blank"));
    }

    @Test
    void nonTextFieldsAreRejected() {
        assertThat(fieldErrors("{\"username\":42,\"password\":{\"x\":1}}"))
                .extracting(LoginProblems.FieldError::message)
                .containsExactly("must be text", "must be text");
    }

    @Test
    void oversizedFieldsAreRejectedWithoutEchoingThem() {
        String longUsername = SENTINEL + "u".repeat(100);
        String longPassword = SENTINEL + "p".repeat(1024);

        ErrorResponseException failure =
                failure("{\"username\":\"" + longUsername + "\",\"password\":\"" + longPassword + "\"}");

        assertThat(errorsOf(failure.getBody()))
                .containsExactly(
                        new LoginProblems.FieldError("username", "is too long (at most 100 characters)"),
                        new LoginProblems.FieldError("password", "is too long (at most 1024 characters)"));
        assertNoSentinel(failure);
    }

    @Test
    void limitsAreInclusive() {
        String username = "u".repeat(100);
        String password = "p".repeat(1024);

        assertThat(read("{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}")
                        .password())
                .hasSize(1024);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"username\":\"SENTINEL-credential-9\",\"password\":",
                "{\"username\": SENTINEL-credential-9}",
                "SENTINEL-credential-9",
                "[\"SENTINEL-credential-9\"]",
                "\"SENTINEL-credential-9\"",
                ""
            })
    void malformedBodiesAreRejectedWithoutEchoingThem(String body) {
        ErrorResponseException failure = failure(body);

        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(failure.getBody().getDetail()).isEqualTo(LoginProblems.MALFORMED_DETAIL);
        assertThat(errorsOf(failure.getBody())).isEmpty();
        assertNoSentinel(failure);
    }

    @Test
    void oversizedBodyIsRejected() {
        String body = "{\"username\":\"a\",\"password\":\"" + "p".repeat(LoginRequestReader.MAX_BODY_BYTES) + "\"}";

        assertThat(failure(body).getBody().getDetail()).isEqualTo(LoginProblems.MALFORMED_DETAIL);
    }

    private LoginRequestReader.Credentials read(String body) {
        return reader.read(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
    }

    private ErrorResponseException failure(String body) {
        return catchThrowableOfType(ErrorResponseException.class, () -> read(body));
    }

    private List<LoginProblems.FieldError> fieldErrors(String body) {
        return errorsOf(failure(body).getBody());
    }

    @SuppressWarnings("unchecked")
    private static List<LoginProblems.FieldError> errorsOf(ProblemDetail problem) {
        return (List<LoginProblems.FieldError>) problem.getProperties().get("errors");
    }

    private static void assertNoSentinel(ErrorResponseException failure) {
        assertThat(failure.getCause()).isNull();
        assertThat(failure.getMessage()).doesNotContain(SENTINEL);
        assertThat(failure.toString()).doesNotContain(SENTINEL);
        assertThat(String.valueOf(failure.getBody())).doesNotContain(SENTINEL);
    }
}

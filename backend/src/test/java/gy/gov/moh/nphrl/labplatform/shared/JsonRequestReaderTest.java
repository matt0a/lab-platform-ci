package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.web.ErrorResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.DecimalNode;

/** {@link JsonRequestReader}: 400 Problem Details with field errors that never quote the submitted text. */
class JsonRequestReaderTest {

    private static final ValidatorFactory VALIDATION = Validation.buildDefaultValidatorFactory();
    private static final String SENTINEL = "SENTINEL-P-7F3K9Q";

    private final JsonRequestReader reader =
            new JsonRequestReader(JsonMapper.builder().build(), VALIDATION.getValidator());

    @AfterAll
    static void close() {
        VALIDATION.close();
    }

    record Probe(
            @NotNull(message = "is required") @Pattern(regexp = "[A-Z]+", message = "must be capital letters")
            String code,

            @Max(value = 10, message = "is too big") Integer count,
            Instant at,
            JsonNode extra) {}

    @Test
    void readsAValidBodyKeepingDecimalsExact() {
        JsonRequestReader.Body<Probe> body = reader.read(
                stream("{\"code\":\"ABC\",\"count\":3,\"at\":\"2026-11-17T12:00:00Z\",\"extra\":{\"v\":6.10}}"),
                Probe.class);

        assertThat(body.value().code()).isEqualTo("ABC");
        assertThat(body.value().at()).isEqualTo(Instant.parse("2026-11-17T12:00:00Z"));
        assertThat(body.value().extra().get("v").decimalValue()).isEqualTo(new BigDecimal("6.10"));
        assertThat(body.tree().get("count").asInt()).isEqualTo(3);
    }

    @Test
    void beanValidationViolationsAreFieldErrorsWithFixedMessages() {
        ErrorResponseException failure = refused("{\"code\":\"" + SENTINEL + "\",\"count\":11}");

        assertThat(errors(failure))
                .containsExactly(
                        new Problems.FieldError("code", "must be capital letters"),
                        new Problems.FieldError("count", "is too big"));
        assertNoSentinel(failure);
    }

    @Test
    void aMissingRequiredFieldIsAFieldError() {
        assertThat(errors(refused("{}"))).containsExactly(new Problems.FieldError("code", "is required"));
    }

    @Test
    void aWrongTypeNamesTheFieldOnly() {
        ErrorResponseException failure = refused("{\"code\":\"ABC\",\"at\":\"" + SENTINEL + "\"}");

        assertThat(errors(failure)).containsExactly(new Problems.FieldError("at", JsonRequestReader.WRONG_TYPE));
        assertNoSentinel(failure);
    }

    @Test
    void aFractionForAWholeNumberIsAWrongTypeNotTruncated() {
        for (String count : List.of("4.7", "4.0", "1e0")) {
            assertThat(errors(refused("{\"code\":\"ABC\",\"count\":" + count + "}")))
                    .as(count)
                    .containsExactly(new Problems.FieldError("count", JsonRequestReader.WRONG_TYPE));
        }
    }

    @Test
    void unknownMembersAreFieldErrorsAndOddNamesAreNotEchoed() {
        ErrorResponseException failure = refused("{\"code\":\"ABC\",\"patientName\":1,\"" + SENTINEL + "\":2}");

        assertThat(errors(failure))
                .containsExactly(
                        new Problems.FieldError("body", JsonRequestReader.UNKNOWN_FIELD),
                        new Problems.FieldError("patientName", JsonRequestReader.UNKNOWN_FIELD));
        assertNoSentinel(failure);
    }

    @Test
    void bodiesThatAreNotJsonObjectsOrTooLargeAreMalformed() {
        for (String body : List.of(
                SENTINEL,
                "[\"" + SENTINEL + "\"]",
                "{\"code\": " + SENTINEL,
                "",
                "{\"code\":\"" + "A".repeat(JsonRequestReader.MAX_BODY_BYTES) + "\"}")) {
            ErrorResponseException failure = refused(body);

            assertThat(failure.getBody().getDetail()).isEqualTo(Problems.MALFORMED_DETAIL);
            assertThat(errors(failure)).isEmpty();
            assertThat(failure.getCause()).isNull();
            assertNoSentinel(failure);
        }
    }

    // ---- hostile bodies: bounded work, fast 400, nothing echoed ----

    @Test
    void numbersWithHugeExponentsAreRefusedFast() {
        for (String number : List.of(
                "1e1000000000",
                "1e-1000000000",
                "1e999999999",
                "-1e-999999999",
                "-7.5E+999999999",
                "1e30",
                "1e-51",
                "1" + "0".repeat(30),
                "0." + "0".repeat(50) + "1")) {
            assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
                ErrorResponseException failure = refused(
                        "{\"code\":\"ABC\",\"extra\":{\"value\":" + number + ",\"note\":\"" + SENTINEL + "\"}}");

                assertThat(errors(failure))
                        .as(number)
                        .containsExactly(new Problems.FieldError("extra", JsonRequestReader.NUMBER_OUT_OF_BOUNDS));
                assertThat(String.valueOf(failure.getBody())).doesNotContain(number);
                assertNoSentinel(failure);
            });
        }
    }

    @Test
    void numbersWithTooManyIntegerOrSignificantDigitsAreRefused() {
        ErrorResponseException failure = refused("{\"code\":\"ABC\",\"extra\":{\"value\":0." + "1".repeat(101) + "}}");

        assertThat(errors(failure))
                .containsExactly(new Problems.FieldError("extra", JsonRequestReader.NUMBER_OUT_OF_BOUNDS));
    }

    @Test
    void normalNumbersAtTheBoundsAreAccepted() {
        JsonRequestReader.Body<Probe> body = reader.read(
                stream("{\"code\":\"ABC\",\"extra\":{\"a\":1e29,\"b\":1e-50,\"c\":0." + "1".repeat(50) + ",\"d\":-"
                        + "9".repeat(30) + ".5}}"),
                Probe.class);

        assertThat(body.value().extra().get("a").decimalValue()).isEqualByComparingTo(new BigDecimal("1e29"));
    }

    /**
     * The check itself, on both sides of each bound (plan M2.16). The acceptance boundary is 30 digits before the
     * point and 50 after it, 80 significant digits. The 100-digit cap is redundant for a non-zero number: the first
     * two bounds already allow at most 80. Only the scale-only cases ({@code 1e-51}, 30 + 51 digits) tell the scale
     * bound apart; {@code 1e1000000000} and 31 integer digits are refused by the integer-digit bound as well.
     */
    @Test
    void theCheckRefusesEachBoundAndAcceptsTheBoundary() {
        String thirty = "9".repeat(30);
        assertThat(within(thirty + "." + "9".repeat(50))).as("30 + 50 digits").isTrue();
        assertThat(within("1e-50")).as("scale 50").isTrue();
        assertThat(within("0")).as("zero").isTrue();
        assertThat(within("1e1000000000")).as("a huge exponent").isFalse();
        assertThat(within("1e-51")).as("scale 51, one digit (scale bound only)").isFalse();
        assertThat(within("9".repeat(31)))
                .as("31 integer digits (integer bound only)")
                .isFalse();
        assertThat(within(thirty + "." + "9".repeat(51)))
                .as("30 + 51 digits (scale bound only)")
                .isFalse();
    }

    private static boolean within(String number) {
        return JsonRequestReader.numberWithinBounds(DecimalNode.valueOf(new BigDecimal(number)));
    }

    @Test
    void longNumbersDeepNestingAndHugeArraysAreRefusedFast() {
        List<String> bodies = List.of(
                "{\"code\":\"ABC\",\"count\":" + "9".repeat(10_000) + "}",
                "{\"code\":\"ABC\",\"extra\":" + "[".repeat(30) + "1" + "]".repeat(30) + "}",
                "{\"code\":\"ABC\",\"extra\":" + "{\"a\":".repeat(30) + "1" + "}".repeat(30) + "}",
                "{\"code\":\"ABC\",\"extra\":[" + "0,".repeat(5_000) + "0]}",
                "{\"code\":\"ABC\",\"extra\":[" + "0,".repeat(1_000) + "0]}");
        for (String body : bodies) {
            assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
                ErrorResponseException failure = refused(body);

                assertThat(failure.getBody().getDetail()).isEqualTo(Problems.TOO_COMPLEX_DETAIL);
                assertThat(errors(failure)).isEmpty();
                assertThat(String.valueOf(failure.getBody())).doesNotContain("99999");
                assertThat(failure.getCause()).isNull();
            });
        }
    }

    @Test
    void nestingAndArraysWithinTheLimitsAreAccepted() {
        reader.read(stream("{\"code\":\"ABC\",\"extra\":" + "[".repeat(15) + "1" + "]".repeat(15) + "}"), Probe.class);
        reader.read(stream("{\"code\":\"ABC\",\"extra\":[" + "0,".repeat(900) + "0]}"), Probe.class);
    }

    private ErrorResponseException refused(String json) {
        ErrorResponseException failure =
                catchThrowableOfType(ErrorResponseException.class, () -> reader.read(stream(json), Probe.class));
        assertThat(failure).as(json.length() > 80 ? "large body" : json).isNotNull();
        assertThat(failure.getStatusCode().value()).isEqualTo(400);
        return failure;
    }

    @SuppressWarnings("unchecked")
    private static List<Problems.FieldError> errors(ErrorResponseException failure) {
        return (List<Problems.FieldError>) failure.getBody().getProperties().get("errors");
    }

    private static void assertNoSentinel(ErrorResponseException failure) {
        assertThat(String.valueOf(failure.getMessage())).doesNotContain("SENTINEL");
        assertThat(String.valueOf(failure.getBody())).doesNotContain("SENTINEL");
        assertThat(failure.getCause()).isNull();
    }

    private static ByteArrayInputStream stream(String json) {
        return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
    }
}

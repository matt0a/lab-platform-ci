package gy.gov.moh.nphrl.labplatform.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import gy.gov.moh.nphrl.labplatform.shared.KeysetCursor.Direction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.ErrorResponseException;

/**
 * {@link KeysetCursor} (plan M1.9): a position in a list, written as base64url of a small JSON object. Every refused
 * form is a 400 Problem Details field error on {@code cursor} that never quotes the submitted text.
 */
class KeysetCursorTest {

    /** A UUIDv7 as the database holds them (48 bits of milliseconds, version 7, RFC variant). */
    private static final UUID ID = UUID.fromString("019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b");

    /** Microsecond precision, as {@code timestamptz} stores it. */
    private static final Instant AT = Instant.parse("2026-11-30T14:05:09.123456Z");

    private static final String SENTINEL = "P-7F3K9Q";

    @Test
    void anAfterCursorRoundTrips() {
        KeysetCursor cursor = KeysetCursor.after(AT, ID);

        KeysetCursor decoded = KeysetCursor.decode(cursor.encode());

        assertThat(decoded).isEqualTo(cursor);
        assertThat(decoded.at()).isEqualTo(AT);
        assertThat(decoded.id()).isEqualTo(ID);
        assertThat(decoded.direction()).isEqualTo(Direction.AFTER);
    }

    @Test
    void aBeforeCursorRoundTrips() {
        KeysetCursor cursor = KeysetCursor.before(AT, ID);

        assertThat(KeysetCursor.decode(cursor.encode())).isEqualTo(cursor);
        assertThat(KeysetCursor.decode(cursor.encode()).direction()).isEqualTo(Direction.BEFORE);
    }

    @Test
    void timesOfEveryPrecisionRoundTrip() {
        for (String time : List.of(
                "2026-11-30T14:05:09Z",
                "2026-11-30T14:05:09.100Z",
                "2026-11-30T14:05:09.000001Z",
                "2026-11-30T14:05:09.123456789Z",
                "0001-01-01T00:00:00Z",
                "9999-12-31T23:59:59.999999Z")) {
            KeysetCursor cursor = KeysetCursor.after(Instant.parse(time), ID);

            assertThat(KeysetCursor.decode(cursor.encode())).as(time).isEqualTo(cursor);
        }
    }

    @Test
    void anyWellFormedUuidIsAPosition() {
        // Production ids are UUIDv7; test fixtures also insert random (version 4) ids. The cursor is only a position.
        UUID random = UUID.fromString("3f2a9c1e-5b7d-4e8f-9a0b-1c2d3e4f5a6b");

        assertThat(KeysetCursor.decode(KeysetCursor.before(AT, random).encode()).id())
                .isEqualTo(random);
    }

    @Test
    void theTextIsUnpaddedBase64UrlOfTheDocumentedJson() {
        String text = KeysetCursor.after(AT, ID).encode();

        assertThat(text).matches("[A-Za-z0-9_-]+");
        assertThat(new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8))
                .isEqualTo("{\"v\":1,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09.123456Z\","
                        + "\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}");
        assertThat(json(KeysetCursor.before(AT, ID).encode())).contains("\"dir\":\"before\"");
        assertThat(text.length()).isLessThanOrEqualTo(KeysetCursor.MAX_LENGTH);
    }

    @Test
    void theLongestCursorFitsTheLengthLimit() {
        String text = KeysetCursor.before(Instant.parse("9999-12-31T23:59:59.999999999Z"), ID)
                .encode();

        assertThat(text.length()).isLessThanOrEqualTo(KeysetCursor.MAX_LENGTH);
        assertThat(KeysetCursor.decode(text).at()).isEqualTo(Instant.parse("9999-12-31T23:59:59.999999999Z"));
    }

    @Test
    void theSameCursorAlwaysHasTheSameText() {
        assertThat(KeysetCursor.after(AT, ID).encode())
                .isEqualTo(KeysetCursor.after(AT, ID).encode())
                .isNotEqualTo(KeysetCursor.before(AT, ID).encode());
    }

    @Test
    void aCursorNeedsEveryPart() {
        assertThatThrownBy(() -> KeysetCursor.after(null, ID)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> KeysetCursor.after(AT, null)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new KeysetCursor(AT, ID, null)).isInstanceOf(NullPointerException.class);
    }

    @Test
    void aTimeOutsideTheStorableYearsCannotBeACursor() {
        Instant earliest = Instant.parse("0001-01-01T00:00:00Z");
        Instant latest = Instant.parse("9999-12-31T23:59:59.999999999Z");

        assertThatThrownBy(() -> KeysetCursor.after(earliest.minusNanos(1), ID))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KeysetCursor.before(latest.plusNanos(1), ID))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KeysetCursor.after(Instant.MAX, ID)).isInstanceOf(IllegalArgumentException.class);
        assertThat(KeysetCursor.after(earliest, ID).at()).isEqualTo(earliest);
        assertThat(KeysetCursor.before(latest, ID).at()).isEqualTo(latest);
    }

    /** M1-U4 privacy review, note 1: lists ask {@code holds} before building a cursor from a boundary row. */
    @Test
    void holdsIsTrueExactlyForTheTimesACursorAccepts() {
        Instant earliest = Instant.parse("0001-01-01T00:00:00Z");
        Instant latest = Instant.parse("9999-12-31T23:59:59.999999999Z");

        assertThat(KeysetCursor.holds(earliest)).isTrue();
        assertThat(KeysetCursor.holds(latest)).isTrue();
        assertThat(KeysetCursor.holds(AT)).isTrue();
        assertThat(KeysetCursor.holds(earliest.minusNanos(1))).isFalse();
        assertThat(KeysetCursor.holds(Instant.parse("0000-06-01T00:00:00Z"))).isFalse();
        assertThat(KeysetCursor.holds(latest.plusNanos(1))).isFalse();
        assertThat(KeysetCursor.holds(Instant.MIN)).isFalse();
        assertThat(KeysetCursor.holds(Instant.MAX)).isFalse();
    }

    /**
     * M1-U5 review round 1, finding 1: the lists read a cursor's time at the database's precision, truncated to the
     * microsecond (never rounded: {@code .123456999} is {@code .123456}), whatever fraction a forged cursor carries; a
     * time already in microseconds is unchanged, and so are the extreme times.
     */
    @Test
    void theTimeAtMicrosecondsTruncatesAnyFinerFraction() {
        Instant micros = Instant.parse("2026-11-30T14:05:09.123456Z");
        for (int nanos : List.of(0, 100, 499, 500, 789, 999)) {
            Instant at = micros.plusNanos(nanos);

            assertThat(KeysetCursor.after(at, ID).atMicroseconds())
                    .as("%d ns", nanos)
                    .isEqualTo(micros);
            assertThat(KeysetCursor.before(at, ID).atMicroseconds())
                    .as("%d ns", nanos)
                    .isEqualTo(micros);
        }
        Instant earliest = Instant.parse("0001-01-01T00:00:00Z");
        Instant latest = Instant.parse("9999-12-31T23:59:59.999999999Z");
        assertThat(KeysetCursor.after(earliest, ID).atMicroseconds()).isEqualTo(earliest);
        assertThat(KeysetCursor.after(latest, ID).atMicroseconds())
                .isEqualTo(Instant.parse("9999-12-31T23:59:59.999999Z"));
        // The cursor itself, and so its text, keeps the time it was given.
        KeysetCursor forged = KeysetCursor.after(micros.plusNanos(789), ID);
        assertThat(KeysetCursor.decode(forged.encode()).at()).isEqualTo(micros.plusNanos(789));
    }

    // ---- Refused forms --------------------------------------------------------------------------------------

    @Test
    void aMissingOrEmptyCursorIsRefused() {
        assertMalformed(null);
        assertMalformed("");
    }

    @ParameterizedTest
    @ValueSource(strings = {"!!!!", "abc$", "ab cd", "a", "abcde", "eyJ2IjoxfQ=x", "%7B%7D"})
    void textThatIsNotBase64UrlIsRefused(String text) {
        assertMalformed(text);
    }

    @Test
    void standardBase64AlphabetIsRefused() {
        // '+' and '/' belong to the standard alphabet, not the URL-safe one the cursor uses.
        assertMalformed("ab+/");
    }

    @Test
    void aPaddedCursorIsRefused() {
        String text = KeysetCursor.after(AT, ID).encode();
        String padded = text + "=".repeat((4 - text.length() % 4) % 4);
        if (padded.equals(text)) {
            padded = text + "====";
        }

        assertMalformed(padded);
    }

    @Test
    void aTruncatedCursorIsRefusedAtEveryLength() {
        String text = KeysetCursor.after(AT, ID).encode();

        for (int length = 1; length < text.length(); length++) {
            assertMalformed(text.substring(0, length));
        }
    }

    @Test
    void aCursorWithExtraTextIsRefused() {
        String text = KeysetCursor.after(AT, ID).encode();

        assertMalformed(text + "A");
        assertMalformed(text + "AAAA");
        assertMalformed("A" + text);
    }

    @Test
    void aTooLongCursorIsRefusedBeforeDecoding() {
        assertMalformed("A".repeat(KeysetCursor.MAX_LENGTH + 1));
        assertMalformed(encode("{\"v\":1,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"" + ID
                + "\",\"pad\":\"" + "x".repeat(KeysetCursor.MAX_LENGTH) + "\"}"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "not json",
                "[]",
                "\"text\"",
                "1",
                "null",
                "{}",
                // Each part missing.
                "{\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"dir\":\"after\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\"}",
                // An extra member (a cursor never carries anything else, such as an identifier).
                "{\"v\":1,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\","
                        + "\"code\":\"P-7F3K9Q\"}",
                // Wrong types or values.
                "{\"v\":\"1\",\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1.0,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":true,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"dir\":\"sideways\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"dir\":\"AFTER\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"dir\":1,\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"dir\":\"after\",\"at\":\"yesterday\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"dir\":\"after\",\"at\":\"2026-11-30\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09-04:00\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"dir\":\"after\",\"at\":1764511509,\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"dir\":\"after\",\"at\":\"+10000-01-01T00:00:00Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"dir\":\"after\",\"at\":\"-0001-01-01T00:00:00Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"not-a-uuid\"}",
                "{\"v\":1,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"1-2-3-4-5\"}",
                "{\"v\":1,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019A2B3C-4D5E-7F60-8A1B-2C3D4E5F6A7B\"}",
                "{\"v\":1,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":42}",
                // Not the canonical text: other member order, white space, a time written differently.
                "{\"dir\":\"after\",\"v\":1,\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\": 1,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09.000Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}",
                "{\"v\":1,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"} ",
                // A repeated member.
                "{\"v\":1,\"dir\":\"after\",\"dir\":\"before\",\"at\":\"2026-11-30T14:05:09Z\","
                        + "\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}"
            })
    void aDocumentThatIsNotACursorIsRefused(String json) {
        assertMalformed(encode(json));
    }

    @Test
    void theCanonicalDocumentIsAccepted() {
        // The positive twin of the refused documents above, so they are refused for the stated reason only.
        KeysetCursor decoded = KeysetCursor.decode(
                encode(
                        "{\"v\":1,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}"));

        assertThat(decoded).isEqualTo(KeysetCursor.after(Instant.parse("2026-11-30T14:05:09Z"), ID));
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 2, 99, -1})
    void aCursorOfAnotherVersionIsRefusedAsOutOfDate(int version) {
        String text = encode(
                "{\"v\":" + version
                        + ",\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-4d5e-7f60-8a1b-2c3d4e5f6a7b\"}");

        ErrorResponseException failure = refused(text);

        assertProblemShape(failure, KeysetCursor.OUT_OF_DATE_MESSAGE);
    }

    @Test
    void anOtherVersionWithAnyOtherShapeIsStillOutOfDate() {
        // A later version may change every other member; the version decides first.
        ErrorResponseException failure = refused(encode("{\"v\":2,\"after\":[\"2026-11-30\",7]}"));

        assertProblemShape(failure, KeysetCursor.OUT_OF_DATE_MESSAGE);
    }

    // ---- The Problem Details answer -------------------------------------------------------------------------

    @Test
    void aRefusalIsA400ProblemWithOneFieldErrorOnCursor() {
        ErrorResponseException failure = refused("not a cursor");

        assertProblemShape(failure, KeysetCursor.INVALID_MESSAGE);
        // Problems' shape: no type (rendered as about:blank), only the errors property, no cause.
        assertThat(failure.getBody().getType()).isNull();
        assertThat(failure.getBody().getProperties()).containsOnlyKeys("errors");
        assertThat(failure.getCause()).isNull();
    }

    @Test
    void aRefusalNeverQuotesTheSubmittedText() {
        String withSentinel = encode("{\"v\":1,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"019a2b3c-"
                + "4d5e-7f60-8a1b-2c3d4e5f6a7b\",\"code\":\"" + SENTINEL + "\"}");
        String wrongVersionWithSentinel = encode("{\"v\":7,\"code\":\"" + SENTINEL + "\"}");

        for (String text : List.of(withSentinel, wrongVersionWithSentinel, SENTINEL, "x" + SENTINEL)) {
            ErrorResponseException failure = refused(text);

            assertThat(String.valueOf(failure.getBody()))
                    .doesNotContain(SENTINEL)
                    .doesNotContain(text);
            assertThat(String.valueOf(failure.getMessage())).doesNotContain(SENTINEL);
            assertThat(failure.getCause()).isNull();
        }
    }

    @Test
    void aCursorHoldsOnlyItsPosition() {
        String json = json(KeysetCursor.after(AT, ID).encode());

        assertThat(json.replaceAll("\"[^\"]*\"", "S")).isEqualTo("{S:1,S:S,S:S,S:S}");
        assertThat(KeysetCursor.after(AT, ID).toString()).doesNotContain("P-");
    }

    // ---- The collecting form, for query parsers (M1.10) -------------------------------------------------------

    @Test
    void theCollectingFormReturnsTheCursorAndAddsNoError() {
        List<Problems.FieldError> errors = new java.util.ArrayList<>();

        KeysetCursor decoded = KeysetCursor.decode(KeysetCursor.before(AT, ID).encode(), errors);

        assertThat(decoded).isEqualTo(KeysetCursor.before(AT, ID));
        assertThat(errors).isEmpty();
    }

    @Test
    void theCollectingFormAddsTheSameFieldErrorsAsTheThrowingForm() {
        String outOfDate = encode("{\"v\":2,\"dir\":\"after\",\"at\":\"2026-11-30T14:05:09Z\",\"id\":\"" + ID + "\"}");
        String truncated = KeysetCursor.after(AT, ID).encode().substring(0, 20);

        for (String text : java.util.Arrays.asList(null, "", "not a cursor", truncated, outOfDate, SENTINEL)) {
            List<Problems.FieldError> errors = new java.util.ArrayList<>(
                    List.of(new Problems.FieldError("size", "must be a whole number from 1 to 200")));

            KeysetCursor decoded = KeysetCursor.decode(text, errors);

            assertThat(decoded).isNull();
            assertThat(errors)
                    .containsExactlyElementsOf(List.of(
                            new Problems.FieldError("size", "must be a whole number from 1 to 200"),
                            errors(refused(text)).getFirst()));
            assertThat(errors.toString()).doesNotContain(SENTINEL);
        }
    }

    // ---- Helpers --------------------------------------------------------------------------------------------

    private static void assertMalformed(String text) {
        assertProblemShape(refused(text), KeysetCursor.INVALID_MESSAGE);
    }

    private static void assertProblemShape(ErrorResponseException failure, String message) {
        assertThat(failure.getStatusCode().value()).isEqualTo(400);
        assertThat(failure.getBody().getStatus()).isEqualTo(400);
        assertThat(failure.getBody().getTitle()).isEqualTo(Problems.INVALID_TITLE);
        assertThat(failure.getBody().getDetail()).isEqualTo(Problems.INVALID_DETAIL);
        assertThat(errors(failure)).containsExactly(new Problems.FieldError(KeysetCursor.FIELD, message));
    }

    private static ErrorResponseException refused(String text) {
        ErrorResponseException failure =
                catchThrowableOfType(ErrorResponseException.class, () -> KeysetCursor.decode(text));
        assertThat(failure)
                .as("refused: %s", text == null ? "null" : "a submitted cursor")
                .isNotNull();
        return failure;
    }

    @SuppressWarnings("unchecked")
    private static List<Problems.FieldError> errors(ErrorResponseException failure) {
        return (List<Problems.FieldError>) failure.getBody().getProperties().get("errors");
    }

    private static String encode(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static String json(String text) {
        return new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8);
    }
}

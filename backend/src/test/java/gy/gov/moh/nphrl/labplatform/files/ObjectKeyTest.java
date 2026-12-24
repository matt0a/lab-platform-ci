package gy.gov.moh.nphrl.labplatform.files;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Object keys (plan M2.12): every refused form named by the plan, each with its fixed message (which never repeats the
 * refused value), and the accepted forms, including the boundaries. The content-type rule every adapter applies at put
 * ({@link StoredObject#requireValidContentType}) and the copies {@link StoredObject} makes are checked here too.
 */
class ObjectKeyTest {

    static Stream<Arguments> refusedKeys() {
        return Stream.of(
                Arguments.of("", ObjectKey.EMPTY),
                Arguments.of(".", ObjectKey.DOT_SEGMENT),
                Arguments.of("..", ObjectKey.DOT_SEGMENT),
                Arguments.of("a/.", ObjectKey.DOT_SEGMENT),
                Arguments.of("a/../b", ObjectKey.DOT_SEGMENT),
                Arguments.of("./a", ObjectKey.DOT_SEGMENT),
                Arguments.of("../a", ObjectKey.DOT_SEGMENT),
                Arguments.of("a//b", ObjectKey.EMPTY_SEGMENT),
                Arguments.of("/a", ObjectKey.SLASH_AT_AN_END),
                Arguments.of("a/", ObjectKey.SLASH_AT_AN_END),
                Arguments.of("/", ObjectKey.SLASH_AT_AN_END),
                Arguments.of("//", ObjectKey.SLASH_AT_AN_END),
                Arguments.of("a\\b", ObjectKey.CHARACTERS),
                Arguments.of("..\\a", ObjectKey.CHARACTERS),
                Arguments.of("Micro/imports/x", ObjectKey.CHARACTERS),
                Arguments.of("micro/imports/X", ObjectKey.CHARACTERS),
                Arguments.of("micro imports", ObjectKey.CHARACTERS),
                Arguments.of("micro:imports", ObjectKey.CHARACTERS),
                Arguments.of("micro/imports/é", ObjectKey.CHARACTERS),
                Arguments.of("micro/\u0000/x", ObjectKey.CHARACTERS),
                Arguments.of("micro/imports/x\n", ObjectKey.CHARACTERS),
                Arguments.of("~/x", ObjectKey.CHARACTERS),
                Arguments.of("a".repeat(ObjectKey.MAX_LENGTH + 1), ObjectKey.TOO_LONG),
                Arguments.of("a/".repeat(256) + "a", ObjectKey.TOO_LONG),
                // Pre-review additions (14 Dec 2026): forms that alias on Windows or fail on Linux.
                Arguments.of("a".repeat(ObjectKey.MAX_SEGMENT_LENGTH + 1), ObjectKey.SEGMENT_TOO_LONG),
                Arguments.of(
                        "micro/" + "b".repeat(ObjectKey.MAX_SEGMENT_LENGTH + 1) + "/x", ObjectKey.SEGMENT_TOO_LONG),
                Arguments.of("a.", ObjectKey.TRAILING_DOT),
                Arguments.of("a..", ObjectKey.TRAILING_DOT),
                Arguments.of("...", ObjectKey.TRAILING_DOT),
                Arguments.of("micro./x", ObjectKey.TRAILING_DOT),
                Arguments.of("micro/imports/x.", ObjectKey.TRAILING_DOT),
                Arguments.of("x/...", ObjectKey.TRAILING_DOT),
                Arguments.of("con", ObjectKey.DEVICE_NAME),
                Arguments.of("prn", ObjectKey.DEVICE_NAME),
                Arguments.of("aux", ObjectKey.DEVICE_NAME),
                Arguments.of("nul", ObjectKey.DEVICE_NAME),
                Arguments.of("com0", ObjectKey.DEVICE_NAME),
                Arguments.of("com1", ObjectKey.DEVICE_NAME),
                Arguments.of("com9", ObjectKey.DEVICE_NAME),
                Arguments.of("lpt0", ObjectKey.DEVICE_NAME),
                Arguments.of("lpt1", ObjectKey.DEVICE_NAME),
                Arguments.of("lpt9", ObjectKey.DEVICE_NAME),
                Arguments.of("nul.txt", ObjectKey.DEVICE_NAME),
                Arguments.of("com1.tar.gz", ObjectKey.DEVICE_NAME),
                Arguments.of("micro/con/x", ObjectKey.DEVICE_NAME),
                Arguments.of("micro/imports/aux.csv", ObjectKey.DEVICE_NAME));
    }

    @Test
    void eachNewRuleHasItsOwnTextAndNoneRepeatsTheValue() {
        assertThat(List.of(
                        ObjectKey.EMPTY,
                        ObjectKey.TOO_LONG,
                        ObjectKey.CHARACTERS,
                        ObjectKey.SLASH_AT_AN_END,
                        ObjectKey.EMPTY_SEGMENT,
                        ObjectKey.DOT_SEGMENT,
                        ObjectKey.SEGMENT_TOO_LONG,
                        ObjectKey.TRAILING_DOT,
                        ObjectKey.DEVICE_NAME))
                .doesNotHaveDuplicates();
        assertThatThrownBy(() -> new ObjectKey("micro/p-7f3k9q./x"))
                .hasMessage(ObjectKey.TRAILING_DOT)
                .message()
                .doesNotContain("7f3k9q");
        assertThatThrownBy(() -> new ObjectKey("micro/nul.p-7f3k9q"))
                .hasMessage(ObjectKey.DEVICE_NAME)
                .message()
                .doesNotContain("7f3k9q");
    }

    @ParameterizedTest
    @MethodSource("refusedKeys")
    void refusesEveryFormThePlanNames(String value, String message) {
        assertThatThrownBy(() -> new ObjectKey(value))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(message);
        assertThatThrownBy(() -> ObjectKey.of(value)).hasMessage(message);
    }

    @Test
    void theRefusalNeverRepeatsTheValue() {
        String marker = "micro/P-7F3K9Q/x";
        assertThatThrownBy(() -> new ObjectKey(marker))
                .hasMessage(ObjectKey.CHARACTERS)
                .message()
                .doesNotContain("7F3K9Q");
    }

    @Test
    void refusesNull() {
        assertThatThrownBy(() -> new ObjectKey(null)).isInstanceOf(NullPointerException.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "a",
                "0",
                "-",
                "_",
                "a.b",
                ".a",
                "..a",
                "a..b",
                // Near-misses of the device-name rule: ordinary names.
                "console",
                "nul0",
                "com10",
                "lpt10",
                "conx",
                "con-x",
                "auxiliary",
                "prnt.csv",
                ".con",
                "x/console/y",
                "staging",
                "objects/x",
                "staging/x",
                "micro/imports/0193b7e2-5f0c-7a41-9d3e-2b8c4f6a1e07",
                "haem-chem/exports/0193b7e2-5f0c-7a41-9d3e-2b8c4f6a1e07.csv",
                "serology/a_b/c-d/e.f/g"
            })
    void acceptsKeysOfTheAlphabetInSegments(String value) {
        assertThat(new ObjectKey(value).value()).isEqualTo(value);
        assertThat(ObjectKey.of(value)).isEqualTo(new ObjectKey(value));
    }

    @Test
    void acceptsTheLongestKeyAndTheLongestSegment() {
        String longestSegment = "a".repeat(ObjectKey.MAX_SEGMENT_LENGTH);
        assertThat(new ObjectKey(longestSegment).value()).hasSize(255);
        // 512 characters with every segment at most 255: 255 + "/" + 254 + "/" + 1.
        String longest = longestSegment + "/" + "a".repeat(ObjectKey.MAX_SEGMENT_LENGTH - 1) + "/b";
        assertThat(longest).hasSize(ObjectKey.MAX_LENGTH);
        assertThat(new ObjectKey(longest).value()).isEqualTo(longest);
        assertThatThrownBy(() -> new ObjectKey(longestSegment + "/" + longestSegment + "a"))
                .as("the last segment has 256 characters")
                .hasMessage(ObjectKey.SEGMENT_TOO_LONG);
        String segmented = "a/".repeat(255) + "aa";
        assertThat(segmented).hasSize(512);
        assertThat(new ObjectKey(segmented).value()).isEqualTo(segmented);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "text/csv",
                "application/pdf",
                "application/octet-stream",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "image/svg+xml"
            })
    void acceptsLowerCaseMediaTypes(String contentType) {
        assertThat(StoredObject.requireValidContentType(contentType)).isEqualTo(contentType);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "text",
                "text/",
                "/csv",
                "Text/CSV",
                "text/csv; charset=utf-8",
                "text/csv\n",
                "text/csv/x",
                "-text/csv"
            })
    void refusesOtherContentTypes(String contentType) {
        assertThatThrownBy(() -> StoredObject.requireValidContentType(contentType))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage(StoredObject.INVALID_CONTENT_TYPE);
    }

    @Test
    void refusesAContentTypeLongerThanTheLimit() {
        String longest = "application/" + "x".repeat(StoredObject.MAX_CONTENT_TYPE_LENGTH - "application/".length());
        assertThat(longest).hasSize(StoredObject.MAX_CONTENT_TYPE_LENGTH);
        assertThat(StoredObject.requireValidContentType(longest)).isEqualTo(longest);
        assertThatThrownBy(() -> StoredObject.requireValidContentType(longest + "x"))
                .hasMessage(StoredObject.INVALID_CONTENT_TYPE);
    }

    @Test
    void aStoredObjectCopiesItsContentInAndOutAndNeverPrintsIt() throws Exception {
        byte[] content = {1, 2, 3};
        StoredObject stored = new StoredObject("application/octet-stream", content);
        content[0] = 9;
        assertThat(stored.content()).containsExactly(1, 2, 3);
        stored.content()[1] = 9;
        assertThat(stored.content()).containsExactly(1, 2, 3);
        assertThat(stored.length()).isEqualTo(3);
        try (var stream = stored.openStream()) {
            assertThat(stream.readAllBytes()).containsExactly(1, 2, 3);
        }
        assertThat(stored).isEqualTo(new StoredObject("application/octet-stream", new byte[] {1, 2, 3}));
        assertThat(stored).hasSameHashCodeAs(new StoredObject("application/octet-stream", new byte[] {1, 2, 3}));
        assertThat(stored).isNotEqualTo(new StoredObject("text/csv", new byte[] {1, 2, 3}));
        assertThat(stored.toString()).isEqualTo("StoredObject[contentType=application/octet-stream, length=3]");
    }
}

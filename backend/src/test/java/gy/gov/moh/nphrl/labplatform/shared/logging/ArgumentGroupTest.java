package gy.gov.moh.nphrl.labplatform.shared.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.event.KeyValuePair;

/**
 * The group rule of {@link RedactedEvent#safe} (code review of M2-U2a, round 2, finding 1): what is printed of an
 * event's arguments and key-value values is either all of them whole or none. Every token kind is given to the rule
 * directly ({@link RedactedEvent#grouped}), including the two that real values cannot reach today
 * ({@link SafeText#RENDERING_FAILED} since correction 2 walks JDK containers only, and {@link SafeText#TO_STRING_FAILED}
 * for an argument of a listed JDK value class). The neighbour is the rest of an accession number. All values are
 * synthetic, from the marker registry.
 */
class ArgumentGroupTest {

    private static final SyntheticMarkers.Marker VALUE = SyntheticMarkers.IdentifierShaped.ACCESSION;

    /**
     * A type that is not on {@link SafeText#LISTED} (a record of this test), so it is printed by its identity: its data
     * is hidden. ({@code StringBuilder} is listed: it is printed through its own text.)
     */
    record Carrier(String text) {}

    /** {@code NPHRL-}, the part a withheld or hidden argument would have held. */
    private static String head() {
        return SafeTextTest.head(VALUE, 6);
    }

    /** {@code 261208-0012}, the neighbour's part. */
    private static String tail() {
        return SafeTextTest.tail(VALUE, 6);
    }

    private static SafeText.Rendered printed(String text) {
        return new SafeText.Rendered(text, false, false);
    }

    private static SafeText.Rendered withheld(String token) {
        return new SafeText.Rendered(token, true, false);
    }

    // ---- A token for the whole argument: the rule always applies ----

    @ParameterizedTest
    @ValueSource(strings = {SafeText.TOO_LONG, SafeText.RENDERING_FAILED, SafeText.TO_STRING_FAILED})
    void aWithheldArgumentWithholdsItsNeighbourOnEitherSide(String token) {
        String right = RedactedEvent.grouped(
                        "{}{}", new SafeText.Rendered[] {withheld(token), printed(tail())}, null, null)
                .message();
        String left = RedactedEvent.grouped(
                        "{}{}", new SafeText.Rendered[] {printed(head()), withheld(token)}, null, null)
                .message();

        assertThat(right.equals(token + SafeText.WITH_A_WITHHELD_ONE))
                .as("withheld, then its neighbour")
                .isTrue();
        assertThat(left.equals(SafeText.WITH_A_WITHHELD_ONE + token))
                .as("the neighbour, then withheld")
                .isTrue();
        MarkerAssertions.lacksFragments(right + left, VALUE, 3);
    }

    @Test
    void theRuleKeepsThePatternsOwnTextAndAppliesWhereverTheWithheldOneStands() {
        SafeText.Rendered[] arguments = {printed(head()), printed(tail()), withheld(SafeText.TOO_LONG)};

        String message =
                RedactedEvent.grouped("a {} b {} c {} d", arguments, null, null).message();

        assertThat(message)
                .isEqualTo("a " + SafeText.WITH_A_WITHHELD_ONE + " b " + SafeText.WITH_A_WITHHELD_ONE + " c "
                        + SafeText.TOO_LONG + " d");
    }

    @Test
    void aWithheldKeyValueValueWithholdsTheArgumentsAndTheOtherValues() {
        List<KeyValuePair> pairs = List.of(new KeyValuePair("first", "v"), new KeyValuePair("second", "v"));
        List<SafeText.Rendered> values = List.of(printed(tail()), withheld(SafeText.TOO_LONG));

        RedactedEvent.Safe safe =
                RedactedEvent.grouped("{}", new SafeText.Rendered[] {printed(head())}, new ArrayList<>(pairs), values);

        assertThat(safe.message()).isEqualTo(SafeText.WITH_A_WITHHELD_ONE);
        assertThat(safe.pairs()).extracting(pair -> pair.key).containsExactly("first", "second");
        assertThat(safe.pairs())
                .extracting(pair -> pair.value)
                .containsExactly(SafeText.WITH_A_WITHHELD_ONE, SafeText.TOO_LONG);
    }

    @Test
    void aWithheldArgumentWithholdsTheKeyValueValues() {
        List<KeyValuePair> pairs = List.of(new KeyValuePair("first", "v"));

        RedactedEvent.Safe safe = RedactedEvent.grouped(
                "{}",
                new SafeText.Rendered[] {withheld(SafeText.TOO_LONG)},
                new ArrayList<>(pairs),
                List.of(printed(tail())));

        assertThat(safe.pairs()).extracting(pair -> pair.value).containsExactly(SafeText.WITH_A_WITHHELD_ONE);
    }

    @Test
    void withNothingWithheldEverythingIsPrintedWhole() {
        RedactedEvent.Safe safe =
                RedactedEvent.grouped("{}{}", new SafeText.Rendered[] {printed(head()), printed(tail())}, null, null);

        // The encoder sees the value whole in this text and replaces it (ScrubbingEncoderTest's positive controls).
        assertThat(IdentifierScrubber.scrub(safe.message())).isEqualTo(IdentifierScrubber.ACCESSION_NUMBER);
        assertThat(safe.pairs()).isNull();
    }

    // ---- An argument printed by its type only: the rule applies when it is joined to another ----

    /** Through the real rendering: a {@link Carrier} is not listed, so it is printed as its identity. */
    @ParameterizedTest
    @ValueSource(
            strings = {"{}{}", "{}-{}", "{}%{}", "{}12{}", "{}\u001B[31m{}", "{}[31m{}", "{}\u001B[{}", "\\{}{}{}"})
    void aHiddenArgumentJoinedToItsNeighbourWithholdsBoth(String pattern) {
        RedactedEvent.Safe safe = RedactedEvent.safe(pattern, new Object[] {new Carrier(head()), tail()}, null);

        assertThat(safe.message().contains(SafeText.WITH_A_WITHHELD_ONE))
                .as("withheld")
                .isTrue();
        assertThat(safe.message().contains("Carrier@"))
                .as("the identity, withheld too")
                .isFalse();
        MarkerAssertions.lacksFragments(safe.message(), VALUE, 4);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{} {}", "{}, {}", "{} : {}", "{}={}", "{}/{}", "({}) {}"})
    void aHiddenArgumentWithFixedTextBetweenLeavesItsNeighbourPrinted(String pattern) {
        RedactedEvent.Safe safe = RedactedEvent.safe(pattern, new Object[] {new Carrier(head()), tail()}, null);

        // A value split with fixed text between its parts is not one shape for the scrubber, withheld or not.
        assertThat(safe.message().contains(SafeText.WITH_A_WITHHELD_ONE))
                .as("not withheld")
                .isFalse();
        assertThat(safe.message().contains("Carrier@")).as("the identity").isTrue();
    }

    @Test
    void aThrowableOrACharArrayJoinedToItsNeighbourWithholdsBoth() {
        Object[][] cases = {
            {MarkerAssertions.exception(IllegalStateException.class, SyntheticMarkers.LEAK_NOTE), tail()},
            {head().toCharArray(), tail()},
            {head(), new Carrier(tail())},
        };
        for (Object[] arguments : cases) {
            String message = RedactedEvent.safe("{}{}", arguments, null).message();

            assertThat(message.equals(SafeText.WITH_A_WITHHELD_ONE + SafeText.WITH_A_WITHHELD_ONE))
                    .as(arguments[0].getClass().getSimpleName() + ", "
                            + arguments[1].getClass().getSimpleName())
                    .isTrue();
        }
    }

    @Test
    void anArgumentThatIsNotPrintedAtAllJoinsNothing() {
        String message = RedactedEvent.safe("{}", new Object[] {new Carrier(head()), tail()}, null)
                .message();

        assertThat(message).startsWith("Carrier@");
        assertThat(message.contains(SafeText.WITH_A_WITHHELD_ONE)).isFalse();
    }

    @Test
    void aPatternHoldingTheNumberingCharactersCountsAsJoined() {
        String message = RedactedEvent.safe("{}\uFDD0 {}", new Object[] {new Carrier(head()), tail()}, null)
                .message();

        assertThat(message.contains(SafeText.WITH_A_WITHHELD_ONE)).isTrue();
    }

    // ---- Terminal control characters in argument data (round 2, point C) ----

    @Test
    void aCompleteControlSequenceIsRemovedFromAnArgumentWithNothingInItsPlace() {
        SafeText.Rendered rendered = SafeText.render(head() + "\u001B[31m" + tail());

        assertThat(rendered.withheld()).isFalse();
        assertThat(IdentifierScrubber.scrub(rendered.text())).isEqualTo(IdentifierScrubber.ACCESSION_NUMBER);
        assertThat(IdentifierScrubber.scrub(SafeText.render(java.util.List.of(head() + "\u009B1m" + tail()))
                        .text()))
                .as("inside a container, the one-byte form")
                .isEqualTo("[" + IdentifierScrubber.ACCESSION_NUMBER + "]");
    }

    @ParameterizedTest
    @ValueSource(strings = {"\u001B", "\u001B[", "\u001B[31", "\u001B]8;;x\u0007", "\u0085", "\u009B"})
    void anEscapeOrAC1CharacterLeftAfterTheRemovalWithholdsTheArgument(String control) {
        SafeText.Rendered rendered = SafeText.render(head() + control + tail());

        assertThat(rendered.withheld()).isTrue();
        assertThat(rendered.text()).isEqualTo(SafeText.CONTROL_CHARACTERS);
    }

    @Test
    void theJoinableTextIsWhatAShapeCanRunThrough() {
        for (String joinable : List.of("", "-", "%2D", "AB12", "\u001B[31m", "\u001B[0;1m-", "31m", "m", "\u001B[")) {
            assertThat(RedactedEvent.JOINABLE.matcher(joinable).matches())
                    .as("joinable: " + joinable.replace("\u001B", "ESC"))
                    .isTrue();
        }
        for (String fixed : List.of(" ", ", ", " : ", "=", "/", ".", "(", " a ", "\"")) {
            assertThat(RedactedEvent.JOINABLE.matcher(fixed).matches())
                    .as("not joinable: " + fixed)
                    .isFalse();
        }
    }

    // ---- Plan M2.6s (Amendment 25): what the scrubber takes inside a shape joins two arguments too ----

    /**
     * An argument printed by its type only, joined to a whole one by a dash other than U+002D, the minus sign, a
     * format character, a percent-encoded dash, or a mix of these with colour sequences: the scrubber takes each of them
     * inside a value (plan M2.6t), so a value can run across them, and both are withheld.
     */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "{}\u2013{}",
                "{}\u2212{}",
                "{}\u200B{}",
                "{}\u00AD{}",
                "{}%E2%80%93{}",
                "{}\u001B[31m\u2013\u200B{}",
                "{}\u00AD\u001B[0m\u2212{}"
            })
    void aHiddenArgumentJoinedByALookAlikeCharacterWithholdsBoth(String pattern) {
        assertJoined(pattern, new Object[] {new Carrier(head()), tail()}, VALUE);
    }

    /** The control: with fixed text that no shape can hold around the look-alike character, the whole one is printed. */
    @ParameterizedTest
    @ValueSource(strings = {"{} \u2013 {}", "{}: \u200B{}", "{} \u00AD{}"})
    void aLookAlikeCharacterBesideFixedTextJoinsNothing(String pattern) {
        RedactedEvent.Safe safe = RedactedEvent.safe(pattern, new Object[] {new Carrier(head()), tail()}, null);

        assertThat(safe.message().contains(SafeText.WITH_A_WITHHELD_ONE))
                .as("not withheld")
                .isFalse();
        assertThat(safe.message()).contains("Carrier@");
    }

    /**
     * Every dash punctuation (Pd) and format character (Cf), enumerated from the JDK, as the whole joining text. The
     * two noncharacters the rule uses to find the arguments (U+FDD0, U+FDD1) are Cn, so no enumerated text holds them.
     */
    @Test
    void everyDashAndEveryFormatCharacterJoins() {
        List<String> notJoined = new ArrayList<>();
        int enumerated = 0;
        for (int codePoint = 0; codePoint <= Character.MAX_CODE_POINT; codePoint++) {
            int type = Character.getType(codePoint);
            if (type != Character.DASH_PUNCTUATION && type != Character.FORMAT) {
                continue;
            }
            enumerated++;
            String pattern = "{}" + new String(Character.toChars(codePoint)) + "{}";
            RedactedEvent.Safe safe = RedactedEvent.safe(pattern, new Object[] {new Carrier(head()), tail()}, null);
            if (!safe.message().contains(SafeText.WITH_A_WITHHELD_ONE)) {
                notJoined.add(String.format("U+%04X", codePoint));
            }
        }
        assertThat(enumerated).as("Pd and Cf code points enumerated").isGreaterThan(150);
        assertThat(notJoined)
                .as("dashes and format characters that do not join")
                .isEmpty();
    }

    /** One surrogate case: the pattern, its two arguments, and the text the three pieces would make as one string. */
    record SurrogateCase(String name, String pattern, Object left, Object right, String whole) {

        @Override
        public String toString() {
            return name;
        }
    }

    /**
     * The surrogate cases of F5, for a supplementary format character (U+E0001) and a supplementary dash (U+10EAD),
     * each with the other half in the pattern text. The value is {@code ScrubbingEncoderTest.PATIENT}, split.
     */
    static List<SurrogateCase> surrogateCases() {
        String patient = ScrubbingEncoderTest.PATIENT;
        String prefix = patient.substring(0, 2);
        String letter = patient.substring(0, 1);
        String rest = patient.substring(2);
        char[] format = Character.toChars(0xE0001);
        char[] dash = Character.toChars(0x10EAD);
        List<SurrogateCase> cases = new ArrayList<>();
        for (Object[] kind : new Object[][] {{"Cf U+E0001", prefix, format}, {"Pd U+10EAD", letter, dash}}) {
            String name = (String) kind[0];
            String before = (String) kind[1];
            char[] pair = (char[]) kind[2];
            String high = String.valueOf(pair[0]);
            String low = String.valueOf(pair[1]);
            String whole = before + high + low + rest;
            cases.add(new SurrogateCase(
                    name + ": hidden left ending with the high half, low half in the pattern",
                    "{}" + low + "{}",
                    new Carrier(before + high),
                    rest,
                    whole));
            cases.add(new SurrogateCase(
                    name + ": high half in the pattern, whole right beginning with the low half",
                    "{}" + high + "{}",
                    new Carrier(before),
                    low + rest,
                    whole));
            cases.add(new SurrogateCase(
                    name + ": whole left ending with the high half, low half in the pattern, hidden right",
                    "{}" + low + "{}",
                    before + high,
                    new Carrier(rest),
                    whole));
        }
        return cases;
    }

    /**
     * Each surrogate case withholds both arguments; and, as its control, the three pieces' texts as one string are a
     * real value: the scrubber replaces them (so the case is not a contrived one). Since M2.6t the control is the
     * scrubber itself, in place of M2.6s's reference pattern.
     */
    @Test
    void aSurrogateHalfInThePatternJoinsLikeTheCharacterItCompletes() {
        List<SurrogateCase> cases = surrogateCases();
        assertThat(cases).hasSize(6);
        for (SurrogateCase surrogate : cases) {
            assertJoined(
                    surrogate.pattern(),
                    new Object[] {surrogate.left(), surrogate.right()},
                    SyntheticMarkers.IdentifierShaped.PATIENT);
            assertThat(IdentifierScrubber.scrub(surrogate.whole()))
                    .as(surrogate.name() + ": the whole text is a value")
                    .isEqualTo(IdentifierScrubber.PATIENT_CODE);
        }
    }

    private static void assertJoined(String pattern, Object[] arguments, SyntheticMarkers.Marker value) {
        RedactedEvent.Safe safe = RedactedEvent.safe(pattern, arguments, null);

        assertThat(safe.message().contains(SafeText.WITH_A_WITHHELD_ONE))
                .as("withheld")
                .isTrue();
        assertThat(safe.message().contains("Carrier@"))
                .as("the identity, withheld too")
                .isFalse();
        MarkerAssertions.lacksFragments(safe.message(), value, 4);
    }
}

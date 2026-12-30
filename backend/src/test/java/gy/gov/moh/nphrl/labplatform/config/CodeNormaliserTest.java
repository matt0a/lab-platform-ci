package gy.gov.moh.nphrl.labplatform.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The normalisation of outside values before matching (main-application plan, stage 6, 5e (g); step M6.8a), one case
 * per rule, the look-alike dashes and invisible characters of {@code docs/DEFERRED.md} item 54's list among them (en
 * dash, U+2010, U+2011, U+2212, the soft hyphen, the zero-width space). Every value is an invented test spelling of a
 * reference code, never patient data. Each invisible or look-alike character is written as an escape inside a string
 * literal, never as the character itself. The expected forms are written out by hand, never computed by the class.
 *
 * <p>From step M6.9g (Erratum 5 to 5e, E211 and E214), the values {@link CodeNormaliser#isMatchable} accepts and refuses,
 * the outputs of the letters that made the rule necessary, and a sweep of every code point. <b>If a sweep turns red after
 * a Java or Unicode update, do not edit the test:</b> check the stored code-map releases and report it.
 */
class CodeNormaliserTest {

    /** NFKC: full-width letters and a ligature become their plain letters. */
    @Test
    void compatibilityFormsBecomeTheirPlainLetters() {
        assertThat(CodeNormaliser.normalise("\uFF21\uFF2D\uFF30")).isEqualTo("amp");
        assertThat(CodeNormaliser.normalise("\uFB01xture code")).isEqualTo("fixture code");
    }

    /** Each look-alike dash of item 54 (en dash, U+2010, U+2011, minus sign) is written as "-". */
    @ParameterizedTest
    @ValueSource(strings = {"\u2013", "\u2010", "\u2011", "\u2212"})
    void eachLookAlikeDashBecomesAHyphen(String dash) {
        assertThat(CodeNormaliser.normalise("Test" + dash + "code")).isEqualTo("test-code");
        assertThat(CodeNormaliser.normalise("Test" + dash + "code"))
                .as("equal to the plain hyphen's spelling, so the two are one value")
                .isEqualTo(CodeNormaliser.normalise("Test-code"));
    }

    /** A dash that is not on the list (the em dash) stays itself: the rule names its dashes, it does not guess. */
    @Test
    void aDashNotOnTheListStays() {
        assertThat(CodeNormaliser.normalise("Test\u2014code")).isEqualTo("test\u2014code");
    }

    /** The soft hyphen and each zero-width character are removed, inside a word too. */
    @ParameterizedTest
    @ValueSource(strings = {"\u00AD", "\u200B", "\u200C", "\u200D", "\u2060", "\uFEFF"})
    void eachInvisibleCharacterIsRemoved(String invisible) {
        assertThat(CodeNormaliser.normalise("Test" + invisible + "code")).isEqualTo("testcode");
        assertThat(CodeNormaliser.normalise(invisible + "AMP" + invisible)).isEqualTo("amp");
    }

    /**
     * Unit M6-U3's code review round 1, finding 8: an invisible character between a letter and a combining mark does not
     * stop their composition, because it is removed before NFKC, so the decomposed spelling matches the composed one.
     */
    @Test
    void anInvisibleCharacterDoesNotBlockComposition() {
        assertThat(CodeNormaliser.normalise("Caf" + "e\u200B\u0301")).isEqualTo("caf\u00E9");
        assertThat(CodeNormaliser.normalise("Caf" + "e\u200B\u0301")).isEqualTo(CodeNormaliser.normalise("CAF\u00C9"));
    }

    /**
     * The result is in NFKC after the case folding too: the upper case of U+01F0 (j with caron) is "J" and a combining
     * caron, whose lower case is "j" and the caron; the last NFKC composes them again.
     */
    @Test
    void theResultIsInNfkcAfterTheCaseFolding() {
        assertThat(CodeNormaliser.normalise("\u01F0")).isEqualTo("\u01F0");
        assertThat(CodeNormaliser.normalise("J\u030C")).isEqualTo("\u01F0");
    }

    /** The ends are trimmed, a no-break space included (NFKC makes it a space first). */
    @Test
    void theEndsAreTrimmed() {
        assertThat(CodeNormaliser.normalise("  AMP  ")).isEqualTo("amp");
        assertThat(CodeNormaliser.normalise("\u00A0AMP\u00A0")).isEqualTo("amp");
        assertThat(CodeNormaliser.normalise("\tAMP\n")).isEqualTo("amp");
    }

    /** Inner runs of white space and space separators collapse to one space. */
    @Test
    void innerSpacesCollapseToOne() {
        assertThat(CodeNormaliser.normalise("Test   code")).isEqualTo("test code");
        assertThat(CodeNormaliser.normalise("Test\t\ncode")).isEqualTo("test code");
        assertThat(CodeNormaliser.normalise("Test\u2003\u3000code")).isEqualTo("test code");
    }

    /** Case is folded with the root locale, upper case first, so the sharp s and "SS" match. */
    @Test
    void caseIsFolded() {
        assertThat(CodeNormaliser.normalise("Test CODE")).isEqualTo("test code");
        assertThat(CodeNormaliser.normalise("TEST code")).isEqualTo("test code");
        assertThat(CodeNormaliser.normalise("Stra\u00DFe")).isEqualTo("strasse");
        assertThat(CodeNormaliser.normalise("STRASSE")).isEqualTo("strasse");
    }

    /**
     * All the rules at once, and normalising this one result again changes nothing. That is no general rule: U+1E9E
     * gives U+00DF, whose own form is "ss" ({@link #theFrozenOutputsOfTheLettersBehindTheRule}).
     */
    @Test
    void theRulesTogetherAndTheFormIsStable() {
        String messy = "\u00A0 Test\u2013Code\u200B  \uFF21 ";
        assertThat(CodeNormaliser.normalise(messy)).isEqualTo("test-code a");
        assertThat(CodeNormaliser.normalise("test-code a")).isEqualTo("test-code a");
    }

    /** Only invisible characters and spaces normalise to the empty text, which no map holds. */
    @Test
    void invisibleOnlyIsEmpty() {
        assertThat(CodeNormaliser.normalise("\u200B \u00AD\u00A0")).isEmpty();
        assertThat(CodeNormaliser.normalise("")).isEmpty();
    }

    @Test
    void nullIsRefused() {
        assertThatThrownBy(() -> CodeNormaliser.normalise(null)).isInstanceOf(NullPointerException.class);
    }

    // ---- step M6.9g: the frozen outputs, and the values matched by their form (Erratum 5 to 5e, E211) ----

    static Stream<Arguments> frozenOutputs() {
        return Stream.of(
                Arguments.of("U+1E9E, the capital sharp s", "\u1E9E", "\u00DF"),
                Arguments.of("U+00DF, the small sharp s", "\u00DF", "ss"),
                Arguments.of("SS", "SS", "ss"),
                Arguments.of("ss", "ss", "ss"),
                Arguments.of("Ma and U+00DF", "Ma\u00DF", "mass"),
                Arguments.of("MASS", "MASS", "mass"),
                Arguments.of("N, U+0130, T", "N\u0130T", "ni\u0307t"),
                Arguments.of("U+1FB3 U+0301", "\u1FB3\u0301", "\u03AC\u03B9"));
    }

    /** Case (a): the outputs as they are, frozen once a release is stored, for the letters behind the rule. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("frozenOutputs")
    void theFrozenOutputsOfTheLettersBehindTheRule(String name, String value, String form) {
        assertThat(CodeNormaliser.normalise(value)).isEqualTo(form);
    }

    static Stream<Arguments> matchable() {
        return Stream.of(
                Arguments.of("plain letters, a hyphen and digits", "AST-N401"),
                Arguments.of("both ends of the range, U+0020 and U+007E", "A ~"),
                Arguments.of("the small sharp s", "Ma\u00DF"),
                Arguments.of("the dotless i", "n\u0131t"),
                Arguments.of("full-width letters", "\uFF21\uFF2D\uFF30"),
                Arguments.of("an en dash", "AST\u2013N401"),
                Arguments.of("a zero-width space inside", "A\u200BMP"),
                Arguments.of("U+1D400, whose form is a", "\uD835\uDC00"));
    }

    /** Case (b): accepted, because the form is plain, whatever the value looks like as written. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("matchable")
    void aValueWithAPlainFormIsMatchable(String name, String value) {
        assertThat(CodeNormaliser.isMatchable(value)).isTrue();
    }

    static Stream<Arguments> notMatchable() {
        return Stream.of(
                Arguments.of("the capital sharp s", "\u1E9E"),
                Arguments.of("the dotted capital I", "N\u0130T"),
                Arguments.of("i and a combining dot", "i\u0307"),
                Arguments.of("U+1FB3 U+0301", "\u1FB3\u0301"),
                Arguments.of("U+1FB4", "\u1FB4"),
                Arguments.of("U+0391 U+0399 U+0301", "\u0391\u0399\u0301"),
                // Before a "B": U+001F and U+2028 are trimmed at the end of a value.
                Arguments.of("U+001F inside", "A\u001FB"),
                Arguments.of("U+007F inside", "A\u007FB"),
                Arguments.of("U+0085 inside", "A\u0085B"),
                Arguments.of("U+200E inside", "A\u200EB"),
                Arguments.of("U+2028 inside", "A\u2028B"),
                Arguments.of("U+2800 inside", "A\u2800B"),
                Arguments.of("U+17B4 inside", "A\u17B4B"),
                Arguments.of("a dash outside the normaliser's four", "AST\u2012N401"),
                Arguments.of("U+0378, unassigned in Java 21", "\u0378"),
                Arguments.of("the empty text", ""),
                Arguments.of("an empty form", " \u200B "));
    }

    /** Case (c): refused, because the form keeps a character outside U+0020 to U+007E, or is empty. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("notMatchable")
    void aValueWithoutAPlainFormIsNotMatchable(String name, String value) {
        assertThat(CodeNormaliser.isMatchable(value)).isFalse();
    }

    /**
     * Case (d), sweep 1: for every code point whose form is plain, its upper and its lower case have the same form, so two
     * spellings that differ only by case cannot be two values. The comparison is written out here, not taken from
     * {@code isMatchable}. The time limit is many times the measured time.
     */
    @Test
    @Timeout(20)
    void everyCodePointWithAPlainFormSharesItWithItsCaseVariants() {
        List<Integer> plain = new ArrayList<>();
        List<String> exceptions = new ArrayList<>();
        for (int codePoint = 0; codePoint <= Character.MAX_CODE_POINT; codePoint++) {
            if (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE) {
                continue;
            }
            String value = Character.toString(codePoint);
            if (!hasPlainForm(value)) {
                continue;
            }
            plain.add(codePoint);
            if (aCaseVariantHasAnotherForm(value)) {
                exceptions.add(String.format("U+%04X", codePoint));
            }
        }

        assertThat(exceptions)
                .as("do not edit this test: check the stored code-map releases and report")
                .isEmpty();
        assertThat(plain)
                .as("letters outside ASCII with a plain form are in the sweep")
                .contains(0x00DF, 0x0131, 0x017F, 0x212A, 0xFB05, 0xFF21);
    }

    /**
     * Case (e), the bounded part of sweep 2 (step M6.9h): each code point outside ASCII that has a plain form and a case
     * change, before and after "T", "s" and "I". The value has a plain form, and its upper and its lower case share it.
     */
    @Test
    @Timeout(20)
    void aLetterWithACaseChangeKeepsOneFormBesidePlainLetters() {
        List<Integer> letters = new ArrayList<>();
        List<String> exceptions = new ArrayList<>();
        for (int codePoint = 0x80; codePoint <= Character.MAX_CODE_POINT; codePoint++) {
            if (codePoint >= Character.MIN_SURROGATE && codePoint <= Character.MAX_SURROGATE) {
                continue;
            }
            String letter = Character.toString(codePoint);
            boolean caseChange = !letter.toUpperCase(Locale.ROOT).equals(letter)
                    || !letter.toLowerCase(Locale.ROOT).equals(letter);
            if (!caseChange || !hasPlainForm(letter)) {
                continue;
            }
            letters.add(codePoint);
            for (String neighbour : List.of("T", "s", "I")) {
                for (String value : List.of(letter + neighbour, neighbour + letter)) {
                    if (!hasPlainForm(value) || aCaseVariantHasAnotherForm(value)) {
                        exceptions.add(String.format("U+%04X with %s", codePoint, neighbour));
                    }
                }
            }
        }

        assertThat(exceptions)
                .as("do not edit this test: check the stored code-map releases and report")
                .isEmpty();
        assertThat(letters).contains(0x00DF, 0x0131, 0xFF21);
    }

    /** The form is not empty and made of U+0020 to U+007E, written out apart from {@code isMatchable}. */
    private static boolean hasPlainForm(String value) {
        return CodeNormaliser.normalise(value).matches("[ -~]+");
    }

    private static boolean aCaseVariantHasAnotherForm(String value) {
        String form = CodeNormaliser.normalise(value);
        return !form.equals(CodeNormaliser.normalise(value.toUpperCase(Locale.ROOT)))
                || !form.equals(CodeNormaliser.normalise(value.toLowerCase(Locale.ROOT)));
    }
}

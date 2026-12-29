package gy.gov.moh.nphrl.labplatform.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * The normalisation of outside values before matching (main-application plan, stage 6, 5e (g); step M6.8a), one case
 * per rule, the look-alike dashes and invisible characters of {@code docs/DEFERRED.md} item 54's list among them (en
 * dash, U+2010, U+2011, U+2212, the soft hyphen, the zero-width space). Every value is an invented test spelling of a
 * reference code, never patient data. Each invisible or look-alike character is written as an escape inside a string
 * literal, never as the character itself. The expected forms are written out by hand, never computed by the class.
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

    /** All the rules at once, and the form is stable: normalising it again changes nothing. */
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
}

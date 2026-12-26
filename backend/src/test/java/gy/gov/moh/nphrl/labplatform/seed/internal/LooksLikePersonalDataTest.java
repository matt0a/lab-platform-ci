package gy.gov.moh.nphrl.labplatform.seed.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;

import gy.gov.moh.nphrl.labplatform.seed.internal.LooksLikePersonalData.Check;
import gy.gov.moh.nphrl.labplatform.seed.internal.LooksLikePersonalData.Findings;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The seed tests' failure message for texts that look like personal data names counts and categories, never a text
 * (plan M1.8, C30). Every planted text is artificial.
 */
class LooksLikePersonalDataTest {

    // The seed tests' patterns, copied verbatim from ClinicalSeedIT (MicroSeedIT uses the first three).
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE = Pattern.compile("(\\+\\d{1,3}[\\s-]?)?\\b\\d{3}[\\s-]?\\d{4}\\b");
    private static final Pattern NAME = Pattern.compile("\\b[A-Z][a-z]+\\s+[A-Z][a-z]+\\b");
    private static final Pattern HONORIFIC = Pattern.compile("\\b(?:Mr|Mrs|Ms|Miss|Dr)\\.?\\s+[A-Z]");

    private static final List<Check> CHECKS = List.of(
            new Check(LooksLikePersonalData.EMAIL_ADDRESS, EMAIL),
            new Check(LooksLikePersonalData.PHONE_NUMBER, PHONE),
            new Check(LooksLikePersonalData.NAME, NAME),
            new Check(LooksLikePersonalData.HONORIFIC, HONORIFIC));

    /** Artificial texts that each match; none is printed. */
    private static final List<String> PLANTED = List.of(
            "P-7F3K9Q someone@example.org",
            "NPHRL-000000-0000 call 000-0000",
            "Test Person",
            "Dr. X",
            "Zzplanted Zzmarker 000-0000");

    /** Artificial texts that match nothing; also never printed. */
    private static final List<String> CLEAN =
            List.of("P-2H4J6K F 30-39", "NPHRL-000000-0001 ROUTINE", "{\"organism\": \"no growth\"}");

    @Test
    void theFailureNamesCountsAndCategoriesButNoText() {
        List<String> texts = new ArrayList<>(CLEAN);
        texts.addAll(PLANTED);

        Findings findings = LooksLikePersonalData.scan(texts, CHECKS);

        assertThat(findings.scanned()).isEqualTo(8);
        assertThat(findings.matching()).isEqualTo(5);
        assertThat(findings.categoriesPerMatch())
                .containsExactly(
                        List.of(LooksLikePersonalData.EMAIL_ADDRESS),
                        List.of(LooksLikePersonalData.PHONE_NUMBER),
                        List.of(LooksLikePersonalData.NAME),
                        List.of(LooksLikePersonalData.HONORIFIC),
                        List.of(LooksLikePersonalData.PHONE_NUMBER, LooksLikePersonalData.NAME));

        Throwable failure = catchThrowable(findings::assertNoneMatch);

        assertThat(failure).isInstanceOf(AssertionError.class);
        String message = failure.getMessage();
        assertThat(message)
                .isEqualTo(findings.message())
                .startsWith("5 of 8 stored texts look like personal data (the texts are not printed).")
                .contains(
                        LooksLikePersonalData.EMAIL_ADDRESS + ": 1",
                        LooksLikePersonalData.PHONE_NUMBER + ": 2",
                        LooksLikePersonalData.NAME + ": 2",
                        LooksLikePersonalData.HONORIFIC + ": 1",
                        "matching text 5: " + LooksLikePersonalData.PHONE_NUMBER + ", " + LooksLikePersonalData.NAME);
        assertNoTextIn(message, texts);
        assertNoTextIn(String.valueOf(failure), texts);
    }

    /** Detection is the seed tests' own: a text matches when any check's {@code find()} is true. */
    @Test
    void aTextMatchesExactlyWhenOneOfThePatternsFindsSomething() {
        List<String> texts = new ArrayList<>(CLEAN);
        texts.addAll(PLANTED);
        long expected = texts.stream()
                .filter(text -> EMAIL.matcher(text).find()
                        || PHONE.matcher(text).find()
                        || NAME.matcher(text).find()
                        || HONORIFIC.matcher(text).find())
                .count();

        assertThat(LooksLikePersonalData.scan(texts, CHECKS).matching())
                .isEqualTo(expected)
                .isEqualTo(5);
        assertThat(LooksLikePersonalData.scan(CLEAN, CHECKS).matching()).isZero();
        assertThat(LooksLikePersonalData.scan(PLANTED, List.of()).matching()).isZero();
    }

    @Test
    void cleanTextsPass() {
        assertThatCode(() -> LooksLikePersonalData.scan(CLEAN, CHECKS).assertNoneMatch())
                .doesNotThrowAnyException();
        assertThatCode(() -> LooksLikePersonalData.scan(List.of(), CHECKS).assertNoneMatch())
                .doesNotThrowAnyException();
    }

    /** Past {@link LooksLikePersonalData#LISTED} matches the rest are counted, still without any text. */
    @Test
    void manyMatchesAreCountedNotListed() {
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < LooksLikePersonalData.LISTED + 7; i++) {
            texts.add("Zzplanted Zzmarker");
        }

        Findings findings = LooksLikePersonalData.scan(texts, CHECKS);
        String message = catchThrowable(findings::assertNoneMatch).getMessage();

        assertThat(findings.matching()).isEqualTo(57);
        assertThat(message)
                .contains("57 of 57 stored texts", LooksLikePersonalData.NAME + ": 57")
                .contains("matching text 50: " + LooksLikePersonalData.NAME)
                .doesNotContain("matching text 51")
                .endsWith("and 7 more matching texts");
        assertNoTextIn(message, texts);
    }

    /**
     * Neither a whole text, nor any word of one, nor any planted fragment appears in the message. Words are compared
     * whole against the message's own words, so the message's fixed wording ("not printed") is no false alarm.
     */
    private static void assertNoTextIn(String message, List<String> texts) {
        List<String> messageWords = List.of(message.split("[\\s,:().]+"));
        for (String text : texts) {
            assertThat(message).doesNotContain(text);
            for (String word : text.split("[\\s{}\":]+")) {
                assertThat(messageWords).as("a word of a scanned text").doesNotContain(word);
            }
        }
        assertThat(message)
                .doesNotContain("P-7F3K9Q", "P-2H4J6K", "NPHRL", "someone", "example", "000-0000", "Zz", "Person")
                .doesNotContain("Dr", "ROUTINE", "organism", "growth");
    }
}

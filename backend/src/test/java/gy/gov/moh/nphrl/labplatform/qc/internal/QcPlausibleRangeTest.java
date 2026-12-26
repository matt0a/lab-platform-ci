package gy.gov.moh.nphrl.labplatform.qc.internal;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.NumericRanges;
import gy.gov.moh.nphrl.labplatform.config.ResultForms.ResultForm;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The plausible range of QC readings (plan S2.16, D69): bounds, the field message and where it comes from. */
class QcPlausibleRangeTest {

    private static final QcPlausibleRange GLUCOSE =
            new QcPlausibleRange(new BigDecimal("0.5"), new BigDecimal("60.0"), "Glucose", "mmol/L", 1);

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource({
        "0.49, false",
        "0.5, true",
        "0.50000, true",
        "5.0, true",
        "60.0, true",
        "60, true",
        "60.0001, false",
        "-1, false",
        "99999, false"
    })
    void bothBoundsAreIncludedAndComparedExactly(String value, boolean inside) {
        assertThat(GLUCOSE.contains(new BigDecimal(value))).isEqualTo(inside);
    }

    @Test
    void theMessageNamesTheTestTheRangeAndTheUnitWithTheDisplayDecimals() {
        assertThat(GLUCOSE.message()).isEqualTo("Enter a glucose value between 0.5 and 60.0 mmol/L.");
        assertThat(new QcPlausibleRange(new BigDecimal("10"), new BigDecimal("3000"), "Creatinine", "µmol/L", 0)
                        .message())
                .isEqualTo("Enter a creatinine value between 10 and 3000 µmol/L.");
        assertThat(new QcPlausibleRange(
                                new BigDecimal("0.0"), new BigDecimal("500.0"), "White blood cell count", "×10⁹/L", 1)
                        .message())
                .isEqualTo("Enter a white blood cell count value between 0.0 and 500.0 ×10⁹/L.");
        assertThat(new QcPlausibleRange(new BigDecimal("1"), new BigDecimal("25"), "Haemoglobin", "g/dL", 1).message())
                .as("bounds written without decimals still show the display decimals")
                .isEqualTo("Enter a haemoglobin value between 1.0 and 25.0 g/dL.");
    }

    @Test
    void aBoundWithMoreDecimalsThanTheDisplayIsNeverShownRounded() {
        assertThat(new QcPlausibleRange(new BigDecimal("0.05"), new BigDecimal("60"), "Glucose", "mmol/L", 1).message())
                .isEqualTo("Enter a glucose value between 0.05 and 60.0 mmol/L.");
    }

    @Test
    void anAbbreviationKeepsItsCapitalsAndAVowelTakesAn() {
        assertThat(new QcPlausibleRange(BigDecimal.ONE, BigDecimal.TEN, "WBC count", "×10⁹/L", 1).message())
                .isEqualTo("Enter a WBC count value between 1.0 and 10.0 ×10⁹/L.");
        assertThat(new QcPlausibleRange(BigDecimal.ONE, BigDecimal.TEN, "Albumin", "g/L", 0).message())
                .isEqualTo("Enter an albumin value between 1 and 10 g/L.");
    }

    @Test
    void aFirstWordWithACapitalAfterItsFirstLetterIsKeptAsWritten() {
        assertThat(new QcPlausibleRange(new BigDecimal("3"), new BigDecimal("20"), "HbA1c", "%", 1).message())
                .isEqualTo("Enter an HbA1c value between 3.0 and 20.0 %.");
        assertThat(new QcPlausibleRange(new BigDecimal("5"), new BigDecimal("1000"), "ALT activity", "U/L", 0)
                        .message())
                .as("an abbreviation starting with a vowel letter")
                .isEqualTo("Enter an ALT activity value between 5 and 1000 U/L.");
        assertThat(new QcPlausibleRange(new BigDecimal("50"), new BigDecimal("150"), "Iron", "µg/dL", 0).message())
                .as("a capitalised ordinary word is lower-cased")
                .isEqualTo("Enter an iron value between 50 and 150 µg/dL.");
    }

    @Test
    void aFirstWordOfCapitalsAndDigitsIsKeptAsWritten() {
        assertThat(new QcPlausibleRange(new BigDecimal("1"), new BigDecimal("300"), "T4", "nmol/L", 0).message())
                .isEqualTo("Enter a T4 value between 1 and 300 nmol/L.");
        assertThat(new QcPlausibleRange(new BigDecimal("50"), new BigDecimal("2000"), "B12 level", "pg/mL", 0)
                        .message())
                .isEqualTo("Enter a B12 level value between 50 and 2000 pg/mL.");
        assertThat(new QcPlausibleRange(BigDecimal.ONE, BigDecimal.TEN, "X", "U", 0).message())
                .as("a single capital is an ordinary first letter")
                .isEqualTo("Enter a x value between 1 and 10 U.");
    }

    /**
     * The article follows the sound (S3.6 polish; see the rule in {@link QcPlausibleRange#message()}'s Javadoc): an
     * abbreviation read letter by letter takes "an" when its first letter's name starts with a vowel sound, and an
     * ordinary word takes "an" before a, e, i and o only. The browser reads these vectors too
     * ({@code qcPlausibleRange.test.ts}).
     */
    @Test
    void theArticleFollowsTheSoundOfTheFirstLetterOrWord() {
        assertThat(new QcPlausibleRange(new BigDecimal("50"), new BigDecimal("150"), "MCV", "fL", 1).message())
                .isEqualTo("Enter an MCV value between 50.0 and 150.0 fL.");
        assertThat(new QcPlausibleRange(new BigDecimal("0.000"), new BigDecimal("4.000"), "HIV Ag/Ab ELISA", "OD", 3)
                        .message())
                .as("the configured limit-control test")
                .isEqualTo("Enter an HIV Ag/Ab ELISA value between 0.000 and 4.000 OD.");
        assertThat(new QcPlausibleRange(BigDecimal.ZERO, BigDecimal.TEN, "HIV", "OD", 3).message())
                .isEqualTo("Enter an HIV value between 0.000 and 10.000 OD.");
        assertThat(new QcPlausibleRange(BigDecimal.ZERO, BigDecimal.TEN, "ELISA", "OD", 3).message())
                .isEqualTo("Enter an ELISA value between 0.000 and 10.000 OD.");
        assertThat(new QcPlausibleRange(BigDecimal.ONE, new BigDecimal("1024"), "RPR titre", "dilution", 0).message())
                .isEqualTo("Enter an RPR titre value between 1 and 1024 dilution.");
        assertThat(new QcPlausibleRange(new BigDecimal("3"), new BigDecimal("20"), "HbA1c", "%", 1).message())
                .isEqualTo("Enter an HbA1c value between 3.0 and 20.0 %.");
        assertThat(new QcPlausibleRange(new BigDecimal("0.5"), new BigDecimal("60"), "Glucose", "mmol/L", 1).message())
                .isEqualTo("Enter a glucose value between 0.5 and 60.0 mmol/L.");
        assertThat(new QcPlausibleRange(new BigDecimal("0.10"), new BigDecimal("35"), "Creatinine", "mg/dL", 2)
                        .message())
                .isEqualTo("Enter a creatinine value between 0.10 and 35.00 mg/dL.");
        assertThat(new QcPlausibleRange(BigDecimal.ONE, new BigDecimal("50"), "Urea", "mmol/L", 1).message())
                .as("an ordinary word starting with u")
                .isEqualTo("Enter a urea value between 1.0 and 50.0 mmol/L.");
        assertThat(new QcPlausibleRange(BigDecimal.ONE, BigDecimal.TEN, "WBC count", "×10⁹/L", 1).message())
                .as("an abbreviation whose first letter's name starts with a consonant sound")
                .isEqualTo("Enter a WBC count value between 1.0 and 10.0 ×10⁹/L.");
        assertThat(new QcPlausibleRange(BigDecimal.ONE, BigDecimal.TEN, "Sodium", "mmol/L", 0).message())
                .as("an ordinary word starting with s")
                .isEqualTo("Enter a sodium value between 1 and 10 mmol/L.");
    }

    @Test
    void theRangeComesFromANumericFormWithBothBounds() {
        NumericRanges.Range bounds = new NumericRanges.Range(new BigDecimal("0.5"), new BigDecimal("60.0"));

        assertThat(QcPlausibleRange.of(form(true, "mmol/L", 1, bounds))).contains(GLUCOSE);
        assertThat(QcPlausibleRange.of(form(true, "mmol/L", 1, null)))
                .as("no minimum or no maximum")
                .isEmpty();
        assertThat(QcPlausibleRange.of(form(false, null, null, null)))
                .as("a qualitative test (kit controls)")
                .isEmpty();
    }

    private static ResultForm form(boolean numeric, String unit, Integer decimals, NumericRanges.Range plausible) {
        return new ResultForm(
                UUID.randomUUID(),
                "glucose",
                "Glucose",
                numeric,
                unit,
                decimals,
                UUID.randomUUID(),
                1,
                numeric ? "value" : null,
                numeric ? null : "result",
                null,
                NumericRanges.NONE,
                plausible,
                false);
    }
}

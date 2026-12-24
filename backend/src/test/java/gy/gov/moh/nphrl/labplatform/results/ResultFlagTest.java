package gy.gov.moh.nphrl.labplatform.results;

import static org.assertj.core.api.Assertions.assertThat;

import gy.gov.moh.nphrl.labplatform.config.NumericRanges;
import gy.gov.moh.nphrl.labplatform.config.NumericRanges.Range;
import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Flag rules of {@link ResultFlag#of} (plan §2.7, S1.7 and S1.8 decisions), with the illustrative ranges (D12). */
class ResultFlagTest {

    /** Glucose: reference 3.9-6.1 for everyone, critical below 2.5 and above 25.0. */
    private static final NumericRanges GLUCOSE =
            new NumericRanges(range("3.9", "6.1"), null, null, new BigDecimal("2.5"), new BigDecimal("25.0"));

    /** Haemoglobin: F 12.0-15.5, M 13.5-17.5, critical below 7.0 and above 20.0. */
    private static final NumericRanges HAEMOGLOBIN = new NumericRanges(
            null, range("12.0", "15.5"), range("13.5", "17.5"), new BigDecimal("7.0"), new BigDecimal("20.0"));

    @ParameterizedTest
    @CsvSource({
        "5.0, ''",
        "3.9, ''",
        "6.1, ''",
        "3.89, LOW",
        "6.11, HIGH",
        "2.5, LOW",
        "2.49, CRITICAL_LOW",
        "25.0, HIGH",
        "25.01, CRITICAL_HIGH"
    })
    void commonRangeWithStrictLimits(String value, String expected) {
        assertThat(ResultFlag.of(new BigDecimal(value), GLUCOSE, "F")).isEqualTo(flag(expected));
        assertThat(ResultFlag.of(new BigDecimal(value), GLUCOSE, "U"))
                .as("a common range applies to sex U too")
                .isEqualTo(flag(expected));
    }

    @ParameterizedTest
    @CsvSource({
        "F, 11.9, LOW",
        "F, 12.0, ''",
        "F, 15.6, HIGH",
        "M, 13.4, LOW",
        "M, 15.6, ''",
        "M, 17.6, HIGH",
        "U, 11.9, ''",
        "U, 17.6, ''",
        "U, 6.9, CRITICAL_LOW",
        "U, 20.1, CRITICAL_HIGH",
        "F, 6.9, CRITICAL_LOW",
        "M, 20.1, CRITICAL_HIGH"
    })
    void rangeBySexWithNoReferenceRangeForUnknownSex(String sex, String value, String expected) {
        assertThat(ResultFlag.of(new BigDecimal(value), HAEMOGLOBIN, sex)).isEqualTo(flag(expected));
    }

    /**
     * Creatinine v2 (S3.13 U1, D106): 0.70-1.50 mg/dL for every sex, as printed on NPHRL's chemistry report; critical
     * above 5.66 (illustrative, D61), no critical low. With one interval for everyone, a patient of unknown sex (U) is
     * flagged LOW and HIGH too, where v1's interval by sex gave U no reference range.
     */
    private static final NumericRanges CREATININE =
            new NumericRanges(range("0.70", "1.50"), null, null, null, new BigDecimal("5.66"));

    @ParameterizedTest
    @CsvSource({"0.69, LOW", "0.70, ''", "1.50, ''", "1.51, HIGH", "5.66, HIGH", "5.67, CRITICAL_HIGH"})
    void creatinineHasOneIntervalForEverySex(String value, String expected) {
        assertThat(ResultFlag.of(new BigDecimal(value), CREATININE, "F")).isEqualTo(flag(expected));
        assertThat(ResultFlag.of(new BigDecimal(value), CREATININE, "M")).isEqualTo(flag(expected));
        assertThat(ResultFlag.of(new BigDecimal(value), CREATININE, "U"))
                .as("the single interval applies to sex U too")
                .isEqualTo(flag(expected));
    }

    @Test
    void noValueOrNoRangesMeansNoFlag() {
        assertThat(ResultFlag.of(null, GLUCOSE, "F")).isEmpty();
        assertThat(ResultFlag.of(new BigDecimal("999"), NumericRanges.NONE, "F"))
                .isEmpty();
        assertThat(ResultFlag.of(new BigDecimal("999"), null, "F")).isEmpty();
    }

    @Test
    void comparesByValueNotByScale() {
        assertThat(ResultFlag.of(new BigDecimal("6.100"), GLUCOSE, "M")).isEmpty();
        assertThat(ResultFlag.of(new BigDecimal("6.1000001"), GLUCOSE, "M")).contains(ResultFlag.HIGH);
    }

    private static Optional<ResultFlag> flag(String name) {
        return name.isEmpty() ? Optional.empty() : Optional.of(ResultFlag.valueOf(name));
    }

    private static Range range(String low, String high) {
        return new Range(new BigDecimal(low), new BigDecimal(high));
    }
}

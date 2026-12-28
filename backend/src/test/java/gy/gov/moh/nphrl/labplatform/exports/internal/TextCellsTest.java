package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The formula guard and the time forms of the export files (plan S3.1). */
class TextCellsTest {

    @ParameterizedTest
    @ValueSource(strings = {"=SUM(A1)", "+1", "-1", "@A1", "\tx", "\rx"})
    void everyFormulaPrefixIsGuarded(String text) {
        assertThat(TextCells.needsGuard(text)).isTrue();
        assertThat(TextCells.csv(text)).isEqualTo("'" + text);
    }

    /** Privacy review S3.1: spreadsheets may skip leading spaces, tabs and line breaks before reading a formula. */
    @ParameterizedTest
    @ValueSource(strings = {" =x", "   +1", " \t-1", "\n@A1", "\n \t=SUM(A1)", " \r=x", "\n\n+x"})
    void aFormulaCharacterAfterLeadingWhitespaceIsGuarded(String text) {
        assertThat(TextCells.needsGuard(text)).isTrue();
        assertThat(TextCells.csv(text)).isEqualTo("'" + text);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Glucose", "mmol/L", "25-34", "65+", "1:8", "'=x", "\nx", "  x=1", " ", "\n", "a-b"})
    void otherTextIsWrittenUnchanged(String text) {
        assertThat(TextCells.needsGuard(text)).isFalse();
        assertThat(TextCells.csv(text)).isEqualTo(text);
    }

    @Test
    void nullAndEmptyTextAreEmpty() {
        assertThat(TextCells.needsGuard(null)).isFalse();
        assertThat(TextCells.needsGuard("")).isFalse();
        assertThat(TextCells.csv((String) null)).isEmpty();
        assertThat(TextCells.csv("")).isEmpty();
    }

    @Test
    void timesAreGuyanaTimeToTheSecond() {
        Instant time = Instant.parse("2026-11-17T03:59:59.987654Z");

        assertThat(TextCells.csv(time)).isEqualTo("2026-11-16T23:59:59-04:00");
        assertThat(TextCells.csv(Instant.parse("2026-11-17T04:00:00Z"))).isEqualTo("2026-11-17T00:00:00-04:00");
        assertThat(TextCells.excel(time)).isEqualTo(LocalDateTime.parse("2026-11-16T23:59:59"));
        assertThat(TextCells.csv((Instant) null)).isEmpty();
        assertThat(TextCells.excel(null)).isNull();
    }
}

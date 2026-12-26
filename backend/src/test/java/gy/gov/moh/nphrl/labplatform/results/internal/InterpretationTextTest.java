package gy.gov.moh.nphrl.labplatform.results.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import gy.gov.moh.nphrl.labplatform.results.internal.InterpretationSetting.Origin;
import gy.gov.moh.nphrl.labplatform.results.internal.InterpretationSetting.Standard;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The text check of interpretation settings (main-application plan, stage 7, step M7.1, design choice (b)): allowed and
 * refused strings, the per-field lengths, a refusal that never echoes the text, and the standard read from a form's
 * breakpoint statement.
 */
class InterpretationTextTest {

    @Test
    void allowedStrings() {
        for (String text : List.of(
                "CLSI M100, 36th edition",
                "EUCAST Breakpoint tables v 15.0",
                "Global CLSI-based (2024)",
                "Parameter set: AES/2024; build 9.02_a+b",
                "R\u00e9glage \u00e9tendu",
                "x")) {
            assertThat(InterpretationText.allowed(text, InterpretationText.GUIDELINE_MAX))
                    .as("%s is allowed", text)
                    .isTrue();
        }
    }

    @Test
    void refusedStrings() {
        for (String text : List.of(
                "",
                "CLSI\tM100",
                "CLSI\nM100",
                "Line one\r",
                "<script>",
                "a 'quoted' text",
                "a \"quoted\" text",
                "50% of",
                "M100 & more",
                "a=b",
                "under\u00a0no-break space",
                "zero\u200bwidth")) {
            assertThat(InterpretationText.allowed(text, InterpretationText.GUIDELINE_MAX))
                    .as(
                            "[%s] is refused",
                            text.replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r"))
                    .isFalse();
        }
        assertThat(InterpretationText.allowed(null, InterpretationText.GUIDELINE_MAX))
                .as("null is not an allowed text")
                .isFalse();
    }

    @Test
    void eachFieldHasItsOwnLength() {
        assertThat(InterpretationText.allowed("a".repeat(200), InterpretationText.GUIDELINE_MAX))
                .isTrue();
        assertThat(InterpretationText.allowed("a".repeat(201), InterpretationText.GUIDELINE_MAX))
                .isFalse();
        assertThat(InterpretationText.allowed("a".repeat(120), InterpretationText.PARAMETER_SET_NAME_MAX))
                .isTrue();
        assertThat(InterpretationText.allowed("a".repeat(121), InterpretationText.PARAMETER_SET_NAME_MAX))
                .isFalse();
        assertThat(InterpretationText.allowed("a".repeat(40), InterpretationText.SOFTWARE_VERSION_MAX))
                .isTrue();
        assertThat(InterpretationText.allowed("a".repeat(41), InterpretationText.SOFTWARE_VERSION_MAX))
                .isFalse();
    }

    @Test
    void aRefusalNamesTheFieldAndNeverTheText() {
        String planted = "planted-marker-text <not allowed>";

        assertThatThrownBy(() -> InterpretationText.checked("guideline", planted, InterpretationText.GUIDELINE_MAX))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("guideline")
                .hasMessageNotContaining("planted-marker-text")
                .hasMessageNotContaining("not allowed>");
        assertThat(InterpretationText.checked("guideline", null, InterpretationText.GUIDELINE_MAX))
                .as("an absent text is allowed (the column is optional)")
                .isNull();
    }

    @Test
    void theKeyChecksEveryText() {
        assertThatThrownBy(() -> new InterpretationSettingKey(
                        Standard.CLSI, "CLSI M100;", "set<1>", null, null, Origin.INSTRUMENT_REPORT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("parameter set name");
        assertThatThrownBy(() -> new InterpretationSettingKey(
                        Standard.CLSI, null, null, null, "9".repeat(41), Origin.INSTRUMENT_REPORT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("software version");
        assertThatThrownBy(() -> new InterpretationSettingKey(null, null, null, null, null, Origin.FORM_STATEMENT))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void aFormStatementNamesItsStandardAtItsStart() {
        assertThat(InterpretationSettingKey.formStatement("CLSI M100, 36th edition"))
                .isEqualTo(new InterpretationSettingKey(
                        Standard.CLSI, "CLSI M100, 36th edition", null, null, null, Origin.FORM_STATEMENT));
        assertThat(InterpretationSettingKey.formStatement("EUCAST Breakpoint tables v 15.0")
                        .standard())
                .isEqualTo(Standard.EUCAST);
        assertThat(InterpretationSettingKey.formStatement("CLSI").standard()).isEqualTo(Standard.CLSI);
        assertThat(InterpretationSettingKey.formStatement("CLSIX tables").standard())
                .as("a standard's name only as a whole word")
                .isEqualTo(Standard.NOT_STATED);
        String local = "Local breakpoints, CLSI based";
        assertThat(InterpretationSettingKey.formStatement(local))
                .as("kept as stated, under NOT_STATED")
                .isEqualTo(new InterpretationSettingKey(
                        Standard.NOT_STATED, local, null, null, null, Origin.FORM_STATEMENT));
        assertThat(InterpretationSettingKey.formStatement(null))
                .as("a version without a statement")
                .isEqualTo(new InterpretationSettingKey(
                        Standard.NOT_STATED, null, null, null, null, Origin.FORM_STATEMENT));
    }
}

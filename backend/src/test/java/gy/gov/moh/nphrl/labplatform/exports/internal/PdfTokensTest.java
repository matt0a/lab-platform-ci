package gy.gov.moh.nphrl.labplatform.exports.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Token parity (plan S3.10, U1-22): every colour of {@link PdfTokens} equals the screen's token of the same name. The
 * list below is copied from {@code frontend/src/styles/tokens.css} (the {@code :root} colour and chart palette
 * variables, whose source is {@code .claude/skills/ui-standards/reference.md}); no file outside {@code backend/} is
 * read. A token changed there must be changed here and in {@link PdfTokens}.
 */
class PdfTokensTest {

    /** From {@code frontend/src/styles/tokens.css}, copied as written there. */
    private static final Map<String, String> TOKENS_CSS = Map.of(
            "text", "#1b1f23",
            "muted", "#57606a",
            "border", "#c9ced4",
            "border-subtle", "#e5e8eb",
            "warning", "#8a5c00",
            "warning-bg", "#fff4d6",
            "chart-1", "#0072b2",
            "chart-2", "#d55e00");

    /** The PDF's token names that differ from the CSS variable's. */
    private static final Map<String, String> CSS_NAME = Map.of("grid", "border-subtle");

    @Test
    void everyColourEqualsTheScreensToken() {
        assertThat(PdfTokens.COLOURS).hasSize(TOKENS_CSS.size());
        for (PdfTokens.Colour colour : PdfTokens.COLOURS) {
            String css = CSS_NAME.getOrDefault(colour.name(), colour.name());
            assertThat(TOKENS_CSS).as(colour.name()).containsKey(css);
            assertThat(colour.hex().toLowerCase(Locale.ROOT)).as(colour.name()).isEqualTo(TOKENS_CSS.get(css));
        }
    }

    /**
     * The band colour (U2-2) is the plan's {@code #D9EAF4}: series colour 1 at the screen's band opacity (0.15, copied
     * from {@code frontend/src/components/charts/chartTokens.ts}) blended on white, each channel within one step of
     * {@code 255 - 0.15 * (255 - c)}; an opaque colour, so no transparency group is needed. The only colour the PDF
     * paints that is not a screen token.
     */
    @Test
    void theBandIsSeriesColourOneBlendedOnWhite() {
        assertThat(PdfTokens.BAND_OPACITY).isEqualTo(0.15);
        assertThat(PdfTokens.CHART_1_BAND.hex()).isEqualTo("#D9EAF4");
        String series = PdfTokens.CHART_1.hex();
        String band = PdfTokens.CHART_1_BAND.hex();
        for (int start : new int[] {1, 3, 5}) {
            int channel = Integer.parseInt(series.substring(start, start + 2), 16);
            double blended = 255 - PdfTokens.BAND_OPACITY * (255 - channel);
            assertThat(Integer.parseInt(band.substring(start, start + 2), 16))
                    .isCloseTo((int) Math.round(blended), org.assertj.core.data.Offset.offset(1));
        }
        assertThat(PdfTokens.ALL).containsAll(PdfTokens.COLOURS).contains(PdfTokens.CHART_1_BAND);
        assertThat(PdfTokens.ALL).hasSize(PdfTokens.COLOURS.size() + 1);
    }

    @Test
    void theChannelsAreTheHexDigits() {
        assertThat(PdfTokens.WARNING.red()).isEqualTo(0x8A / 255f);
        assertThat(PdfTokens.WARNING.green()).isEqualTo(0x5C / 255f);
        assertThat(PdfTokens.WARNING.blue()).isZero();
    }

    @Test
    void theSizesAreThePlans() {
        assertThat(PdfTokens.TITLE).isEqualTo(16f);
        assertThat(PdfTokens.HEADING).isEqualTo(11f);
        assertThat(PdfTokens.BODY).isEqualTo(9.5f);
        assertThat(PdfTokens.KEY_FIGURES).isEqualTo(8.5f);
        assertThat(PdfTokens.SMALL).isEqualTo(8f);
        assertThat(PdfTokens.KEY_FIGURES_LEADING).isEqualTo(11f);
        assertThat(PdfTokens.ROW).isEqualTo(10f);
        assertThat(PdfTokens.PADDING).isEqualTo(3f);
    }
}

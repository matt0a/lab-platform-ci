package gy.gov.moh.nphrl.labplatform.exports.internal;

import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The PDF summary's design tokens (plan S3.10, decision 10): the screen's colours from
 * {@code .claude/skills/ui-standards/reference.md} (as {@code frontend/src/styles/tokens.css} states them; held equal
 * by {@code PdfTokensTest}) and the print sizes in points. The only colours and sizes the writer uses: no gradients,
 * shadows, transparency or decoration.
 */
final class PdfTokens {

    private PdfTokens() {}

    /** An opaque sRGB colour, {@code #RRGGBB}. */
    record Colour(String name, String hex) {

        private static final Pattern HEX = Pattern.compile("#[0-9A-F]{6}");

        Colour {
            Objects.requireNonNull(name, "name");
            if (!HEX.matcher(hex).matches()) {
                throw new IllegalArgumentException("A colour is #RRGGBB in upper case");
            }
        }

        float red() {
            return channel(1);
        }

        float green() {
            return channel(3);
        }

        float blue() {
            return channel(5);
        }

        private float channel(int start) {
            return Integer.parseInt(hex.substring(start, start + 2), 16) / 255f;
        }
    }

    /** Body text ({@code --text}). */
    static final Colour TEXT = new Colour("text", "#1B1F23");

    /** Secondary text: footers, the period under a heading ({@code --muted}). */
    static final Colour MUTED = new Colour("muted", "#57606A");

    /** Table rules ({@code --border}). */
    static final Colour BORDER = new Colour("border", "#C9CED4");

    /** Lines between table rows ({@code --border-subtle}). */
    static final Colour GRID = new Colour("grid", "#E5E8EB");

    /** Warning text: the notice and low-confidence notes ({@code --warning}). */
    static final Colour WARNING = new Colour("warning", "#8A5C00");

    /** The notice's background ({@code --warning-bg}). */
    static final Colour WARNING_BACKGROUND = new Colour("warning-bg", "#FFF4D6");

    /** Chart series 1 ({@code --chart-1}). */
    static final Colour CHART_1 = new Colour("chart-1", "#0072B2");

    /** Chart series 2 ({@code --chart-2}). */
    static final Colour CHART_2 = new Colour("chart-2", "#D55E00");

    /** Every colour above: the screen's tokens. */
    static final List<Colour> COLOURS =
            List.of(TEXT, MUTED, BORDER, GRID, WARNING, WARNING_BACKGROUND, CHART_1, CHART_2);

    /** The screen's band opacity ({@code BAND_OPACITY} in {@code frontend/src/components/charts/chartTokens.ts}). */
    static final double BAND_OPACITY = 0.15;

    /**
     * The positivity chart's 95% interval band (plan S3.10, U2-2): series colour 1 at the band opacity, blended on white
     * into one opaque colour, so the PDF needs no transparency group. Not a screen token: derived from
     * {@link #CHART_1} ({@code PdfTokensTest} checks the blend).
     */
    static final Colour CHART_1_BAND = new Colour("chart-1-band", "#D9EAF4");

    /** Every colour the PDF may paint: the screen's tokens and the band derived from them. */
    static final List<Colour> ALL =
            List.of(TEXT, MUTED, BORDER, GRID, WARNING, WARNING_BACKGROUND, CHART_1, CHART_2, CHART_1_BAND);

    /** Title, 16/600. */
    static final float TITLE = 16f;

    /** Section headings, 11/600. */
    static final float HEADING = 11f;

    /** Body: the heading lines and the notice, 9.5/400. */
    static final float BODY = 9.5f;

    /** The key-figures table, 8.5/400 with a 600 header. */
    static final float KEY_FIGURES = 8.5f;

    /** Page-2 tables, the notes and the footers, 8. */
    static final float SMALL = 8f;

    /** Line pitch of the key-figures table's wrapped lines. */
    static final float KEY_FIGURES_LEADING = 11f;

    /** Row height of the page-2 tables. */
    static final float ROW = 10f;

    /** Cell padding left and right. */
    static final float PADDING = 3f;
}

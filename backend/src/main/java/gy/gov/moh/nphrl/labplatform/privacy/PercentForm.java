package gy.gov.moh.nphrl.labplatform.privacy;

/** How {@link ShownText} writes a percent (plan (f), "The signatures"). */
public enum PercentForm {

    /** "41.5%": the tiles ({@code tilePercent}) and the weekly tables' cells ({@code chartPercent}). */
    WITH_SIGN,

    /** "41.5": the digits alone, where the column header carries the "%" ({@code chartPercentFigure}). */
    DIGITS
}

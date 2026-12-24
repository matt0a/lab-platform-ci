package gy.gov.moh.nphrl.labplatform.privacy;

/**
 * Who a figure is shown to (plan stage 4, rule R0; D240). Decided by the server from the access context, never by a
 * request parameter; that resolution is not this module's (it would need {@code identity}).
 */
public enum Audience {

    /**
     * The reader holds {@code RESULT_READ} in the department the figure counts, so may open the records it counts. Sees
     * exact values, small counts included, unless {@code labplatform.privacy.hide-for-record-readers} is on.
     */
    RECORD_READER,

    /**
     * The reader may not open the department's records, or the figure goes into a file that leaves the department.
     * Small counts are hidden (R1 to R6).
     */
    FIGURES_ONLY;

    /**
     * The audience of every file that leaves the department (the PDF summary, the summary sheets of the Excel exports
     * and of the culture workbooks), whoever made it: always {@link #FIGURES_ONLY}.
     */
    public static Audience leavingDepartment() {
        return FIGURES_ONLY;
    }
}

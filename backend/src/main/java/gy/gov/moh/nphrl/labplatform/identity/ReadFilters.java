package gy.gov.moh.nphrl.labplatform.identity;

import java.time.LocalDate;

/**
 * The filters of a list read, as {@link ReadAudited} records them (main-application plan, section 5d, parts (a) and
 * (c); step M4.5a): each optional. The controller passes them from the parsed query it gives the service; the
 * per-kind table of {@link ReadAudited} validates them (codes only; the status {@code ENTERED} or {@code VERIFIED}).
 *
 * @param testCode the test filter: a test's configured code, or null
 * @param resultStatus the status filter, or null
 * @param firstDay the Guyana date of the list's {@code from}, or null
 * @param lastDay the Guyana date of the instant just before its exclusive {@code to}, or null
 */
public record ReadFilters(String testCode, String resultStatus, LocalDate firstDay, LocalDate lastDay) {

    /** No filter at all. */
    public static final ReadFilters NONE = new ReadFilters(null, null, null, null);
}

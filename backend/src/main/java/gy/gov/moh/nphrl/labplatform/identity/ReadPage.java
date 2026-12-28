package gy.gov.moh.nphrl.labplatform.identity;

/**
 * Which page of a keyset-paged list a list read served (main-application plan, section 5d, part (a); step M4.5): the
 * first page, or the page after or before a cursor. Recorded in the row's {@code diff} as {@code "page"}, in lower case.
 */
public enum ReadPage {
    /** The first page (no cursor). */
    FIRST,
    /** The page after a cursor. */
    AFTER,
    /** The page before a cursor. */
    BEFORE
}

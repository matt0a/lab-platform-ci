package gy.gov.moh.nphrl.labplatform;

import java.util.List;

/**
 * The one home of intentional obsolete paging requests (main-application plan M1.19): constants only, no request code.
 * Every test that deliberately sends the removed page-number parameter, or names the removed response fields, takes
 * them from here, so that no other test file spells an obsolete request. M1.20's {@code NoOffsetPagingRequestsTest}
 * excepts exactly this file and its own, and checks that this one holds no request code.
 *
 * <p>The four keyset lists ({@code /api/v1/results}, {@code /api/v1/qc/runs}, {@code /api/v1/audit-events},
 * {@code /api/v1/notifications}) refuse every one of {@link #OBSOLETE_QUERIES} with a 400 field error on
 * {@link #PARAMETER}, and their answers carry neither {@link #PAGE_FIELD} nor {@link #TOTAL_PAGES_FIELD}.
 */
public final class OffsetPagingRejection {

    /** The removed query parameter, and the field of its refusal. */
    public static final String PARAMETER = "page";

    /** The removed response field holding the page number. */
    public static final String PAGE_FIELD = "page";

    /** The removed response field holding the number of pages. */
    public static final String TOTAL_PAGES_FIELD = "totalPages";

    /** The first page by number. */
    public static final String FIRST_PAGE = "page=0";

    /** A later page by number. */
    public static final String SECOND_PAGE = "page=1";

    /** A negative page number. */
    public static final String NEGATIVE_PAGE = "page=-1";

    /** Not a number. */
    public static final String NOT_A_NUMBER = "page=abc";

    /** Present with no value: refused as well (the parameter is refused when sent at all). */
    public static final String EMPTY_PAGE = "page=";

    /** Beyond every former limit. */
    public static final String DEEP_PAGE = "page=100001";

    /** The parameter sent twice. */
    public static final String REPEATED_PAGE = "page=0&page=1";

    /** A value shaped like a patient code (synthetic): sent as the page, it must never be echoed. */
    public static final String IDENTIFIER_VALUE = "P-7F3K9Q";

    /** The identifier-shaped value as the page. */
    public static final String IDENTIFIER_SHAPED_PAGE = "page=" + IDENTIFIER_VALUE;

    /**
     * Every form of the obsolete parameter a test sends, each to be appended to a query after {@code ?} or {@code &}.
     */
    public static final List<String> OBSOLETE_QUERIES = List.of(
            FIRST_PAGE,
            SECOND_PAGE,
            NEGATIVE_PAGE,
            NOT_A_NUMBER,
            EMPTY_PAGE,
            DEEP_PAGE,
            REPEATED_PAGE,
            IDENTIFIER_SHAPED_PAGE);

    /**
     * The same forms as values, for the query parsers' unit tests, which receive the parameter's value as the controller
     * does (the parameter sent twice arrives joined by a comma). An empty value is refused too.
     */
    public static final List<String> OBSOLETE_VALUES =
            List.of("0", "1", "-1", "abc", "", " ", "100001", "0,1", IDENTIFIER_VALUE);

    private OffsetPagingRejection() {}
}

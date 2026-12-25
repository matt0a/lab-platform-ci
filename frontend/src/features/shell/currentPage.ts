/*
 * A shell link to the page already shown (S3.6, found in S3.7): the click
 * stays on the page and asks for its data again, rather than navigating to
 * the same address (which would drop the URL's range, facility or tab and
 * fetch nothing, as the cached answers are still within their 30 s).
 */

/** A path without its trailing slash (the root stays "/"). */
function trimmed(path: string): string {
  return path.length > 1 && path.endsWith('/') ? path.slice(0, -1) : path
}

/** The link leads to the page being shown (the path alone; the URL's search is the page's own state). */
export function isCurrentPage(href: string, pathname: string): boolean {
  return trimmed(href) === trimmed(pathname)
}

/*
 * The entry forms: register a sample, enter a result (the culture form
 * included), enter a QC run. Their pages read the test list, the form schema
 * and the sample lookup; a refresh of those that failed, or that came back
 * with a test retired meanwhile, would take the form off the screen with
 * what the user typed. On these pages the current link does nothing.
 */
const ENTRY_FORM_PAGE = /^\/d\/[^/]+\/(?:samples|results|qc)\/new$/

/** The page is an entry form, whose data is not asked for again from the navigation. */
export function isEntryFormPage(pathname: string): boolean {
  return ENTRY_FORM_PAGE.test(trimmed(pathname))
}

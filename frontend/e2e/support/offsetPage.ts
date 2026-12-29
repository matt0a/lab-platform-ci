import { invalidRequest, refusedOffsetPage } from '../../src/test/fakeCursor.ts'

/*
 * The API's refusal of a page number on the four keyset lists (results, QC runs, alerts, audit
 * records; M1.19), for the browser tests' own answers of those lists (main-application plan M1.20,
 * Amendment 17). A request that pages by number in a form no source scan sees fails here as it
 * fails on the server: a 400 with the API's field error, never an answer.
 */

/** The four keyset lists' addresses (M1.10 to M1.13). */
export const KEYSET_LISTS: readonly string[] = [
  '/api/v1/results',
  '/api/v1/qc/runs',
  '/api/v1/notifications',
  '/api/v1/audit-events',
]

/**
 * What a refusal reads of a route and how it answers: the shape of Playwright's `Route` that is
 * used here, so the refusal (and the hold of `support/pager.ts`) can be driven without a browser.
 */
export interface RefusableRoute {
  request(): { method(): string; url(): string }
  fulfill(response: { status: number; contentType: string; body: string }): Promise<void>
}

/**
 * The API's 400 for a GET of a keyset list that carries a page number at all (any value, an empty
 * one included), with the API's validation answer (`invalidRequest` in `src/test/fakeCursor.ts`:
 * the API's title, detail and field error); null for any other request. Every route handler that
 * answers one of the four lists in the browser calls this first, before it holds, fails or answers
 * the request. The API answers 401, then 403, then this; the browser tests' fakes have no sign-in
 * or permission check of their own.
 */
export function refuseOffsetPage(route: RefusableRoute): Promise<void> | null {
  const request = route.request()
  if (request.method() !== 'GET') return null
  const refused = refusedOffsetPage(new URL(request.url()).searchParams)
  if (!refused) return null
  return route.fulfill({
    status: 400,
    contentType: 'application/problem+json',
    body: JSON.stringify(invalidRequest([refused])),
  })
}

/**
 * `refuseOffsetPage` for a route that may match any address (a hold, `support/pager.ts`): only a
 * GET of one of the four keyset lists is refused; null for every other request.
 */
export function refuseOffsetPageOfList(route: RefusableRoute): Promise<void> | null {
  if (!KEYSET_LISTS.includes(new URL(route.request().url()).pathname)) return null
  return refuseOffsetPage(route)
}

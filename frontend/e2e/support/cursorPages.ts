/*
 * Walks a keyset-paged list to its end (main-application plan M1.17, part of C49). The four long
 * lists (results, QC runs, audit events, notifications) answer one page with `items` and
 * `nextCursor`: the position of the next page, sent back as `cursor` with the same filters, or
 * null on the last page. `allCursorPages` asks for the first page with no cursor, follows
 * `nextCursor` until it is null, and returns every row in the order served.
 *
 * It fails closed, so a list that does not end cannot hang a test or pass it on part of the rows:
 * more than `limit` pages, a cursor returned twice, or a page without a `nextCursor` field is an
 * error. The errors name no cursor, row or address (a cursor holds a row's time and id; an address
 * holds the filters), so nothing from the data reaches the test output through them.
 *
 * A pure function: the requests are the caller's `fetchPage`, so its traversal is proven by
 * `cursor-pages.spec.ts` with scripted pages, whatever the seed's size.
 */

/** One page of a cursor-paged list, as far as the walk reads it. */
export interface CursorPage<T> {
  items: readonly T[]
  /** The next page's position; null on the last page. */
  nextCursor: string | null
}

/**
 * Every row of the list, page after page from the first (`fetchPage(undefined)`), following
 * `nextCursor`; at most `limit` pages.
 *
 * @throws if the list has more than `limit` pages, returns a cursor it returned before, or a page
 *     comes without a `nextCursor` (a non-empty string, or null on the last page)
 */
export async function allCursorPages<T>(
  fetchPage: (cursor: string | undefined) => Promise<CursorPage<T>>,
  limit: number,
): Promise<T[]> {
  if (!Number.isInteger(limit) || limit < 1) {
    throw new Error('The page limit must be a whole number of at least 1.')
  }
  const rows: T[] = []
  const seen = new Set<string>()
  let cursor: string | undefined
  for (let pages = 1; pages <= limit; pages += 1) {
    const { items, nextCursor } = await fetchPage(cursor)
    rows.push(...items)
    if (nextCursor === null) return rows
    if (typeof nextCursor !== 'string' || nextCursor === '') {
      throw new Error('A page came without a nextCursor (a position, or null on the last page).')
    }
    if (seen.has(nextCursor)) {
      throw new Error('A cursor was returned twice; the list does not end.')
    }
    seen.add(nextCursor)
    cursor = nextCursor
  }
  throw new Error(`More than ${limit} pages; the list did not end within the limit.`)
}

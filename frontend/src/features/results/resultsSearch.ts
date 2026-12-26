import { z } from 'zod'

import type { ListResultsParams } from '@/api/results'

import {
  createTimeRangeSearchSchema,
  DEFAULT_RANGE,
  resolveTimeRange,
  type RangeKey,
  type ResolvedRange,
  type TimeRangeSearch,
} from '@/lib/timeRange'

/*
 * The results table's state in the URL (plan S1.14, §2.9): the time range
 * (`range`, `from`, `to`, as in the charts), and `test`, `status`, `sort`,
 * `size`, and the page as `cursor` and `row` (main-application plan M1.14 and
 * Amendment 5). Defaults are left out of the URL, so `/d/serology/results`
 * is the newest 50 results of the last 30 days. A value the page cannot use
 * (an unknown status, size 7, a malformed test code or cursor) is dropped and
 * the default applies: an odd address never shows an error page.
 *
 * `cursor` is the API's opaque position (a time and a row id, `KeysetCursor`);
 * absent, the first page. `row` is display-only: the estimated position of the
 * page's first row, for "Showing 51 to 100 of 1,234". It is never sent to the
 * API, never part of a query key and never used to choose rows; without a
 * `cursor` it means nothing and is dropped. `from` stays the start date of a
 * custom range: the two keys are parsed independently.
 */

/** Page sizes offered; the API allows at most 200. */
export const PAGE_SIZES = [25, 50, 100, 200] as const
export type PageSize = (typeof PAGE_SIZES)[number]
export const DEFAULT_PAGE_SIZE: PageSize = 50

/**
 * A cursor as the API writes it (`KeysetCursor`): unpadded base64url, at most
 * 256 characters. Anything else is not a position the API gave, so the page
 * starts at the first page without asking.
 */
export const CURSOR = /^[A-Za-z0-9_-]{1,256}$/

/** Statuses as written in the URL, and as the API expects them. */
/*
 * Verified is not offered (S2.16 browser review): the MVP has no verification
 * step (D8), so it could only ever find nothing. The API still knows the
 * status; an old address with `status=verified` falls back to all statuses.
 */
export const STATUSES = ['entered'] as const
export type StatusKey = (typeof STATUSES)[number]
export const STATUS_API: Readonly<Record<StatusKey, 'ENTERED' | 'VERIFIED'>> = {
  entered: 'ENTERED',
}

/** Sort orders: the API sorts by received time only. */
export const SORTS = ['received-desc', 'received-asc'] as const
export type SortKey = (typeof SORTS)[number]
export const DEFAULT_SORT: SortKey = 'received-desc'
const SORT_API: Readonly<Record<SortKey, 'receivedAt,desc' | 'receivedAt,asc'>> = {
  'received-desc': 'receivedAt,desc',
  'received-asc': 'receivedAt,asc',
}

/** A department test code (same rule as the entry page's `?test=`). */
export const TEST_CODE = /^[a-z][a-z0-9_-]{0,63}$/

export interface ResultsSearch extends Omit<TimeRangeSearch, 'range'> {
  /** Absent: the default, 30 days. */
  range?: RangeKey
  test?: string
  status?: StatusKey
  /** Absent: newest first. */
  sort?: SortKey
  /** The API's position of the page; absent: the first page. */
  cursor?: string
  /** Display-only estimate of the page's first row (1 or more); only with a `cursor`. */
  row?: number
  /**
   * Offset paging's key before M1.14. Never kept: read only so that an old
   * address with a page number loses it instead of carrying it into every link.
   */
  page?: never
  /** Absent: 50. */
  size?: PageSize
}

/**
 * The display-only `row`: a whole number of 1 or more, from a number or a
 * string of digits; anything else fails (the cursor-paged screens share it).
 */
export const rowNumber = z
  .unknown()
  .transform((value) =>
    typeof value === 'number'
      ? value
      : typeof value === 'string' && /^[0-9]{1,16}$/.test(value)
        ? Number(value)
        : Number.NaN,
  )
  .pipe(z.number().int().min(1).max(Number.MAX_SAFE_INTEGER))

/**
 * Every field falls back on its own: a bad `cursor` does not reset the test or
 * the range. Invalid values become `undefined` (not left out), because
 * TanStack Router merges the raw search params under the validated ones.
 */
const filtersSchema = z.object({
  test: z.string().regex(TEST_CODE).optional().catch(undefined),
  status: z.enum(STATUSES).optional().catch(undefined),
  sort: z
    .enum(SORTS)
    .optional()
    .transform((value) => (value === DEFAULT_SORT ? undefined : value))
    .catch(undefined),
  cursor: z.string().regex(CURSOR).optional().catch(undefined),
  row: rowNumber.optional().catch(undefined),
  size: z.coerce
    .number()
    .refine((value): value is PageSize => (PAGE_SIZES as readonly number[]).includes(value))
    .optional()
    .transform((value) => (value === DEFAULT_PAGE_SIZE ? undefined : (value as PageSize)))
    .catch(undefined),
})

/** `validateSearch` for `/d/$dept/results` (and its detail page). `now` is injectable for tests. */
export function createResultsSearchSchema(now: () => Date = () => new Date()) {
  const range = createTimeRangeSearchSchema(now)
  // Input: any of the keys, any value (links pass a ResultsSearch); each part checks its own.
  const anyValue = z.unknown().optional()
  return z
    .object({
      range: anyValue,
      from: anyValue,
      to: anyValue,
      test: anyValue,
      status: anyValue,
      sort: anyValue,
      cursor: anyValue,
      row: anyValue,
      page: anyValue,
      size: anyValue,
    })
    .catch({})
    .transform((raw): ResultsSearch => {
      const time = range.parse(raw)
      const filters = filtersSchema.parse(raw)
      return {
        ...time,
        // The default range is left out of the URL like every other default.
        range: time.range === DEFAULT_RANGE ? undefined : time.range,
        ...filters,
        // A row number means something only beside the cursor it was counted for.
        row: filters.cursor === undefined ? undefined : filters.row,
        page: undefined,
      }
    })
}

export const resultsSearchSchema = createResultsSearchSchema()

/** The search with every default filled in. */
export interface EffectiveResultsSearch {
  range: ResolvedRange
  test: string | undefined
  status: StatusKey | undefined
  sort: SortKey
  size: PageSize
}

/** The time range part, as the picker and `resolveTimeRange` take it. */
export function timeRangeOf(search: ResultsSearch): TimeRangeSearch {
  return { range: search.range ?? DEFAULT_RANGE, from: search.from, to: search.to }
}

export function effectiveSearch(search: ResultsSearch, now: Date): EffectiveResultsSearch {
  return {
    range: resolveTimeRange(timeRangeOf(search), now),
    test: search.test,
    status: search.status,
    sort: search.sort ?? DEFAULT_SORT,
    size: search.size ?? DEFAULT_PAGE_SIZE,
  }
}

/**
 * The URL state as API query parameters. `knownTests` are the department's
 * test codes: a test that is not one of them is dropped (the table then shows
 * all tests, as the test filter does), rather than asking the API for it.
 * The page is the `cursor` alone (none: the first page); `row` is never read
 * here, so it cannot reach the API or the query key.
 */
export function toListQuery(
  department: string,
  search: ResultsSearch,
  now: Date,
  knownTests: readonly string[],
): ListResultsParams {
  const effective = effectiveSearch(search, now)
  const test = effective.test && knownTests.includes(effective.test) ? effective.test : undefined
  return {
    department,
    ...(test ? { test } : {}),
    ...(effective.status ? { status: STATUS_API[effective.status] } : {}),
    from: effective.range.start,
    to: effective.range.end,
    ...(search.cursor ? { cursor: search.cursor } : {}),
    size: effective.size,
    sort: SORT_API[effective.sort],
  }
}

/**
 * Search params for a change of filter, range, sort or page size: back to the
 * first page, without `cursor` and `row` (a position means nothing under other
 * filters); other settings stay.
 */
export function withFilter(
  search: ResultsSearch,
  change: Partial<Pick<ResultsSearch, 'test' | 'status' | 'sort' | 'size'>> | TimeRangeSearch,
): ResultsSearch {
  const next: ResultsSearch = { ...search, ...change, cursor: undefined, row: undefined }
  if ('range' in change) {
    // A preset carries no dates; drop any custom dates that were there.
    next.from = change.range === 'custom' ? change.from : undefined
    next.to = change.range === 'custom' ? change.to : undefined
    if (next.range === DEFAULT_RANGE) next.range = undefined
  }
  if (next.sort === DEFAULT_SORT) next.sort = undefined
  if (next.size === DEFAULT_PAGE_SIZE) next.size = undefined
  return next
}

/**
 * Search params for another page: its `cursor` and, when the position is
 * known, its `row`; without a cursor, the first page (no `row` either).
 */
export function withPlace(
  search: ResultsSearch,
  place: { cursor?: string; row?: number },
): ResultsSearch {
  return {
    ...search,
    cursor: place.cursor,
    row: place.cursor === undefined ? undefined : place.row,
  }
}

/**
 * TanStack Router marks a link current (`aria-current="page"`) when its
 * address is a prefix of this one and its search a subset of this one, so
 * "First" would be "current" on page 2. Links within the results views are
 * current only when they point at exactly this address.
 */
export const EXACT_ONLY = { exact: true, includeSearch: true } as const

import { z } from 'zod'

import type { QcLot, QcReviewState, QcRunStatus, QcRunsQuery, QcWindow } from '@/api/qc'
import { toDashboardSearch, type DashboardSearch } from '@/features/dashboard/dashboardSearch'
import {
  CURSOR,
  DEFAULT_PAGE_SIZE,
  PAGE_SIZES,
  rowNumber,
  TEST_CODE,
  type PageSize,
} from '@/features/results/resultsSearch'
import {
  addCalendarDays,
  createTimeRangeSearchSchema,
  guyanaToday,
  inclusiveDays,
  MAX_CUSTOM_DAYS,
  PRESET_DAYS,
  DEFAULT_RANGE,
  resolveTimeRange,
  type ResolvedRange,
  type TimeRangeSearch,
} from '@/lib/timeRange'

/*
 * The QC pages' state in the URL (plan S2.9a, §2.9).
 *
 * `/d/$dept/qc`: `test`, `status`, `review`, `size`, and the page as `cursor`
 * and the display-only `row` (main-application plan M1.15, Amendment 5: as on
 * the results screen; `row` is never sent and means nothing without a
 * `cursor`). Defaults are left out, so `/d/haem-chem/qc` is the newest 50 runs
 * of every test. A value the page cannot use is dropped and the default
 * applies; an odd address never shows an error page. The runs API has no date
 * filter (S2.6a), so the list has no time range: it is newest first, paged.
 *
 * `/d/$dept/qc/$lot`: the time range of the chart (`range`, or
 * `range=custom&from=&to=`, 30 days when absent), as on the dashboard.
 */

export const QC_STATUSES = ['accepted', 'warning', 'rejected'] as const
export type QcStatusKey = (typeof QC_STATUSES)[number]
export const QC_STATUS_API: Readonly<Record<QcStatusKey, QcRunStatus>> = {
  accepted: 'ACCEPTED',
  warning: 'WARNING',
  rejected: 'REJECTED',
}

export const QC_REVIEWS = ['open', 'closed', 'none'] as const
export type QcReviewKey = (typeof QC_REVIEWS)[number]
export const QC_REVIEW_API: Readonly<Record<QcReviewKey, QcReviewState>> = {
  open: 'OPEN',
  closed: 'CLOSED',
  none: 'NONE',
}

export interface QcRunsSearch {
  test?: string
  status?: QcStatusKey
  review?: QcReviewKey
  /** The API's position of the page; absent: the first page. */
  cursor?: string
  /** Display-only estimate of the page's first row (1 or more); only with a `cursor`. */
  row?: number
  /** Offset paging's key before M1.15: read only so that an old address loses it. */
  page?: never
  /** Absent: 50. */
  size?: PageSize
}

/**
 * Each field falls back on its own. Invalid values become `undefined` (not
 * left out), because TanStack Router merges the raw search params under the
 * validated ones.
 */
export const qcRunsSearchSchema = z
  .object({
    test: z.unknown().optional(),
    status: z.unknown().optional(),
    review: z.unknown().optional(),
    cursor: z.unknown().optional(),
    row: z.unknown().optional(),
    page: z.unknown().optional(),
    size: z.unknown().optional(),
  })
  .catch({})
  .transform((raw): QcRunsSearch => {
    const parsed = z
      .object({
        test: z.string().regex(TEST_CODE).optional().catch(undefined),
        status: z.enum(QC_STATUSES).optional().catch(undefined),
        review: z.enum(QC_REVIEWS).optional().catch(undefined),
        cursor: z.string().regex(CURSOR).optional().catch(undefined),
        row: rowNumber.optional().catch(undefined),
        size: z.coerce
          .number()
          .refine((value): value is PageSize => (PAGE_SIZES as readonly number[]).includes(value))
          .optional()
          .transform((value) => (value === DEFAULT_PAGE_SIZE ? undefined : (value as PageSize)))
          .catch(undefined),
      })
      .parse(raw)
    return {
      ...parsed,
      // A row number means something only beside the cursor it was counted for.
      row: parsed.cursor === undefined ? undefined : parsed.row,
      page: undefined,
    }
  })

/**
 * The URL state as API query parameters. A test that is not one of the
 * department's is dropped (the list then shows every test, as the filter
 * does), rather than asking the API for it. The page is the `cursor` alone
 * (none: the first page); `row` is never read here.
 */
export function toRunsQuery(
  department: string,
  search: QcRunsSearch,
  knownTests: readonly string[],
): QcRunsQuery {
  const test = search.test && knownTests.includes(search.test) ? search.test : undefined
  return {
    department,
    ...(test ? { test } : {}),
    ...(search.status ? { status: QC_STATUS_API[search.status] } : {}),
    ...(search.review ? { review: QC_REVIEW_API[search.review] } : {}),
    ...(search.cursor ? { cursor: search.cursor } : {}),
    size: search.size ?? DEFAULT_PAGE_SIZE,
  }
}

/**
 * Search params for a change of filter or page size: back to the first page,
 * without `cursor` and `row`; other settings stay.
 */
export function withRunsFilter(
  search: QcRunsSearch,
  change: Partial<Pick<QcRunsSearch, 'test' | 'status' | 'review' | 'size'>>,
): QcRunsSearch {
  const next: QcRunsSearch = { ...search, ...change, cursor: undefined, row: undefined }
  if (next.size === DEFAULT_PAGE_SIZE) next.size = undefined
  return next
}

/**
 * Search params for another page: its `cursor` and, when the position is
 * known, its `row`; without a cursor, the first page (no `row` either).
 */
export function withRunsPlace(
  search: QcRunsSearch,
  place: { cursor?: string; row?: number },
): QcRunsSearch {
  return {
    ...search,
    cursor: place.cursor,
    row: place.cursor === undefined ? undefined : place.row,
  }
}

/**
 * How far ahead of its clock the API accepts a QC run's time (S2.6a: runs
 * more than 5 minutes ahead are refused). Just before Guyana midnight an
 * accepted run can therefore fall on tomorrow.
 */
export const QC_CLOCK_TOLERANCE_MS = 5 * 60_000

/** The last Guyana day an accepted run can fall on: today, or tomorrow just before midnight. */
function latestRunDay(now: Date): string {
  return guyanaToday(new Date(now.getTime() + QC_CLOCK_TOLERANCE_MS))
}

/**
 * `validateSearch` for `/d/$dept/qc/$lot`: the chart's time range, default
 * 30 days. A custom end day may be the latest day a run can fall on (the
 * API's clock tolerance), so the period opened for such a run is kept.
 */
export function createLeveyJenningsSearchSchema(now: () => Date = () => new Date()) {
  return createTimeRangeSearchSchema(
    () => new Date(now().getTime() + QC_CLOCK_TOLERANCE_MS),
  ).transform(toDashboardSearch)
}

export const leveyJenningsSearchSchema = createLeveyJenningsSearchSchema()

/** The chart's period: Guyana calendar days, and the window the API is asked for. */
export function chartWindow(
  range: TimeRangeSearch,
  now: Date,
): { resolved: ResolvedRange; window: QcWindow } {
  const resolved = resolveTimeRange(range, now)
  return { resolved, window: { from: resolved.start, to: resolved.end } }
}

/**
 * Where a chart was opened from, when that is not the QC runs list (S3.6): an
 * alert on the Open tab (`alerts`) or the All tab (`all-alerts`) of the
 * alerts page. It travels in the router's history state, not the address: it
 * names a page, never a record, it survives a reload and Back/Forward in the
 * same tab, and a link copied elsewhere simply goes back to the QC runs.
 * A result opened from an alert carries the same state (its page offers
 * "Back to alerts" the same way).
 */
export const CHART_ORIGINS = ['alerts', 'all-alerts'] as const
export type ChartOrigin = (typeof CHART_ORIGINS)[number]

declare module '@tanstack/react-router' {
  interface HistoryState {
    /** Where the QC chart on this history entry was opened from (`chartState`). */
    chartBack?: ChartOrigin
  }
}

/** The history state for a chart link: where its back link returns. */
export function chartState(back: ChartOrigin | undefined): { chartBack?: ChartOrigin } {
  return back ? { chartBack: back } : {}
}

/** The chart's origin from a history entry's state; anything unknown counts as none. */
export function chartOriginOf(state: unknown): ChartOrigin | undefined {
  if (typeof state !== 'object' || state === null) return undefined
  const back: unknown = (state as Record<string, unknown>).chartBack
  return CHART_ORIGINS.find((origin) => origin === back)
}

/** Days either side of a run when its chart opens on a period of its own. */
const AROUND_RUN_DAYS = 15

/**
 * The chart period a run's link opens on, which always contains the run:
 * the default 30 days while the run is in them; otherwise the 30 days around
 * the run's Guyana day, ending no later than the latest day a run can fall
 * on (tomorrow just before midnight, for a run a few minutes ahead of the
 * clock) and never before the run's own day.
 */
export function chartSearchForRun(runAt: string, now: Date): DashboardSearch {
  const today = guyanaToday(now)
  const day = guyanaToday(new Date(runAt))
  if (day <= today && inclusiveDays(day, today) <= PRESET_DAYS[DEFAULT_RANGE]) {
    return toDashboardSearch({ range: DEFAULT_RANGE })
  }
  const latest = latestRunDay(now)
  const from = addCalendarDays(day, -AROUND_RUN_DAYS)
  const end = addCalendarDays(day, AROUND_RUN_DAYS - 1)
  const capped = end < latest ? end : latest
  return { range: 'custom', from, to: capped < day ? day : capped }
}

/**
 * The lot's whole period of use as a custom range: from its first Guyana day
 * to its last (while it is still in use, the latest day a run can fall on:
 * today, or tomorrow just before midnight), at most the longest custom range
 * (its last 366 days). Null for a lot that starts after that.
 */
export function lotPeriodSearch(lot: Pick<QcLot, 'validFrom' | 'validTo'>, now: Date) {
  const latest = latestRunDay(now)
  const first = guyanaToday(new Date(lot.validFrom))
  const last = lot.validTo ? guyanaToday(new Date(Date.parse(lot.validTo) - 1)) : latest
  const to = last < latest ? last : latest
  if (first > to) return null
  const from =
    inclusiveDays(first, to) > MAX_CUSTOM_DAYS ? addCalendarDays(to, -(MAX_CUSTOM_DAYS - 1)) : first
  return { range: 'custom' as const, from, to }
}

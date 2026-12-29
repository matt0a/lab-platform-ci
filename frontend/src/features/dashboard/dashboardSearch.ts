import {
  createTimeRangeSearchSchema,
  DEFAULT_RANGE,
  METRICS_DATE_BOUNDS,
  type RangeKey,
  type TimeRangeSearch,
} from '@/lib/timeRange'

/*
 * The dashboard's time range in the URL (plan S2.8a, §2.9): `?range=7d`, or
 * `?range=custom&from=&to=`. The default, 30 days, is left out of the URL
 * (as on the results page), so `/d/serology` stays a clean address; anything
 * unusable falls back to it.
 */

export interface DashboardSearch {
  /** Absent: the default, 30 days. */
  range?: RangeKey
  from?: string
  to?: string
}

/**
 * The URL form of a time range: the default becomes `undefined` (not left
 * out), because TanStack Router merges the raw search params under the
 * validated ones and would otherwise keep a stray `range=30d`.
 */
export function toDashboardSearch(range: TimeRangeSearch): DashboardSearch {
  if (range.range === DEFAULT_RANGE) return { range: undefined, from: undefined, to: undefined }
  return range
}

/**
 * `validateSearch` for `/d/$dept`. Custom dates keep to the metrics API's
 * bounds (2000–2099), so the API is never asked for a period it refuses.
 */
export const dashboardSearchSchema = createTimeRangeSearchSchema(
  undefined,
  METRICS_DATE_BOUNDS,
).transform(toDashboardSearch)

/** The time range a dashboard URL stands for. */
export function timeRangeOf(search: DashboardSearch): TimeRangeSearch {
  return search.range === 'custom'
    ? { range: 'custom', from: search.from, to: search.to }
    : { range: search.range ?? DEFAULT_RANGE }
}

import { TZDate } from '@date-fns/tz'
import { format } from 'date-fns'
import { z } from 'zod'

import { formatDateRange, GUYANA_TIME_ZONE, isCalendarDate } from './format'

/*
 * Time ranges in America/Guyana calendar days (lab-qc-statistics "Period
 * comparison"). "Last 30 days" is the 30 Guyana calendar days ending today,
 * inclusive. The query window is [start, end) in UTC instants; the previous
 * window is the same length immediately before. "This quarter" runs from the
 * first day of the current calendar quarter to today, "This year" from
 * 1 January to today (plan S2.15, D61); their previous window is the same
 * number of days immediately before, as for the other presets.
 */

export const RANGE_PRESETS = ['7d', '30d', '60d', '90d', 'quarter', 'year'] as const
export type RangePreset = (typeof RANGE_PRESETS)[number]
/** The presets of a fixed number of days ending today. */
export type DayPreset = Exclude<RangePreset, 'quarter' | 'year'>
export type RangeKey = RangePreset | 'custom'

export const DEFAULT_RANGE: DayPreset = '30d'

/** Longest custom range, in calendar days (one leap year). */
export const MAX_CUSTOM_DAYS = 366

/** First and last calendar day (`yyyy-MM-dd`, inclusive) a custom range may use. */
export interface DateBounds {
  first: string
  last: string
}

/**
 * The days the metrics API accepts in a custom period (S2.5: 2000-01-01 to
 * 2099-12-31). Only pages that ask the metrics API pass these (the
 * dashboard); the results API takes any date, so the results page keeps
 * historical ranges (S2.8a review).
 */
export const METRICS_DATE_BOUNDS: DateBounds = { first: '2000-01-01', last: '2099-12-31' }

export const PRESET_DAYS: Readonly<Record<DayPreset, number>> = {
  '7d': 7,
  '30d': 30,
  '60d': 60,
  '90d': 90,
}

/** The time range as kept in the URL: `?range=30d` or `?range=custom&from=2026-10-01&to=2026-10-31`. */
export interface TimeRangeSearch {
  range: RangeKey
  /** `yyyy-MM-dd`, only with `range=custom`. */
  from?: string
  /** `yyyy-MM-dd`, inclusive, only with `range=custom`. */
  to?: string
}

export interface ResolvedWindow {
  /** First calendar day, `yyyy-MM-dd`. */
  from: string
  /** Last calendar day (inclusive), `yyyy-MM-dd`. */
  to: string
  /** Guyana midnight at the start of `from`, as a UTC ISO instant. */
  start: string
  /** Guyana midnight after `to` (exclusive), as a UTC ISO instant. */
  end: string
  /** `18 Oct – 16 Nov 2026`. */
  label: string
  /** `18 Oct – 16 Nov` (year only when the ends are in different years), for "vs ..." wording. */
  shortLabel: string
}

export interface ResolvedRange extends ResolvedWindow {
  key: RangeKey
  days: number
  previous: ResolvedWindow
}

const DAY_MS = 24 * 60 * 60 * 1000

/** Today's calendar date in Guyana, `yyyy-MM-dd`. */
export function guyanaToday(now: Date): string {
  return format(new TZDate(now.getTime(), GUYANA_TIME_ZONE), 'yyyy-MM-dd')
}

/** Calendar arithmetic on `yyyy-MM-dd` (no time zone involved). */
export function addCalendarDays(date: string, days: number): string {
  const [y, m, d] = date.split('-').map(Number)
  return new Date(Date.UTC(y, m - 1, d) + days * DAY_MS).toISOString().slice(0, 10)
}

/** Whole calendar days from `from` to `to`, inclusive of both. */
export function inclusiveDays(from: string, to: string): number {
  const ms = (date: string) => {
    const [y, m, d] = date.split('-').map(Number)
    return Date.UTC(y, m - 1, d)
  }
  return Math.round((ms(to) - ms(from)) / DAY_MS) + 1
}

/**
 * First day of a preset ending on `today` (`yyyy-MM-dd`): the last 7, 30, 60
 * or 90 days, the first day of today's calendar quarter, or 1 January.
 */
export function presetFirstDay(preset: RangePreset, today: string): string {
  if (preset === 'quarter') {
    const month = Number(today.slice(5, 7))
    const first = Math.floor((month - 1) / 3) * 3 + 1
    return `${today.slice(0, 4)}-${String(first).padStart(2, '0')}-01`
  }
  if (preset === 'year') return `${today.slice(0, 4)}-01-01`
  return addCalendarDays(today, -(PRESET_DAYS[preset] - 1))
}

/** Guyana midnight at the start of a calendar day, as a UTC ISO instant. */
function guyanaMidnight(date: string): string {
  const [y, m, d] = date.split('-').map(Number)
  return new Date(new TZDate(y, m - 1, d, GUYANA_TIME_ZONE).getTime()).toISOString()
}

function calendarWindow(from: string, to: string): ResolvedWindow {
  return {
    from,
    to,
    start: guyanaMidnight(from),
    end: guyanaMidnight(addCalendarDays(to, 1)),
    label: formatDateRange(from, to),
    shortLabel: formatDateRange(from, to, { withYear: false }),
  }
}

/**
 * Resolve a URL time range against `now`. Presets end today (Guyana); a custom
 * range uses its own dates. Pass a value parsed by `timeRangeSearchSchema`.
 */
export function resolveTimeRange(search: TimeRangeSearch, now: Date): ResolvedRange {
  let from: string
  let to: string
  if (search.range === 'custom' && search.from && search.to) {
    from = search.from
    to = search.to
  } else {
    const preset = search.range === 'custom' ? DEFAULT_RANGE : search.range
    to = guyanaToday(now)
    from = presetFirstDay(preset, to)
  }
  const days = inclusiveDays(from, to)
  const previousTo = addCalendarDays(from, -1)
  return {
    key: search.range,
    days,
    ...calendarWindow(from, to),
    previous: calendarWindow(addCalendarDays(previousTo, -(days - 1)), previousTo),
  }
}

export type CustomRangeErrors = Partial<Record<'from' | 'to', string>>

/** `1 Jan 2000`. */
const dayText = (date: string) => formatDateRange(date, date)

/**
 * Check a custom range; messages say what is wrong and how to fix it. Empty
 * object: valid. `bounds` adds first and last allowed days (the metrics
 * API's for the dashboard); without them any real date up to today is fine.
 */
export function validateCustomRange(
  from: string | undefined,
  to: string | undefined,
  now: Date,
  bounds?: DateBounds,
): CustomRangeErrors {
  const errors: CustomRangeErrors = {}
  const today = guyanaToday(now)
  if (!from) errors.from = 'Enter a start date.'
  else if (!isCalendarDate(from)) errors.from = 'Enter a real start date, for example 1 Oct 2026.'
  else if (bounds && from < bounds.first) {
    errors.from = `Enter a start date on or after ${dayText(bounds.first)}.`
  } else if (bounds && from > bounds.last) {
    errors.from = `Enter a start date on or before ${dayText(bounds.last)}.`
  }
  if (!to) errors.to = 'Enter an end date.'
  else if (!isCalendarDate(to)) errors.to = 'Enter a real end date, for example 31 Oct 2026.'
  else if (bounds && to < bounds.first) {
    errors.to = `Enter an end date on or after ${dayText(bounds.first)}.`
  } else if (bounds && to > bounds.last) {
    errors.to = `Enter an end date on or before ${dayText(bounds.last)}.`
  } else if (to > today) {
    errors.to = `Enter an end date on or before today, ${formatDateRange(today, today)}.`
  }
  if (errors.from || errors.to || !from || !to) return errors
  if (from > to) {
    errors.from = 'Enter a start date on or before the end date.'
  } else if (inclusiveDays(from, to) > MAX_CUSTOM_DAYS) {
    errors.from = `Choose a range of ${MAX_CUSTOM_DAYS} days or fewer.`
  }
  return errors
}

/**
 * Zod schema for TanStack Router `validateSearch`. A missing or unusable range
 * (unknown preset, invalid or out-of-order custom dates) falls back to the
 * default 30 days instead of failing the route; `from`/`to` are dropped
 * unless the range is custom. They are set to `undefined` rather than left
 * out, because TanStack Router merges the raw search params under the
 * validated ones and would otherwise keep stray dates. `now` is injectable
 * for tests; `bounds` limits custom dates (see `validateCustomRange`).
 */
export function createTimeRangeSearchSchema(
  now: () => Date = () => new Date(),
  bounds?: DateBounds,
) {
  const preset = (range: RangePreset): TimeRangeSearch => ({
    range,
    from: undefined,
    to: undefined,
  })
  return z
    .object({
      range: z.enum([...RANGE_PRESETS, 'custom']).default(DEFAULT_RANGE),
      from: z.string().optional(),
      to: z.string().optional(),
    })
    .superRefine((value, ctx) => {
      if (value.range !== 'custom') return
      for (const [path, message] of Object.entries(
        validateCustomRange(value.from, value.to, now(), bounds),
      )) {
        ctx.addIssue({ code: 'custom', path: [path], message })
      }
    })
    .transform((value): TimeRangeSearch =>
      value.range === 'custom'
        ? { range: 'custom', from: value.from, to: value.to }
        : preset(value.range),
    )
    .catch(() => preset(DEFAULT_RANGE))
}

export const timeRangeSearchSchema = createTimeRangeSearchSchema()

/** Button and announcement text for each range. */
export const RANGE_LABELS: Readonly<Record<RangeKey, string>> = {
  '7d': '7 days',
  '30d': '30 days',
  '60d': '60 days',
  '90d': '90 days',
  quarter: 'This quarter',
  year: 'This year',
  custom: 'Custom',
}

/**
 * A preset’s figures in mid-sentence: "the 90-day figures", "this quarter’s
 * figures", "this year’s figures".
 */
export function presetFiguresText(preset: RangePreset): string {
  if (preset === 'quarter') return 'this quarter’s figures'
  if (preset === 'year') return 'this year’s figures'
  return `the ${PRESET_DAYS[preset]}-day figures`
}

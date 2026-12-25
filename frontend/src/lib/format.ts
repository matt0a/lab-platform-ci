import { tz } from '@date-fns/tz'
import { format } from 'date-fns'

/*
 * Display formatting (ui-standards copy rules). The API sends UTC instants; the
 * UI always shows Guyana time (America/Guyana, UTC-4, no daylight saving),
 * whatever the browser's own time zone. Round only for display.
 */

export const GUYANA_TIME_ZONE = 'America/Guyana'

const inGuyana = tz(GUYANA_TIME_ZONE)

const inUtc = tz('UTC')

/**
 * A no-break space (U+00A0). Dates keep their day, month and year on one line
 * (S2.8a UI review: never "1" at the end of a line and "Jan" on the next).
 * Testing Library and Playwright read it as an ordinary space.
 */
export const NBSP = '\u00a0'

/** `16 Nov 2026`, `16 Nov`, `16 Nov 2026, 14:32`: date-fns patterns with no-break spaces. */
const DATE_PATTERN = `d${NBSP}MMM${NBSP}yyyy`
const DAY_MONTH_PATTERN = `d${NBSP}MMM`
const DATE_TIME_PATTERN = `${DATE_PATTERN}, HH:mm`

/** Between the ends of a range: a line may break after the dash, never before it. */
export const RANGE_DASH = `${NBSP}– `

/**
 * An instant: a Date, epoch milliseconds, or an ISO-8601 date-time string with
 * a `Z` or `±hh:mm` offset (`2026-11-16T18:32:00Z`). Strings without an offset
 * are rejected: they would be read in the browser's own time zone.
 */
export type Instant = Date | number | string

/** Supported years. Anything outside is a data error, not a date to display. */
export const MIN_YEAR = 1900
export const MAX_YEAR = 2100

const MIN_MS = Date.UTC(MIN_YEAR, 0, 1)
const MAX_MS = Date.UTC(MAX_YEAR + 1, 0, 1) // exclusive

const DATE_ONLY = /^(\d{4})-(\d{2})-(\d{2})$/
const DATE_TIME =
  /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2})(?:\.(\d{1,9}))?)?(Z|([+-])(\d{2}):?(\d{2}))$/

/**
 * Midnight UTC of a calendar date, or null when the parts are not a real date
 * in the supported range. JavaScript would silently roll month 13, day 32 or
 * 31 Apr over into the next month (and treats years 0-99 as 1900-1999), so every
 * part is checked to survive the round trip unchanged.
 */
function calendarDateUtc(year: number, month: number, day: number): Date | null {
  if (year < MIN_YEAR || year > MAX_YEAR || month < 1 || month > 12 || day < 1) return null
  const date = new Date(0)
  date.setUTCFullYear(year, month - 1, day)
  const roundTrips =
    date.getUTCFullYear() === year && date.getUTCMonth() === month - 1 && date.getUTCDate() === day
  return roundTrips ? date : null
}

/** Strict ISO-8601 date-time with offset: every part is range-checked, no rollover. */
function parseDateTime(value: string): Date | null {
  const match = DATE_TIME.exec(value)
  if (!match) return null
  const [, y, mo, d, h, mi, s = '0', fraction = '', zone, sign, offH = '0', offM = '0'] = match
  const day = calendarDateUtc(Number(y), Number(mo), Number(d))
  const [hour, minute, second] = [Number(h), Number(mi), Number(s)]
  const [offsetHours, offsetMinutes] = [Number(offH), Number(offM)]
  if (!day || hour > 23 || minute > 59 || second > 59) return null
  if (zone !== 'Z' && (offsetHours > 14 || offsetMinutes > 59)) return null
  const millis = Number(fraction.padEnd(3, '0').slice(0, 3))
  const offset = zone === 'Z' ? 0 : (sign === '-' ? -1 : 1) * (offsetHours * 60 + offsetMinutes)
  return new Date(day.getTime() + ((hour * 60 + minute - offset) * 60 + second) * 1000 + millis)
}

function toDate(value: Instant): Date {
  const date =
    typeof value === 'string'
      ? parseDateTime(value)
      : value instanceof Date
        ? value
        : new Date(value)
  const time = date?.getTime() ?? Number.NaN
  if (!date || Number.isNaN(time) || time < MIN_MS || time >= MAX_MS) {
    throw new RangeError(`Not a valid date and time: ${String(value)}`)
  }
  return date
}

/**
 * `16 Nov 2026`. A date-only string (`2026-11-16`, an API `LocalDate`) is a
 * calendar date and is shown as is; anything else is an instant shown in Guyana time.
 */
export function formatDate(value: Instant): string {
  if (typeof value === 'string') {
    const match = DATE_ONLY.exec(value)
    if (match) {
      const date = calendarDateUtc(Number(match[1]), Number(match[2]), Number(match[3]))
      if (!date) throw new RangeError(`Not a valid date: ${value}`)
      return format(date, DATE_PATTERN, { in: inUtc })
    }
  }
  return format(toDate(value), DATE_PATTERN, { in: inGuyana })
}

/** `14:32`, 24-hour, Guyana time. */
export function formatTime(value: Instant): string {
  return format(toDate(value), 'HH:mm', { in: inGuyana })
}

interface DateTimeOptions {
  /** Append "GYT" where the time zone could be ambiguous (exports, emails). */
  withZone?: boolean
}

/** `16 Nov 2026, 14:32`, 24-hour, Guyana time. */
export function formatDateTime(value: Instant, options: DateTimeOptions = {}): string {
  const text = format(toDate(value), DATE_TIME_PATTERN, { in: inGuyana })
  return options.withZone ? `${text} GYT` : text
}

const numberFormats = new Map<number, Intl.NumberFormat>()

function numberFormat(decimals: number): Intl.NumberFormat {
  let nf = numberFormats.get(decimals)
  if (!nf) {
    nf = new Intl.NumberFormat('en-GB', {
      minimumFractionDigits: decimals,
      maximumFractionDigits: decimals,
      // Half away from zero, on the decimal value as written (1.005 -> 1.01).
      roundingMode: 'halfExpand',
      // No "-0.00" when a small negative rounds to zero.
      signDisplay: 'negative',
    })
    numberFormats.set(decimals, nf)
  }
  return nf
}

function checkDecimals(decimals: number): void {
  if (!Number.isInteger(decimals) || decimals < 0 || decimals > 6) {
    throw new RangeError(`decimals must be a whole number from 0 to 6, got ${decimals}`)
  }
}

/** Fixed decimals with thousands separators: `formatNumber(1284.5, 2)` -> `1,284.50`. */
export function formatNumber(value: number, decimals = 0): string {
  checkDecimals(decimals)
  if (!Number.isFinite(value)) {
    throw new RangeError(`Not a finite number: ${value}`)
  }
  return numberFormat(decimals).format(value)
}

/** A proportion (0 to 1) as a percentage with 1 decimal: `0.314` -> `31.4%`. */
export function formatPercent(proportion: number): string {
  if (!Number.isFinite(proportion)) {
    throw new RangeError(`Not a finite number: ${proportion}`)
  }
  // Drop binary noise from the scaling before rounding: 0.4145 * 100 is
  // 41.449999999999996, which would round down; at 15 significant digits it is
  // 41.45 and rounds half up to 41.5. (0.3145 * 100 is already the double
  // nearest 31.45 and needs no tidying.)
  const percent = Number((proportion * 100).toPrecision(15))
  return `${formatNumber(percent, 1)}%`
}

/**
 * True when `value` is a real calendar date written `yyyy-MM-dd` (an API
 * `LocalDate`, a date input's value) in the supported years.
 */
export function isCalendarDate(value: string): boolean {
  const match = DATE_ONLY.exec(value)
  if (!match) return false
  return calendarDateUtc(Number(match[1]), Number(match[2]), Number(match[3])) !== null
}

/** A `yyyy-MM-dd` calendar date as is, or an instant's Guyana calendar day, as midnight UTC. */
function calendarDay(value: Instant): Date {
  const text =
    typeof value === 'string' && DATE_ONLY.test(value)
      ? value
      : format(toDate(value), 'yyyy-MM-dd', { in: inGuyana })
  const [year, month, day] = text.split('-').map(Number)
  const date = calendarDateUtc(year, month, day)
  if (!date) throw new RangeError(`Not a valid date: ${text}`)
  return date
}

/** `16 Nov`: day and month only, for chart axis labels where the year is shown elsewhere. */
export function formatDayMonth(value: Instant): string {
  return format(calendarDay(value), DAY_MONTH_PATTERN, { in: inUtc })
}

/**
 * A period from `formatDateRange` in mid-sentence, with its preposition:
 * "on 21 Nov 2026" for a single day, "in 21 Oct – 19 Nov 2026" for longer
 * (S2.16 browser review). One helper, so tiles, chart text and empty states agree.
 */
export function inPeriod(label: string): string {
  return `${periodPreposition(label)} ${label}`
}

/** The preposition alone, for text that keeps the period in its own element. */
export function periodPreposition(label: string): 'in' | 'on' {
  // A range always has its en dash (RANGE_DASH); a single day never does.
  return label.includes('–') ? 'in' : 'on'
}

interface DateRangeOptions {
  /** Drop the year when both ends are in the same year ("18 Sep – 17 Oct"), for comparison windows. */
  withYear?: boolean
}

/**
 * An inclusive range of calendar days: `18 Oct – 16 Nov 2026`, or
 * `18 Dec 2026 – 16 Jan 2027` across a year end. A single day is `16 Nov 2026`.
 * Date-only strings are calendar dates; instants are read in Guyana time.
 */
export function formatDateRange(
  from: Instant,
  to: Instant,
  options: DateRangeOptions = {},
): string {
  const withYear = options.withYear ?? true
  const start = calendarDay(from)
  const end = calendarDay(to)
  if (start.getTime() > end.getTime()) {
    throw new RangeError('The start of a date range must not be after its end')
  }
  if (start.getUTCFullYear() !== end.getUTCFullYear()) {
    return `${format(start, DATE_PATTERN, { in: inUtc })}${RANGE_DASH}${format(end, DATE_PATTERN, { in: inUtc })}`
  }
  const endText = format(end, withYear ? DATE_PATTERN : DAY_MONTH_PATTERN, { in: inUtc })
  if (start.getTime() === end.getTime()) return endText
  return `${format(start, DAY_MONTH_PATTERN, { in: inUtc })}${RANGE_DASH}${endText}`
}

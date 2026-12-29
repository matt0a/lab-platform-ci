import { formatDate, formatDateRange, formatDayMonth } from '@/lib/format'
import { addCalendarDays, inclusiveDays } from '@/lib/timeRange'

import { cell, formatValue, NO_VALUE, type ChartSpec, type ValueUnit } from './chartSpec'
import { lineChart, type DatedValue } from './lineChart'

/*
 * Volume over time against a comparison period (S2.7 review decisions). Lab
 * volume has a strong weekday pattern (weekends are low), so the comparison
 * is always shifted back by whole weeks (7 × ceil(n / 7) days), which lines
 * weekdays and Monday weeks up exactly:
 * - up to 31 days: daily points;
 * - longer ranges: totals per calendar week (Monday to Sunday, Guyana days).
 *   Only whole weeks are plotted; part weeks at either end and the current
 *   week are stated under the chart and listed in the table.
 * Missing days are never hidden: a plotted week with a missing day is
 * hollow with its coverage, a day or week with no data is a gap, and today
 * counts as "so far".
 * KPI deltas are not affected: they always use the immediately preceding window.
 */

/**
 * Whether a comparison window ending on `windowTo` needs its year: when it is
 * not the year of the range (ending `rangeTo`) or, if known, of `today`.
 */
export function needsYear(windowTo: string, rangeTo: string, today?: string): boolean {
  const year = windowTo.slice(0, 4)
  return year !== rangeTo.slice(0, 4) || (today != null && year !== today.slice(0, 4))
}

/** Longest range drawn with daily points. */
export const DAILY_MAX_DAYS = 31

export interface VolumeComparison {
  bucket: 'day' | 'week'
  /** The comparison window to fetch, `yyyy-MM-dd`, inclusive. */
  from: string
  to: string
  /** Days the comparison is shifted back by: always whole weeks. */
  shiftDays: number
  /** Tooltip and table name: "5 weeks earlier", "13 weeks earlier". */
  name: string
  /**
   * Legend text: the name only (S2.8a UI review). The legend is a key; the
   * window's dates and why it is shifted are stated once, in the chart's note.
   */
  legendLabel: string
  /** The window's dates for that note: "13 Sep – 12 Oct", "27 Nov – 27 Dec 2024". */
  windowLabel: string
}

/**
 * Which comparison window the volume chart uses for a range (fetch this one).
 * The window's dates carry their year when it differs from the range's year
 * or, given `today`, from this year (S2.8a UI review): "27 Nov – 27 Dec 2024"
 * never reads as a month to come.
 */
export function volumeComparison(from: string, to: string, today?: string): VolumeComparison {
  const days = inclusiveDays(from, to)
  const weeks = Math.ceil(days / 7)
  const shiftDays = weeks * 7
  const window = { from: addCalendarDays(from, -shiftDays), to: addCalendarDays(to, -shiftDays) }
  const name = `${weeks} ${weeks === 1 ? 'week' : 'weeks'} earlier`
  const bucket = days <= DAILY_MAX_DAYS ? 'day' : 'week'
  return {
    bucket,
    ...window,
    shiftDays,
    name,
    legendLabel: name,
    windowLabel: formatDateRange(window.from, window.to, {
      withYear: needsYear(window.to, to, today),
    }),
  }
}

export interface VolumeChartInput {
  seriesName: string
  /** What is counted, without the bucket: "Tests" (the axis says "Tests per day"). */
  quantity: string
  unit: ValueUnit
  /** The selected range, `yyyy-MM-dd`, inclusive. */
  from: string
  to: string
  /** Daily values for the selected range; a missing day or null is "no data". */
  daily: readonly DatedValue[]
  /** Daily values for `volumeComparison(from, to)`'s window. */
  comparisonDaily?: readonly DatedValue[]
  /** Today in Guyana (`yyyy-MM-dd`): its value is "so far", so its point or week is incomplete. */
  today?: string
  /**
   * The API's `dataFrom` (S2.16): the first day with a stored result for the
   * department and the selected tests, for both the current and the
   * comparison series. The API answers every day before it with 0, which is
   * not "no tests"; those days are gaps, marked "before the data starts".
   * Null: the API has no stored result, so there is nothing to compare with
   * either (the chart keeps its no-data states, as the tile does). Absent:
   * not from the metrics API (the chart showcase, builder tests): the series
   * are drawn as given and nothing is marked.
   */
  dataFrom?: string | null
}

const byDate = (values: readonly DatedValue[]) =>
  new Map(values.map((value) => [value.date, value.value]))

/**
 * A comparison window with no data to compare with (S2.15b UI review, S2.16):
 * it ends before the data starts, or the API has no stored result at all
 * (`dataFrom` null). No dashed line, a note instead. Decided from `dataFrom`
 * alone, so it is known before the comparison series is asked for (and that
 * request is skipped).
 */
export function comparisonBeforeData(
  window: { to: string },
  dataFrom: string | null | undefined,
): boolean {
  if (dataFrom === undefined) return false
  return dataFrom === null || window.to < dataFrom
}

/** The values from `start` on; the days before it are not data (see `dataFrom`). */
function fromDay(values: Map<string, number | null>, start: string): Map<string, number | null> {
  return new Map([...values].filter(([date]) => date >= start))
}

/** A day or week before the first day with data: a gap, said in the table and the tooltip. */
export const BEFORE_DATA = 'before the data starts'

/** A plotted week total over fewer days than the week has (S2.16 wording). */
export const WEEK_HOLLOW_NOTE =
  'Hollow marker: a week with days that have no data, so its total is lower.'
export const COMPARISON_WEEK_HOLLOW_NOTE =
  'Hollow marker on the dashed line: a comparison week with days that have no data, so its total is lower.'

/** "Data starts 26 May 2026." */
const dataStartsNote = (dataFrom: string) => `Data starts ${formatDate(dataFrom)}.`

/** The window starts before the data and the data starts inside it. */
const startsInside = (from: string, to: string, dataFrom: string | null | undefined) =>
  dataFrom != null && from < dataFrom && dataFrom <= to

const daysFrom = (from: string, count: number) =>
  Array.from({ length: count }, (_, index) => addCalendarDays(from, index))

/** Monday of the calendar week containing `date`. */
export function mondayOf(date: string): string {
  const weekday = new Date(`${date}T12:00:00Z`).getUTCDay() // 0 = Sunday
  return addCalendarDays(date, -((weekday + 6) % 7))
}

/** One Monday-to-Sunday week, cut to the range. */
interface Week {
  monday: string
  /** First and last day of the week inside the range. */
  first: string
  last: string
  /** Days of the week inside the range, and how many of those have data. */
  days: number
  known: number
  /** Sum of the known days; null when no day has data. */
  value: number | null
  /** Contains today: the total is "so far". */
  soFar: boolean
}

/** Monday weeks covering [from, to]. */
function weeksOf(
  from: string,
  to: string,
  values: Map<string, number | null>,
  today: string | undefined,
): Week[] {
  const weeks: Week[] = []
  for (let monday = mondayOf(from); monday <= to; monday = addCalendarDays(monday, 7)) {
    const dates = daysFrom(monday, 7).filter((date) => date >= from && date <= to)
    const known = dates
      .map((date) => values.get(date))
      .filter((value): value is number => value != null)
    weeks.push({
      monday,
      first: dates[0],
      last: dates[dates.length - 1],
      days: dates.length,
      known: known.length,
      value: known.length === 0 ? null : known.reduce((sum, value) => sum + value, 0),
      soFar: today != null && dates.includes(today),
    })
  }
  return weeks
}

/** A week that is plotted: whole (7 days in range) and not the current one. */
const isWhole = (week: Week) => week.days === 7 && !week.soFar

/** Plotted point: a whole week with a missing day is hollow, with its coverage. */
function toPoint(week: Week | undefined): DatedValue | undefined {
  if (!week) return undefined
  const incomplete =
    week.value != null && week.known < week.days ? `${week.known} of 7 days` : undefined
  return { date: week.monday, value: week.value, incomplete }
}

export function volumeChart(input: VolumeChartInput): ChartSpec {
  const { seriesName, quantity, unit, from, to, daily, comparisonDaily, today } = input
  const dataFrom = input.dataFrom ?? null
  const comparison = volumeComparison(from, to, today)
  const current = byDate(daily)
  /*
   * A comparison window wholly before the data, or no stored data at all, is
   * no data to compare with, as on the tiles (S2.15b UI review): no dashed
   * line at 0, a note instead. It is decided from the API's dataFrom, never
   * from the series, and whether or not the comparison was asked for (S2.16).
   */
  const comparisonEmpty = comparisonBeforeData(comparison, input.dataFrom)
  const before = comparisonDaily && !comparisonEmpty ? byDate(comparisonDaily) : null
  const emptyComparisonNote = comparisonEmpty
    ? [`No data for ${comparison.windowLabel} to compare.`]
    : []
  // "Data starts …" is said once: for the current window, or for a drawn comparison window.
  const currentStarts = startsInside(from, to, dataFrom)
  const comparisonStarts = before != null && startsInside(comparison.from, comparison.to, dataFrom)
  const startNote = (starts: boolean) => (starts && dataFrom ? [dataStartsNote(dataFrom)] : [])
  const beforeData = (date: string) => dataFrom != null && date < dataFrom

  const common = {
    seriesName,
    quantity: `${quantity} per ${comparison.bucket}`,
    unit,
    bucket: comparison.bucket,
    previousName: comparison.name,
    previousLegendLabel: comparison.legendLabel,
  }

  if (comparison.bucket === 'day') {
    const dates = daysFrom(from, inclusiveDays(from, to))
    // A day before the data starts is a gap, marked as such (S2.16), never a 0.
    const dayPoint = (date: string, value: number | null): DatedValue =>
      beforeData(date) ? { date, value: null, incomplete: BEFORE_DATA } : { date, value }
    const points: DatedValue[] = dates.map((date) => {
      const value = current.get(date) ?? null
      if (value != null && date === today && !beforeData(date)) {
        return { date, value, incomplete: 'so far' }
      }
      return dayPoint(date, value)
    })
    const previous = before
      ? dates.map((date) => {
          const earlier = addCalendarDays(date, -comparison.shiftDays)
          return dayPoint(earlier, before.get(earlier) ?? null)
        })
      : undefined
    const notes: string[] = []
    const comparisonNotes: string[] = []
    const noDataGap = (point: DatedValue) => point.value == null && point.incomplete !== BEFORE_DATA
    if (points.some((point) => point.incomplete === 'so far')) {
      notes.push(`${formatDayMonth(today!)} is today, so its count is not final (hollow marker).`)
    }
    notes.push(...startNote(currentStarts))
    if (points.some(noDataGap)) notes.push('Gaps show days with no data.')
    comparisonNotes.push(...startNote(comparisonStarts))
    if (previous?.some(noDataGap)) {
      comparisonNotes.push('Gaps in the dashed line show comparison days with no data.')
    }
    comparisonNotes.push(...emptyComparisonNote)
    return lineChart({ ...common, points, notes, comparisonNotes, previous })
  }

  /*
   * Weekly: only whole Monday-to-Sunday weeks are plotted. Part weeks at
   * either end (and the current week, which is "so far") would plot as
   * misleading dips, so they are left off the line, stated under the chart
   * and kept in the data table. The comparison weeks line up index for index
   * (the shift is whole weeks), so the same positions are left off.
   */
  /*
   * Weeks before the first day with data (a long range reaching back before
   * the data begins, "This year") are not weeks with no tests: they are left
   * out as gaps, marked "before the data starts" in the table (the first part
   * week too), and said once, "Data starts 25 May 2026." A week the data
   * starts in counts only its days from then on (a hollow marker with its
   * coverage). Zero weeks inside the data stay zeros. The start is the API's
   * dataFrom, for the comparison weeks too, never read from the series
   * (S2.15b UI review, S2.16).
   */
  const sinceData = (values: Map<string, number | null>, windowFrom: string) =>
    dataFrom != null && dataFrom > windowFrom ? fromDay(values, dataFrom) : values
  const weeks = weeksOf(from, to, sinceData(current, from), today)
  const previousWeeks = before
    ? weeksOf(comparison.from, comparison.to, sinceData(before, comparison.from), undefined)
    : null
  const weekBeforeData = (week: Week | undefined) => week != null && beforeData(week.last)
  const pointOf = (week: Week | undefined): DatedValue | undefined =>
    week && weekBeforeData(week)
      ? { date: week.monday, value: null, incomplete: BEFORE_DATA }
      : toPoint(week)
  const plotted = weeks.flatMap((week, index) => (isWhole(week) ? [index] : []))
  const points = plotted.map((index) => pointOf(weeks[index])!)
  const previous = previousWeeks
    ? plotted.map((index) => pointOf(previousWeeks[index]) ?? { date: '', value: null })
    : undefined

  const notes: string[] = []
  const comparisonNotes: string[] = []
  // A hollow marker is a plotted total over part of a week; a week before the data starts is a gap.
  const hollow = (point: DatedValue) => point.value != null && point.incomplete != null
  // Short enough for one line at 1366 px each (S2.16 browser review).
  if (points.some(hollow)) notes.push(WEEK_HOLLOW_NOTE)
  if (previous?.some(hollow)) comparisonNotes.push(COMPARISON_WEEK_HOLLOW_NOTE)
  notes.push(...startNote(currentStarts))
  const noDataGap = (point: DatedValue) => point.value == null && point.incomplete !== BEFORE_DATA
  if (points.some(noDataGap)) notes.push('Gaps show weeks with no data.')
  comparisonNotes.push(...startNote(comparisonStarts))
  if (previous?.some(noDataGap)) {
    comparisonNotes.push('Gaps in the dashed line show comparison weeks with no data.')
  }
  comparisonNotes.push(...emptyComparisonNote)

  const amount = (value: number | null) => {
    if (value == null) return 'no data'
    const text = formatValue(value, unit)
    return unit === 'count' ? `${text} ${quantity.toLowerCase()}` : text
  }
  const span = (week: Week) =>
    week.first === week.last
      ? formatDayMonth(week.first)
      : formatDateRange(week.first, week.last, { withYear: false })
  const partName = (week: Week, index: number) =>
    week.soFar ? 'This week so far' : index === 0 ? 'First part week' : 'Last part week'

  // Footnotes: the current week first (most wanted), then the other part weeks in date order.
  const partIndexes = weeks
    .map((week, index) => ({ week, index }))
    .filter(({ week }) => !isWhole(week))
    .sort((a, b) => Number(b.week.soFar) - Number(a.week.soFar) || a.index - b.index)
  // "No data" is decided over the whole range, part weeks included: data only
  // in a part week is still data, stated in the footnotes.
  const anyData = weeks.some((week) => week.value != null)
  // The footnotes are the only place a part week's values are shown outside
  // the table, so they stay whenever either period has something to state:
  // any current data, or comparison values in a part week (the current period
  // may be empty; "No data in this range." still says so).
  const comparisonPartData = partIndexes.some(({ index }) => previousWeeks?.[index]?.value != null)
  const footnotes = (anyData || comparisonPartData ? partIndexes : []).map(({ week, index }) => {
    // A part week before the data starts is said as such (S2.16); so is the earlier one with it.
    if (weekBeforeData(week)) return `${partName(week, index)} (${span(week)}): ${BEFORE_DATA}.`
    const earlier = previousWeeks?.[index]
    // A partial comparison total states its coverage, as the table does.
    const coverage =
      earlier && earlier.value != null && earlier.known < 7 ? ` (${earlier.known} of 7 days)` : ''
    const comparisonText = earlier
      ? `; ${comparison.name.toLowerCase()}: ${weekBeforeData(earlier) ? BEFORE_DATA : `${amount(earlier.value)}${coverage}`}`
      : ''
    return `${partName(week, index)} (${span(week)}, ${week.known} of 7 days): ${amount(week.value)}${comparisonText}.`
  })

  const spec = lineChart({
    ...common,
    points,
    notes,
    comparisonNotes,
    noData: !anyData,
    previous,
  })

  // The data table keeps every week; part weeks are marked as partial.
  // A part week before the data starts is marked as such, like a whole one (S2.16).
  const partLabel = (week: Week, kind: string) =>
    weekBeforeData(week)
      ? `${formatDate(week.monday)} (${BEFORE_DATA})`
      : `${formatDate(week.monday)} (${kind}, ${week.known} of 7 days)`
  const partRow = (index: number): string[] => {
    const week = weeks[index]
    const row = [partLabel(week, week.soFar ? 'this week so far' : 'part week'), cell(week.value)]
    if (previousWeeks) {
      const earlier = previousWeeks[index]
      row.push(earlier ? partLabel(earlier, 'part week') : NO_VALUE, cell(earlier?.value ?? null))
    }
    return row
  }
  const rows: (readonly string[])[] = []
  let plottedRow = 0
  weeks.forEach((week, index) => {
    rows.push(isWhole(week) ? spec.table.rows[plottedRow++] : partRow(index))
  })

  // A weekly range has up to three one-line notes, some arriving with its comparison: keep room (S2.16).
  return { ...spec, table: { ...spec.table, rows }, footnotes, reservedNoteLines: 3 }
}

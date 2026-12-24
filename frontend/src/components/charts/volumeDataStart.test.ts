import { describe, expect, it } from 'vitest'

import { addCalendarDays, inclusiveDays } from '@/lib/timeRange'
import { asRead } from '@/test/text'

import { NO_DATA_NOTE } from './chartSpec'
import type { DatedValue } from './lineChart'
import { BEFORE_DATA, comparisonBeforeData, volumeChart, volumeComparison } from './volumeChart'

/*
 * The volume chart over a range reaching back before the data begins (S2.15b
 * UI review, "This year"): the API answers those days with 0, which is not
 * "the lab did no work". Where the data starts is the API's `dataFrom`
 * (S2.16), for the current and the comparison series alike, never read from
 * a series: weeks (and days) before it are gaps marked "before the data
 * starts", said once; a comparison window wholly before it is no data to
 * compare with; zero weeks inside the data stay zeros.
 */

/** Daily counts from `from` to `to`: `count(date)` per day. */
function days(from: string, to: string, count: (date: string) => number): DatedValue[] {
  return Array.from({ length: inclusiveDays(from, to) }, (_, index) => {
    const date = addCalendarDays(from, index)
    return { date, value: count(date) }
  })
}

const FROM = '2026-01-01'
const TODAY = '2026-11-18'
/** Data begins on Tuesday 26 May 2026; the week of Monday 3 Aug had no test at all. */
const DATA_START = '2026-05-26'
const quietWeek = (date: string) => date >= '2026-08-03' && date <= '2026-08-09'
const daily = days(FROM, TODAY, (date) => (date < DATA_START || quietWeek(date) ? 0 : 50))

const thisYear = (comparisonDaily?: DatedValue[], dataFrom: string | null = DATA_START) =>
  volumeChart({
    seriesName: 'Tests completed',
    quantity: 'Tests',
    unit: 'count',
    from: FROM,
    to: TODAY,
    daily,
    comparisonDaily,
    today: TODAY,
    dataFrom,
  })

/** The plotted series' values, by name (a point is a number, null, or `{ value, symbol }`). */
function seriesValues(spec: ReturnType<typeof volumeChart>) {
  const series = spec.option.series as { name: string; data: unknown[] }[]
  return series.map((entry) => ({
    name: entry.name,
    values: entry.data.map((point) =>
      point != null && typeof point === 'object' ? (point as { value: number }).value : point,
    ),
  }))
}

const notesOf = (spec: ReturnType<typeof volumeChart>) => spec.notes.map(asRead)

describe('volume chart: where the data starts, from the API’s dataFrom (S2.15b, S2.16)', () => {
  it('leaves the weeks before the data out as gaps, says when the data starts, and keeps a zero week inside the data', () => {
    const spec = thisYear()
    const [current] = seriesValues(spec)
    const rows = spec.table.rows
    // Monday 5 Jan, the first whole week: before the data, a gap, marked in the table.
    const first = rows.find((row) => asRead(row[0]!).startsWith('5 Jan 2026'))!
    expect(asRead(first[0]!)).toBe(`5 Jan 2026 (${BEFORE_DATA})`)
    expect(first[1]).toBe('–')
    // Monday 25 May: the data starts on its Tuesday, so 6 of its 7 days count (a hollow marker).
    const start = rows.find((row) => asRead(row[0]!).startsWith('25 May 2026'))!
    expect(asRead(start[0]!)).toBe('25 May 2026 (6 of 7 days)')
    expect(start[1]).toBe('300')
    // Monday 3 Aug, inside the data, had no test: a real 0, plotted.
    const quiet = rows.find((row) => asRead(row[0]!).startsWith('3 Aug 2026'))!
    expect(quiet[1]).toBe('0')
    expect(current!.values).toContain(0)
    // Never a 0 before the data: the first plotted values are gaps until 25 May.
    const firstValue = current!.values.findIndex((value) => value != null)
    expect(current!.values.slice(0, firstValue).every((value) => value == null)).toBe(true)
    expect(current!.values[firstValue]).toBe(300)
    // Said once; no "no data" gap note for weeks that are only before the data.
    expect(notesOf(spec)).toContain('Data starts 26 May 2026.')
    expect(notesOf(spec)).not.toContain('Gaps show weeks with no data.')
    expect(notesOf(spec)).toContain(
      'Hollow marker: a week with days that have no data, so its total is lower.',
    )
  })

  it('marks the first part week before the data too, in the table and its footnote', () => {
    const spec = thisYear()
    // 1 Jan 2026 is a Thursday: the part week of Monday 29 Dec 2025 (1 – 4 Jan) is before the data.
    expect(asRead(spec.table.rows[0]![0]!)).toBe(`29 Dec 2025 (${BEFORE_DATA})`)
    expect(spec.table.rows[0]![1]).toBe('–')
    const footnote = (spec.footnotes ?? []).map(asRead).find((note) => note.startsWith('First'))
    expect(footnote).toMatch(/^First part week \(1 (Jan )?– 4 Jan\): before the data starts\.$/)
  })

  it('takes the start from dataFrom, never from its own series: an early week with no test is a real 0', () => {
    // The API says the data starts on Monday 18 May; its first week happened to have no test.
    const spec = thisYear(undefined, '2026-05-18')
    const rows = spec.table.rows
    const firstWeek = rows.find((row) => asRead(row[0]!).startsWith('18 May 2026'))!
    expect(asRead(firstWeek[0]!)).toBe('18 May 2026')
    expect(firstWeek[1]).toBe('0')
    const before = rows.find((row) => asRead(row[0]!).startsWith('11 May 2026'))!
    expect(asRead(before[0]!)).toBe(`11 May 2026 (${BEFORE_DATA})`)
    expect(notesOf(spec)).toContain('Data starts 18 May 2026.')
    expect(notesOf(spec).join(' ')).not.toMatch(/26 May/)
  })

  it('without dataFrom (not from the metrics API) marks nothing and draws the series as given', () => {
    const window = volumeComparison(FROM, TODAY, TODAY)
    const spec = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from: FROM,
      to: TODAY,
      daily,
      comparisonDaily: days(window.from, window.to, () => 0),
      today: TODAY,
    })
    expect(notesOf(spec).join(' ')).not.toMatch(/Data starts|No data for/)
    expect(spec.table.rows.some((row) => row[0]!.includes(BEFORE_DATA))).toBe(false)
    expect(asRead(spec.table.rows.find((row) => asRead(row[0]!).startsWith('5 Jan'))![1]!)).toBe(
      '0',
    )
    expect(seriesValues(spec)).toHaveLength(2)
  })

  it('dataFrom null (no stored result): no dashed zero line, no data to compare, as on the tile', () => {
    const window = volumeComparison(FROM, TODAY, TODAY)
    const spec = thisYear(
      days(window.from, window.to, () => 0),
      null,
    )
    expect(seriesValues(spec).map((series) => series.name)).toEqual(['Tests completed'])
    expect(notesOf(spec)).toContain(`No data for ${asRead(window.windowLabel)} to compare.`)
    expect(notesOf(spec).join(' ')).not.toMatch(/Data starts|Dashed line/)
  })

  it('decides "no data to compare" from dataFrom before the comparison series arrives', () => {
    // The comparison is not loaded yet: the note is there at once, so it never arrives late.
    const window = volumeComparison(FROM, TODAY, TODAY)
    expect(notesOf(thisYear(undefined, DATA_START))).toContain(
      `No data for ${asRead(window.windowLabel)} to compare.`,
    )
    expect(notesOf(thisYear(undefined, null))).toContain(
      `No data for ${asRead(window.windowLabel)} to compare.`,
    )
  })

  it('comparison window wholly before the data: no comparison line, and a note', () => {
    const window = volumeComparison(FROM, TODAY, TODAY)
    expect(comparisonBeforeData(window, DATA_START)).toBe(true)
    const spec = thisYear(days(window.from, window.to, () => 0))
    // One series, no comparison columns, never "47 weeks earlier: 0 tests".
    expect(seriesValues(spec).map((series) => series.name)).toEqual(['Tests completed'])
    expect(spec.table.columns).toHaveLength(2)
    expect(notesOf(spec)).toContain(`No data for ${asRead(window.windowLabel)} to compare.`)
    expect(asRead(window.windowLabel)).toBe('13 Feb – 31 Dec 2025')
    expect((spec.footnotes ?? []).join(' ')).not.toMatch(/weeks earlier/)
  })

  it('comparison window straddling the start: its weeks before the data are gaps, said once, the rest compared', () => {
    const from = '2026-08-21'
    const window = volumeComparison(from, TODAY, TODAY)
    expect(window.from).toBe('2026-05-22')
    // The data begins on Wednesday 3 Jun (the API's dataFrom), inside the comparison window.
    const spec = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from,
      to: TODAY,
      daily: days(from, TODAY, () => 50),
      comparisonDaily: days(window.from, window.to, (date) => (date < '2026-06-03' ? 0 : 45)),
      today: TODAY,
      dataFrom: '2026-06-03',
    })
    const [current, previous] = seriesValues(spec)
    expect(current!.values.every((value) => value != null)).toBe(true)
    // Comparison week of Monday 25 May: before the data, a gap, not 0.
    expect(previous!.values[0]).toBeNull()
    expect(previous!.values.slice(2).every((value) => value === 315)).toBe(true)
    expect(notesOf(spec)).toContain('Data starts 3 Jun 2026.')
    // A gap before the data is explained by that note, not as a week with no data.
    expect(notesOf(spec).join(' ')).not.toMatch(/Gaps in the dashed line/)
    const marked = spec.table.rows.find((row) => asRead(row[0]!).startsWith('24 Aug 2026'))
    expect(marked && asRead(marked[2]!)).toBe(`25 May 2026 (${BEFORE_DATA})`)
  })

  it('comparison window wholly after the start: compared, with no start note', () => {
    const from = '2026-08-21'
    const window = volumeComparison(from, TODAY, TODAY)
    const spec = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from,
      to: TODAY,
      daily: days(from, TODAY, () => 50),
      comparisonDaily: days(window.from, window.to, () => 45),
      today: TODAY,
      dataFrom: '2026-01-05',
    })
    expect(seriesValues(spec).map((series) => series.name)).toHaveLength(2)
    expect(notesOf(spec).join(' ')).not.toMatch(/Data starts|No data for/)
  })

  it('current window wholly before the data: every week a gap, never a 0', () => {
    const spec = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from: '2025-01-01',
      to: '2025-03-31',
      daily: days('2025-01-01', '2025-03-31', () => 0),
      today: TODAY,
      dataFrom: DATA_START,
    })
    const [current] = seriesValues(spec)
    expect(current!.values.every((value) => value == null)).toBe(true)
    expect(notesOf(spec)).toContain(NO_DATA_NOTE)
    expect(notesOf(spec).join(' ')).not.toMatch(/Data starts/)
  })
})

describe('daily volume chart: where the data starts (S2.16)', () => {
  const from = '2026-11-12'

  it('current window straddling the start: days before it are gaps, marked, and the start said', () => {
    const window = volumeComparison(from, TODAY, TODAY)
    const spec = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from,
      to: TODAY,
      daily: days(from, TODAY, (date) => (date < '2026-11-15' ? 0 : 40)),
      comparisonDaily: days(window.from, window.to, () => 0),
      today: TODAY,
      dataFrom: '2026-11-15',
    })
    const [current] = seriesValues(spec)
    expect(current!.values.slice(0, 3)).toEqual([null, null, null])
    expect(asRead(spec.table.rows[0]![0]!)).toBe(`12 Nov 2026 (${BEFORE_DATA})`)
    expect(notesOf(spec)).toContain('Data starts 15 Nov 2026.')
    expect(notesOf(spec)).not.toContain('Gaps show days with no data.')
    // Its comparison window lies wholly before the data: no dashed line.
    expect(seriesValues(spec).map((series) => series.name)).toEqual(['Tests completed'])
    expect(notesOf(spec)).toContain(`No data for ${asRead(window.windowLabel)} to compare.`)
  })

  it('comparison window wholly inside the data: a day with no test is a real 0 on the dashed line', () => {
    const window = volumeComparison(from, TODAY, TODAY)
    const spec = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from,
      to: TODAY,
      daily: days(from, TODAY, () => 40),
      comparisonDaily: days(window.from, window.to, () => 0),
      today: TODAY,
      dataFrom: '2026-01-05',
    })
    const [, previous] = seriesValues(spec)
    expect(previous!.values.every((value) => value === 0)).toBe(true)
    expect(notesOf(spec).join(' ')).not.toMatch(/No data for|Data starts/)
  })

  it('dataFrom null (no stored result): no dashed zero line, no data to compare', () => {
    const window = volumeComparison(from, TODAY, TODAY)
    const spec = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from,
      to: TODAY,
      daily: days(from, TODAY, () => 0),
      comparisonDaily: days(window.from, window.to, () => 0),
      today: TODAY,
      dataFrom: null,
    })
    expect(seriesValues(spec).map((series) => series.name)).toEqual(['Tests completed'])
    expect(notesOf(spec)).toContain(`No data for ${asRead(window.windowLabel)} to compare.`)
    expect(notesOf(spec).join(' ')).not.toMatch(/Dashed line/)
  })
})

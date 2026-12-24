import { describe, expect, it } from 'vitest'

import { addCalendarDays, inclusiveDays } from '@/lib/timeRange'

import type { ChartSpec } from './chartSpec'
import type { DatedValue } from './lineChart'
import { DAILY_MAX_DAYS, mondayOf, volumeChart, volumeComparison } from './volumeChart'

/* eslint-disable @typescript-eslint/no-explicit-any -- tests read loosely typed ECharts options */
const seriesOf = (spec: ChartSpec) => spec.option.series as any[]
const tooltip = (spec: ChartSpec, index: number): string =>
  (spec.option.tooltip as any).formatter([{ dataIndex: index }])
const weekday = (date: string) => new Date(`${date}T12:00:00Z`).getUTCDay()

/** One value per day; `value(date, i)` for day i of the window. */
function daily(
  from: string,
  to: string,
  value: (date: string, index: number) => number | null,
): DatedValue[] {
  return Array.from({ length: inclusiveDays(from, to) }, (_, i) => {
    const date = addCalendarDays(from, i)
    return { date, value: value(date, i) }
  })
}

describe('mondayOf', () => {
  it.each([
    ['2026-11-16', '2026-11-16'], // Monday
    ['2026-11-17', '2026-11-16'],
    ['2026-11-22', '2026-11-16'], // Sunday
    ['2026-08-19', '2026-08-17'],
    ['2027-01-01', '2026-12-28'],
  ])('%s is in the week starting %s', (date, monday) => {
    expect(mondayOf(date)).toBe(monday)
    expect(weekday(mondayOf(date))).toBe(1)
  })
})

describe('volumeComparison', () => {
  it('compares up to 31 days with the same weekdays a whole number of weeks earlier', () => {
    const c = volumeComparison('2026-10-18', '2026-11-16')
    expect(c).toEqual({
      bucket: 'day',
      from: '2026-09-13',
      to: '2026-10-12',
      shiftDays: 35,
      name: '5 weeks earlier',
      legendLabel: '5 weeks earlier',
      windowLabel: '13\u00a0Sep\u00a0– 12\u00a0Oct',
    })
    expect(weekday(c.from)).toBe(weekday('2026-10-18'))
    expect(weekday(c.to)).toBe(weekday('2026-11-16'))
  })

  it.each([
    [7, 7, '1 week earlier'],
    [8, 14, '2 weeks earlier'],
    [31, 35, '5 weeks earlier'],
  ])('%d days shift back %d days', (days, shift, name) => {
    const to = '2026-11-16'
    const c = volumeComparison(addCalendarDays(to, -(days - 1)), to)
    expect(c.bucket).toBe('day')
    expect(c.shiftDays).toBe(shift)
    expect(c.name).toBe(name)
  })

  it("names the year of a comparison window outside the range's year or this year (S2.8a UI review)", () => {
    // 1-31 Jan 2025 seen on 19 Nov 2026: the window 5 weeks earlier is in 2024.
    expect(volumeComparison('2025-01-01', '2025-01-31', '2026-11-19').windowLabel).toBe(
      '27\u00a0Nov\u00a0– 27\u00a0Dec\u00a02024',
    )
    // A window this year, like the range: no year.
    expect(volumeComparison('2026-10-21', '2026-11-19', '2026-11-19').windowLabel).toBe(
      '16\u00a0Sep\u00a0– 15\u00a0Oct',
    )
    // The range in 2025, seen in 2026: the year is stated even when the window is in 2025 too.
    expect(volumeComparison('2025-06-01', '2025-06-30', '2026-11-19').windowLabel).toBe(
      '27\u00a0Apr\u00a0– 26\u00a0May\u00a02025',
    )
  })

  it('uses calendar weeks above 31 days, shifted by whole weeks so the weeks line up', () => {
    expect(DAILY_MAX_DAYS).toBe(31)
    expect(volumeComparison('2026-10-16', '2026-11-16')).toMatchObject({
      bucket: 'week',
      from: '2026-09-11',
      to: '2026-10-12',
      shiftDays: 35,
      name: '5 weeks earlier',
    })
    const c = volumeComparison('2026-08-19', '2026-11-16')
    expect(c).toMatchObject({
      bucket: 'week',
      from: '2026-05-20',
      to: '2026-08-17',
      shiftDays: 91,
      name: '13 weeks earlier',
      legendLabel: '13 weeks earlier',
      windowLabel: '20\u00a0May\u00a0– 17\u00a0Aug',
    })
    expect(weekday(c.from)).toBe(weekday('2026-08-19'))
  })
})

describe('volumeChart, 30 days: daily against the same weekdays', () => {
  const from = '2026-10-18'
  const to = '2026-11-16'
  const comparison = volumeComparison(from, to)
  const spec = volumeChart({
    seriesName: 'Tests completed',
    quantity: 'Tests',
    unit: 'count',
    from,
    to,
    // 1 Nov has no data.
    daily: daily(from, to, (date, i) => (date === '2026-11-01' ? null : 100 + i)),
    comparisonDaily: daily(comparison.from, comparison.to, (_, i) => 200 + i),
    today: '2026-11-16',
  })
  const [current, previous] = seriesOf(spec)

  it('draws one point per day, with a gap for a day with no data', () => {
    expect((spec.option.xAxis as any).data).toHaveLength(30)
    expect(current.data[0]).toBe(100)
    expect(current.data[14]).toBeNull()
    expect((spec.option.yAxis as any).name).toBe('Tests per day (count)')
  })

  it('marks today as "so far": hollow, with a note and in the tooltip and table', () => {
    expect(current.data[29]).toEqual({ value: 129, symbol: 'emptyCircle', symbolSize: 7 })
    expect(spec.notes).toEqual([
      '16\u00a0Nov is today, so its count is not final (hollow marker).',
      'Gaps show days with no data.',
    ])
    expect(tooltip(spec, 29)).toContain(
      '<div style="font-weight:600">16\u00a0Nov\u00a02026 (so far)</div>',
    )
    expect(spec.table.rows[29][0]).toBe('16\u00a0Nov\u00a02026 (so far)')
  })

  it('lines each day up with the same weekday 35 days earlier', () => {
    expect(previous.data[0]).toEqual({ value: 200, symbol: 'none' })
    expect(previous.data[29]).toEqual({ value: 229, symbol: 'none' })
    expect(tooltip(spec, 0)).toBe(
      '<div style="font-weight:600">18\u00a0Oct\u00a02026</div><div>Tests completed: 100</div>' +
        '<div>5 weeks earlier, 13\u00a0Sep\u00a02026: 200</div>',
    )
    expect((spec.option.legend as any).data[1]).toEqual({
      // The legend is a key; the dates of the window are in the chart's note (S2.8a UI review).
      name: '5 weeks earlier',
      itemStyle: { opacity: 0 },
    })
  })
})

describe('volumeChart, 90 days: only whole calendar weeks are plotted', () => {
  const from = '2026-08-19' // a Wednesday
  const to = '2026-11-16' // a Monday, today
  const comparison = volumeComparison(from, to)
  const spec = volumeChart({
    seriesName: 'Tests completed',
    quantity: 'Tests',
    unit: 'count',
    from,
    to,
    // No data at all for the week of 24 Aug, and none on 2 Sep.
    daily: daily(from, to, (date) =>
      (date >= '2026-08-24' && date <= '2026-08-30') || date === '2026-09-02' ? null : 10,
    ),
    comparisonDaily: daily(comparison.from, comparison.to, () => 20),
    today: '2026-11-16',
  })
  const [current, previous] = seriesOf(spec)
  const weeks = (spec.option.xAxis as any).data as string[]

  it('plots the whole Monday-to-Sunday weeks only, labelled by their Monday', () => {
    // 14 calendar weeks touch the range; the first (19-23 Aug) and the current one are partial.
    expect(weeks).toHaveLength(12)
    expect(weeks[0]).toBe('2026-08-24')
    expect(weeks.at(-1)).toBe('2026-11-09')
    expect(weeks.every((week) => weekday(week) === 1)).toBe(true)
    expect((spec.option.xAxis as any).name).toBe('Week starting')
    expect((spec.option.yAxis as any).name).toBe('Tests per week (count)')
  })

  it('states the part weeks under the chart, the current week first', () => {
    expect(spec.footnotes).toEqual([
      'This week so far (16\u00a0Nov, 1 of 7 days): 10 tests; 13 weeks earlier: 20 tests (1 of 7 days).',
      'First part week (19\u00a0Aug\u00a0– 23\u00a0Aug, 5 of 7 days): 50 tests; 13 weeks earlier: 100 tests (5 of 7 days).',
    ])
  })

  it('states the coverage of a partial comparison total, and none when its week is complete', () => {
    // Ends on a Sunday that is today: the current week has all 7 days in range.
    const sunday = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from,
      to: '2026-11-15',
      daily: daily(from, '2026-11-15', () => 10),
      // Comparison 20 May – 16 Aug: its first part week has data on 20 and 21 May only.
      comparisonDaily: daily('2026-05-20', '2026-08-16', (date) =>
        date >= '2026-05-22' && date <= '2026-05-24' ? null : 20,
      ),
      today: '2026-11-15',
    })
    expect(sunday.footnotes).toEqual([
      'This week so far (9\u00a0Nov\u00a0– 15\u00a0Nov, 7 of 7 days): 70 tests; 13 weeks earlier: 140 tests.',
      'First part week (19\u00a0Aug\u00a0– 23\u00a0Aug, 5 of 7 days): 50 tests; 13 weeks earlier: 40 tests (2 of 7 days).',
    ])
  })

  it('keeps every week in the data table, part weeks marked as partial', () => {
    expect(spec.table.rows).toHaveLength(14)
    expect(spec.table.rows[0]).toEqual([
      '17\u00a0Aug\u00a02026 (part week, 5 of 7 days)',
      '50',
      '18\u00a0May\u00a02026 (part week, 5 of 7 days)',
      '100',
    ])
    expect(spec.table.rows[13]).toEqual([
      '16\u00a0Nov\u00a02026 (this week so far, 1 of 7 days)',
      '10',
      '17\u00a0Aug\u00a02026 (part week, 1 of 7 days)',
      '20',
    ])
    expect(spec.table.rows[2]).toEqual([
      '31\u00a0Aug\u00a02026 (6 of 7 days)',
      '60',
      '1\u00a0Jun\u00a02026',
      '140',
    ])
  })

  it('leaves a gap for a week with no data at all', () => {
    expect(current.data[0]).toBeNull()
    expect(spec.table.rows[1].slice(0, 2)).toEqual(['24\u00a0Aug\u00a02026', '–'])
  })

  it('draws a whole week with a missing day hollow, with its coverage', () => {
    expect(current.data[1]).toEqual({ value: 60, symbol: 'emptyCircle', symbolSize: 7 })
    expect(tooltip(spec, 1)).toContain('Week starting 31\u00a0Aug\u00a02026 (6 of 7 days)')
    expect(current.data[2]).toBe(70)
  })

  it('explains hollow markers and gaps, starting with the same phrase', () => {
    expect(spec.notes).toEqual([
      'Hollow marker: a week with days that have no data, so its total is lower.',
      'Gaps show weeks with no data.',
    ])
  })

  it('leaves the same positions off the comparison line', () => {
    expect(previous.data).toHaveLength(12)
    expect(previous.data[0]).toEqual({ value: 140, symbol: 'none' })
    expect(tooltip(spec, 0)).toBe(
      '<div style="font-weight:600">Week starting 24\u00a0Aug\u00a02026</div>' +
        '<div>Tests completed: no data</div>' +
        '<div>13 weeks earlier, week starting 25\u00a0May\u00a02026: 140</div>',
    )
  })

  it('has nothing to state when the range is whole weeks and today is outside it', () => {
    const whole = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from: '2026-09-21',
      to: '2026-11-15',
      daily: daily('2026-09-21', '2026-11-15', () => 1),
      today: '2026-11-16',
    })
    expect(whole.notes).toEqual([])
    expect(whole.footnotes).toEqual([])
    expect(seriesOf(whole)).toHaveLength(1)
    expect(seriesOf(whole)[0].data).toEqual(Array(8).fill(7))
  })

  it('names a part week at the end that is not the current week', () => {
    const ending = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from: '2026-09-21',
      to: '2026-11-11', // a Wednesday, today is later
      daily: daily('2026-09-21', '2026-11-11', () => 1),
      today: '2026-11-16',
    })
    expect(ending.footnotes).toEqual([
      'Last part week (9\u00a0Nov\u00a0– 11\u00a0Nov, 3 of 7 days): 3 tests.',
    ])
  })
})

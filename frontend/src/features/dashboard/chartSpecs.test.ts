import { describe, expect, it } from 'vitest'

/* eslint-disable @typescript-eslint/no-explicit-any -- tests read loosely typed ECharts options */
import type { DashboardChart } from '@/api/dashboard'
import { HOLLOW, NEEDS_WHOLE_WEEK } from '@/components/charts/chartSpec'
import { BAND_OPACITY, CHART_PALETTE } from '@/components/charts/chartTokens'
import { BAND_NAME } from '@/components/charts/positivityChart'
import { MEDIAN_NAME, P90_NAME } from '@/components/charts/turnaroundChart'
import {
  metricResult,
  minutesValue,
  periods,
  rateValue,
  weekSeries,
  weekTurnaround,
} from '@/test/dashboardBackend'
import { asRead } from '@/test/text'

import {
  hasRateData,
  positivityPoints,
  positivitySpec,
  rateBarSpec,
  rateEmptyText,
  WEEK_NOT_OVER,
} from './rateSpec'
import {
  hasTurnaroundData,
  turnaroundEmptyText,
  turnaroundPoints,
  turnaroundSpec,
} from './turnaroundSpec'

/*
 * The dashboard's positivity, rate and turnaround charts (plan S2.8b), from
 * API answers as the metric service gives them: weeks keyed by their Monday
 * and clipped to the period, rates with their Wilson interval, turnaround in
 * minutes. Synthetic figures only.
 */

const NOW = new Date('2026-11-18T16:00:00Z')
const TODAY = '2026-11-18'
// 90 days: 21 Aug – 18 Nov 2026, a Friday to a Wednesday (14 weeks, both ends part weeks).
const { range } = periods({ range: '90d' }, NOW)

const chart = (overrides: Partial<DashboardChart>): DashboardChart => ({
  type: 'line',
  metric: 'results.positivity_rate',
  title: 'Dengue NS1 positivity by week',
  test: 'dengue_ns1',
  groupBy: 'week',
  ci: true,
  qc: null,
  result: null,
  ...overrides,
})

/** Weekly positivity: week 2 has no eligible result, week 3 has 12, the rest 60 or more. */
const positivity = metricResult('results.positivity_rate', 'serology', range, rateValue(90, 800), {
  groupBy: 'week',
  test: 'dengue_ns1',
  series: weekSeries(range, ({ days, index }) =>
    index === 2 ? rateValue(0, 0) : index === 3 ? rateValue(3, 12) : rateValue(days, days * 10),
  ),
})

const seriesOf = (spec: { option: unknown }) => (spec.option as any).series as any[]

describe('positivity over time (S2.8b)', () => {
  const spec = positivitySpec(
    chart({}),
    positivity,
    'Dengue NS1 positivity',
    'Dengue NS1 antigen',
    TODAY,
  )
  // Plotted: the 12 whole weeks (24 Aug – 9 Nov); the part weeks at either end are stated.
  const [base, band, rate] = seriesOf(spec)
  const plotted = (week: number) => week - 1

  it('maps each week from its Monday, with its counts, interval and coverage', () => {
    const points = positivityPoints(positivity, TODAY)
    expect(points[0]).toMatchObject({
      period: '2026-08-17',
      tests: 30,
      positives: 3,
      partial: '3 of 7 days',
    })
    expect(points[1]).not.toHaveProperty('partial')
    expect(points.at(-1)).toMatchObject({ period: '2026-11-16', partial: '3 of 7 days, so far' })
    expect(points[0]!.rate).toBeCloseTo(0.1)
    expect(points[0]!.lower).toBeCloseTo(0.05)
    expect(points[2]).toEqual({
      period: '2026-08-31',
      tests: 0,
      positives: 0,
      rate: null,
      lower: null,
      upper: null,
    })
  })

  it('plots whole weeks only, like the weekly volume chart, and states the part weeks (S2.7)', () => {
    expect((spec.option.xAxis as any).data).toHaveLength(12)
    expect((spec.option.xAxis as any).data[0]).toBe('2026-08-24')
    expect(spec.footnotes?.map(asRead)).toEqual([
      'Week starting 17 Aug 2026 (3 of 7 days), not plotted: 10.0% (95% confidence interval 5.0% to 15.0%) from 30 eligible results.',
      'Week starting 16 Nov 2026 (3 of 7 days, so far), not plotted: 10.0% (95% confidence interval 5.0% to 15.0%) from 30 eligible results.',
    ])
    // The table keeps every week, the part weeks marked.
    expect(spec.table.rows).toHaveLength(14)
    expect(asRead(spec.table.rows[0]![0]!)).toBe('17 Aug 2026 (part week, 3 of 7 days)')
    expect(asRead(spec.table.rows[13]![0]!)).toBe('16 Nov 2026 (part week, 3 of 7 days, so far)')
  })

  it('leaves a gap where n = 0, in the rate and the band, never a zero', () => {
    expect(rate.data[plotted(2)]).toBeNull()
    expect(base.data[plotted(2)]).toBeNull()
    expect(band.data[plotted(2)]).toBeNull()
    expect(rate.connectNulls).toBe(false)
    expect(rate.smooth).toBe(false)
  })

  it('draws a hollow marker where n < 30, with a note saying so', () => {
    expect(rate.data[plotted(3)].symbol).toBe('emptyCircle')
    expect(rate.data[plotted(4)].symbol).toBe('circle')
    expect(spec.notes).toContain(`${HOLLOW}, fewer than 30 eligible results that week.`)
    expect(spec.notes).toContain('Gaps show weeks with no eligible results.')
  })

  it('draws the 95% Wilson interval as a band in the series colour at 15% opacity', () => {
    expect(band.areaStyle).toEqual({ color: CHART_PALETTE[0], opacity: BAND_OPACITY })
    expect(base.stack).toBe('ci')
    expect(band.stack).toBe('ci')
    // Week 5: rate 10%, interval 5%–15%: the band starts at 5 and is 10 points high.
    expect(base.data[plotted(5)]).toBeCloseTo(5)
    expect(band.data[plotted(5)]).toBeCloseTo(10)
    const legend = (spec.option.legend as any).data.map((item: any) => item.name)
    expect(legend).toEqual(['Dengue NS1 positivity', BAND_NAME])
    expect((spec.option.yAxis as any).name).toBe('Positivity (%)')
  })

  it('says when the period has no eligible results at all', () => {
    const none = metricResult('results.positivity_rate', 'serology', range, rateValue(0, 0))
    expect(hasRateData(positivity)).toBe(true)
    expect(hasRateData(none)).toBe(false)
    expect(rateEmptyText(chart({}), '1 Jan – 31 Jan 2025')).toBe(
      'No eligible results in 1 Jan – 31 Jan 2025. Choose another time range.',
    )
    expect(rateEmptyText(chart({ metric: 'results.abnormal_rate' }), '1 Jan – 31 Jan 2025')).toBe(
      'No results in 1 Jan – 31 Jan 2025. Choose another time range.',
    )
  })
})

describe('weekly charts over 7 days, with no whole week (S2.8b UI review)', () => {
  // 12 – 18 Nov 2026: Thursday to Wednesday, a part week each side.
  const week = periods({ range: '7d' }, NOW).range

  it('positivity: the period’s figure in words, then why there is no chart', () => {
    const result = metricResult('results.positivity_rate', 'serology', week, rateValue(12, 95), {
      groupBy: 'week',
      test: 'dengue_ns1',
      series: weekSeries(week, ({ days }) => rateValue(days, days * 10)),
    })
    const spec = positivitySpec(
      chart({}),
      result,
      'Dengue NS1 positivity',
      'Dengue NS1 antigen',
      TODAY,
    )
    expect(spec.textOnly?.map(asRead)).toEqual([
      'Dengue NS1 positivity for the whole period: 12.6% (95% confidence interval 7.6% to 17.6%), from 95 eligible results.',
      NEEDS_WHOLE_WEEK,
    ])
    expect(spec.footnotes).toHaveLength(2)
  })

  it('turnaround: median and P90 for the period in words, or the median alone', () => {
    const tat = chart({ metric: 'results.tat_median', title: 'Turnaround', test: null, ci: false })
    const median = metricResult('results.tat_median', 'haem-chem', week, minutesValue(312, 266), {
      groupBy: 'week',
      series: weekSeries(week, weekTurnaround('median')),
    })
    const p90 = metricResult('results.tat_p90', 'haem-chem', week, minutesValue(540, 266), {
      groupBy: 'week',
      series: weekSeries(week, weekTurnaround('p90')),
    })
    expect(
      turnaroundSpec({ chart: tat, median, p90, p90Failed: false, today: TODAY }).textOnly,
    ).toEqual([
      'Turnaround for the whole period: median 5.2 hours, 90th percentile (P90) 9.0 hours, from 266 results released.',
      NEEDS_WHOLE_WEEK,
    ])
    expect(
      turnaroundSpec({ chart: tat, median, p90: undefined, p90Failed: true, today: TODAY })
        .textOnly?.[0],
    ).toBe('Turnaround for the whole period: median 5.2 hours, from 266 results released.')
  })
})

describe('empty states on a single day say "on" (S2.16 browser review)', () => {
  it('rates and turnaround', () => {
    expect(rateEmptyText(chart({}), '22 Nov 2026')).toBe(
      'No eligible results on 22 Nov 2026. Choose another time range.',
    )
    expect(turnaroundEmptyText('22 Nov 2026')).toBe(
      'No results released on 22 Nov 2026. Choose another time range.',
    )
    expect(turnaroundEmptyText('12 Nov – 18 Nov 2026')).toBe(
      'No results released in 12 Nov – 18 Nov 2026. Choose another time range.',
    )
  })
})

describe('weekly charts over 7 days that are one whole week, not over yet (S2.16)', () => {
  // Monday 9 Nov to Sunday 15 Nov 2026, viewed on that Sunday: all seven days, "so far".
  const SUNDAY = '2026-11-15'
  const { range: wholeWeek } = periods({ from: '2026-11-09', to: SUNDAY }, NOW)
  const series = weekSeries(wholeWeek, ({ days }) => rateValue(days, days * 10))

  it('says the week is not over yet, never that it needs a whole week', () => {
    expect(series).toHaveLength(1)
    const result = metricResult(
      'results.positivity_rate',
      'serology',
      wholeWeek,
      rateValue(7, 70),
      {
        groupBy: 'week',
        test: 'dengue_ns1',
        series,
      },
    )
    const spec = positivitySpec(chart({}), result, 'Dengue NS1 positivity', 'Dengue NS1', SUNDAY)
    expect(spec.textOnly).toContain(WEEK_NOT_OVER)
    expect(spec.textOnly).not.toContain(NEEDS_WHOLE_WEEK)
    expect(asRead(spec.footnotes![0]!)).toMatch(/\(7 of 7 days, so far\), not plotted/)
    expect(WEEK_NOT_OVER).toBe(
      'The weekly chart shows only weeks that are over, and this week is not over yet. Choose 30 days or more to see the weeks before it.',
    )
  })

  it('turnaround says the same', () => {
    const tat = chart({ metric: 'results.tat_median', title: 'Turnaround', test: null, ci: false })
    const median = metricResult(
      'results.tat_median',
      'haem-chem',
      wholeWeek,
      minutesValue(312, 70),
      {
        groupBy: 'week',
        series: weekSeries(wholeWeek, weekTurnaround('median')),
      },
    )
    const spec = turnaroundSpec({
      chart: tat,
      median,
      p90: undefined,
      p90Failed: true,
      today: SUNDAY,
    })
    expect(spec.textOnly).toContain(WEEK_NOT_OVER)
    expect(spec.textOnly).not.toContain(NEEDS_WHOLE_WEEK)
  })
})

describe('rates by test (S2.8b)', () => {
  const byTest = (metric: 'results.positivity_rate' | 'results.abnormal_rate', ci: boolean) =>
    rateBarSpec(
      chart({ metric, groupBy: 'test', ci, title: 'By test', test: null }),
      metricResult(metric, 'serology', range, rateValue(70, 420), {
        groupBy: 'test',
        series: [
          {
            key: 'dengue_ns1',
            label: 'Dengue NS1 antigen',
            firstDay: null,
            lastDay: null,
            value: rateValue(60, 400),
          },
          {
            key: 'hiv_screen',
            label: 'HIV screen',
            firstDay: null,
            lastDay: null,
            value: rateValue(0, 0),
          },
          {
            key: 'syphilis_rpr',
            label: null,
            firstDay: null,
            lastDay: null,
            value: rateValue(2, 20),
          },
        ],
      }),
    )

  it('names each bar after its test, no bar where n = 0, a hollow one where n < 30', () => {
    const spec = byTest('results.positivity_rate', true)
    expect((spec.option.xAxis as any).data).toEqual([
      'Dengue NS1 antigen',
      'HIV screen',
      'syphilis_rpr',
    ])
    const [bars] = seriesOf(spec)
    expect(bars.data[1]).toBeNull()
    expect(bars.data[2].itemStyle.borderWidth).toBe(2)
    expect(bars.markLine.data).toHaveLength(2)
    expect(spec.table.columns[1]!.label).toBe('Eligible results (count)')
  })

  it('takes its words from the metric, and its interval from the config', () => {
    const spec = byTest('results.abnormal_rate', false)
    expect((spec.option.yAxis as any).name).toBe('Abnormal results (%)')
    expect(spec.table.columns.map((column) => column.label)).toEqual([
      'Test',
      'Results (count)',
      'Abnormal (count)',
      'Abnormal results (%)',
      'Note',
    ])
    expect(seriesOf(spec)[0].markLine.data).toEqual([])
  })
})

describe('turnaround: median and P90 lines in hours (S2.8b)', () => {
  const tatChart = chart({
    metric: 'results.tat_median',
    title: 'Turnaround time by week (median and 90th percentile)',
    test: null,
    ci: false,
  })
  const median = metricResult('results.tat_median', 'haem-chem', range, minutesValue(312, 3000), {
    groupBy: 'week',
    series: weekSeries(range, (week) =>
      week.index === 1 ? minutesValue(null, 0) : weekTurnaround('median')(week),
    ),
  })
  const p90 = metricResult('results.tat_p90', 'haem-chem', range, minutesValue(540, 3000), {
    groupBy: 'week',
    series: weekSeries(range, weekTurnaround('p90')),
  })

  it('draws both lines in hours over whole weeks, matched by week, with a gap where nothing was released', () => {
    const spec = turnaroundSpec({ chart: tatChart, median, p90, p90Failed: false, today: TODAY })
    const [medianLine, p90Line] = seriesOf(spec)
    expect(medianLine.name).toBe(MEDIAN_NAME)
    expect(p90Line.name).toBe(P90_NAME)
    // Plotted: the 12 whole weeks, 24 Aug – 9 Nov (week 1 released nothing: a gap).
    expect((spec.option.xAxis as any).data).toHaveLength(12)
    expect((spec.option.xAxis as any).data[0]).toBe('2026-08-24')
    expect(medianLine.data).toHaveLength(12)
    expect(p90Line.data).toHaveLength(12)
    expect(medianLine.data[0]).toBeNull()
    expect(p90Line.data[0]).toBeNull()
    expect(medianLine.data[1]).toBeCloseTo(5.2) // 312 minutes
    expect(p90Line.data[1]).toBeCloseTo(9.2) // 552 minutes
    expect((spec.option.yAxis as any).name).toBe('Turnaround (hours)')
    expect(spec.notes).toEqual(['Gaps show weeks with no results released.'])
    expect(turnaroundPoints(median, p90, TODAY)[2]).toEqual({
      period: '2026-08-31',
      results: 266,
      medianMinutes: 312,
      p90Minutes: 552,
    })
  })

  it('leaves part weeks at both ends and the current week off both lines, states them, and lists them (S2.7)', () => {
    const spec = turnaroundSpec({ chart: tatChart, median, p90, p90Failed: false, today: TODAY })
    expect(turnaroundPoints(median, p90, TODAY)[0]).toMatchObject({ partial: '3 of 7 days' })
    expect(turnaroundPoints(median, p90, TODAY).at(-1)).toMatchObject({
      partial: '3 of 7 days, so far',
    })
    expect(spec.footnotes?.map(asRead)).toEqual([
      'Week starting 17 Aug 2026 (3 of 7 days), not plotted: median 5.0 hours, 90th percentile (P90) 9.0 hours, from 114 results released.',
      'Week starting 16 Nov 2026 (3 of 7 days, so far), not plotted: median 6.3 hours, 90th percentile (P90) 10.3 hours, from 114 results released.',
    ])
    // The table keeps every week, the part weeks marked, with their figures.
    expect(spec.table.rows).toHaveLength(14)
    expect(spec.table.rows[0]!.map(asRead)).toEqual([
      '17 Aug 2026 (part week, 3 of 7 days)',
      '114',
      '5.0',
      '9.0',
    ])
    expect(asRead(spec.table.rows[13]![0]!)).toBe('16 Nov 2026 (part week, 3 of 7 days, so far)')
  })

  it('treats the current week as a part week even when the range covers all seven days', () => {
    // 9–15 Nov (Monday to Sunday), seen on Sunday 15 Nov: the week is not over.
    const week = periods({ from: '2026-11-09', to: '2026-11-15' }, NOW).range
    const one = metricResult('results.tat_median', 'haem-chem', week, minutesValue(312, 266), {
      groupBy: 'week',
      series: weekSeries(week, weekTurnaround('median')),
    })
    const spec = turnaroundSpec({
      chart: tatChart,
      median: one,
      p90: undefined,
      p90Failed: true,
      today: '2026-11-15',
    })
    expect((spec.option.xAxis as any).data).toEqual([])
    expect(spec.footnotes?.map(asRead)).toEqual([
      'Week starting 9 Nov 2026 (7 of 7 days, so far), not plotted: median 5.0 hours, from 266 results released.',
    ])
    // Over whole weeks that are done, nothing is left off.
    const done = turnaroundSpec({
      chart: tatChart,
      median: one,
      p90: undefined,
      p90Failed: true,
      today: '2026-11-18',
    })
    expect((done.option.xAxis as any).data).toEqual(['2026-11-09'])
    expect(done.footnotes).toEqual([])
  })

  it('draws the median alone when the P90 could not be loaded', () => {
    const alone = turnaroundSpec({
      chart: tatChart,
      median,
      p90: undefined,
      p90Failed: true,
      today: TODAY,
    })
    expect(seriesOf(alone).map((series) => series.name)).toEqual([MEDIAN_NAME])
  })

  it('says when nothing was released in the period', () => {
    expect(hasTurnaroundData(median)).toBe(true)
    expect(
      hasTurnaroundData(
        metricResult('results.tat_median', 'haem-chem', range, minutesValue(null, 0)),
      ),
    ).toBe(false)
    expect(asRead(turnaroundEmptyText('1 Jan – 31 Jan 2025'))).toBe(
      'No results released in 1 Jan – 31 Jan 2025. Choose another time range.',
    )
  })
})

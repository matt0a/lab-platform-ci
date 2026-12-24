import { render, screen, waitFor } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import { barChart, stackedBarChart } from './barChart'
import type { ChartSpec } from './chartSpec'
import { EChart } from './EChart'
import { leveyJenningsChart } from './leveyJenningsChart'
import { lineChart } from './lineChart'
import { positivityChart } from './positivityChart'
import { qcViolationsChart } from './qcViolationsChart'
import { rateBarChart } from './rateBarChart'
import { turnaroundChart } from './turnaroundChart'
import { volumeChart } from './volumeChart'

/*
 * Empty input never throws: a range with no data gives a usable spec with an
 * empty table and a note saying so, and the chart still draws (axes only).
 */

const NO_DATA = 'No data in this range.'

const builders: Record<string, () => ChartSpec> = {
  lineChart: () =>
    lineChart({
      seriesName: 'Tests completed',
      quantity: 'Tests per day',
      unit: 'count',
      points: [],
    }),
  'lineChart with an empty comparison': () =>
    lineChart({
      seriesName: 'Tests completed',
      quantity: 'Tests per day',
      unit: 'count',
      points: [],
      previous: [],
    }),
  'volumeChart, daily': () =>
    volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from: '2026-11-10',
      to: '2026-11-16',
      daily: [],
      comparisonDaily: [],
    }),
  'volumeChart, weekly': () =>
    volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from: '2026-08-19',
      to: '2026-11-16',
      daily: [],
      comparisonDaily: [],
      today: '2026-11-16',
    }),
  barChart: () =>
    barChart({
      seriesName: 'Tests completed',
      quantity: 'Tests per week',
      unit: 'count',
      bucket: 'week',
      bars: [],
    }),
  'stackedBarChart, no categories': () =>
    stackedBarChart({
      quantity: 'Results',
      unit: 'count',
      bucket: 'week',
      categories: [],
      series: [{ name: 'Negative', values: [] }],
    }),
  'stackedBarChart, no series': () =>
    stackedBarChart({
      quantity: 'Results',
      unit: 'count',
      bucket: 'week',
      categories: [],
      series: [],
    }),
  positivityChart: () => positivityChart({ testName: 'Dengue NS1', bucket: 'week', points: [] }),
  turnaroundChart: () => turnaroundChart({ bucket: 'week', points: [] }),
  'turnaroundChart, median only': () => turnaroundChart({ bucket: 'week', points: [], p90: false }),
  qcViolationsChart: () => qcViolationsChart({ categoryTitle: 'Test', bars: [] }),
  rateBarChart: () =>
    rateBarChart({
      seriesName: 'Positivity',
      numeratorLabel: 'Positive',
      denominatorLabel: 'Eligible results',
      categoryTitle: 'Test',
      ci: true,
      bars: [],
    }),
  'leveyJenningsChart, no lots': () =>
    leveyJenningsChart({
      analyte: 'Glucose',
      levelName: 'Level 2',
      unit: 'mmol/L',
      decimals: 1,
      lots: [],
      readings: [],
    }),
  'leveyJenningsChart, lots configured': () =>
    leveyJenningsChart({
      analyte: 'Glucose',
      levelName: 'Level 2',
      unit: 'mmol/L',
      decimals: 1,
      lots: [{ lot: 'GLU-L2-2611', mean: 15, sd: 0.4 }],
      readings: [],
    }),
}

describe.each(Object.entries(builders))('%s with no data', (_name, build) => {
  it('returns a usable spec with an empty table and a note', () => {
    const spec = build()
    expect(spec.table.columns.length).toBeGreaterThan(0)
    expect(spec.notes.some((note) => /^No (data|QC readings) in this range\./.test(note))).toBe(
      true,
    )
  })

  it('draws without errors', async () => {
    render(
      <EChart title="Empty" dateRange="10\u00a0Nov\u00a0– 16\u00a0Nov\u00a02026" spec={build()} />,
    )
    const chart = screen.getByRole('img')
    await waitFor(() => expect(chart).toHaveAttribute('data-ready', 'true'))
  })
})

it('uses one wording for "no data", in place of the gap notes', () => {
  for (const name of ['lineChart', 'volumeChart, daily', 'volumeChart, weekly', 'barChart']) {
    expect(builders[name]().notes).toEqual([NO_DATA])
  }
  expect(builders['volumeChart, weekly']().footnotes).toEqual([])
})

describe('Levey-Jennings with no readings', () => {
  it('says so and asks for a reading, with no lot to show', () => {
    const spec = builders['leveyJenningsChart, no lots']()
    expect(spec.notes).toEqual([
      'No QC readings in this range. Record a reading or choose a longer range.',
    ])
    expect(spec.table.rows).toEqual([])
    const lotChange = (
      spec.option.series as { name: string; markLine?: { data: unknown[] } }[]
    ).find((s) => s.name === 'Lot change')
    expect(lotChange?.markLine?.data).toEqual([])
  })

  it('still states the configured targets when lots exist', () => {
    const spec = builders['leveyJenningsChart, lots configured']()
    expect(spec.notes).toEqual([
      'No QC readings in this range. Record a reading or choose a longer range.',
      'Targets: lot GLU-L2-2611 mean 15.0 mmol/L, SD 0.40 mmol/L.',
    ])
    expect(spec.option.xAxis).toMatchObject({ min: -0.5, max: 0.5 })
  })
})

describe('"no data" is decided over the whole range', () => {
  const weekly = (daily: { date: string; value: number | null }[], dataFrom?: string) =>
    volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from: '2026-08-19',
      to: '2026-11-16',
      daily,
      today: '2026-11-16',
      dataFrom,
    })

  it('data only in the current part week is data: stated under the chart, no "No data" note', () => {
    // The API's dataFrom says the data starts today (S2.16).
    const spec = weekly([{ date: '2026-11-16', value: 12 }], '2026-11-16')
    expect(spec.notes).not.toContain(NO_DATA)
    // The weeks before are before the data starts (S2.15b UI review): said once, not as gaps of no data.
    // Its comparison window lies wholly before the data: said from dataFrom at once (S2.16).
    expect(spec.notes.map((note) => note.replace(/\s/g, ' '))).toEqual([
      'Data starts 16 Nov 2026.',
      'No data for 20 May – 17 Aug to compare.',
    ])
    expect(spec.footnotes?.[0]).toBe('This week so far (16\u00a0Nov, 1 of 7 days): 12 tests.')
  })

  it('data only in the first part week is data too', () => {
    const spec = weekly(
      ['2026-08-19', '2026-08-20', '2026-08-21', '2026-08-22', '2026-08-23'].map((date) => ({
        date,
        value: 2,
      })),
    )
    expect(spec.notes).not.toContain(NO_DATA)
    expect(spec.footnotes).toContain(
      'First part week (19\u00a0Aug\u00a0– 23\u00a0Aug, 5 of 7 days): 10 tests.',
    )
  })

  it('keeps the comparison notes, after "No data", when only the comparison has values', () => {
    const spec = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from: '2026-11-10',
      to: '2026-11-16',
      daily: [],
      // Comparison window 3-9 Nov: data on two days only.
      comparisonDaily: [
        { date: '2026-11-03', value: 90 },
        { date: '2026-11-04', value: 95 },
      ],
    })
    expect(spec.notes).toEqual([
      NO_DATA,
      'Gaps in the dashed line show comparison days with no data.',
    ])
  })
})

describe('comparison values in part weeks are stated when the current period is empty', () => {
  // Range 19 Aug (Wednesday) – 16 Nov 2026 (Monday); comparison 20 May – 17 Aug 2026.
  const weeklyWithComparison = (
    comparisonDaily: { date: string; value: number | null }[],
    today?: string,
  ) =>
    volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from: '2026-08-19',
      to: '2026-11-16',
      daily: [],
      comparisonDaily,
      today,
    })

  it('first part week: the comparison value is in the footnotes, "No data" stays', () => {
    const spec = weeklyWithComparison([{ date: '2026-05-20', value: 12 }], '2026-11-16')
    expect(spec.notes).toEqual([NO_DATA])
    expect(spec.footnotes).toEqual([
      'This week so far (16\u00a0Nov, 0 of 7 days): no data; 13 weeks earlier: no data.',
      'First part week (19\u00a0Aug\u00a0– 23\u00a0Aug, 0 of 7 days): no data; 13 weeks earlier: 12 tests (1 of 7 days).',
    ])
  })

  it('last part week, the current one: the comparison value is in the footnotes', () => {
    const spec = weeklyWithComparison([{ date: '2026-08-17', value: 7 }], '2026-11-16')
    expect(spec.notes).toEqual([NO_DATA])
    expect(spec.footnotes).toEqual([
      'This week so far (16\u00a0Nov, 0 of 7 days): no data; 13 weeks earlier: 7 tests (1 of 7 days).',
      'First part week (19\u00a0Aug\u00a0– 23\u00a0Aug, 0 of 7 days): no data; 13 weeks earlier: no data.',
    ])
  })

  it('last part week, not the current one: named as the last part week', () => {
    const spec = weeklyWithComparison([{ date: '2026-08-17', value: 7 }], '2026-11-20')
    expect(spec.notes).toEqual([NO_DATA])
    expect(spec.footnotes).toEqual([
      'First part week (19\u00a0Aug\u00a0– 23\u00a0Aug, 0 of 7 days): no data; 13 weeks earlier: no data.',
      'Last part week (16\u00a0Nov, 0 of 7 days): no data; 13 weeks earlier: 7 tests (1 of 7 days).',
    ])
  })

  it('no footnotes when neither period has a value in a part week', () => {
    // Comparison data only in a whole week (25-31 May): it is plotted, not footnoted.
    const spec = weeklyWithComparison([{ date: '2026-05-26', value: 5 }], '2026-11-16')
    expect(spec.notes).toEqual([
      NO_DATA,
      'Hollow marker on the dashed line: a comparison week with days that have no data, so its total is lower.',
      'Gaps in the dashed line show comparison weeks with no data.',
    ])
    expect(spec.footnotes).toEqual([])
    // One of 7 days known: hollow.
    expect((spec.option.series as { data: unknown[] }[])[1].data[0]).toEqual({
      value: 5,
      symbol: 'emptyCircle',
      symbolSize: 7,
    })
  })

  it('daily mode: a comparison-only value is drawn on the dashed line under "No data"', () => {
    const spec = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from: '2026-11-10',
      to: '2026-11-16',
      daily: [],
      comparisonDaily: [{ date: '2026-11-03', value: 12 }],
    })
    expect(spec.notes).toEqual([
      NO_DATA,
      'Gaps in the dashed line show comparison days with no data.',
    ])
    expect(spec.footnotes ?? []).toEqual([])
    expect((spec.option.series as { data: unknown[] }[])[1].data[0]).toEqual({
      value: 12,
      symbol: 'circle',
      symbolSize: 6,
    })
  })

  it('renders the footnotes under the chart with the "No data" note', async () => {
    const spec = weeklyWithComparison([{ date: '2026-05-20', value: 12 }], '2026-11-16')
    render(
      <EChart
        title="Tests completed"
        dateRange="19\u00a0Aug\u00a0– 16\u00a0Nov\u00a02026"
        spec={spec}
      />,
    )
    expect(screen.getByText(NO_DATA)).toBeInTheDocument()
    expect(
      screen.getByText(
        // Testing Library reads the no-break spaces of dates as ordinary spaces.
        'First part week (19 Aug – 23 Aug, 0 of 7 days): no data; 13 weeks earlier: 12 tests (1 of 7 days).',
      ),
    ).toBeInTheDocument()
    await waitFor(() => expect(screen.getByRole('img')).toHaveAttribute('data-ready', 'true'))
  })
})

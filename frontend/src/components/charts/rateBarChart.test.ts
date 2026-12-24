import { describe, expect, it } from 'vitest'

/* eslint-disable @typescript-eslint/no-explicit-any -- tests read loosely typed ECharts options */
import { HOLLOW, NEEDS_WHOLE_WEEK, NO_DATA_NOTE } from './chartSpec'
import { CHART_PALETTE, CHART_TOKENS } from './chartTokens'
import { positivityChart } from './positivityChart'
import { rateBarChart, type RateBar } from './rateBarChart'
import { turnaroundChart, MEDIAN_NAME, P90_NAME } from './turnaroundChart'

/*
 * Rates by category (plan S2.8b: "Positivity by test", "Abnormal results by
 * test"), and the dashboard's wording options of the positivity and
 * turnaround builders. Synthetic figures only.
 */

const bar = (category: string, numerator: number, denominator: number): RateBar => {
  if (denominator === 0) {
    return { category, numerator, denominator, rate: null, lower: null, upper: null }
  }
  const rate = numerator / denominator
  return {
    category,
    numerator,
    denominator,
    rate,
    lower: Math.max(0, rate - 0.05),
    upper: Math.min(1, rate + 0.05),
  }
}

const positivityByTest = rateBarChart({
  seriesName: 'Positivity',
  numeratorLabel: 'Positive',
  denominatorLabel: 'Eligible results',
  categoryTitle: 'Test',
  ci: true,
  bars: [bar('Dengue NS1 antigen', 60, 400), bar('HIV screen', 0, 0), bar('Syphilis RPR', 2, 20)],
})

const seriesOf = (spec: ReturnType<typeof rateBarChart>) => (spec.option.series as any[])[0]
const tooltip = (spec: ReturnType<typeof rateBarChart>, index: number) =>
  (spec.option.tooltip as any).formatter([{ dataIndex: index }])

describe('rateBarChart', () => {
  it('draws the rate in percent, with no bar (never a zero) where n = 0', () => {
    const series = seriesOf(positivityByTest)
    expect(series.type).toBe('bar')
    expect(series.data[0]).toBeCloseTo(15)
    expect(series.data[1]).toBeNull()
    expect(series.itemStyle).toEqual({ color: CHART_PALETTE[0], borderRadius: 0 })
    expect((positivityByTest.option.yAxis as any).name).toBe('Positivity (%)')
    expect((positivityByTest.option.yAxis as any).min).toBe(0)
    expect((positivityByTest.option.xAxis as any).name).toBe('Test')
  })

  it('draws a bar hollow where n < 30, and says why', () => {
    const hollow = seriesOf(positivityByTest).data[2]
    expect(hollow.value).toBeCloseTo(10)
    expect(hollow.itemStyle).toEqual({
      color: CHART_TOKENS.surface,
      borderColor: CHART_PALETTE[0],
      borderWidth: 2,
    })
    expect(positivityByTest.notes).toContain(`${HOLLOW}, fewer than 30 eligible results.`)
  })

  it('draws each 95% interval as a vertical line in the text colour, none where n = 0', () => {
    const markLine = seriesOf(positivityByTest).markLine
    expect(markLine.lineStyle.color).toBe(CHART_TOKENS.text)
    expect(markLine.silent).toBe(true)
    expect(markLine.data).toHaveLength(2)
    expect(markLine.data[0][0].coord[0]).toBe(0)
    expect(markLine.data[0][0].coord[1]).toBeCloseTo(10)
    expect(markLine.data[0][1].coord[1]).toBeCloseTo(20)
    expect(markLine.data[1][0].coord[0]).toBe(2)
    expect(positivityByTest.notes).toEqual([
      'Vertical lines show the 95% confidence interval.',
      `${HOLLOW}, fewer than 30 eligible results.`,
      'No bar: no eligible results for that test.',
    ])
  })

  it('gives the same figures in the tooltip and the table', () => {
    expect(tooltip(positivityByTest, 0)).toBe(
      '<div style="font-weight:600">Dengue NS1 antigen</div><div>Positivity: 15.0%</div>' +
        '<div>95% confidence interval: 10.0% to 20.0%</div><div>Eligible results: 400</div>' +
        '<div>Positive: 60</div>',
    )
    expect(tooltip(positivityByTest, 1)).toContain('<div>No eligible results</div>')
    expect(tooltip(positivityByTest, 2)).toContain('Eligible results: 20 (low confidence)')
    expect(positivityByTest.table.columns.map((column) => column.label)).toEqual([
      'Test',
      'Eligible results (count)',
      'Positive (count)',
      'Positivity (%)',
      '95% confidence interval (%)',
      'Note',
    ])
    // The long headers may wrap rather than widen the table (S3.6 browser review).
    expect(positivityByTest.table.columns.map((column) => column.wrapHeader ?? false)).toEqual([
      false,
      true,
      false,
      false,
      true,
      false,
    ])
    expect(positivityByTest.table.rows).toEqual([
      ['Dengue NS1 antigen', '400', '60', '15.0%', '10.0% to 20.0%', ''],
      ['HIV screen', '0', '–', '–', '–', 'No eligible results'],
      ['Syphilis RPR', '20', '2', '10.0%', '5.0% to 15.0%', 'Low confidence'],
    ])
  })

  it('leaves the interval out when the chart does not ask for it', () => {
    const spec = rateBarChart({
      seriesName: 'Abnormal results',
      numeratorLabel: 'Abnormal',
      denominatorLabel: 'Results',
      categoryTitle: 'Test',
      ci: false,
      bars: [bar('Glucose', 40, 200), bar('Creatinine', 30, 150)],
    })
    expect(seriesOf(spec).markLine.data).toEqual([])
    expect(spec.notes).toEqual([])
    expect(spec.table.columns.map((column) => column.label)).not.toContain(
      '95% confidence interval (%)',
    )
    expect(tooltip(spec, 0)).not.toContain('confidence interval')
    expect((spec.option.yAxis as any).name).toBe('Abnormal results (%)')
  })

  it('says "No data in this range." when no category has results', () => {
    const spec = rateBarChart({
      seriesName: 'Positivity',
      numeratorLabel: 'Positive',
      denominatorLabel: 'Eligible results',
      categoryTitle: 'Test',
      ci: true,
      bars: [bar('Dengue NS1 antigen', 0, 0)],
    })
    expect(spec.notes).toEqual([NO_DATA_NOTE])
  })
})

describe('positivityChart: the dashboard names the series and what n counts', () => {
  it('uses "Eligible results" in notes, tooltip and table', () => {
    const point = (period: string, positives: number, tests: number) => ({
      period,
      tests,
      positives,
      rate: tests ? positives / tests : null,
      lower: tests ? 0.05 : null,
      upper: tests ? 0.3 : null,
    })
    const spec = positivityChart({
      testName: 'Dengue NS1 antigen',
      seriesName: 'Dengue NS1 positivity',
      countLabel: 'Eligible results',
      bucket: 'week',
      points: [point('2026-11-02', 4, 20), point('2026-11-09', 0, 0), point('2026-11-16', 9, 60)],
    })
    expect(spec.notes).toEqual([
      `${HOLLOW}, fewer than 30 eligible results that week.`,
      'Gaps show weeks with no eligible results.',
      'Vertical bars show the 95% confidence interval for weeks with no neighbouring data.',
    ])
    const legend = (spec.option.legend as any).data.map((item: any) => item.name)
    expect(legend[0]).toBe('Dengue NS1 positivity')
    const formatter = (spec.option.tooltip as any).formatter
    expect(formatter([{ dataIndex: 0 }])).toContain('Eligible results: 20 (low confidence)')
    expect(formatter([{ dataIndex: 1 }])).toContain('<div>No eligible results</div>')
    expect(spec.table.columns[1].label).toBe('Eligible results (count)')
    expect(spec.table.rows[1].at(-1)).toBe('No eligible results')
  })

  it('lets only the two long headers wrap, so the table fits 1366×768 (S3.6 browser review)', () => {
    const spec = positivityChart({
      testName: 'Dengue IgM',
      countLabel: 'Eligible results',
      bucket: 'week',
      points: [
        { period: '2026-11-16', tests: 20, positives: 4, rate: 0.2, lower: 0.08, upper: 0.42 },
      ],
    })
    expect(spec.table.columns.map((column) => [column.label, column.wrapHeader ?? false])).toEqual([
      ['Week starting', false],
      ['Eligible results (count)', true],
      ['Positive (count)', false],
      ['Positivity (%)', false],
      ['95% confidence interval (%)', true],
      ['Note', false],
    ])
  })
})

describe('weekly charts with no whole week to plot (S2.8b UI review)', () => {
  const partWeek = (period: string, partial: string) => ({
    period,
    tests: 60,
    positives: 6,
    rate: 0.1,
    lower: 0.05,
    upper: 0.2,
    partial,
  })

  it('positivity: no grid, a line saying why, and the part weeks still stated and listed', () => {
    const spec = positivityChart({
      testName: 'Dengue NS1 antigen',
      countLabel: 'Eligible results',
      bucket: 'week',
      points: [
        partWeek('2026-11-09', '2 of 7 days'),
        partWeek('2026-11-16', '3 of 7 days, so far'),
      ],
    })
    expect(spec.textOnly).toEqual([NEEDS_WHOLE_WEEK])
    expect((spec.option.xAxis as any).data).toEqual([])
    expect(spec.footnotes).toHaveLength(2)
    expect(spec.table.rows).toHaveLength(2)
  })

  it('turnaround: the same', () => {
    const spec = turnaroundChart({
      bucket: 'week',
      points: [
        {
          period: '2026-11-09',
          results: 40,
          medianMinutes: 300,
          p90Minutes: 540,
          partial: '2 of 7 days',
        },
        {
          period: '2026-11-16',
          results: 60,
          medianMinutes: 320,
          p90Minutes: 560,
          partial: '3 of 7 days, so far',
        },
      ],
    })
    expect(spec.textOnly).toEqual([NEEDS_WHOLE_WEEK])
    expect(spec.footnotes).toHaveLength(2)
    expect(spec.table.rows).toHaveLength(2)
  })

  it('keeps the grid when a whole week can be plotted, or when there is no data at all', () => {
    const spec = positivityChart({
      testName: 'Dengue NS1 antigen',
      bucket: 'week',
      points: [
        { ...partWeek('2026-11-02', ''), partial: undefined },
        partWeek('2026-11-16', '3 of 7 days, so far'),
      ],
    })
    expect(spec.textOnly).toBeUndefined()
    expect(
      positivityChart({ testName: 'Dengue NS1', bucket: 'week', points: [] }).textOnly,
    ).toBeUndefined()
    expect(turnaroundChart({ bucket: 'week', points: [] }).textOnly).toBeUndefined()
  })
})

describe('data tables leave out an empty Note column (S2.8b UI review)', () => {
  it('positivity and rate bars keep "Note" only when some row has one', () => {
    const full = { tests: 60, positives: 6, rate: 0.1, lower: 0.05, upper: 0.2 }
    const quiet = positivityChart({
      testName: 'Dengue NS1 antigen',
      bucket: 'week',
      points: [
        { period: '2026-11-02', ...full },
        { period: '2026-11-09', ...full },
      ],
    })
    expect(quiet.table.columns.map((column) => column.label)).not.toContain('Note')
    expect(quiet.table.rows.every((row) => row.length === quiet.table.columns.length)).toBe(true)
    const bars = rateBarChart({
      seriesName: 'Abnormal results',
      numeratorLabel: 'Abnormal',
      denominatorLabel: 'Results',
      categoryTitle: 'Test',
      ci: false,
      bars: [bar('Glucose', 40, 200)],
    })
    expect(bars.table.columns.map((column) => column.label)).not.toContain('Note')
    expect(bars.table.rows[0]).toHaveLength(bars.table.columns.length)
    // With a note to give, the column is there.
    expect(positivityByTest.table.columns.at(-1)?.label).toBe('Note')
  })
})

describe('turnaroundChart without its P90', () => {
  it('draws the median alone and leaves the P90 out of the tooltip and table', () => {
    const spec = turnaroundChart({
      bucket: 'week',
      p90: false,
      points: [{ period: '2026-11-02', results: 640, medianMinutes: 300, p90Minutes: null }],
    })
    expect((spec.option.series as any[]).map((series) => series.name)).toEqual([MEDIAN_NAME])
    expect(spec.table.columns.map((column) => column.label)).not.toContain(`${P90_NAME} (hours)`)
    expect(spec.table.rows[0]).toHaveLength(3)
    expect((spec.option.tooltip as any).formatter([{ dataIndex: 0 }])).not.toContain(P90_NAME)
  })
})

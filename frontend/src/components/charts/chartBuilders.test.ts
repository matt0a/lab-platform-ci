import { describe, expect, it } from 'vitest'

import {
  dailyVolume30,
  dailyVolume30Comparison,
  dailyVolumeCurrent,
  dailyVolumePrevious,
  glucoseLevel2,
  outcomeSeries,
  outcomeWeeks,
  positivityPoints,
  turnaroundPoints,
  volumeRange,
  volumeRange30,
  weeklyVolume,
} from '@/features/dev/chartExampleData'

import { asRead } from '@/test/text'

import { barChart, stackedBarChart } from './barChart'
import { chartTheme } from './chartTheme'
import { BAND_OPACITY, CHART_PALETTE, CHART_TOKENS, PREVIOUS_PERIOD_COLOUR } from './chartTokens'
import {
  chartNumber,
  MINUS,
  recordedNumber,
  storedDecimals,
  storedNumber,
  zScoreText,
  type ChartSpec,
} from './chartSpec'
import {
  classifyRules,
  DASH,
  leveyJenningsChart,
  LONG_DASH,
  LOT_CHANGE_NAME,
  READINGS_NAME,
  REJECT_NAME,
  LABEL_HALO,
  REOPENED_NAME,
  RULE_LABELS_ID,
  RULE_LABELS_NAME,
  leftOffNote,
  limitDecimals,
  STREAK_NAME,
  targetDecimals,
  targetSdDecimals,
  runTicks,
  violationStreaks,
  violationStretches,
  WARNING_NAME,
  type LeveyJenningsInput,
} from './leveyJenningsChart'
import { lineChart, markedData } from './lineChart'
import { BAND_NAME, positivityChart, type PositivityPoint } from './positivityChart'
import { MEDIAN_NAME, P90_NAME, turnaroundChart } from './turnaroundChart'
import { volumeChart } from './volumeChart'

/* eslint-disable @typescript-eslint/no-explicit-any -- tests read loosely typed ECharts options */
type AnySeries = Record<string, any>

const seriesOf = (spec: ChartSpec): AnySeries[] => spec.option.series as AnySeries[]
const named = (spec: ChartSpec, name: string) => seriesOf(spec).filter((s) => s.name === name)
const tooltip = (spec: ChartSpec, params: unknown): string =>
  (spec.option.tooltip as any).formatter(params)

/**
 * Run a Levey-Jennings spec's placement on a plain linear geometry, as the
 * EChart wrapper does with ECharts' own (rendered tests cover the real one):
 * runs spread over the plot's width, values over its height.
 */
function placeOn(spec: ChartSpec, size: { width?: number; height?: number } = {}) {
  const width = size.width ?? 900
  const height = size.height ?? 260
  const plot = { left: 60, top: 64, right: 60 + width, bottom: 64 + height }
  const xAxis = spec.option.xAxis as any
  const values = seriesOf(spec)
    .filter((s) => s.type === 'line' || s.type === 'scatter')
    .flatMap((s) => (Array.isArray(s.data) ? s.data : []))
    .map((d: any) => (Array.isArray(d) ? d[1] : d?.value?.[1]))
    .filter((v: unknown): v is number => typeof v === 'number')
  const [low, high] = [Math.min(...values), Math.max(...values)]
  const pad = (high - low) * 0.08
  return spec.place!({
    plot,
    toPixel: (x, y) => [
      plot.left + ((x - xAxis.min) / (xAxis.max - xAxis.min)) * width,
      plot.bottom - ((y - (low - pad)) / (high + pad - (low - pad))) * height,
    ],
  })
}

/* ------------------------------------------------------------------ */
/* Fixtures                                                            */
/* ------------------------------------------------------------------ */

const point = (period: string, tests: number, positives: number): PositivityPoint =>
  tests === 0
    ? { period, tests, positives: 0, rate: null, lower: null, upper: null }
    : { period, tests, positives, rate: positives / tests, lower: 0.05, upper: 0.5 }

const positivityFixture = positivityChart({
  testName: 'Dengue NS1',
  bucket: 'week',
  points: [
    point('2026-10-05', 40, 8),
    point('2026-10-12', 0, 0),
    point('2026-10-19', 22, 6),
    point('2026-10-26', 30, 9),
  ],
})

const ljFixture: LeveyJenningsInput = {
  analyte: 'Glucose',
  levelName: 'Level 2',
  unit: 'mmol/L',
  decimals: 1,
  lots: [
    { lot: 'LOT-A', mean: 15, sd: 0.4 },
    { lot: 'LOT-B', mean: 15.2, sd: 0.5 },
  ],
  readings: [
    { id: 'r1', measuredAt: '2026-11-01T11:30:00Z', value: 15.1, lot: 'LOT-A', rules: [] },
    { id: 'r2', measuredAt: '2026-11-02T11:30:00Z', value: 15.9, lot: 'LOT-A', rules: ['1-2s'] },
    {
      id: 'r3',
      measuredAt: '2026-11-03T11:30:00Z',
      value: 15.96,
      lot: 'LOT-A',
      rules: ['1-2s', '2-2s'],
    },
    { id: 'r4', measuredAt: '2026-11-04T11:30:00Z', value: 15.3, lot: 'LOT-B', rules: [] },
    { id: 'r5', measuredAt: '2026-11-05T11:30:00Z', value: 15.0, lot: 'LOT-B', rules: [] },
  ],
}
const lj = leveyJenningsChart(ljFixture)

/* ------------------------------------------------------------------ */
/* Builders                                                            */
/* ------------------------------------------------------------------ */

describe('lineChart', () => {
  const spec = lineChart({
    seriesName: 'Tests completed',
    quantity: 'Tests',
    unit: 'count',
    points: [
      { date: '2026-11-15', value: 120 },
      { date: '2026-11-16', value: null },
    ],
    previous: [
      { date: '2026-11-13', value: 110 },
      { date: '2026-11-14', value: 90 },
    ],
  })

  it('draws the current period solid in palette 1 and the previous period dashed in palette 6', () => {
    const [current, previous] = seriesOf(spec)
    expect(current).toMatchObject({ type: 'line', smooth: false, connectNulls: false })
    expect(current.lineStyle).toMatchObject({ color: CHART_PALETTE[0], type: 'solid' })
    expect(previous.lineStyle).toMatchObject({ color: PREVIOUS_PERIOD_COLOUR, type: 'dashed' })
    expect(previous.data).toEqual([
      { value: 110, symbol: 'none' },
      { value: 90, symbol: 'none' },
    ])
  })

  it('leaves a gap (null) for a missing value, never a zero', () => {
    // 15 Nov has no neighbour with a value, so it keeps a visible marker.
    expect(seriesOf(spec)[0].data).toEqual([{ value: 120, symbol: 'circle', symbolSize: 6 }, null])
  })

  it('has axis titles with units and a plain tooltip', () => {
    expect((spec.option.yAxis as any).name).toBe('Tests (count)')
    expect((spec.option.xAxis as any).name).toBe('Date')
    expect(tooltip(spec, [{ dataIndex: 0 }])).toBe(
      '<div style="font-weight:600">15\u00a0Nov\u00a02026</div><div>Tests completed: 120</div>' +
        '<div>Previous period, 13\u00a0Nov\u00a02026: 110</div>',
    )
  })

  it('shows line-only legend icons for lines drawn without markers', () => {
    const legend = (spec.option.legend as any).data
    // Two daily points: the current line has markers; the comparison never does.
    expect(legend).toEqual([
      { name: 'Tests completed' },
      { name: 'Previous period', itemStyle: { opacity: 0 } },
    ])
    const long = lineChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      points: Array.from({ length: 40 }, (_, i) => ({ date: '2026-10-01', value: i })),
    })
    // Dense daily lines draw no markers (except hollow incomplete ones).
    expect(seriesOf(long)[0].data[5]).toEqual({ value: 5, symbol: 'none' })
    // One series: no legend, the title says what it is (S2.8a UI review).
    expect((long.option.legend as any).show).toBe(false)
  })

  it('gives the same data as a table', () => {
    expect(spec.table.columns.map((c) => c.label)).toEqual([
      'Date',
      'Tests completed (count)',
      'Previous period: date',
      'Previous period (count)',
    ])
    expect(spec.table.rows[1]).toEqual([
      '16\u00a0Nov\u00a02026',
      '–',
      '14\u00a0Nov\u00a02026',
      '90',
    ])
  })
})

describe('barChart and stackedBarChart', () => {
  it('draws counts by week as square-ended bars in palette 1', () => {
    const spec = barChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      bucket: 'week',
      bars: [{ category: '2026-11-09', value: 712 }],
    })
    const [bars] = seriesOf(spec)
    expect(bars).toMatchObject({ type: 'bar', data: [712] })
    expect(bars.itemStyle).toMatchObject({ color: CHART_PALETTE[0], borderRadius: 0 })
    expect((spec.option.xAxis as any).name).toBe('Week starting')
    expect(tooltip(spec, [{ dataIndex: 0 }])).toContain('Week starting 9\u00a0Nov\u00a02026')
    // One series: the title says what it is; no legend (S2.8a UI review).
    expect((spec.option.legend as any).show).toBe(false)
  })

  it('stacks the parts of a whole with a total in the tooltip and table', () => {
    const spec = stackedBarChart({
      quantity: 'Results',
      unit: 'count',
      bucket: 'week',
      categories: ['2026-11-09'],
      series: [
        { name: 'Negative', values: [80] },
        { name: 'Positive', values: [30] },
      ],
    })
    const bars = seriesOf(spec)
    expect(bars.every((s) => s.type === 'bar' && s.stack === 'total')).toBe(true)
    expect(bars.map((s) => s.itemStyle.color)).toEqual([CHART_PALETTE[0], CHART_PALETTE[1]])
    expect(tooltip(spec, [{ dataIndex: 0 }])).toContain('<div>Total: 110</div>')
    expect((spec.option.legend as any).data.map((d: any) => d.icon)).toEqual(['rect', 'rect'])
    expect(spec.table.rows[0]).toEqual(['9\u00a0Nov\u00a02026', '80', '30', '110'])
  })

  it('refuses more parts than the palette has colours', () => {
    expect(() =>
      stackedBarChart({
        quantity: 'Results',
        unit: 'count',
        bucket: 'week',
        categories: ['2026-11-09'],
        series: Array.from({ length: 7 }, (_, i) => ({ name: `Part ${i}`, values: [1] })),
      }),
    ).toThrow(RangeError)
  })
})

describe('positivityChart', () => {
  const [base, band, rate] = seriesOf(positivityFixture)

  it('draws a gap, never a zero, where n = 0 (rate and band)', () => {
    expect(rate.data[1]).toBeNull()
    expect(base.data[1]).toBeNull()
    expect(band.data[1]).toBeNull()
    expect(rate.connectNulls).toBe(false)
  })

  it('uses hollow markers where n < 30 and filled ones from 30', () => {
    expect(rate.data[0].symbol).toBe('circle')
    expect(rate.data[2].symbol).toBe('emptyCircle')
    expect(rate.data[3].symbol).toBe('circle')
  })

  it('draws the 95% interval as a stacked band in the series colour at 15% opacity, no border', () => {
    expect(base.stack).toBe('ci')
    expect(band.stack).toBe('ci')
    expect(base.data[0]).toBeCloseTo(5)
    expect(band.data[0]).toBeCloseTo(45)
    expect(band.areaStyle).toEqual({ color: CHART_PALETTE[0], opacity: BAND_OPACITY })
    expect(band.lineStyle.opacity).toBe(0)
    expect(base.lineStyle.opacity).toBe(0)
    expect(base.areaStyle).toBeUndefined()
    // The base of the band is not a legend entry.
    const legend = (positivityFixture.option.legend as any).data.map((d: any) => d.name)
    expect(legend).toEqual(['Dengue NS1 positivity', BAND_NAME])
  })

  it('explains hollow markers and gaps in notes, the tooltip and the table', () => {
    expect(positivityFixture.notes).toEqual([
      'Hollow marker: read with care, fewer than 30 tests that week.',
      'Gaps show weeks with no tests.',
      // Week 1 sits between the range start and a week with no tests.
      'Vertical bars show the 95% confidence interval for weeks with no neighbouring data.',
    ])
    expect(tooltip(positivityFixture, [{ dataIndex: 1 }])).toContain('<div>No tests</div>')
    expect(tooltip(positivityFixture, [{ dataIndex: 2 }])).toContain('Tests: 22 (low confidence)')
    expect(tooltip(positivityFixture, [{ dataIndex: 0 }])).toContain('Dengue NS1 positivity: 20.0%')
    expect(positivityFixture.table.rows[1]).toEqual([
      '12\u00a0Oct\u00a02026',
      '0',
      '–',
      '–',
      '–',
      'No tests',
    ])
    expect(positivityFixture.table.rows[2].at(-1)).toBe('Low confidence')
  })

  it('has no notes when every week has 30 or more tests', () => {
    const spec = positivityChart({
      testName: 'Dengue NS1',
      bucket: 'week',
      points: [point('2026-10-05', 40, 8), point('2026-10-12', 45, 9)],
    })
    expect(spec.notes).toEqual([])
    expect((spec.option.series as any)[2].markLine.data).toEqual([])
  })
})

describe('turnaroundChart', () => {
  const spec = turnaroundChart({
    bucket: 'week',
    points: [
      { period: '2026-11-02', results: 640, medianMinutes: 300, p90Minutes: 690 },
      { period: '2026-11-09', results: 0, medianMinutes: null, p90Minutes: null },
    ],
  })

  it('draws the median and P90 in hours, told apart by colour and marker shape', () => {
    const [median] = named(spec, MEDIAN_NAME)
    const [p90] = named(spec, P90_NAME)
    expect(median.data).toEqual([5, null])
    expect(p90.data).toEqual([11.5, null])
    expect(median.symbol).not.toBe(p90.symbol)
    expect(median.lineStyle.color).toBe(CHART_PALETTE[0])
    expect(p90.lineStyle.color).toBe(CHART_PALETTE[1])
    expect((spec.option.yAxis as any).name).toBe('Turnaround (hours)')
    expect(tooltip(spec, [{ dataIndex: 0 }])).toContain('Median: 5.0 hours')
    expect(spec.notes).toEqual(['Gaps show weeks with no results released.'])
  })
})

describe('leveyJenningsChart', () => {
  it('draws the readings with a thin line, broken at the lot change', () => {
    const readings = named(lj, READINGS_NAME)
    expect(readings).toHaveLength(2)
    expect(readings[0].lineStyle.width).toBe(1)
    // [run number, value]: the x-axis is the run number, labelled with its date.
    expect(readings[0].data).toEqual([
      [0, 15.1],
      [1, 15.9],
      [2, 15.96],
    ])
    expect(readings[1].data).toEqual([
      [3, 15.3],
      [4, 15.0],
    ])
    expect(lj.option.xAxis).toMatchObject({
      type: 'value',
      min: -0.5,
      max: 4.5,
      axisLabel: { customValues: [0, 1, 2, 3, 4] },
    })
    const ticks = (lj.option.xAxis as any).axisLabel.formatter
    expect(ticks(0)).toBe('1\u00a0Nov')
    expect(ticks(4)).toBe('5\u00a0Nov')
    expect(ticks(0.5)).toBe('')
    expect(ticks(-0.5)).toBe('')
  })

  it('styles the mean solid in --text and ±1/2/3 SD dashed in --border-strong, --warning, --error', () => {
    const style = (name: string) => named(lj, name).map((s) => s.lineStyle)
    expect(style('Mean')).toContainEqual({ color: CHART_TOKENS.text, type: 'solid', width: 1 })
    expect(style('±1 SD')[0]).toMatchObject({ color: CHART_TOKENS.borderStrong, type: DASH })
    expect(style('±2 SD')[0]).toMatchObject({ color: CHART_TOKENS.warning, type: DASH })
    // ±3 SD differs from ±2 SD by dash pattern as well as colour.
    expect(style('±3 SD')[0]).toMatchObject({ color: CHART_TOKENS.error, type: LONG_DASH })
    expect(LONG_DASH[0]).toBeGreaterThan(DASH[0])
    // Two lots, each with +k and -k.
    expect(named(lj, '±2 SD')).toHaveLength(4)
    expect(named(lj, 'Mean')).toHaveLength(2)
  })

  it('draws each lot at its own targets, half a run beyond its first and last reading', () => {
    const plusTwo = named(lj, '±2 SD').map((s) =>
      s.data.map((d: any) => (Array.isArray(d) ? d : d.value)),
    )
    // Lot A: runs 0-2, so -0.5 to 2.5; lot B: runs 3-4, so 2.5 to 4.5.
    expect(plusTwo[0]).toEqual([
      [-0.5, 15.8],
      [2.5, 15.8],
    ])
    expect(plusTwo[2]).toEqual([
      [2.5, 16.2],
      [4.5, 16.2],
    ])
  })

  it('labels every limit line on the right with its value, for the current lot', () => {
    const labels = seriesOf(lj)
      .flatMap((s) => (Array.isArray(s.data) ? s.data : []))
      .filter((d: any) => d && typeof d === 'object' && typeof d.label?.formatter === 'string')
      .map((d: any) => d.label.formatter)
    expect(labels.sort()).toEqual(
      [
        '+1 SD 15.7',
        '+2 SD 16.2',
        '+3 SD 16.7',
        '\u22121 SD 14.7',
        '\u22122 SD 14.2',
        '\u22123 SD 13.7',
        'Mean 15.2',
      ]
        .slice()
        .sort(),
    )
  })

  it('writes a lot’s targets with the decimals they need and never rounds a stored target (S3.6)', () => {
    // Creatinine (2 decimals): mean 0.90, SD 0.030, as the QC entry hint now writes the SD too.
    expect(targetDecimals(0.9, 0.03, 2)).toEqual({ mean: 2, sd: 3 })
    expect(targetSdDecimals(0.03, 2)).toBe(3)
    // Glucose (1 decimal): 5.00 and 0.15; 15.0 and 0.40.
    expect(targetDecimals(5, 0.15, 1)).toEqual({ mean: 2, sd: 2 })
    expect(targetDecimals(15, 0.4, 1)).toEqual({ mean: 1, sd: 2 })
    // Set with more decimals than the rule gives: shown with all of them.
    expect(targetDecimals(0.9125, 0.03, 2)).toEqual({ mean: 4, sd: 3 })
    expect(targetSdDecimals(0.1234, 1)).toBe(4)
    // Past four decimals, and a very small SD that JavaScript writes in exponent form (S3.6 review).
    expect(targetDecimals(0.91256, 0.03, 2)).toEqual({ mean: 5, sd: 3 })
    expect(targetSdDecimals(0.00001, 2)).toBe(5)
    expect(targetSdDecimals(1.5e-7, 2)).toBe(8)
  })

  it('writes a stored number with every decimal it has, padded, from its decimal string (S3.6 review)', () => {
    expect(storedDecimals(0.9)).toBe(1)
    expect(storedDecimals(0.91256)).toBe(5)
    expect(storedDecimals(1e-7)).toBe(7)
    expect(storedDecimals(1.5e-7)).toBe(8)
    expect(storedDecimals(-2.5e-9)).toBe(10)
    expect(storedDecimals(1e21)).toBe(0)
    expect(storedNumber(0.9, 2)).toBe('0.90')
    expect(storedNumber(0.91256, 2)).toBe('0.91256')
    expect(storedNumber(0.00001, 3)).toBe('0.00001')
    expect(storedNumber(1e-7, 2)).toBe('0.0000001')
    expect(storedNumber(1.5e-7, 2)).toBe('0.00000015')
    expect(storedNumber(0.1 + 0.2, 1)).toBe('0.30000000000000004')
    expect(storedNumber(1284.5, 2)).toBe('1,284.50')
    expect(storedNumber(1e21, 0)).toBe('1,000,000,000,000,000,000,000')
    expect(storedNumber(-0.000025, 2)).toBe(MINUS + '0.000025')
    expect(storedNumber(-0, 1)).toBe('0.0')
    expect(storedNumber(5, 0)).toBe('5')
    // Where nothing is past the padding, the same text as the chart's own numbers.
    for (const [value, places] of [
      [5, 2],
      [15.4, 1],
      [-3.25, 3],
      [12345.678, 3],
    ] as const) {
      expect(storedNumber(value, places)).toBe(chartNumber(value, places))
    }
  })

  it('writes the Targets note with every decimal a lot target was set with (S3.6 review)', () => {
    const targets = (mean: number, sd: number) =>
      asRead(
        leveyJenningsChart({
          analyte: 'Creatinine',
          levelName: 'Level 1',
          unit: 'mg/dL',
          decimals: 2,
          lots: [{ lot: 'CRE-L1-2612', mean, sd }],
          readings: [],
        }).notes.find((note) => note.startsWith('Targets: ')) ?? '',
      )
    expect(targets(0.91256, 0.03125)).toBe(
      'Targets: lot CRE-L1-2612 mean 0.91256 mg/dL, SD 0.03125 mg/dL.',
    )
    expect(targets(0.9, 0.00001)).toBe(
      'Targets: lot CRE-L1-2612 mean 0.900 mg/dL, SD 0.00001 mg/dL.',
    )
    expect(targets(0.9, 1.5e-7)).toBe(
      'Targets: lot CRE-L1-2612 mean 0.900 mg/dL, SD 0.00000015 mg/dL.',
    )
  })

  it('gives a small SD the decimals it needs on the limit labels: 2.62 and 2.38, not 2.6 and 2.4 (S2.15b UI review)', () => {
    expect(limitDecimals(0.4, 1)).toBe(1)
    expect(limitDecimals(0.12, 1)).toBe(2)
    expect(limitDecimals(0.25, 0)).toBe(2)
    expect(limitDecimals(3, 0)).toBe(0)
    expect(limitDecimals(0.1234, 1)).toBe(3)
    const wbc = leveyJenningsChart({
      ...ljFixture,
      analyte: 'White blood cell count',
      levelName: 'Level 3',
      unit: '×10⁹/L',
      lots: [{ lot: 'WBC-L3', mean: 2.5, sd: 0.12 }],
      readings: [
        { id: 'w1', measuredAt: '2026-11-01T11:30:00Z', value: 2.5, lot: 'WBC-L3', rules: [] },
        { id: 'w2', measuredAt: '2026-11-02T11:30:00Z', value: 2.6, lot: 'WBC-L3', rules: [] },
      ],
    })
    const labels = seriesOf(wbc)
      .flatMap((s) => (Array.isArray(s.data) ? s.data : []))
      .filter((d: any) => d && typeof d === 'object' && typeof d.label?.formatter === 'string')
      .map((d: any) => d.label.formatter)
    expect(labels.sort()).toEqual(
      [
        '+1 SD 2.62',
        '+2 SD 2.74',
        '+3 SD 2.86',
        '\u22121 SD 2.38',
        '\u22122 SD 2.26',
        '\u22123 SD 2.14',
        'Mean 2.50',
      ].sort(),
    )
    // The targets line reads the same: "mean 2.50", not "mean 2.5".
    expect(wbc.notes[0]).toBe('Targets: lot WBC-L3 mean 2.50 ×10⁹/L, SD 0.12 ×10⁹/L.')
  })

  it('draws a reading with a warning and a reject rule as reject, with both labels', () => {
    const [reject] = named(lj, REJECT_NAME)
    const [warning] = named(lj, WARNING_NAME)
    expect(reject.data.map((d: any) => d.value[0])).toEqual([2])
    expect(reject.data[0].name).toBe('2-2s, 1-2s')
    expect(warning.data.map((d: any) => d.value[0])).toEqual([1])
    expect(warning.data[0].name).toBe('1-2s')
    expect(reject.itemStyle).toEqual({ color: CHART_TOKENS.error, opacity: 1 })
    expect(warning.itemStyle).toEqual({ color: CHART_TOKENS.warning, opacity: 1 })
    expect(reject.symbolSize).toBeGreaterThan(named(lj, READINGS_NAME)[0].symbolSize)
    // Markers carry no text: the rule labels are a series of their own, placed on the laid-out chart.
    expect(reject.label).toEqual({ show: false })
    expect(warning.label).toEqual({ show: false })
    const [labels] = named(lj, RULE_LABELS_NAME)
    expect(labels.id).toBe(RULE_LABELS_ID)
    expect(labels.label).toMatchObject({
      formatter: '{b}',
      fontWeight: 600,
      opacity: 1,
      ...LABEL_HALO,
    })
    // Reject labels first, each in its marker's colour; hidden until placed. A rejected
    // reading shows only its reject rule on the chart (round 4, D57); the tooltip and
    // tables keep "2-2s, 1-2s".
    expect(labels.data.map((d: any) => [d.value[0], d.name, d.label])).toEqual([
      [2, '2-2s', { show: false }],
      [1, '1-2s', { show: false }],
    ])
    const placed = placeOn(lj)
    expect(placed.notes).toEqual([])
    const [series] = placed.option.series as any[]
    expect(series).toMatchObject({ id: RULE_LABELS_ID, type: 'scatter' })
    expect(series.data.map((d: any) => [d.name, d.label.show, d.label.color])).toEqual([
      ['2-2s', true, CHART_TOKENS.error],
      ['1-2s', true, CHART_TOKENS.warning],
    ])
    for (const d of series.data) {
      expect(d.label.position).toBe('inside')
      expect(d.label.offset).toHaveLength(2)
    }
  })

  it('never leaves the reject label off; leaves the warning off, and says how many', () => {
    // On a tiny plot nothing fits: the reject label is still drawn, the warning is left off.
    const cramped = placeOn(lj, { width: 30, height: 30 })
    const [series] = cramped.option.series as any[]
    expect(series.data.map((d: any) => [d.name, d.label.show])).toEqual([
      ['2-2s', true],
      ['1-2s', false],
    ])
    expect(cramped.notes).toEqual([leftOffNote(1)])
    expect(cramped.attributes).toEqual({
      'labels-left-off': '1',
      'reject-labels-left-off': '0',
      'reject-labels': '1',
    })
    expect(leftOffNote(1)).toBe(
      '1 rule label is left off where it would overlap; every rule break is in the Readings table.',
    )
    expect(leftOffNote(3)).toBe(
      '3 rule labels are left off where they would overlap; every rule break is in the Readings table.',
    )
  })

  it('never leaves a reopened warning off: its run was rejected by the other level (Codex round 5)', () => {
    // r2 broke only the 1-2s on this level, and its run is reopened (the reject came from the
    // other level); r5 is an ordinary 1-2s (r4 between them, so no stretch). On a tiny plot ordinary warnings are left off.
    const reopenedWarning = leveyJenningsChart({
      ...ljFixture,
      readings: ljFixture.readings.map((reading) =>
        reading.id === 'r2'
          ? { ...reading, reopened: true }
          : reading.id === 'r5'
            ? { ...reading, value: 16.3, rules: ['1-2s'] }
            : reading,
      ),
    })
    const cramped = placeOn(reopenedWarning, { width: 30, height: 30 })
    const [series] = cramped.option.series as any[]
    const shown = Object.fromEntries(series.data.map((d: any) => [d.name, d.label.show]))
    expect(shown).toEqual({ '2-2s': true, '1-2s (reopened)': true, '1-2s': false })
    // Counted with the labels that must be drawn, and never as left off.
    expect(cramped.attributes).toEqual({
      'labels-left-off': '1',
      'reject-labels-left-off': '0',
      'reject-labels': '2',
    })
    // In the warning colour, as its marker.
    expect(series.data.find((d: any) => d.name === '1-2s (reopened)').label.color).toBe(
      CHART_TOKENS.warning,
    )
  })

  it('never rounds a reading to a cached lot precision lower than its own (Codex round 5)', () => {
    // The whole-lot read (cached, older) says 0 decimals; the reading on screen has 2.
    const spec = leveyJenningsChart({
      ...ljFixture,
      decimals: 0,
      lotDecimals: new Map([
        ['LOT-A', 0],
        ['LOT-B', 0],
      ]),
      readings: ljFixture.readings.map((reading) =>
        reading.id === 'r5' ? { ...reading, value: 15.01 } : reading,
      ),
    })
    const rows = spec.table.rows.map((row) => row.join(' | '))
    expect(rows.at(-1)).toContain('15.01')
    // And a whole-lot precision above the shown one still pads (3 decimals here).
    const padded = leveyJenningsChart({ ...ljFixture, lotDecimals: new Map([['LOT-B', 3]]) })
    expect(padded.table.rows.at(-1)!.join(' | ')).toContain('15.000')
  })

  it('draws a 1 px leader line in the rule colour to a label placed more than 8 px away', () => {
    const cramped = placeOn(lj, { width: 30, height: 30 })
    const [series] = cramped.option.series as any[]
    for (const [from, to] of series.markLine.data as any[]) {
      expect(from.lineStyle).toEqual({ color: CHART_TOKENS.error, width: 1, type: 'solid' })
      expect(typeof from.x).toBe('number')
      expect(typeof to.y).toBe('number')
    }
    expect(series.markLine).toMatchObject({ silent: true, symbol: 'none', label: { show: false } })
  })

  it('marks the lot boundary with a labelled vertical line', () => {
    const [lotChange] = named(lj, LOT_CHANGE_NAME)
    expect(lotChange.markLine.data).toEqual([
      // The first lot is named at its start, with no line.
      {
        xAxis: -0.5,
        lineStyle: { opacity: 0 },
        label: { formatter: 'Lot LOT-A', align: 'left', offset: [6, 18], opacity: 1 },
      },
      // Between the last run on lot A (2) and the first on lot B (3).
      { xAxis: 2.5, label: { formatter: 'Lot LOT-B' } },
    ])
  })

  it('labels only the current lot’s lines, outside the plot; earlier lots step with no label inside it', () => {
    // Labels inside the plot collided with rule labels and the readings line on long
    // ranges (S2.9a UI review, round 2); the Targets note gives every lot's values.
    for (const spec of [lj, leveyJenningsChart(glucoseLevel2)]) {
      const limitSeries = seriesOf(spec).filter((s) =>
        ['Mean', '±1 SD', '±2 SD', '±3 SD'].includes(s.name),
      )
      const labelled = limitSeries.filter((s) => s.data.some((d: any) => d && d.label))
      // Mean + six SD lines of the last lot only.
      expect(labelled).toHaveLength(7)
      for (const s of labelled) expect(s.data.at(-1).label.position).toBe('right')
      expect(limitSeries.length).toBe(14)
    }
    expect(lj.notes[0]).toMatch(
      /^Targets: lot LOT-A mean 15\.0 mmol\/L, SD 0\.40 mmol\/L; lot LOT-B/,
    )
  })

  it('shows readings as recorded, so two that differ never look the same (UI review, round 2)', () => {
    // Creatinine (0 display decimals) level 1, mean 80, SD 3: 73.99 is past −2 SD, 74.01 is not.
    const creatinine = leveyJenningsChart({
      analyte: 'Creatinine',
      levelName: 'Level 1',
      unit: 'µmol/L',
      decimals: 0,
      lots: [{ lot: 'CRE-L1', mean: 80, sd: 3 }],
      readings: [
        {
          id: 'a',
          measuredAt: '2026-09-15T11:30:00Z',
          value: 73.99,
          lot: 'CRE-L1',
          rules: ['1-2s'],
        },
        { id: 'b', measuredAt: '2026-09-16T11:30:00Z', value: 74.01, lot: 'CRE-L1', rules: [] },
        { id: 'c', measuredAt: '2026-09-17T11:30:00Z', value: 80, lot: 'CRE-L1', rules: [] },
      ],
    })
    expect(creatinine.table.rows.map((row) => [row[2], row[3], row[5]])).toEqual([
      ['73.99', '−2.003', 'Warning'],
      ['74.01', '−1.997', 'Pass'],
      ['80.00', '0.00', 'Pass'],
    ])
    expect(tooltip(creatinine, { dataIndex: 0, value: [0, 73.99] })).toContain(
      'Creatinine level 1: 73.99 µmol/L (z −2.003)',
    )
  })

  it('has a legend that explains readings, limits, markers and lot changes', () => {
    const legend = (lj.option.legend as any).data.map((d: any) => d.name)
    expect(legend).toEqual([
      READINGS_NAME,
      'Mean',
      '±1 SD',
      '±2 SD',
      '±3 SD',
      REJECT_NAME,
      WARNING_NAME,
      LOT_CHANGE_NAME,
    ])
  })

  it('has a value axis with the unit, a run-date axis, a tooltip and a table', () => {
    expect((lj.option.yAxis as any).name).toBe('Glucose (mmol/L)')
    expect((lj.option.xAxis as any).name).toBe('Run (in date order)')
    expect(tooltip(lj, { dataIndex: 2, value: [2, 15.96] })).toBe(
      '<div style="font-weight:600">3\u00a0Nov\u00a02026, 07:30</div>' +
        '<div>Glucose level 2: 15.96 mmol/L (z +2.40)</div><div>Lot LOT-A</div>' +
        '<div>Rules: 2-2s, 1-2s</div>',
    )
    expect(lj.table.rows[2]).toEqual([
      '3\u00a0Nov\u00a02026, 07:30',
      'LOT-A',
      '15.96',
      '+2.40',
      '2-2s, 1-2s',
      'Reject',
    ])
    expect(lj.notes[0]).toBe(
      'Targets: lot LOT-A mean 15.0 mmol/L, SD 0.40 mmol/L; lot LOT-B mean 15.2 mmol/L, SD 0.50 mmol/L.',
    )
  })

  it('writes negative z-scores with the real minus sign (display only)', () => {
    // r5: 15.0 on LOT-B (mean 15.2, SD 0.5) is z = -0.40.
    expect(lj.table.rows[4][3]).toBe('\u22120.40')
    expect(tooltip(lj, { dataIndex: 4 })).toContain('(z \u22120.40)')
    // The data ECharts plots stays numeric.
    expect(named(lj, READINGS_NAME)[1].data[1]).toEqual([4, 15.0])
  })

  it('shows the z-score it is given (the API’s, at full precision) rather than recomputing it', () => {
    // 15.01 on mean 15, SD 0.4: the API's z is 0.025; recomputed in floating point it is
    // 0.0249999…, which would show as +0.02 (Codex S2.9a, 1).
    const spec = leveyJenningsChart({
      ...ljFixture,
      lots: [{ lot: 'LOT-A', mean: 15, sd: 0.4 }],
      readings: [
        {
          id: 'z1',
          measuredAt: '2026-11-01T11:30:00Z',
          value: 15.01,
          lot: 'LOT-A',
          rules: [],
          z: 0.025,
        },
      ],
    })
    expect(spec.table.rows[0][3]).toBe('+0.03')
    expect(tooltip(spec, { dataIndex: 0, value: [0, 15.01] })).toContain('(z +0.03)')
    // Without a given z (the S2.7 showcase), it is computed from the lot's targets.
    expect(lj.table.rows[2][3]).toBe('+2.40')
  })

  it('refuses a reading without lot targets or a lot with no SD', () => {
    expect(() =>
      leveyJenningsChart({ ...ljFixture, lots: [{ lot: 'LOT-A', mean: 15, sd: 0.4 }] }),
    ).toThrow(RangeError)
    expect(() =>
      leveyJenningsChart({
        ...ljFixture,
        lots: [
          { lot: 'LOT-A', mean: 15, sd: 0 },
          { lot: 'LOT-B', mean: 15, sd: 0.4 },
        ],
      }),
    ).toThrow(RangeError)
  })
})

describe('leveyJenningsChart: run verdicts, reopened reviews and rule streaks (S2.9a)', () => {
  /** Glucose level 2 on one lot: a reject streak, a reopened run without a rule of its own. */
  const reading = (
    index: number,
    value: number,
    rules: string[] = [],
    extra: Partial<LeveyJenningsInput['readings'][number]> = {},
  ) => ({
    id: `s${index}`,
    measuredAt: `2026-11-${String(index + 1).padStart(2, '0')}T11:30:00Z`,
    value,
    lot: 'LOT-A',
    rules,
    ...extra,
  })
  const input: LeveyJenningsInput = {
    analyte: 'Glucose',
    levelName: 'Level 2',
    unit: 'mmol/L',
    decimals: 1,
    lots: [{ lot: 'LOT-A', mean: 15, sd: 0.4 }],
    readings: [
      reading(0, 15.5),
      reading(1, 15.6),
      reading(2, 15.5),
      reading(3, 15.6, ['4-1s'], { runStatus: 'REJECTED', reviewState: 'OPEN' }),
      reading(4, 15.7, ['4-1s'], { runStatus: 'REJECTED', reviewState: 'OPEN' }),
      reading(5, 15.5, ['10x', '4-1s'], { runStatus: 'REJECTED', reviewState: 'OPEN' }),
      reading(6, 14.9, [], {
        runStatus: 'REJECTED',
        reviewState: 'OPEN',
        reopened: true,
      }),
      reading(7, 16.4, ['1-3s', '1-2s'], {
        runStatus: 'REJECTED',
        reviewState: 'OPEN',
        reopened: true,
      }),
      reading(8, 15.1, [], { runStatus: 'ACCEPTED', reviewState: 'NONE' }),
    ],
  }
  const spec = leveyJenningsChart(input)

  it('labels a stretch of three or more flagged runs once, horizontally, with its rules and dates (S2.9a UI review)', () => {
    expect(violationStreaks([false, true, true, true, false, true, true])).toEqual([
      false,
      true,
      true,
      true,
      false,
      false,
      false,
    ])
    expect(violationStretches([true, true, true, false, true, true, true, true])).toEqual([
      { first: 0, last: 2 },
      { first: 4, last: 7 },
    ])
    const [reject] = named(spec, REJECT_NAME)
    // Runs 3, 4 and 5 (4-6 Nov) form a stretch: every marker stays, none carries a label of its own.
    const stretch = reject.data.filter((d: any) => [3, 4, 5].includes(d.value[0]))
    expect(stretch).toHaveLength(3)
    // Markers carry no text, and no rule label is asked for inside the stretch.
    for (const d of stretch) expect(d.label).toBeUndefined()
    expect(
      named(spec, RULE_LABELS_NAME)[0].data.filter((d: any) => [3, 4, 5].includes(d.value[0])),
    ).toEqual([])
    // The stretch is shaded and labelled once, horizontally, at the top of the plot.
    const [area] = named(spec, STREAK_NAME)
    expect(JSON.parse(asRead(JSON.stringify(area.markArea.data)))).toEqual([
      [
        {
          xAxis: 2.5,
          name: '4-1s, 10x: 4 Nov – 6 Nov',
          // A stretch above the mean is labelled at the bottom of the plot, away from its readings.
          label: { position: 'insideBottom', distance: 8 },
        },
        { xAxis: 5.5 },
      ],
    ])
    expect(area.markArea.label).toMatchObject({
      show: true,
      color: CHART_TOKENS.error,
      ...LABEL_HALO,
    })
    expect(area.markArea.label.rotate).toBeUndefined()
    expect(area.markArea.itemStyle).toEqual({ color: CHART_TOKENS.error, opacity: 0.08 })
    // Not a legend entry: its label says what it is.
    expect((spec.option.legend as any).data.map((d: any) => d.name)).not.toContain(STREAK_NAME)
    // A reading outside a stretch has a label of its own; the stretch's readings have none.
    const [labels] = named(spec, RULE_LABELS_NAME)
    expect(labels.data.map((d: any) => d.value[0])).toEqual([7, 6])
  })

  it('describes the chart in a short summary: period, targets, stretches and other rule breaks', () => {
    expect(asRead(spec.summary!)).toBe(
      'Glucose level 2: 9 control readings, 1 Nov 2026 to 9 Nov 2026. ' +
        'Targets: lot LOT-A mean 15.0 mmol/L, SD 0.40 mmol/L. ' +
        'Runs of rule breaks: 4-1s, 10x: 4 Nov – 6 Nov. ' +
        'Other rule breaks: 1-3s, 1-2s on 8 Nov 2026.',
    )
    expect(asRead(leveyJenningsChart({ ...input, readings: [reading(0, 15.1)] }).summary!)).toBe(
      'Glucose level 2: 1 control reading, 1 Nov 2026 to 1 Nov 2026. ' +
        'Targets: lot LOT-A mean 15.0 mmol/L, SD 0.40 mmol/L. No rules broken.',
    )
    expect(leveyJenningsChart({ ...input, readings: [] }).summary).toMatch(
      /^Glucose level 2: no control readings in this range\./,
    )
  })

  it('gives every rule label a white halo and places each clear of lines, markers and other labels', () => {
    const [labels] = named(spec, RULE_LABELS_NAME)
    expect(labels.label).toMatchObject(LABEL_HALO)
    expect(LABEL_HALO).toEqual({ textBorderColor: CHART_TOKENS.surface, textBorderWidth: 3 })
    expect(spec.notes.join(' ')).not.toMatch(/hidden|left off/)
    const placed = placeOn(spec)
    const [series] = placed.option.series as any[]
    expect(series.data.map((d: any) => d.label.show)).toEqual([true, true])
    expect(placed.notes).toEqual([])
  })

  it('rings every reading of a reopened run, and says so in its label, the legend, the tooltip and the table', () => {
    const [ring] = named(spec, REOPENED_NAME)
    expect(ring).toMatchObject({ type: 'scatter', symbol: 'circle' })
    expect(ring.itemStyle).toMatchObject({ borderColor: CHART_TOKENS.error, opacity: 1 })
    expect(ring.symbolSize).toBeGreaterThan(named(spec, REJECT_NAME)[0].symbolSize)
    expect(ring.data.map((d: any) => d.value[0])).toEqual([6, 7])
    // Run 6 broke no rule itself: its label says "Reopened". Run 7's rule label says so.
    expect(ring.label).toEqual({ show: false })
    const [labels] = named(spec, RULE_LABELS_NAME)
    expect(labels.data.map((d: any) => [d.value[0], d.name])).toEqual([
      [7, '1-3s (reopened)'],
      [6, 'Reopened'],
    ])
    const [reject] = named(spec, REJECT_NAME)
    expect(reject.data.find((d: any) => d.value[0] === 7).name).toBe('1-3s, 1-2s (reopened)')

    const legend = (spec.option.legend as any).data.map((d: any) => d.name)
    expect(legend).toContain(REOPENED_NAME)
    expect(tooltip(spec, { dataIndex: 6, value: [6, 14.9] })).toContain(
      '<div>Run rejected, review reopened</div>',
    )
    expect(spec.table.rows[6].at(-1)).toBe('Pass, review reopened')
    expect(spec.table.rows[7].at(-1)).toBe('Reject, review reopened')
  })

  it('states the run verdict and review in the tooltip when known', () => {
    expect(tooltip(spec, { dataIndex: 3, value: [3, 15.6] })).toContain(
      '<div>Run rejected, review open</div>',
    )
    expect(tooltip(spec, { dataIndex: 8, value: [8, 15.1] })).toContain('<div>Run accepted</div>')
    // Without a run verdict (the S2.7 showcase), no run line.
    expect(tooltip(lj, { dataIndex: 0, value: [0, 15.1] })).not.toContain('Run ')
  })

  it('has no reopened legend entry or series when no run was reopened', () => {
    expect(named(lj, REOPENED_NAME)).toEqual([])
    expect((lj.option.legend as any).data.map((d: any) => d.name)).not.toContain(REOPENED_NAME)
  })

  it('labels the seeded glucose level 2 shape once: "4-1s" then "10x" join in one stretch', () => {
    /** One reading a day from 1 Aug 2026. */
    const daily = (i: number, value: number, rules: string[]) => ({
      ...reading(i, value, rules),
      measuredAt: new Date(Date.UTC(2026, 7, 1, 11, 30) + i * 86_400_000).toISOString(),
    })
    // 90 days; the shift: 4-1s on days 63-68, 4-1s and 10x on days 69-75 (13 runs).
    const rules = (i: number) =>
      i >= 69 && i <= 75 ? ['4-1s', '10x'] : i >= 63 && i <= 68 ? ['4-1s'] : []
    const shift = leveyJenningsChart({
      ...input,
      readings: Array.from({ length: 90 }, (_, i) =>
        daily(i, rules(i).length ? 15.6 : 15.1, rules(i)),
      ),
    })
    expect(JSON.parse(asRead(JSON.stringify(named(shift, STREAK_NAME)[0].markArea.data)))).toEqual([
      [
        {
          xAxis: 62.5,
          name: '4-1s, 10x: 3 Oct – 15 Oct',
          label: { position: 'insideBottom', distance: 8 },
        },
        { xAxis: 75.5 },
      ],
    ])
    // A stretch below the mean is labelled at the top, below the first lot's name.
    const below = leveyJenningsChart({
      ...input,
      readings: [0, 1, 2].map((i) => reading(i, 14.4, ['4-1s'])),
    })
    expect(named(below, STREAK_NAME)[0].markArea.data[0][0].label).toEqual({
      position: 'insideTop',
      distance: 28,
    })
    // The whole shift is one stretch: no rule labels of its own.
    expect(named(shift, RULE_LABELS_NAME)[0].data).toEqual([])
  })
})

describe('runTicks', () => {
  it.each([
    [1, [0]],
    [5, [0, 1, 2, 3, 4]],
    [12, [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11]],
    [13, [0, 2, 4, 6, 8, 10, 12]],
    [50, [0, 5, 10, 15, 20, 25, 30, 35, 40, 45]],
  ])('labels %d runs at %j', (runs, ticks) => {
    expect(runTicks(runs)).toEqual(ticks)
    expect(runTicks(runs).length).toBeLessThanOrEqual(12)
  })
})

describe('zScoreText and recordedNumber (UI review, round 2)', () => {
  it.each([
    [0.025, '+0.03'],
    [-1.42, '−1.42'],
    [0.001, '0.00'],
    [-0.001, '0.00'],
    [2, '+2.00'],
    [-3, '−3.00'],
    [-2.003, '−2.003'],
    [1.9967, '+1.997'],
    [2.0004, '+2.0004'],
    [3.00049, '+3.0005'],
    [0.9996, '+0.9996'],
    [2.5, '+2.50'],
  ])('z %d reads %j', (z, text) => {
    expect(zScoreText(z)).toBe(text)
  })

  it.each([
    [73.99, 0, '73.99'],
    [74, 0, '74'],
    [5.1, 2, '5.10'],
    [15.96, 1, '15.96'],
    [-0.5, 1, '−0.5'],
    [12.123456, 1, '12.1235'],
  ])('%d with %d display decimals reads %j', (value, decimals, text) => {
    expect(recordedNumber(value, decimals)).toBe(text)
  })
})

describe('classifyRules', () => {
  it.each([
    [[], 'none', ''],
    [['1-2s'], 'warning', '1-2s'],
    [['1-2s', '1-3s'], 'reject', '1-3s, 1-2s'],
    [['10x', '4-1s', '1-2s'], 'reject', '4-1s, 10x, 1-2s'],
    [['R-4s'], 'reject', 'R-4s'],
    [['new-rule'], 'reject', 'new-rule'],
  ])('%j is %s, labelled %j', (rules, severity, label) => {
    expect(classifyRules(rules)).toEqual({ severity, label })
  })
})

/* ------------------------------------------------------------------ */
/* Theme and every builder: tokens only, no gradients, shadows or pies */
/* ------------------------------------------------------------------ */

const allowedColours = new Set<string>([...CHART_PALETTE, ...Object.values(CHART_TOKENS)])

interface Found {
  colours: string[]
  keys: string[]
  smooth: boolean[]
}

/** Every colour string, every key and every `smooth` flag anywhere in an option. */
function walk(value: unknown, found: Found): void {
  if (typeof value === 'string') {
    if (/^(#|rgb|hsl)/i.test(value.trim())) found.colours.push(value.toLowerCase())
    return
  }
  if (Array.isArray(value)) {
    value.forEach((item) => walk(item, found))
    return
  }
  if (value && typeof value === 'object') {
    for (const [k, v] of Object.entries(value)) {
      found.keys.push(k)
      if (k === 'smooth') found.smooth.push(Boolean(v))
      walk(v, found)
    }
  }
}

function inspect(value: unknown): Found {
  const found: Found = { colours: [], keys: [], smooth: [] }
  walk(value, found)
  return found
}

const seriesTypes = (option: unknown): string[] =>
  ((option as { series?: AnySeries[] }).series ?? []).map((s) => String(s.type))

const examples: Record<string, unknown> = {
  theme: chartTheme,
  line: lineChart({
    seriesName: 'Tests completed',
    quantity: 'Tests',
    unit: 'count',
    points: dailyVolumeCurrent,
    previous: dailyVolumePrevious,
  }).option,
  bar: barChart({
    seriesName: 'Tests completed',
    quantity: 'Tests',
    unit: 'count',
    bucket: 'week',
    bars: weeklyVolume,
  }).option,
  stackedBar: stackedBarChart({
    quantity: 'Results',
    unit: 'count',
    bucket: 'week',
    categories: outcomeWeeks.map((p) => p.period),
    series: outcomeSeries,
  }).option,
  positivity: positivityChart({ testName: 'Dengue NS1', bucket: 'week', points: positivityPoints })
    .option,
  turnaround: turnaroundChart({ bucket: 'week', points: turnaroundPoints }).option,
  leveyJennings: leveyJenningsChart(glucoseLevel2).option,
  volumeWeekly: volumeChart({
    seriesName: 'Tests completed',
    quantity: 'Tests',
    unit: 'count',
    from: volumeRange.from,
    to: volumeRange.to,
    daily: dailyVolumeCurrent,
    comparisonDaily: dailyVolumePrevious,
  }).option,
  volumeDaily: volumeChart({
    seriesName: 'Tests completed',
    quantity: 'Tests',
    unit: 'count',
    from: volumeRange30.from,
    to: volumeRange30.to,
    daily: dailyVolume30,
    comparisonDaily: dailyVolume30Comparison,
  }).option,
}

describe.each(Object.entries(examples))('%s', (_name, option) => {
  const found = inspect(option)

  it('uses only palette and token colours', () => {
    expect(found.colours.length).toBeGreaterThan(0)
    for (const colour of found.colours) expect(allowedColours).toContain(colour)
  })

  it('has no gradient, shadow or 3D settings', () => {
    expect(found.keys.filter((k) => /shadow|gradient|colorStops|3d/i.test(k))).toEqual([])
    expect(JSON.stringify(option)).not.toMatch(/"type":"(linear|radial)"/)
  })

  it('has a legend that explains but never hides series', () => {
    const legend = (option as { legend?: { selectedMode?: unknown } }).legend
    expect(legend?.selectedMode).toBe(false)
  })

  it('has no pie or donut series and no smoothed lines', () => {
    expect(found.smooth).not.toContain(true)
    if (option === chartTheme) return
    const types = seriesTypes(option)
    expect(types.length).toBeGreaterThan(0)
    for (const type of types) expect(['line', 'bar', 'scatter']).toContain(type)
  })
})

it('the theme removes the tooltip shadow and transition ECharts adds by default', () => {
  expect(chartTheme.tooltip.extraCssText).toContain('box-shadow: none')
  expect(chartTheme.tooltip.transitionDuration).toBe(0)
  expect(chartTheme.bar.itemStyle.borderRadius).toBe(0)
  expect(chartTheme.line.smooth).toBe(false)
})

describe('markedData: no value may draw nothing', () => {
  const v = (value: number | null, incomplete?: string) => ({
    date: '2026-11-16',
    value,
    incomplete,
  })

  it('marks isolated and incomplete points even when the series hides markers', () => {
    expect(markedData([v(1), v(2), v(null), v(4), v(null), v(6, '6 of 7 days')], false)).toEqual([
      { value: 1, symbol: 'none' },
      { value: 2, symbol: 'none' },
      null,
      { value: 4, symbol: 'circle', symbolSize: 6 },
      null,
      { value: 6, symbol: 'emptyCircle', symbolSize: 7 },
    ])
  })

  it('leaves joined points to the series default when it shows markers', () => {
    expect(markedData([v(1), v(2), undefined], true)).toEqual([1, 2, null])
    expect(markedData([v(5)], true)).toEqual([{ value: 5, symbol: 'circle', symbolSize: 6 }])
  })
})

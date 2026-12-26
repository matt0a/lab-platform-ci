import { render, screen, waitFor } from '@testing-library/react'
import { describe, expect, it } from 'vitest'

import type { ChartSpec } from './chartSpec'
import { CHART_PALETTE, CHART_TOKENS, PREVIOUS_PERIOD_COLOUR } from './chartTokens'
import { EChart } from './EChart'
import { leveyJenningsChart, type QcReading } from './leveyJenningsChart'
import { positivityChart, type PositivityPoint } from './positivityChart'
import { rateBarChart } from './rateBarChart'
import { volumeChart } from './volumeChart'

/*
 * Rendered checks: what ECharts actually draws as SVG (jsdom, 640×320
 * fallback size). Path geometry needs no browser layout, so these catch
 * marks that exist in the option but draw nothing.
 */

interface Extent {
  width: number
  height: number
}

/** Horizontal and vertical extent of each path stroked in `colour`. */
function strokedExtents(container: HTMLElement, colour: string): Extent[] {
  return Array.from(container.querySelectorAll(`path[stroke="${colour}"]`)).map((path) => {
    const numbers = (path.getAttribute('d') ?? '').match(/-?\d+(?:\.\d+)?(?:e-?\d+)?/g) ?? []
    const xs = numbers.filter((_, i) => i % 2 === 0).map(Number)
    const ys = numbers.filter((_, i) => i % 2 === 1).map(Number)
    return {
      width: xs.length ? Math.max(...xs) - Math.min(...xs) : 0,
      height: ys.length ? Math.max(...ys) - Math.min(...ys) : 0,
    }
  })
}

async function draw(spec: ChartSpec): Promise<HTMLElement> {
  render(
    <EChart
      title="Rendered check"
      dateRange="1\u00a0Nov\u00a0– 16\u00a0Nov\u00a02026"
      spec={spec}
    />,
  )
  const chart = screen.getByRole('img')
  await waitFor(() => expect(chart).toHaveAttribute('data-ready', 'true'))
  return chart
}

/** Legend icons are 24px wide; plot lines are much wider. */
const LEGEND_ICON_WIDTH = 24
const plotLines = (extents: Extent[]) => extents.filter((e) => e.width > LEGEND_ICON_WIDTH + 1)

const reading = (id: string, day: number, value: number, lot: string): QcReading => ({
  id,
  measuredAt: `2026-11-${String(day).padStart(2, '0')}T11:30:00Z`,
  value,
  lot,
  rules: [],
})

const LOTS = [
  { lot: 'LOT-A', mean: 15, sd: 0.4 },
  { lot: 'LOT-B', mean: 15.2, sd: 0.5 },
]

describe('Levey-Jennings limits always have width', () => {
  it('draws the mean and every SD line for a lot with a single reading', async () => {
    const chart = await draw(
      leveyJenningsChart({
        analyte: 'Glucose',
        levelName: 'Level 2',
        unit: 'mmol/L',
        decimals: 1,
        lots: LOTS,
        readings: [reading('r1', 1, 15.1, 'LOT-A')],
      }),
    )
    const mean = plotLines(strokedExtents(chart, CHART_TOKENS.text))
    expect(mean).toHaveLength(1)
    expect(mean[0].width).toBeGreaterThan(100)
    expect(mean[0].height).toBe(0)
    expect(plotLines(strokedExtents(chart, CHART_TOKENS.warning))).toHaveLength(2)
    expect(plotLines(strokedExtents(chart, CHART_TOKENS.error))).toHaveLength(2)
    expect(
      plotLines(strokedExtents(chart, CHART_TOKENS.borderStrong)).length,
    ).toBeGreaterThanOrEqual(2)
    expect(chart.textContent).toContain('Mean 15.0')
    // The run is labelled with its date on the x-axis.
    expect(chart.textContent).toContain('1\u00a0Nov')
  })

  it('draws both lots when a lot change is followed by a single reading', async () => {
    const chart = await draw(
      leveyJenningsChart({
        analyte: 'Glucose',
        levelName: 'Level 2',
        unit: 'mmol/L',
        decimals: 1,
        lots: LOTS,
        readings: [
          reading('r1', 1, 15.1, 'LOT-A'),
          reading('r2', 2, 14.8, 'LOT-A'),
          reading('r3', 3, 15.3, 'LOT-A'),
          reading('r4', 4, 15.4, 'LOT-B'),
        ],
      }),
    )
    const means = plotLines(strokedExtents(chart, CHART_TOKENS.text))
    expect(means).toHaveLength(2)
    // Lot A spans three runs, lot B one: both visible, lot B a quarter as wide.
    const [wide, narrow] = [...means].sort((a, b) => b.width - a.width)
    expect(narrow.width).toBeGreaterThan(30)
    expect(wide.width / narrow.width).toBeCloseTo(3, 0)
    expect(plotLines(strokedExtents(chart, CHART_TOKENS.error))).toHaveLength(4)
    expect(chart.textContent).toContain('Mean 15.2')
    expect(chart.textContent).toContain('Lot LOT-B')
    for (const day of ['1\u00a0Nov', '2\u00a0Nov', '3\u00a0Nov', '4\u00a0Nov'])
      expect(chart.textContent).toContain(day)
  })
})

/** Interval bars as [x, lower %, upper %], compared to 3 decimals (hand-checked Wilson bounds). */
function expectBars(data: unknown, expected: [number, number, number][]) {
  const bars = (data ?? []) as { coord: [number, number] }[][]
  expect(bars).toHaveLength(expected.length)
  bars.forEach(([low, high], i) => {
    expect(low.coord[0]).toBe(expected[i][0])
    expect(high.coord[0]).toBe(expected[i][0])
    expect(low.coord[1]).toBeCloseTo(expected[i][1], 3)
    expect(high.coord[1]).toBeCloseTo(expected[i][2], 3)
  })
}

describe('positivity interval for an isolated point', () => {
  /** Wilson vector P1 (lab-qc-statistics): 5 of 10, 50.0%, 95% CI 23.659–76.341%. */
  const P1: Omit<PositivityPoint, 'period'> = {
    tests: 10,
    positives: 5,
    rate: 0.5,
    lower: 0.23659,
    upper: 0.76341,
  }
  const noTests = (period: string): PositivityPoint => ({
    period,
    tests: 0,
    positives: 0,
    rate: null,
    lower: null,
    upper: null,
  })

  it('puts a vertical interval bar on a single-period range (P1)', async () => {
    const spec = positivityChart({
      testName: 'Dengue NS1',
      bucket: 'day',
      points: [{ period: '2026-11-16', ...P1 }],
    })
    const rate = (spec.option.series as { markLine?: { data: unknown } }[])[2]
    expectBars(rate.markLine?.data, [[0, 23.659, 76.341]])
    expect(spec.notes).toContain(
      'Vertical bars show the 95% confidence interval for days with no neighbouring data.',
    )

    const chart = await draw(spec)
    const bars = strokedExtents(chart, CHART_PALETTE[0]).filter(
      (e) => e.width === 0 && e.height > 0,
    )
    expect(bars).toHaveLength(1)
    expect(bars[0].height).toBeGreaterThan(20)
  })

  it('puts a bar on a point between two weeks with no tests, and none on joined points', async () => {
    const spec = positivityChart({
      testName: 'Dengue NS1',
      bucket: 'week',
      points: [
        { period: '2026-10-05', ...P1 },
        { period: '2026-10-12', ...P1 },
        noTests('2026-10-19'),
        { period: '2026-10-26', ...P1 },
        noTests('2026-11-02'),
      ],
    })
    const rate = (spec.option.series as { markLine?: { data: unknown[] } }[])[2]
    // Only week 4 (index 3) is isolated; weeks 1 and 2 share a band.
    expectBars(rate.markLine?.data, [[3, 23.659, 76.341]])

    const chart = await draw(spec)
    const bars = strokedExtents(chart, CHART_PALETTE[0]).filter(
      (e) => e.width === 0 && e.height > 0,
    )
    expect(bars).toHaveLength(1)
  })
})

describe('rate bars: every 95% interval line is inside the axis (Codex S2.8b round 1)', () => {
  /** Wilson vector P1 (lab-qc-statistics): 5 of 10, 50.0%, 95% CI 23.659–76.341%. */
  const p1 = {
    category: 'Dengue NS1 antigen',
    numerator: 5,
    denominator: 10,
    rate: 0.5,
    lower: 0.23659,
    upper: 0.76341,
  }

  it('draws the whole interval of P1, above the bar, with the axis reaching past its upper bound', async () => {
    const spec = rateBarChart({
      seriesName: 'Positivity',
      numeratorLabel: 'Positive',
      denominatorLabel: 'Eligible results',
      categoryTitle: 'Test',
      ci: true,
      bars: [p1],
    })
    const axis = spec.option.yAxis as { max?: number }
    expect(axis.max).toBeGreaterThanOrEqual(76.341)
    expect(axis.max).toBeLessThanOrEqual(100)

    const chart = await draw(spec)
    // The interval: one vertical line in the text colour, as tall as 23.7%–76.3% of the axis.
    const lines = strokedExtents(chart, CHART_TOKENS.text).filter(
      (e) => e.width === 0 && e.height > 0,
    )
    expect(lines).toHaveLength(1)
    // Where 0% and the top of the axis are drawn: the horizontal grid lines.
    const gridYs = Array.from(chart.querySelectorAll(`path[stroke="${CHART_TOKENS.borderSubtle}"]`))
      .map((path) => Number((path.getAttribute('d') ?? '').match(/^M[\d.]+ ([\d.]+)/)?.[1]))
      .filter((y) => !Number.isNaN(y))
    const zero = Math.max(...gridYs)
    const top = Math.min(...gridYs)
    const pxPerPoint = (zero - top) / axis.max!
    // The line runs from 23.659% to 76.341%, inside the plot, to within 2 px.
    const [line] = Array.from(chart.querySelectorAll(`path[stroke="${CHART_TOKENS.text}"]`))
      .map((path) => (path.getAttribute('d') ?? '').match(/-?\d+(?:\.\d+)?/g)!.map(Number))
      .filter((n) => n.length === 4 && n[0] === n[2] && n[1] !== n[3])
    const [lowY, highY] = [Math.max(line![1]!, line![3]!), Math.min(line![1]!, line![3]!)]
    expect(Math.abs(lowY - (zero - 23.659 * pxPerPoint))).toBeLessThan(2)
    expect(Math.abs(highY - (zero - 76.341 * pxPerPoint))).toBeLessThan(2)
    expect(highY).toBeGreaterThanOrEqual(top)
  })

  it('keeps a narrow interval on its own scale when no bound is high', () => {
    const spec = rateBarChart({
      seriesName: 'Positivity',
      numeratorLabel: 'Positive',
      denominatorLabel: 'Eligible results',
      categoryTitle: 'Test',
      ci: true,
      bars: [{ ...p1, numerator: 30, denominator: 400, rate: 0.075, lower: 0.053, upper: 0.105 }],
    })
    expect((spec.option.yAxis as { max?: number }).max).toBeGreaterThanOrEqual(10.5)
    expect((spec.option.yAxis as { max?: number }).max).toBeLessThanOrEqual(20)
  })
})

/**
 * Point markers drawn in `colour` inside the plot (below the legend row):
 * symbol paths contain arcs. `hollow` markers are filled white with a
 * coloured outline; solid ones are filled with the colour. Transparent
 * paths (legend icon tricks) are ignored.
 */
function markers(container: HTMLElement, colour: string, kind: 'solid' | 'hollow'): number {
  return Array.from(container.querySelectorAll('path')).filter((path) => {
    const d = path.getAttribute('d') ?? ''
    if (!/A/.test(d)) return false
    if (path.getAttribute('opacity') === '0' || path.getAttribute('fill-opacity') === '0') {
      return false
    }
    // Symbols are unit shapes placed by the path's own transform:
    // matrix(sx,0,0,sy,x,y) for plot markers, translate(x y) for legend icons.
    const transform = path.getAttribute('transform') ?? ''
    const matrix = /matrix\(([^)]+)\)/.exec(transform)
    const translate = /translate\(([^)]+)\)/.exec(transform)
    const ys = (d.match(/-?\d+(?:\.\d+)?/g) ?? []).filter((_, i) => i % 2 === 1).map(Number)
    const y = matrix
      ? Number(matrix[1].split(/[ ,]+/)[5])
      : Number(translate?.[1].split(/[ ,]+/)[1] ?? 0) + Math.min(...ys)
    // Legend icons sit in the top row; the plot starts well below it.
    if (y < 40) return false
    const fill = (path.getAttribute('fill') ?? '').toLowerCase()
    const stroke = (path.getAttribute('stroke') ?? '').toLowerCase()
    return kind === 'solid'
      ? fill === colour
      : stroke === colour && (fill === '#fff' || fill === '#ffffff')
  }).length
}

describe('comparison series never lose a value', () => {
  const COMPARISON = PREVIOUS_PERIOD_COLOUR

  it('marks a single comparison point (one-day range)', async () => {
    const spec = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from: '2026-11-10',
      to: '2026-11-10',
      daily: [{ date: '2026-11-10', value: 50 }],
      comparisonDaily: [{ date: '2026-11-03', value: 40 }],
    })
    const [current, previous] = spec.option.series as { data: unknown[] }[]
    expect(previous.data).toEqual([{ value: 40, symbol: 'circle', symbolSize: 6 }])
    expect(current.data).toEqual([{ value: 50, symbol: 'circle', symbolSize: 6 }])

    const chart = await draw(spec)
    expect(markers(chart, COMPARISON, 'solid')).toBe(1)
    expect(markers(chart, CHART_PALETTE[0], 'solid')).toBe(1)
  })

  it('marks a comparison value with no data either side', async () => {
    const spec = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from: '2026-11-04',
      to: '2026-11-10',
      daily: Array.from({ length: 7 }, (_, i) => ({
        date: `2026-11-${String(4 + i).padStart(2, '0')}`,
        value: 100 + i,
      })),
      // Comparison window 28 Oct – 3 Nov: only 31 Oct has data.
      comparisonDaily: [{ date: '2026-10-31', value: 90 }],
    })
    const previous = (spec.option.series as { data: unknown[] }[])[1]
    expect(previous.data).toEqual([
      null,
      null,
      null,
      { value: 90, symbol: 'circle', symbolSize: 6 },
      null,
      null,
      null,
    ])
    expect(spec.notes).toContain('Gaps in the dashed line show comparison days with no data.')

    const chart = await draw(spec)
    expect(markers(chart, COMPARISON, 'solid')).toBe(1)
  })

  it('marks comparison weeks with missing days hollow, when only the comparison has them', async () => {
    const days = (from: string, count: number, value: (date: string) => number | null) =>
      Array.from({ length: count }, (_, i) => {
        const date = new Date(Date.UTC(2026, 0, 1) + 0)
        void date
        const d = new Date(`${from}T12:00:00Z`)
        d.setUTCDate(d.getUTCDate() + i)
        const iso = d.toISOString().slice(0, 10)
        return { date: iso, value: value(iso) }
      })
    // 8 whole weeks, Mon 21 Sep – Sun 15 Nov, today outside the range: the
    // current series is complete. The comparison (8 weeks earlier) has no
    // data on 5 Aug.
    const spec = volumeChart({
      seriesName: 'Tests completed',
      quantity: 'Tests',
      unit: 'count',
      from: '2026-09-21',
      to: '2026-11-15',
      daily: days('2026-09-21', 56, () => 1),
      comparisonDaily: days('2026-07-27', 56, (date) => (date === '2026-08-05' ? null : 2)),
      today: '2026-11-16',
    })
    const [current, previous] = spec.option.series as { data: unknown[] }[]
    expect(current.data.every((v) => v === 7)).toBe(true)
    expect(previous.data[1]).toEqual({ value: 12, symbol: 'emptyCircle', symbolSize: 7 })
    expect(previous.data[0]).toEqual({ value: 14, symbol: 'none' })
    expect(spec.notes).toEqual([
      'Hollow marker on the dashed line: a comparison week with days that have no data, so its total is lower.',
    ])
    const tip = (spec.option.tooltip as { formatter: (p: unknown) => string }).formatter([
      { dataIndex: 1 },
    ])
    expect(tip).toContain('8 weeks earlier, week starting 3\u00a0Aug\u00a02026 (6 of 7 days): 12')
    expect(spec.table.rows[1][2]).toBe('3\u00a0Aug\u00a02026 (6 of 7 days)')

    const chart = await draw(spec)
    expect(markers(chart, COMPARISON, 'hollow')).toBe(1)
    expect(markers(chart, COMPARISON, 'solid')).toBe(0)
  })
})

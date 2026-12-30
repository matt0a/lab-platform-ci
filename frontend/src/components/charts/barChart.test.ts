import { describe, expect, it } from 'vitest'

import { barChart, stackedBarChart } from './barChart'
import type { ChartSpec } from './chartSpec'
import { CHART_PALETTE, CHART_TOKENS } from './chartTokens'

/* eslint-disable @typescript-eslint/no-explicit-any -- tests read loosely typed ECharts options */
const seriesOf = (spec: ChartSpec) => spec.option.series as any[]
const tooltip = (spec: ChartSpec, index: number): string =>
  (spec.option.tooltip as any).formatter([{ dataIndex: index }])

describe('barChart: missing and incomplete periods', () => {
  const spec = barChart({
    seriesName: 'Tests completed',
    quantity: 'Tests per week',
    unit: 'count',
    bucket: 'week',
    bars: [
      { category: '2026-10-26', value: 700 },
      { category: '2026-11-02', value: 0 },
      { category: '2026-11-09', value: null },
      { category: '2026-11-16', value: 120, incomplete: '1 of 7 days, 16\u00a0Nov so far' },
    ],
  })
  const [bars] = seriesOf(spec)

  it('keeps an explicit 0 distinct from no data', () => {
    expect(bars.data[1]).toBe(0)
    expect(bars.data[2]).toBeNull()
    expect(tooltip(spec, 1)).toContain('Tests completed: 0')
    expect(tooltip(spec, 2)).toContain('Tests completed: no data')
    expect(spec.table.rows[1][1]).toBe('0')
    expect(spec.table.rows[2][1]).toBe('–')
  })

  it('draws an incomplete period hollow, with its coverage and a note', () => {
    expect(bars.data[3]).toEqual({
      value: 120,
      itemStyle: { color: CHART_TOKENS.surface, borderColor: CHART_PALETTE[0], borderWidth: 2 },
    })
    expect(tooltip(spec, 3)).toContain(
      'Week starting 16\u00a0Nov\u00a02026 (1 of 7 days, 16\u00a0Nov so far)',
    )
    expect(spec.table.rows[3][0]).toBe('16\u00a0Nov\u00a02026 (1 of 7 days, 16\u00a0Nov so far)')
    expect(spec.notes).toEqual([
      'Hollow marker: read with care, incomplete periods; their totals are lower.',
      'Gaps show periods with no data.',
    ])
    expect((spec.option.yAxis as any).name).toBe('Tests per week (count)')
  })
})

describe('stackedBarChart: missing parts', () => {
  const spec = stackedBarChart({
    quantity: 'Results',
    unit: 'count',
    bucket: 'week',
    categories: ['2026-10-26', '2026-11-02', '2026-11-09', '2026-11-16'],
    series: [
      { name: 'Negative', values: [80, 70, null, 0] },
      { name: 'Positive', values: [30, null, null, 0] },
      { name: 'Indeterminate', values: [2, 1, null, 0] },
    ],
  })

  it('totals a complete stack', () => {
    expect(tooltip(spec, 0)).toContain('<div>Total: 112</div>')
    expect(spec.table.rows[0]).toEqual(['26\u00a0Oct\u00a02026', '80', '30', '2', '112'])
  })

  it('keeps a missing part as "no data" and calls the total incomplete', () => {
    expect(seriesOf(spec)[1].data[1]).toBeNull()
    const text = tooltip(spec, 1)
    expect(text).toContain('<div>Positive: no data</div>')
    expect(text).toContain('<div>Total: 71 (incomplete: no data for Positive)</div>')
    expect(spec.table.rows[1]).toEqual(['2\u00a0Nov\u00a02026', '70', '–', '1', '71 (incomplete)'])
    expect(spec.notes[0]).toBe(
      'Hollow marker: read with care, incomplete stacks (week starting 2\u00a0Nov\u00a02026): some parts have no data, so the total is lower.',
    )
    // The whole stack is hollow: outline only, in each part's colour.
    expect(seriesOf(spec)[0].data[1]).toEqual({
      value: 70,
      itemStyle: { color: CHART_TOKENS.surface, borderColor: CHART_PALETTE[0], borderWidth: 2 },
    })
    expect(seriesOf(spec)[2].data[1]).toEqual({
      value: 1,
      itemStyle: { color: CHART_TOKENS.surface, borderColor: CHART_PALETTE[2], borderWidth: 2 },
    })
    // Complete stacks stay filled.
    expect(seriesOf(spec)[0].data[0]).toBe(80)
  })

  it('shows a stack with every part missing as a gap, not "Total: 0"', () => {
    expect(seriesOf(spec).map((s) => s.data[2])).toEqual([null, null, null])
    expect(tooltip(spec, 2)).toBe(
      '<div style="font-weight:600">Week starting 9\u00a0Nov\u00a02026</div><div>No data</div>',
    )
    expect(tooltip(spec, 2)).not.toContain('Total')
    expect(spec.table.rows[2]).toEqual(['9\u00a0Nov\u00a02026', '–', '–', '–', '–'])
    expect(spec.notes).toContain('Gaps show weeks with no data.')
  })

  it('keeps an all-zero stack as a real total of 0', () => {
    expect(tooltip(spec, 3)).toContain('<div>Total: 0</div>')
    expect(spec.table.rows[3]).toEqual(['16\u00a0Nov\u00a02026', '0', '0', '0', '0'])
  })
})

describe('barChart: part periods at either end', () => {
  const spec = barChart({
    seriesName: 'Tests completed',
    quantity: 'Tests per week',
    unit: 'count',
    bucket: 'week',
    bars: [
      { category: '2026-10-26', value: 412, incomplete: '5 of 7 days', partial: true },
      { category: '2026-11-02', value: 700 },
      { category: '2026-11-09', value: 690 },
      {
        category: '2026-11-16',
        value: 138,
        incomplete: '1 of 7 days, 16\u00a0Nov so far',
        partial: true,
      },
    ],
  })

  it('plots whole periods only and states the part periods under the chart', () => {
    expect((spec.option.xAxis as any).data).toEqual(['2026-11-02', '2026-11-09'])
    expect(seriesOf(spec)[0].data).toEqual([700, 690])
    expect(spec.footnotes).toEqual([
      'Week starting 26\u00a0Oct\u00a02026 (5 of 7 days), not plotted: 412.',
      'Week starting 16\u00a0Nov\u00a02026 (1 of 7 days, 16\u00a0Nov so far), not plotted: 138.',
    ])
  })

  it('keeps them in the table, marked as partial', () => {
    expect(spec.table.rows).toEqual([
      ['26\u00a0Oct\u00a02026 (partial, 5 of 7 days)', '412'],
      ['2\u00a0Nov\u00a02026', '700'],
      ['9\u00a0Nov\u00a02026', '690'],
      ['16\u00a0Nov\u00a02026 (partial, 1 of 7 days, 16\u00a0Nov so far)', '138'],
    ])
  })
})

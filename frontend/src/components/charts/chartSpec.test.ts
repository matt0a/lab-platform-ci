import { describe, expect, it } from 'vitest'

/* eslint-disable @typescript-eslint/no-explicit-any -- tests read loosely typed ECharts options */
import { barChart, stackedBarChart } from './barChart'
import { leveyJenningsChart } from './leveyJenningsChart'
import { lineChart } from './lineChart'
import {
  cell,
  chartNumber,
  countSteps,
  formatValue,
  GRID,
  LEGEND,
  MINUS,
  tickLabel,
  tooltipHtml,
  valueAxis,
  withMinusSign,
} from './chartSpec'

describe('numbers in chart text use the real minus sign (U+2212)', () => {
  it('is U+2212, not a hyphen', () => {
    expect(MINUS).toBe('−')
    expect(MINUS).not.toBe('-')
  })

  it.each([
    ['-0.50', '−0.50'],
    ['0.50', '0.50'],
    ['-1,284', '−1,284'],
    ['GLU-L2-2611', 'GLU-L2-2611'],
  ])('withMinusSign(%j) is %j', (input, expected) => {
    expect(withMinusSign(input)).toBe(expected)
  })

  it('applies to chart numbers, values with units, table cells and ticks', () => {
    expect(chartNumber(-0.4, 2)).toBe('−0.40')
    expect(chartNumber(-0.001, 2)).toBe('0.00')
    expect(formatValue(-1.5, 'mmol/L', 1)).toBe('−1.5 mmol/L')
    expect(formatValue(-3, '%', 1)).toBe('−3.0%')
    expect(cell(-12)).toBe('−12')
    expect(cell(null)).toBe('–')
    expect(tickLabel(-2)).toBe('−2')
  })
})

describe('tick labels', () => {
  it.each([
    [800, undefined, '800'],
    [1200, undefined, '1,200'],
    [0.30000000000000004, undefined, '0.3'],
    [2.5, undefined, '2.5'],
    [14, 1, '14.0'],
    [16.5, 1, '16.5'],
  ])('tickLabel(%d, %s) is %j', (value, decimals, expected) => {
    expect(tickLabel(value, decimals)).toBe(expected)
  })

  it('every value axis formats its ticks', () => {
    const axis = valueAxis('Tests (count)') as { axisLabel: { formatter: (v: number) => string } }
    expect(axis.axisLabel.formatter(-1200)).toBe('−1,200')
  })

  it('counts in whole steps: a count axis never shows "0.2 tests" (S2.8a UI review)', () => {
    expect(valueAxis('Tests (count)', countSteps('count'))).toMatchObject({ minInterval: 1 })
    expect(valueAxis('Glucose (mmol/L)', countSteps('mmol/L'))).not.toHaveProperty('minInterval')
    expect(valueAxis('Positivity (%)', countSteps('%'))).not.toHaveProperty('minInterval')
  })
})

describe('count axes in the builders (S2.8a UI review)', () => {
  it('line and bar charts of counts step by whole numbers', () => {
    const line = lineChart({
      seriesName: 'Tests completed',
      quantity: 'Tests per day',
      unit: 'count',
      points: [{ date: '2026-11-16', value: 1 }],
    })
    expect(line.option.yAxis).toMatchObject({ minInterval: 1 })
    const bar = barChart({
      seriesName: 'Tests',
      quantity: 'Tests',
      unit: 'count',
      bucket: 'category',
      bars: [{ category: 'Region 1', value: 2 }],
    })
    expect(bar.option.yAxis).toMatchObject({ minInterval: 1 })
    const stacked = stackedBarChart({
      quantity: 'Results',
      unit: 'count',
      bucket: 'week',
      categories: ['2026-11-09'],
      series: [{ name: 'Positive', values: [1] }],
    })
    expect(stacked.option.yAxis).toMatchObject({ minInterval: 1 })
    const hours = lineChart({
      seriesName: 'Median',
      quantity: 'Turnaround',
      unit: 'hours',
      points: [{ date: '2026-11-16', value: 1.5 }],
    })
    expect(hours.option.yAxis).not.toHaveProperty('minInterval')
  })
})

describe('tooltips escape every piece of text', () => {
  const PAYLOAD = `<img src=x onerror="alert('x')"> & "quoted" 'single'`

  /** Parse the tooltip HTML in a detached document (nothing runs) and return its body. */
  function parse(html: string) {
    return new DOMParser().parseFromString(html, 'text/html').body
  }

  it('escapes the heading and every line', () => {
    const html = tooltipHtml(PAYLOAD, [`Series ${PAYLOAD}: 1`])
    expect(html).not.toContain('<img')
    expect(html).toContain('&lt;img src=x onerror=&quot;alert(&#39;x&#39;)&quot;&gt; &amp;')
    const host = parse(html)
    expect(host.querySelector('img')).toBeNull()
    expect(host.children[0].textContent).toBe(PAYLOAD)
    expect(host.children[1].textContent).toBe(`Series ${PAYLOAD}: 1`)
  })

  it('escapes category, series and rule text coming through the builders', () => {
    const stacked = stackedBarChart({
      quantity: 'Results',
      unit: 'count',
      bucket: 'category',
      categories: [PAYLOAD],
      series: [{ name: PAYLOAD, values: [3] }],
    })
    const stackedHost = parse((stacked.option.tooltip as any).formatter([{ dataIndex: 0 }]))
    expect(stackedHost.querySelector('img')).toBeNull()
    expect(stackedHost.textContent).toContain(PAYLOAD)

    const lj = leveyJenningsChart({
      analyte: PAYLOAD,
      levelName: 'Level 1',
      unit: '&<>',
      decimals: 1,
      lots: [{ lot: PAYLOAD, mean: 5, sd: 0.2 }],
      readings: [
        {
          id: 'r1',
          measuredAt: '2026-11-16T11:30:00Z',
          value: 5.9,
          lot: PAYLOAD,
          rules: [PAYLOAD],
        },
      ],
    })
    const ljHtml = (lj.option.tooltip as any).formatter({ dataIndex: 0, value: [0, 5.9] })
    const ljHost = parse(ljHtml)
    expect(ljHost.querySelector('img')).toBeNull()
    expect(ljHost.textContent).toContain(`Lot ${PAYLOAD}`)
    expect(ljHost.textContent).toContain(`Rules: ${PAYLOAD}`)
    expect(ljHost.textContent).toContain('5.9 &<>')
  })
})

describe('layout and legend', () => {
  it('keeps tick labels at least 16px inside the left edge', () => {
    expect(GRID.left).toBeGreaterThanOrEqual(16)
    expect(GRID.outerBounds.left).toBeGreaterThanOrEqual(16)
  })

  it('never lets the legend toggle series', () => {
    expect(LEGEND.selectedMode).toBe(false)
  })
})

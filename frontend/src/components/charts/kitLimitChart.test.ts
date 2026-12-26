import { describe, expect, it } from 'vitest'

import { asRead } from '@/test/text'

import { CHART_TOKENS } from './chartTokens'
import {
  controlInSentence,
  kitLimitChart,
  kitLimitLabel,
  kitLimitName,
  kitLimitNumber,
  kitLimitRange,
  OUTSIDE_LABEL,
  OUTSIDE_NAME,
  type KitLimitInput,
  type KitLimitReading,
} from './kitLimitChart'
import {
  LIMITS,
  LONG_DASH,
  MEAN_NAME,
  READINGS_NAME,
  REJECT_MARKER,
  REJECT_NAME,
  REOPENED_NAME,
  WARNING_NAME,
} from './leveyJenningsChart'

/* eslint-disable @typescript-eslint/no-explicit-any -- tests read loosely typed ECharts options */

/*
 * The kit limit chart (plan S3.13 U4b2, row 25): one dashed limit line with
 * its label and legend entry, KIT_LIMIT readings on the reject marker
 * labelled "Kit limit", no mean or SD lines and no z, the y range over the
 * limit and every reading, and the data table's exact columns. Synthetic
 * optical densities of the HIV Ag/Ab ELISA's antigen positive control.
 */

const reading = (
  id: string,
  day: string,
  value: number,
  overrides: Partial<KitLimitReading> = {},
): KitLimitReading => ({
  id,
  measuredAt: `${day}T14:00:00Z`,
  value,
  lot: 'HIVE-2611',
  rules: [],
  runStatus: 'ACCEPTED',
  reviewState: 'NONE',
  reopened: false,
  ...overrides,
})

const outside = { rules: ['KIT_LIMIT'], runStatus: 'REJECTED', reviewState: 'OPEN' } as const

const input = (overrides: Partial<KitLimitInput> = {}): KitLimitInput => ({
  analyte: 'HIV Ag/Ab ELISA',
  controlName: 'Antigen positive control',
  quantity: 'Optical density',
  unit: 'OD',
  decimals: 3,
  lots: [{ lot: 'HIVE-2611', side: 'above', value: 0.9 }],
  readings: [
    reading('r1', '2026-08-31', 1.72),
    reading('r2', '2026-09-01', 0.84, { ...outside, reviewState: 'CLOSED' }),
    reading('r3', '2026-09-02', 1.655),
    reading('r4', '2026-09-03', 0.9, { ...outside, reopened: true }),
  ],
  ...overrides,
})

const seriesNamed = (spec: ReturnType<typeof kitLimitChart>, name: string) =>
  (spec.option.series as any[]).filter((series) => series.name === name)

describe('kitLimitChart', () => {
  it('draws one dashed limit line, labelled on the right and in the legend, and no mean or SD lines', () => {
    const spec = kitLimitChart(input())
    const [limit, ...others] = seriesNamed(spec, 'Kit limit (valid above 0.900 OD)')
    expect(others).toEqual([])
    expect(limit.lineStyle).toEqual({ color: CHART_TOKENS.error, type: LONG_DASH, width: 1 })
    // Across every run, at the limit, with "Kit limit 0.900" on its right-hand end.
    expect(limit.data[0]).toEqual([-0.5, 0.9])
    expect(limit.data[1].value).toEqual([3.5, 0.9])
    expect(limit.data[1].label).toMatchObject({ position: 'right', formatter: 'Kit limit 0.900' })

    const names = (spec.option.series as any[]).map((series) => series.name)
    for (const westgard of [MEAN_NAME, ...LIMITS.map((l) => l.name), REJECT_NAME, WARNING_NAME]) {
      expect(names).not.toContain(westgard)
    }
    expect((spec.option.legend as any).data.map((entry: any) => entry.name)).toEqual([
      READINGS_NAME,
      'Kit limit (valid above 0.900 OD)',
      OUTSIDE_NAME,
      REOPENED_NAME,
    ])
    expect((spec.option.yAxis as any).name).toBe('Optical density (OD)')
  })

  it('marks each KIT_LIMIT reading with the reject marker and "Kit limit", under the line when valid above it', () => {
    const spec = kitLimitChart(input())
    const [markers] = seriesNamed(spec, OUTSIDE_NAME)
    expect(markers.symbol).toBe(REJECT_MARKER.symbol)
    expect(markers.itemStyle.color).toBe(REJECT_MARKER.colour)
    expect(markers.label.show).toBe(true)
    // A reading on the limit (0.900) is outside it: the server's KIT_LIMIT decides, not the chart.
    expect(markers.data.map((d: any) => [d.value, d.name, d.label.position])).toEqual([
      [[1, 0.84], OUTSIDE_LABEL, 'bottom'],
      [[3, 0.9], `${OUTSIDE_LABEL} (reopened)`, 'bottom'],
    ])
    // The reopened run keeps its ring.
    expect(seriesNamed(spec, REOPENED_NAME)[0].data.map((d: any) => d.value)).toEqual([[3, 0.9]])
  })

  it('labels an outside reading above the line when valid below it (negative controls)', () => {
    const spec = kitLimitChart(
      input({
        controlName: 'Highest negative control',
        lots: [{ lot: 'HIVE-2611', side: 'below', value: 0.17 }],
        readings: [reading('n1', '2026-10-02', 0.094), reading('n2', '2026-10-05', 0.188, outside)],
      }),
    )
    expect(seriesNamed(spec, OUTSIDE_NAME)[0].data[0].label.position).toBe('top')
    expect(seriesNamed(spec, 'Kit limit (valid below 0.170 OD)')).toHaveLength(1)
    // No reopened run: no ring and no legend entry for one.
    expect(seriesNamed(spec, REOPENED_NAME)).toEqual([])
  })

  it('says in the tooltip which side the value must be on, with no z-score', () => {
    const spec = kitLimitChart(input())
    const tooltip = (index: number) =>
      asRead(
        (spec.option.tooltip as any)
          .formatter({ dataIndex: index, value: [index, 0] })
          .replace(/<[^>]+>/g, '|'),
      )
    expect(tooltip(1)).toBe(
      '|1 Sep 2026, 10:00||Antigen positive control: 0.840 OD||Outside the kit limit (must be above 0.900 OD)||Run rejected, review closed|',
    )
    expect(tooltip(0)).toBe(
      '|31 Aug 2026, 10:00||Antigen positive control: 1.720 OD||Within the kit limit (must be above 0.900 OD)||Run accepted|',
    )
    expect(tooltip(3)).toContain('Run rejected, review reopened')
    for (const index of [0, 1, 2, 3]) expect(tooltip(index)).not.toMatch(/\bz\b|SD/)
  })

  it('gives the data table exactly Run, OD, Kit limit and Run status', () => {
    const { table } = kitLimitChart(input())
    expect(table.columns.map((column) => column.label)).toEqual([
      'Run',
      'OD',
      'Kit limit',
      'Run status',
    ])
    expect(table.columns[1]!.numeric).toBe(true)
    expect(table.rows.map((row) => row.map(asRead))).toEqual([
      ['31 Aug 2026, 10:00', '1.720', 'Within', 'Accepted'],
      ['1 Sep 2026, 10:00', '0.840', 'Outside', 'Rejected'],
      ['2 Sep 2026, 10:00', '1.655', 'Within', 'Accepted'],
      ['3 Sep 2026, 10:00', '0.900', 'Outside', 'Rejected, review reopened'],
    ])
  })

  it('pads each lot to its recorded precision, at least the lot’s 3 decimals', () => {
    const spec = kitLimitChart(input({ lotDecimals: new Map([['HIVE-2611', 4]]) }))
    expect(spec.table.rows[0]![1]).toBe('1.7200')
  })

  it('summarises the readings, the limit and the readings outside it for screen readers', () => {
    expect(asRead(kitLimitChart(input()).summary ?? '')).toBe(
      'HIV Ag/Ab ELISA antigen positive control: 4 control readings, 31 Aug 2026 to 3 Sep 2026. ' +
        'Valid above 0.900 OD (kit limit). ' +
        'Outside the kit limit: 0.840 OD on 1 Sep 2026; 0.900 OD on 3 Sep 2026.',
    )
    expect(
      asRead(kitLimitChart(input({ readings: [reading('r1', '2026-08-31', 1.72)] })).summary ?? ''),
    ).toContain('Every reading is within the kit limit.')
  })

  it('says when there are no readings, and when they start after the range does', () => {
    const empty = kitLimitChart(input({ readings: [] }))
    expect(empty.notes).toEqual([
      'No QC readings in this range. Record a reading or choose a longer range.',
    ])
    expect(empty.summary).toContain('no control readings in this range')
    const late = kitLimitChart(input({ rangeFirstDay: '2026-08-20' }))
    expect(late.notes.map(asRead)).toEqual(['Readings start 31 Aug 2026.'])
  })

  it('refuses a reading of a lot it has no kit limit for, and an input with no lot', () => {
    expect(() =>
      kitLimitChart(input({ readings: [reading('x', '2026-09-01', 1, { lot: 'OTHER' })] })),
    ).toThrow(RangeError)
    expect(() => kitLimitChart(input({ lots: [], readings: [] }))).toThrow(RangeError)
  })

  it('marks a lot change between two lots, each with its own limit line', () => {
    const spec = kitLimitChart(
      input({
        lots: [
          { lot: 'HIVE-2608', side: 'above', value: 0.9 },
          { lot: 'HIVE-2611', side: 'above', value: 0.9 },
        ],
        readings: [
          reading('a', '2026-08-18', 1.7, { lot: 'HIVE-2608' }),
          reading('b', '2026-08-21', 1.8),
        ],
      }),
    )
    expect(seriesNamed(spec, 'Kit limit (valid above 0.900 OD)')).toHaveLength(2)
    const [change] = seriesNamed(spec, 'Lot change')
    expect(change.markLine.data.map((d: any) => [d.xAxis, d.label.formatter])).toEqual([
      [0.5, 'Lot HIVE-2611'],
    ])
  })
})

describe('a lot without display decimals or unit (U4b review)', () => {
  const bare = input({
    quantity: 'Value',
    unit: '',
    decimals: 0,
    lots: [{ lot: 'HIVE-2611', side: 'below', value: 0.15 }],
    readings: [reading('n1', '2026-10-02', 0.071), reading('n2', '2026-10-05', 0.163, outside)],
  })

  it('writes the limit with its own decimals, never rounded to 0', () => {
    expect(kitLimitNumber(0.15, null)).toBe('0.15')
    expect(kitLimitNumber(0.17, undefined)).toBe('0.17')
    expect(kitLimitNumber(0.9, null)).toBe('0.9')
    expect(kitLimitNumber(0.9, 3)).toBe('0.900')
    const spec = kitLimitChart(bare)
    const [line] = seriesNamed(spec, 'Kit limit (valid below 0.15)')
    expect(line.data[1].label.formatter).toBe('Kit limit 0.15')
    expect(spec.summary).toContain('Valid below 0.15 (kit limit).')
    const tooltip = (spec.option.tooltip as any).formatter({ dataIndex: 1, value: [1, 0] })
    // No unit: no trailing space or empty text after the limit.
    expect(tooltip).toContain('Outside the kit limit (must be below 0.15)<')
    expect(tooltip).not.toMatch(/0\.15 \)|\(\)/)
    expect(tooltip).toContain('Antigen positive control: 0.163<')
  })

  it('titles the axis with the quantity alone, never "Value ()"', () => {
    const spec = kitLimitChart(bare)
    expect((spec.option.yAxis as any).name).toBe('Value')
    expect(kitLimitChart(input()).option.yAxis).toMatchObject({ name: 'Optical density (OD)' })
    expect(spec.table.columns[1]!.label).toBe('Value')
    expect(spec.table.rows.map((row) => row[1])).toEqual(['0.071', '0.163'])
  })
})

describe('kitLimitRange: the limit and every reading, with 10% padding', () => {
  it.each([
    // [limits, readings]: an antigen positive control with a failure, and negative controls.
    [[0.9], [0.84, 1.61, 1.79]],
    [[0.17], [0.07, 0.094, 0.188]],
    [[0.15], [0.06, 0.163]],
    [[0.9], [2.0, 2.2]],
  ])('covers %j and %j with at least 10% of their span each side', (limits, values) => {
    const { min, max, step, decimals } = kitLimitRange(limits, values)
    const low = Math.min(...limits, ...values)
    const high = Math.max(...limits, ...values)
    const padding = (high - low) * 0.1
    expect(min).toBeLessThanOrEqual(Math.max(0, low - padding) + 1e-12)
    expect(max).toBeGreaterThanOrEqual(high + padding - 1e-12)
    // Round ends on the tick step, never below 0 for optical densities.
    expect(min).toBeGreaterThanOrEqual(0)
    expect(Math.abs(min / step - Math.round(min / step))).toBeLessThan(1e-9)
    expect(Math.abs(max / step - Math.round(max / step))).toBeLessThan(1e-9)
    expect(Number(step.toFixed(decimals))).toBe(step)
  })

  it.each([
    ['zero readings on a zero limit', [0], [0, 0]],
    ['all values equal', [0.9], [0.9, 0.9, 0.9]],
    ['a reading equal to the limit', [0.15], [0.06, 0.15]],
    ['a 0.900 limit with readings up to 4', [0.9], [0.84, 1.7, 4]],
    ['readings of 0 under a 0.150 limit', [0.15], [0, 0.07]],
  ])(
    '%s: finite ends, a positive interval, every value covered, never below 0',
    (_, limits, values) => {
      const { min, max, step, decimals } = kitLimitRange(limits, values)
      for (const bound of [min, max, step]) expect(Number.isFinite(bound)).toBe(true)
      expect(step).toBeGreaterThan(0)
      expect(max).toBeGreaterThan(min)
      expect(min).toBeGreaterThanOrEqual(0)
      for (const value of [...limits, ...values]) {
        expect(value).toBeGreaterThanOrEqual(min)
        expect(value).toBeLessThanOrEqual(max)
      }
      expect(Number.isInteger(decimals) && decimals >= 0).toBe(true)
    },
  )

  it('sets the axis to those ends with the step as its interval', () => {
    const spec = kitLimitChart(input())
    expect(spec.option.yAxis).toMatchObject({ min: 0.5, max: 2, interval: 0.5 })
  })
})

describe('kit limit words', () => {
  it('names the limit in the legend and on the line', () => {
    const lot = { lot: 'HIVE-2611', side: 'below', value: 0.15 } as const
    expect(kitLimitName(lot, 'OD', 3)).toBe('Kit limit (valid below 0.150 OD)')
    expect(kitLimitLabel(lot, 3)).toBe('Kit limit 0.150')
  })

  it('puts a control name in mid-sentence, keeping acronyms', () => {
    expect(controlInSentence('Antigen positive control')).toBe('antigen positive control')
    expect(controlInSentence('HIV positive control')).toBe('HIV positive control')
  })
})

import { describe, expect, it } from 'vitest'

/* eslint-disable @typescript-eslint/no-explicit-any -- tests read loosely typed ECharts options */
import { CHART_PALETTE, CHART_TOKENS } from './chartTokens'
import {
  NO_QC_READINGS_NOTE,
  qcViolationsChart,
  REJECT_NAME,
  REJECT_RULES_NOTE,
  WARNING_NAME,
} from './qcViolationsChart'

/*
 * QC rule violations by test (plan S2.8b: Haem/Chem "QC rule violations by
 * test"). Synthetic counts only.
 */

const spec = qcViolationsChart({
  categoryTitle: 'Test',
  bars: [
    { category: 'Glucose', readings: 60, rejections: 3, warnings: 2 },
    { category: 'Creatinine', readings: 0, rejections: 0, warnings: 0 },
    { category: 'Haemoglobin', readings: 58, rejections: 0, warnings: 0 },
  ],
})
const [rejections, warnings] = (spec.option.series as any[])!

describe('qcViolationsChart', () => {
  it('stacks reject-rule violations under 1-2s warnings, square-ended, with a 1px surface line', () => {
    expect(rejections.name).toBe(REJECT_NAME)
    expect(warnings.name).toBe(WARNING_NAME)
    expect(rejections.stack).toBe('violations')
    expect(warnings.stack).toBe('violations')
    expect(rejections.color).toBe(CHART_PALETTE[1])
    expect(warnings.color).toBe(CHART_PALETTE[4])
    expect(rejections.itemStyle).toMatchObject({
      borderColor: CHART_TOKENS.surface,
      borderWidth: 1,
      borderRadius: 0,
    })
    const legend = (spec.option.legend as any).data.map((item: any) => item.name)
    expect(legend).toEqual([REJECT_NAME, WARNING_NAME])
    expect((spec.option.legend as any).selectedMode).toBe(false)
  })

  it('draws real zeros where QC was run, and no bar where it was not', () => {
    expect(rejections.data).toEqual([3, null, 0])
    expect(warnings.data).toEqual([2, null, 0])
    expect(spec.notes).toEqual([REJECT_RULES_NOTE, 'No bar: no QC readings for that test.'])
  })

  it('counts on a whole-number axis from 0, with its unit', () => {
    expect(spec.option.yAxis).toMatchObject({
      name: 'Violations (count)',
      min: 0,
      minInterval: 1,
    })
    expect((spec.option.xAxis as any).name).toBe('Test')
  })

  it('gives the readings behind each bar in the tooltip and the data table', () => {
    const formatter = (spec.option.tooltip as any).formatter
    expect(formatter([{ dataIndex: 0 }])).toBe(
      '<div style="font-weight:600">Glucose</div><div>1-2s warnings: 2</div>' +
        '<div>Reject-rule violations: 3</div><div>QC readings: 60</div>',
    )
    expect(formatter([{ dataIndex: 1 }])).toContain('<div>No QC readings</div>')
    expect(spec.table.columns.map((column) => column.label)).toEqual([
      'Test',
      'QC readings (count)',
      'Reject-rule violations (count)',
      '1-2s warnings (count)',
    ])
    expect(spec.table.rows).toEqual([
      ['Glucose', '60', '3', '2'],
      ['Creatinine', '0', '–', '–'],
      ['Haemoglobin', '58', '0', '0'],
    ])
  })

  it('says when no test had a QC reading in the range', () => {
    const none = qcViolationsChart({
      categoryTitle: 'Test',
      bars: [{ category: 'Glucose', readings: 0, rejections: 0, warnings: 0 }],
    })
    expect(none.notes).toEqual([NO_QC_READINGS_NOTE])
  })
})

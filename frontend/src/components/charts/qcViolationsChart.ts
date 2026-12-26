import type { BarSeriesOption } from 'echarts/charts'

import {
  axisTitle,
  barLegendItem,
  categoryAxis,
  countSteps,
  formatValue,
  GRID,
  hoveredIndex,
  LEGEND,
  NO_VALUE,
  tooltipHtml,
  valueAxis,
  type ChartSpec,
} from './chartSpec'
import { CHART_PALETTE, CHART_TOKENS } from './chartTokens'

const BAR_MAX_WIDTH = 40

export interface QcViolationBar {
  /** "Glucose", "Haemoglobin". */
  category: string
  /** QC readings in the period; 0 means no QC was run, never "no violations". */
  readings: number
  /** Violations of reject rules (1-3s, 2-2s, R-4s, 4-1s, 10x, kit control mismatch). */
  rejections: number
  /** 1-2s warnings. */
  warnings: number
}

export interface QcViolationsChartInput {
  /** Title of the category axis: "Test". */
  categoryTitle: string
  bars: readonly QcViolationBar[]
}

export const REJECT_NAME = 'Reject-rule violations'
export const WARNING_NAME = '1-2s warnings'

/** The note under every QC violations chart: which rules count as reject rules. */
export const REJECT_RULES_NOTE =
  'Reject rules: 1-3s, 2-2s, R-4s, 4-1s, 10x and kit control mismatch. 1-2s is a warning. Counted per QC reading.'

/** The note when no test had a QC reading in the period. */
export const NO_QC_READINGS_NOTE = 'No QC readings in this range.'

/**
 * QC rule violations by category (plan S2.8b, Haem/Chem "QC rule violations
 * by test"): one stacked bar per test, reject-rule violations below and 1-2s
 * warnings above, separated by a 1px surface line; whole-number counts. A
 * test with no QC reading has no bar (never a zero: nothing was checked),
 * and a note says so. The table adds the readings behind each bar.
 */
export function qcViolationsChart(input: QcViolationsChartInput): ChartSpec {
  const { categoryTitle, bars } = input
  const checked = (bar: QcViolationBar) => bar.readings > 0
  const part = (
    name: string,
    colour: string,
    pick: (bar: QcViolationBar) => number,
  ): BarSeriesOption => ({
    name,
    type: 'bar',
    stack: 'violations',
    data: bars.map((bar) => (checked(bar) ? pick(bar) : null)),
    color: colour,
    itemStyle: {
      color: colour,
      borderColor: CHART_TOKENS.surface,
      borderWidth: 1,
      borderRadius: 0,
    },
    barMaxWidth: BAR_MAX_WIDTH,
  })

  const notes = bars.some(checked) ? [REJECT_RULES_NOTE] : [NO_QC_READINGS_NOTE]
  if (bars.some(checked) && bars.some((bar) => !checked(bar))) {
    notes.push(`No bar: no QC readings for that ${categoryTitle.toLowerCase()}.`)
  }

  const count = (value: number) => formatValue(value, 'count')

  return {
    option: {
      grid: { ...GRID },
      legend: {
        ...LEGEND,
        data: [barLegendItem(REJECT_NAME), barLegendItem(WARNING_NAME)],
      },
      tooltip: {
        trigger: 'axis',
        formatter: (params: unknown) => {
          const bar = bars[hoveredIndex(params)]
          if (!bar) return ''
          if (!checked(bar)) return tooltipHtml(bar.category, ['No QC readings'])
          return tooltipHtml(bar.category, [
            `${WARNING_NAME}: ${count(bar.warnings)}`,
            `${REJECT_NAME}: ${count(bar.rejections)}`,
            `QC readings: ${count(bar.readings)}`,
          ])
        },
      },
      xAxis: categoryAxis(
        'category',
        bars.map((bar) => bar.category),
        { name: categoryTitle },
      ),
      yAxis: valueAxis(axisTitle('Violations', 'count'), { min: 0, ...countSteps('count') }),
      series: [
        part(REJECT_NAME, CHART_PALETTE[1], (bar) => bar.rejections),
        part(WARNING_NAME, CHART_PALETTE[4], (bar) => bar.warnings),
      ],
    },
    table: {
      columns: [
        { label: categoryTitle },
        { label: axisTitle('QC readings', 'count'), numeric: true },
        { label: axisTitle(REJECT_NAME, 'count'), numeric: true },
        { label: axisTitle(WARNING_NAME, 'count'), numeric: true },
      ],
      rows: bars.map((bar) => [
        bar.category,
        count(bar.readings),
        checked(bar) ? count(bar.rejections) : NO_VALUE,
        checked(bar) ? count(bar.warnings) : NO_VALUE,
      ]),
    },
    notes,
  }
}

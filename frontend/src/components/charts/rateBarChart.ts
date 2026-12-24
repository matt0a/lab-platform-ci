import type { BarSeriesOption } from 'echarts/charts'

import { formatPercent } from '@/lib/format'

import {
  axisTitle,
  categoryAxis,
  formatValue,
  HOLLOW,
  hoveredIndex,
  legendAndGrid,
  barLegendItem,
  NO_DATA_NOTE,
  withNotesIfAny,
  NO_VALUE,
  tooltipHtml,
  valueAxis,
  type ChartSpec,
} from './chartSpec'
import { CHART_PALETTE, CHART_TOKENS } from './chartTokens'
import { LOW_CONFIDENCE_N } from './positivityChart'

const BAR_MAX_WIDTH = 40

export interface RateBar {
  /** "Dengue NS1 antigen", "Region 4". */
  category: string
  /** Results counted (n): eligible results for positivity, results for the abnormal rate. */
  denominator: number
  numerator: number
  /** Proportion 0–1 from the API; null when n = 0. */
  rate: number | null
  /** 95% Wilson interval, proportions 0–1; null when n = 0. */
  lower: number | null
  upper: number | null
}

export interface RateBarChartInput {
  /** The rate, sentence case: "Positivity", "Abnormal results". The axis adds "(%)". */
  seriesName: string
  /** What the numerator counts: "Positive", "Abnormal". */
  numeratorLabel: string
  /** What n counts: "Eligible results", "Results". */
  denominatorLabel: string
  /** Title of the category axis: "Test", "Region". */
  categoryTitle: string
  /** Draw the 95% interval as a vertical line on each bar (the dashboard config's `ci`). */
  ci: boolean
  bars: readonly RateBar[]
}

const percent = (proportion: number) => proportion * 100
const lowerFirst = (text: string) => text.charAt(0).toLowerCase() + text.slice(1)

/**
 * A rate by category (test, region): one bar per category in palette 1,
 * square ends. Where n = 0 there is no bar (never a zero bar); where n < 30
 * the bar is hollow and a note says why. With `ci`, the 95% Wilson interval
 * is a thin vertical line through each bar, in the text colour so it shows
 * on the filled bar too.
 */
export function rateBarChart(input: RateBarChartInput): ChartSpec {
  const { seriesName, numeratorLabel, denominatorLabel, categoryTitle, ci, bars } = input
  const colour = CHART_PALETTE[0]
  const nNoun = lowerFirst(denominatorLabel)
  const hasData = (bar: RateBar) => bar.denominator > 0 && bar.rate != null
  const lowConfidence = (bar: RateBar) => hasData(bar) && bar.denominator < LOW_CONFIDENCE_N
  const hasInterval = (bar: RateBar) => hasData(bar) && bar.lower != null && bar.upper != null

  const series: BarSeriesOption = {
    name: seriesName,
    type: 'bar',
    data: bars.map((bar) => {
      if (!hasData(bar)) return null
      const value = percent(bar.rate!)
      return lowConfidence(bar)
        ? { value, itemStyle: { color: CHART_TOKENS.surface, borderColor: colour, borderWidth: 2 } }
        : value
    }),
    color: colour,
    itemStyle: { color: colour, borderRadius: 0 },
    barMaxWidth: BAR_MAX_WIDTH,
    markLine: {
      silent: true,
      symbol: ['none', 'none'],
      animation: false,
      label: { show: false },
      lineStyle: { color: CHART_TOKENS.text, width: 1.5, type: 'solid' },
      data: ci
        ? bars.flatMap((bar, index) =>
            hasInterval(bar)
              ? [[{ coord: [index, percent(bar.lower!)] }, { coord: [index, percent(bar.upper!)] }]]
              : [],
          )
        : [],
    },
  }

  /*
   * ECharts sizes the axis to the bars only, not to markLine ends: an
   * interval above the tallest bar would be cut off or not drawn (Codex
   * S2.8b round 1, Wilson vector P1). With intervals, the axis reaches past
   * the highest upper bound, rounded up to a whole step (5 points up to 20%,
   * then 10), and never beyond 100%.
   */
  const intervalTop = Math.max(
    0,
    ...(ci ? bars.filter(hasInterval).map((bar) => percent(bar.upper!)) : []),
  )
  const step = intervalTop <= 20 ? 5 : 10
  const axisMax = intervalTop > 0 ? Math.min(100, Math.ceil(intervalTop / step) * step) : undefined

  // The tiles' rounding rule (formatPercent), as in the positivity table (S3.6).
  const rateText = (bar: RateBar) => formatPercent(bar.rate!)
  const intervalText = (bar: RateBar) =>
    hasInterval(bar) ? `${formatPercent(bar.lower!)} to ${formatPercent(bar.upper!)}` : NO_VALUE

  const notes: string[] = []
  if (ci && bars.some(hasInterval)) notes.push('Vertical lines show the 95% confidence interval.')
  if (bars.some(lowConfidence)) {
    notes.push(`${HOLLOW}, fewer than ${LOW_CONFIDENCE_N} ${nNoun}.`)
  }
  if (bars.some((bar) => !hasData(bar))) {
    notes.push(`No bar: no ${nNoun} for that ${lowerFirst(categoryTitle)}.`)
  }

  return {
    option: {
      ...legendAndGrid([barLegendItem(seriesName)]),
      tooltip: {
        trigger: 'axis',
        formatter: (params: unknown) => {
          const bar = bars[hoveredIndex(params)]
          if (!bar) return ''
          if (!hasData(bar)) return tooltipHtml(bar.category, [`No ${nNoun}`])
          return tooltipHtml(bar.category, [
            `${seriesName}: ${rateText(bar)}`,
            ...(ci ? [`95% confidence interval: ${intervalText(bar)}`] : []),
            `${denominatorLabel}: ${formatValue(bar.denominator, 'count')}${lowConfidence(bar) ? ' (low confidence)' : ''}`,
            `${numeratorLabel}: ${formatValue(bar.numerator, 'count')}`,
          ])
        },
      },
      xAxis: categoryAxis(
        'category',
        bars.map((bar) => bar.category),
        { name: categoryTitle },
      ),
      yAxis: valueAxis(axisTitle(seriesName, '%'), {
        min: 0,
        ...(axisMax === undefined ? {} : { max: axisMax }),
      }),
      series: [series],
    },
    table: withNotesIfAny({
      // The long headers may wrap, as in the positivity-by-week table (S3.6 browser review).
      columns: [
        { label: categoryTitle },
        { label: axisTitle(denominatorLabel, 'count'), numeric: true, wrapHeader: true },
        { label: axisTitle(numeratorLabel, 'count'), numeric: true },
        { label: axisTitle(seriesName, '%'), numeric: true },
        ...(ci ? [{ label: '95% confidence interval (%)', numeric: true, wrapHeader: true }] : []),
        { label: 'Note' },
      ],
      rows: bars.map((bar) => [
        bar.category,
        formatValue(bar.denominator, 'count'),
        hasData(bar) ? formatValue(bar.numerator, 'count') : NO_VALUE,
        hasData(bar) ? rateText(bar) : NO_VALUE,
        ...(ci ? [intervalText(bar)] : []),
        !hasData(bar) ? `No ${nNoun}` : lowConfidence(bar) ? 'Low confidence' : '',
      ]),
    }),
    notes: bars.some(hasData) ? notes : [NO_DATA_NOTE],
  }
}

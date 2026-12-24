import type { BarSeriesOption } from 'echarts/charts'

import {
  axisTitle,
  barLegendItem,
  bucketAxisTitle,
  bucketCell,
  bucketLong,
  categoryAxis,
  cell,
  countSteps,
  formatValue,
  GRID,
  HOLLOW,
  hoveredIndex,
  LEGEND,
  legendAndGrid,
  NO_DATA_NOTE,
  NO_VALUE,
  tooltipHtml,
  valueAxis,
  type Bucket,
  type ChartSpec,
  type ValueUnit,
} from './chartSpec'
import { CHART_PALETTE, CHART_TOKENS } from './chartTokens'

const BAR_MAX_WIDTH = 40

const lowerFirst = (text: string) => text.charAt(0).toLowerCase() + text.slice(1)

export interface Bar {
  category: string
  /** null is "no data" (a gap), never a zero. */
  value: number | null
  /** Coverage when the period is not complete ("6 of 7 days"); the bar is drawn hollow. */
  incomplete?: string
  /**
   * A part period at either end of the range (a part week, this week so far):
   * not plotted, stated under the chart and listed in the table. Give its
   * coverage in `incomplete`.
   */
  partial?: boolean
}

export interface BarChartInput {
  seriesName: string
  /** "Tests per week". */
  quantity: string
  unit: ValueUnit
  decimals?: number
  bucket: Bucket
  /** Title of the x-axis when `bucket` is `category` ("Test", "Region"). */
  categoryTitle?: string
  bars: readonly Bar[]
}

const withCoverage = (text: string, bar: Bar) =>
  bar.incomplete ? `${text} (${bar.incomplete})` : text

/** Counts by category or time bucket: one series, palette 1, square ends; incomplete bars hollow. */
export function barChart(input: BarChartInput): ChartSpec {
  const { seriesName, quantity, unit, decimals = 0, bucket, categoryTitle } = input
  const allBars = input.bars
  // Part periods are stated in words, not drawn as misleading short bars.
  const bars = allBars.filter((bar) => !bar.partial)
  const xTitle = bucketAxisTitle(bucket, categoryTitle)
  const colour = CHART_PALETTE[0]
  const series: BarSeriesOption = {
    name: seriesName,
    type: 'bar',
    data: bars.map((bar) =>
      bar.incomplete && bar.value != null
        ? {
            value: bar.value,
            itemStyle: { color: CHART_TOKENS.surface, borderColor: colour, borderWidth: 2 },
          }
        : bar.value,
    ),
    color: colour,
    itemStyle: { color: colour, borderRadius: 0 },
    barMaxWidth: BAR_MAX_WIDTH,
  }

  const notes: string[] = []
  if (bars.some((bar) => bar.incomplete)) {
    notes.push(`${HOLLOW}, incomplete periods; their totals are lower.`)
  }
  if (bars.some((bar) => bar.value == null)) notes.push('Gaps show periods with no data.')

  return {
    option: {
      ...legendAndGrid([barLegendItem(seriesName)]),
      tooltip: {
        trigger: 'axis',
        formatter: (params: unknown) => {
          const bar = bars[hoveredIndex(params)]
          if (!bar) return ''
          const value = bar.value == null ? 'no data' : formatValue(bar.value, unit, decimals)
          return tooltipHtml(withCoverage(bucketLong(bucket, bar.category), bar), [
            `${seriesName}: ${value}`,
          ])
        },
      },
      xAxis: categoryAxis(
        bucket,
        bars.map((bar) => bar.category),
        { name: xTitle },
      ),
      yAxis: valueAxis(axisTitle(quantity, unit), countSteps(unit)),
      series: [series],
    },
    table: {
      columns: [{ label: xTitle }, { label: axisTitle(seriesName, unit), numeric: true }],
      rows: allBars.map((bar) => [
        bar.partial
          ? `${bucketCell(bucket, bar.category)} (partial${bar.incomplete ? `, ${bar.incomplete}` : ''})`
          : withCoverage(bucketCell(bucket, bar.category), bar),
        cell(bar.value, decimals),
      ]),
    },
    notes: allBars.every((bar) => bar.value == null) ? [NO_DATA_NOTE] : notes,
    footnotes: allBars
      .filter((bar) => bar.partial)
      .map(
        (bar) =>
          `${withCoverage(bucketLong(bucket, bar.category), bar)}, not plotted: ${
            bar.value == null ? 'no data' : formatValue(bar.value, unit, decimals)
          }.`,
      ),
  }
}

export interface StackedBarChartInput {
  quantity: string
  unit: ValueUnit
  bucket: Bucket
  categoryTitle?: string
  categories: readonly string[]
  /** The parts, bottom of the stack first; at most six (the palette size). null is "no data". */
  series: readonly { name: string; values: readonly (number | null)[] }[]
}

/**
 * Parts of a whole per category or time bucket (used instead of pie and donut
 * charts). Segments are separated by a 1px surface-coloured line so adjacent
 * colours stay distinguishable. Missing parts stay missing: a stack with a
 * missing part has an incomplete total (said so in the tooltip, table and
 * notes), and a stack with every part missing is a gap, not "Total: 0".
 */
export function stackedBarChart(input: StackedBarChartInput): ChartSpec {
  const { quantity, unit, bucket, categoryTitle, categories, series } = input
  if (series.length > CHART_PALETTE.length) {
    throw new RangeError(`A stacked bar chart takes at most ${CHART_PALETTE.length} series`)
  }
  const xTitle = bucketAxisTitle(bucket, categoryTitle)
  const partValue = (part: (typeof series)[number], index: number) => part.values[index] ?? null
  const missingParts = (index: number) =>
    series.filter((part) => partValue(part, index) == null).map((part) => part.name)
  /** Sum of known parts; null when every part is missing. */
  const total = (index: number): number | null => {
    const known = series.map((part) => partValue(part, index)).filter((v): v is number => v != null)
    return known.length === 0 ? null : known.reduce((sum, v) => sum + v, 0)
  }
  const isPartial = (index: number) => total(index) != null && missingParts(index).length > 0
  const totalText = (index: number) => {
    const value = total(index)
    if (value == null) return 'no data'
    return isPartial(index)
      ? `${formatValue(value, unit)} (incomplete: no data for ${missingParts(index).join(', ')})`
      : formatValue(value, unit)
  }

  const bars: BarSeriesOption[] = series.map((part, partIndex) => ({
    name: part.name,
    type: 'bar',
    stack: 'total',
    // An incomplete stack is drawn hollow, outline only, in each part's colour.
    data: categories.map((_, index) => {
      const value = partValue(part, index)
      return value != null && isPartial(index)
        ? {
            value,
            itemStyle: {
              color: CHART_TOKENS.surface,
              borderColor: CHART_PALETTE[partIndex],
              borderWidth: 2,
            },
          }
        : value
    }),
    color: CHART_PALETTE[partIndex],
    itemStyle: {
      color: CHART_PALETTE[partIndex],
      borderColor: CHART_TOKENS.surface,
      borderWidth: 1,
      borderRadius: 0,
    },
    barMaxWidth: BAR_MAX_WIDTH,
  }))

  const notes: string[] = []
  const partial = categories.filter((_, index) => isPartial(index))
  if (partial.length > 0) {
    notes.push(
      `${HOLLOW}, incomplete stacks (${partial
        .map((c) => lowerFirst(bucketLong(bucket, c)))
        .join('; ')}): some parts have no data, so the total is lower.`,
    )
  }
  if (categories.some((_, index) => total(index) == null)) {
    notes.push(
      `Gaps show ${bucket === 'week' ? 'weeks' : bucket === 'day' ? 'days' : 'categories'} with no data.`,
    )
  }

  return {
    option: {
      grid: { ...GRID },
      legend: { ...LEGEND, data: series.map((part) => barLegendItem(part.name)) },
      tooltip: {
        trigger: 'axis',
        formatter: (params: unknown) => {
          const index = hoveredIndex(params)
          const category = categories[index]
          if (category == null) return ''
          const heading = bucketLong(bucket, category)
          if (total(index) == null) return tooltipHtml(heading, ['No data'])
          // Top of the stack first, as drawn.
          const lines = [...series].reverse().map((part) => {
            const value = partValue(part, index)
            return `${part.name}: ${value == null ? 'no data' : formatValue(value, unit)}`
          })
          lines.push(`Total: ${totalText(index)}`)
          return tooltipHtml(heading, lines)
        },
      },
      xAxis: categoryAxis(bucket, categories, { name: xTitle }),
      yAxis: valueAxis(axisTitle(quantity, unit), countSteps(unit)),
      series: bars,
    },
    table: {
      columns: [
        { label: xTitle },
        ...series.map((part) => ({ label: axisTitle(part.name, unit), numeric: true })),
        { label: axisTitle('Total', unit), numeric: true },
      ],
      rows: categories.map((category, index) => [
        bucketCell(bucket, category),
        ...series.map((part) => cell(partValue(part, index))),
        total(index) == null
          ? NO_VALUE
          : isPartial(index)
            ? `${cell(total(index))} (incomplete)`
            : cell(total(index)),
      ]),
    },
    notes: categories.every((_, index) => total(index) == null) ? [NO_DATA_NOTE] : notes,
  }
}

import type { LineSeriesOption } from 'echarts/charts'

import {
  axisTitle,
  bucketAxisTitle,
  bucketCell,
  bucketLong,
  categoryAxis,
  cell,
  formatValue,
  GRID,
  hoveredIndex,
  LEGEND,
  legendAndGrid,
  NEEDS_WHOLE_WEEK,
  NO_DATA_NOTE,
  tooltipHtml,
  valueAxis,
  type Bucket,
  type ChartSpec,
} from './chartSpec'
import { CHART_PALETTE } from './chartTokens'

export interface TurnaroundPoint {
  /** Period start, `yyyy-MM-dd`. */
  period: string
  /** Released results in the period (n). */
  results: number
  /** From the API, in minutes; null when no results were released. */
  medianMinutes: number | null
  p90Minutes: number | null
  /**
   * Set for a part period at either end of the range or the current one,
   * with its coverage ("3 of 7 days", "4 of 7 days, so far"): left off both
   * lines (S2.7 rule for weekly charts), stated under the chart, kept in the table.
   */
  partial?: string
}

export interface TurnaroundChartInput {
  bucket: Exclude<Bucket, 'category'>
  points: readonly TurnaroundPoint[]
  /**
   * Draw the P90 line (default). False when the P90 could not be loaded: the
   * median is drawn alone, and the P90 is left out of the tooltip and table.
   */
  p90?: boolean
}

export const MEDIAN_NAME = 'Median'
export const P90_NAME = '90th percentile (P90)'

const toHours = (minutes: number | null) => (minutes == null ? null : minutes / 60)

/**
 * Turnaround time (received to released): median and P90 lines in hours. The
 * two lines differ by colour and marker shape (circle, triangle); n = 0 is a
 * gap. Part periods (`partial`) are not plotted: stated under the chart and
 * listed in the table.
 */
export function turnaroundChart(input: TurnaroundChartInput): ChartSpec {
  const { bucket, p90 = true } = input
  const allPoints = input.points
  const points = allPoints.filter((point) => !point.partial)
  const hours = (point: TurnaroundPoint, minutes: number | null) =>
    point.results > 0 ? toHours(minutes) : null

  const line = (
    name: string,
    colour: string,
    symbol: string,
    pick: (point: TurnaroundPoint) => number | null,
  ): LineSeriesOption => ({
    name,
    type: 'line',
    data: points.map((point) => hours(point, pick(point))),
    color: colour,
    lineStyle: { color: colour, width: 2, type: 'solid' },
    itemStyle: { color: colour },
    symbol,
    symbolSize: 7,
    showSymbol: true,
    smooth: false,
    connectNulls: false,
  })

  const series = [
    line(MEDIAN_NAME, CHART_PALETTE[0], 'circle', (point) => point.medianMinutes),
    ...(p90 ? [line(P90_NAME, CHART_PALETTE[1], 'triangle', (point) => point.p90Minutes)] : []),
  ]

  const hoursText = (value: number | null) =>
    value == null ? 'no data' : formatValue(value, 'hours', 1)

  return {
    option: {
      ...(p90
        ? { grid: { ...GRID }, legend: { ...LEGEND, data: [MEDIAN_NAME, P90_NAME] } }
        : legendAndGrid([MEDIAN_NAME])),
      tooltip: {
        trigger: 'axis',
        formatter: (params: unknown) => {
          const point = points[hoveredIndex(params)]
          if (!point) return ''
          const heading = bucketLong(bucket, point.period)
          if (point.results === 0) return tooltipHtml(heading, ['No results released'])
          return tooltipHtml(heading, [
            `${MEDIAN_NAME}: ${hoursText(hours(point, point.medianMinutes))}`,
            ...(p90 ? [`${P90_NAME}: ${hoursText(hours(point, point.p90Minutes))}`] : []),
            `Results released: ${formatValue(point.results, 'count')}`,
          ])
        },
      },
      xAxis: categoryAxis(
        bucket,
        points.map((point) => point.period),
        { boundaryGap: false },
      ),
      yAxis: valueAxis(axisTitle('Turnaround', 'hours'), { min: 0 }),
      series,
    },
    table: {
      columns: [
        { label: bucketAxisTitle(bucket) },
        { label: 'Results released (count)', numeric: true },
        { label: axisTitle(MEDIAN_NAME, 'hours'), numeric: true },
        ...(p90 ? [{ label: axisTitle(P90_NAME, 'hours'), numeric: true }] : []),
      ],
      rows: allPoints.map((point) => [
        point.partial
          ? `${bucketCell(bucket, point.period)} (part ${bucket}, ${point.partial})`
          : bucketCell(bucket, point.period),
        formatValue(point.results, 'count'),
        cell(hours(point, point.medianMinutes), 1),
        ...(p90 ? [cell(hours(point, point.p90Minutes), 1)] : []),
      ]),
    },
    notes: !allPoints.some((point) => point.results > 0)
      ? [NO_DATA_NOTE]
      : points.some((point) => point.results === 0)
        ? [`Gaps show ${bucket === 'week' ? 'weeks' : 'days'} with no results released.`]
        : [],
    // Data, but only in part periods: no empty grid, a line saying why (S2.8b UI review).
    ...(points.length === 0 && allPoints.some((point) => point.results > 0)
      ? { textOnly: [NEEDS_WHOLE_WEEK] }
      : {}),
    footnotes: allPoints
      .filter((point) => point.partial)
      .map((point) => {
        const when = `${bucketLong(bucket, point.period)} (${point.partial})`
        if (point.results === 0) return `${when}, not plotted: no results released.`
        const figures = [
          `median ${hoursText(hours(point, point.medianMinutes))}`,
          ...(p90 ? [`${P90_NAME} ${hoursText(hours(point, point.p90Minutes))}`] : []),
        ]
        return `${when}, not plotted: ${figures.join(', ')}, from ${formatValue(point.results, 'count')} ${point.results === 1 ? 'result' : 'results'} released.`
      }),
  }
}

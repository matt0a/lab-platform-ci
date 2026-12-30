import type { LineSeriesOption } from 'echarts/charts'

import {
  axisTitle,
  bucketAxisTitle,
  bucketCell,
  bucketLong,
  categoryAxis,
  cell,
  countSteps,
  formatValue,
  hoveredIndex,
  legendAndGrid,
  lineLegendItem,
  NO_DATA_NOTE,
  NO_VALUE,
  tooltipHtml,
  valueAxis,
  type Bucket,
  type ChartSpec,
  type ValueUnit,
} from './chartSpec'
import { CHART_PALETTE, PREVIOUS_PERIOD_COLOUR } from './chartTokens'

export interface DatedValue {
  /** Period start, `yyyy-MM-dd` (Guyana calendar day; Monday for weeks). */
  date: string
  /** null draws a gap, never a zero. */
  value: number | null
  /**
   * Set when the value does not cover its whole period (a part week, missing
   * days, today so far): shown in brackets, "5 of 7 days", "16 Nov so far".
   * The point is drawn hollow.
   */
  incomplete?: string
}

export interface LineChartInput {
  /** Legend and tooltip name: "Tests completed". */
  seriesName: string
  /** What the y-axis measures, without the unit: "Tests per day". */
  quantity: string
  unit: ValueUnit
  decimals?: number
  bucket?: Exclude<Bucket, 'category'>
  points: readonly DatedValue[]
  /**
   * The comparison series, aligned by position with `points` (bucket 1 with
   * bucket 1). Drawn dashed in palette 6.
   */
  previous?: readonly DatedValue[]
  /** Tooltip and table name of the comparison: "Previous period", "Same weekdays, 5 weeks earlier". */
  previousName?: string
  /** Legend text of the comparison, may add its dates: "13 weeks earlier (20 May – 17 Aug)". */
  previousLegendLabel?: string
  /** Notes explaining incomplete points, gaps and so on; shown above the chart. */
  notes?: readonly string[]
  /** Notes about the comparison line only; kept even when the current period has no data. */
  comparisonNotes?: readonly string[]
  /**
   * Whether the whole range has no data. Defaults to "every plotted point is
   * null"; a caller that leaves values off the plot (part weeks) decides it
   * from the whole range instead.
   */
  noData?: boolean
}

/** Above this many points the line drops its markers (except hollow ones); the tooltip still shows each value. */
const MAX_POINTS_WITH_MARKERS = 31

/**
 * Line data with the markers a reader needs, whatever the series default:
 * - an incomplete point is hollow;
 * - an isolated point (no value either side) gets a solid marker, because a
 *   line with one point draws nothing;
 * - other points get a marker only when `markers` is on.
 * Missing values stay null: a gap, never a zero.
 */
export function markedData(
  values: readonly (DatedValue | undefined)[],
  markers: boolean,
): (number | null | { value: number; symbol: string; symbolSize?: number })[] {
  const has = (index: number) => values[index]?.value != null
  return values.map((point, index) => {
    if (point?.value == null) return null
    if (point.incomplete) return { value: point.value, symbol: 'emptyCircle', symbolSize: 7 }
    const isolated = !has(index - 1) && !has(index + 1)
    if (isolated) return { value: point.value, symbol: 'circle', symbolSize: 6 }
    return markers ? point.value : { value: point.value, symbol: 'none' }
  })
}

/** "Week starting 9 Nov 2026" in the middle of a sentence. */
const lowerFirst = (text: string) => text.charAt(0).toLowerCase() + text.slice(1)

const withCoverage = (text: string, point: DatedValue | undefined) =>
  point?.incomplete ? `${text} (${point.incomplete})` : text

/**
 * Trend over time, optionally against a comparison period (dashed, palette 6).
 * Incomplete points (part weeks, missing days, today so far) are hollow and
 * carry their coverage in the tooltip and table, never a plain total.
 */
export function lineChart(input: LineChartInput): ChartSpec {
  const {
    seriesName,
    quantity,
    unit,
    decimals = 0,
    bucket = 'day',
    points,
    previous,
    previousName = 'Previous period',
    previousLegendLabel = previousName,
    notes = [],
    comparisonNotes = [],
    noData = points.every((point) => point.value == null),
  } = input
  const dense = bucket === 'day' && points.length > MAX_POINTS_WITH_MARKERS
  const previousAt = (index: number) => previous?.[index]
  const previousPoints: (DatedValue | undefined)[] = points.map((_, index) => previousAt(index))

  const current: LineSeriesOption = {
    name: seriesName,
    type: 'line',
    data: markedData(points, !dense),
    color: CHART_PALETTE[0],
    lineStyle: { color: CHART_PALETTE[0], width: 2, type: 'solid' },
    itemStyle: { color: CHART_PALETTE[0] },
    symbol: 'circle',
    symbolSize: 6,
    showSymbol: true,
    smooth: false,
    connectNulls: false,
    z: 3,
  }

  const series: LineSeriesOption[] = [current]
  const legend = [lineLegendItem(seriesName, !dense)]
  if (previous) {
    series.push({
      name: previousLegendLabel,
      type: 'line',
      // No markers on ordinary comparison points, but hollow ones where a
      // comparison period is incomplete and solid ones where a value has no
      // neighbour to draw a line to (it would otherwise be invisible).
      data: markedData(previousPoints, false),
      color: PREVIOUS_PERIOD_COLOUR,
      lineStyle: { color: PREVIOUS_PERIOD_COLOUR, width: 2, type: 'dashed' },
      itemStyle: { color: PREVIOUS_PERIOD_COLOUR },
      symbol: 'circle',
      symbolSize: 6,
      showSymbol: true,
      smooth: false,
      connectNulls: false,
      z: 2,
    })
    legend.push(lineLegendItem(previousLegendLabel, false))
  }

  const valueText = (value: number | null) =>
    value == null ? 'no data' : formatValue(value, unit, decimals)

  return {
    option: {
      ...legendAndGrid(legend),
      tooltip: {
        trigger: 'axis',
        formatter: (params: unknown) => {
          const index = hoveredIndex(params)
          const point = points[index]
          if (!point) return ''
          const lines = [`${seriesName}: ${valueText(point.value)}`]
          const before = previousAt(index)
          if (before) {
            const when = withCoverage(lowerFirst(bucketLong(bucket, before.date)), before)
            lines.push(`${previousName}, ${when}: ${valueText(before.value)}`)
          }
          return tooltipHtml(withCoverage(bucketLong(bucket, point.date), point), lines)
        },
      },
      xAxis: categoryAxis(
        bucket,
        points.map((point) => point.date),
        { boundaryGap: false },
      ),
      yAxis: valueAxis(axisTitle(quantity, unit), countSteps(unit)),
      series,
    },
    table: {
      columns: [
        { label: bucketAxisTitle(bucket) },
        { label: axisTitle(seriesName, unit), numeric: true },
        ...(previous
          ? [
              { label: `${previousName}: ${bucketAxisTitle(bucket).toLowerCase()}` },
              { label: axisTitle(previousName, unit), numeric: true },
            ]
          : []),
      ],
      rows: points.map((point, index) => {
        const row = [
          withCoverage(bucketCell(bucket, point.date), point),
          cell(point.value, decimals),
        ]
        if (previous) {
          const before = previousAt(index)
          row.push(before ? withCoverage(bucketCell(bucket, before.date), before) : NO_VALUE)
          row.push(cell(before?.value ?? null, decimals))
        }
        return row
      }),
    },
    // With no data, one note says so (the per-gap notes would repeat it); the
    // comparison's own notes stay when the comparison has values.
    notes: noData
      ? [NO_DATA_NOTE, ...(previous?.some((point) => point.value != null) ? comparisonNotes : [])]
      : [...notes, ...comparisonNotes],
  }
}

import type { LineSeriesOption } from 'echarts/charts'

import { formatPercent } from '@/lib/format'

import {
  bucketAxisTitle,
  bucketCell,
  bucketLong,
  categoryAxis,
  formatValue,
  GRID,
  HOLLOW,
  hoveredIndex,
  LEGEND,
  NEEDS_WHOLE_WEEK,
  NO_DATA_NOTE,
  withNotesIfAny,
  NO_VALUE,
  tooltipHtml,
  valueAxis,
  type Bucket,
  type ChartSpec,
} from './chartSpec'
import { BAND_OPACITY, CHART_PALETTE } from './chartTokens'

/** Below this many tests a rate is marked low confidence (lab-qc-statistics). */
export const LOW_CONFIDENCE_N = 30

export interface PositivityPoint {
  /** Period start, `yyyy-MM-dd`. */
  period: string
  /** Tests in the period (n). */
  tests: number
  positives: number
  /** Proportion 0–1 from the API; null when n = 0. */
  rate: number | null
  /** 95% Wilson interval, proportions 0–1; null when n = 0. */
  lower: number | null
  upper: number | null
  /**
   * Set for a part period at either end of the range (a part week, this week
   * so far), with its coverage: "3 of 7 days", "4 of 7 days, so far". Like
   * the weekly volume chart (S2.7), it is not plotted (a two-day week's wide
   * interval would stretch the axis), but stated under the chart and listed
   * in the table.
   */
  partial?: string
}

export interface PositivityChartInput {
  /** "Dengue NS1". */
  testName: string
  /** Legend and tooltip name of the rate; default "<testName> positivity". */
  seriesName?: string
  /**
   * What n counts, plural and sentence case; default "Tests". The dashboard
   * says "Eligible results": positivity leaves equivocal results out.
   */
  countLabel?: string
  bucket: Exclude<Bucket, 'category'>
  points: readonly PositivityPoint[]
}

export const BAND_NAME = '95% confidence interval'
/** Invisible base of the stacked band; not in the legend or tooltip. */
const BAND_BASE_ID = 'ci-lower'

const MARKER_SIZE = 7

const percent = (proportion: number) => proportion * 100

/**
 * Positivity rate with its 95% Wilson interval as a light band (series colour
 * at 15% opacity). Where n = 0 the rate and band are suppressed (a gap, never a
 * zero); where n < 30 the marker is hollow and a note explains it. Part
 * periods (`partial`) are stated under the chart and listed in the table,
 * not plotted.
 */
export function positivityChart(input: PositivityChartInput): ChartSpec {
  const { testName, bucket, countLabel = 'Tests' } = input
  const allPoints = input.points
  const points = allPoints.filter((point) => !point.partial)
  const rateName = input.seriesName ?? `${testName} positivity`
  const nNoun = countLabel.charAt(0).toLowerCase() + countLabel.slice(1)
  const colour = CHART_PALETTE[0]
  const unit = bucket === 'week' ? 'week' : 'day'
  const hasData = (point: PositivityPoint) => point.tests > 0 && point.rate != null
  const lowConfidence = (point: PositivityPoint) => hasData(point) && point.tests < LOW_CONFIDENCE_N
  const bandOk = (point: PositivityPoint) =>
    hasData(point) && point.lower != null && point.upper != null

  const bandBase: LineSeriesOption = {
    id: BAND_BASE_ID,
    type: 'line',
    stack: 'ci',
    data: points.map((point) => (bandOk(point) ? percent(point.lower!) : null)),
    lineStyle: { opacity: 0 },
    symbol: 'none',
    silent: true,
    connectNulls: false,
    z: 1,
  }

  const band: LineSeriesOption = {
    name: BAND_NAME,
    type: 'line',
    stack: 'ci',
    data: points.map((point) => (bandOk(point) ? percent(point.upper! - point.lower!) : null)),
    lineStyle: { opacity: 0 },
    areaStyle: { color: colour, opacity: BAND_OPACITY },
    color: colour,
    symbol: 'none',
    silent: true,
    connectNulls: false,
    z: 1,
  }

  /** Points whose band has no width: no usable interval on either side. */
  const isolated = points.flatMap((point, index) =>
    bandOk(point) &&
    (index === 0 || !bandOk(points[index - 1])) &&
    (index === points.length - 1 || !bandOk(points[index + 1]))
      ? [index]
      : [],
  )

  const rate: LineSeriesOption = {
    name: rateName,
    type: 'line',
    data: points.map((point) =>
      hasData(point)
        ? {
            value: percent(point.rate!),
            symbol: lowConfidence(point) ? 'emptyCircle' : 'circle',
          }
        : null,
    ),
    color: colour,
    lineStyle: { color: colour, width: 2, type: 'solid' },
    itemStyle: { color: colour },
    symbolSize: MARKER_SIZE,
    showSymbol: true,
    smooth: false,
    connectNulls: false,
    z: 3,
    // A point with no neighbouring interval has a zero-width band: draw its
    // interval as a vertical bar instead.
    markLine: {
      silent: true,
      symbol: ['none', 'none'],
      animation: false,
      label: { show: false },
      lineStyle: { color: colour, width: 2, type: 'solid' },
      data: isolated.map((index) => [
        { coord: [index, percent(points[index].lower!)] },
        { coord: [index, percent(points[index].upper!)] },
      ]),
    },
  }

  const notes: string[] = []
  if (points.some(lowConfidence)) {
    notes.push(`${HOLLOW}, fewer than ${LOW_CONFIDENCE_N} ${nNoun} that ${unit}.`)
  }
  if (points.some((point) => !hasData(point))) {
    notes.push(`Gaps show ${unit}s with no ${nNoun}.`)
  }
  if (isolated.length > 0) {
    notes.push(
      `Vertical bars show the 95% confidence interval for ${unit}s with no neighbouring data.`,
    )
  }

  // The tiles' rule (formatPercent): a table never reads 41.4% under a 41.5% tile (S3.6).
  const rateText = (point: PositivityPoint) => formatPercent(point.rate!)
  const intervalText = (point: PositivityPoint) =>
    bandOk(point) ? `${formatPercent(point.lower!)} to ${formatPercent(point.upper!)}` : NO_VALUE

  return {
    option: {
      grid: { ...GRID },
      legend: {
        ...LEGEND,
        data: [
          { name: rateName },
          { name: BAND_NAME, icon: 'rect', itemStyle: { color: colour, opacity: BAND_OPACITY } },
        ],
      },
      tooltip: {
        trigger: 'axis',
        formatter: (params: unknown) => {
          const point = points[hoveredIndex(params)]
          if (!point) return ''
          const heading = bucketLong(bucket, point.period)
          if (!hasData(point)) return tooltipHtml(heading, [`No ${nNoun}`])
          const lines = [
            `${rateName}: ${rateText(point)}`,
            `${BAND_NAME}: ${intervalText(point)}`,
            `${countLabel}: ${formatValue(point.tests, 'count')}${lowConfidence(point) ? ' (low confidence)' : ''}`,
          ]
          return tooltipHtml(heading, lines)
        },
      },
      xAxis: categoryAxis(
        bucket,
        points.map((point) => point.period),
        { boundaryGap: false },
      ),
      yAxis: valueAxis('Positivity (%)', { min: 0 }),
      series: [bandBase, band, rate],
    },
    table: withNotesIfAny({
      // The two long headers may wrap, so the table fits 1366×768 without scrolling sideways
      // (Note cells wrap too; S3.6 browser review).
      columns: [
        { label: bucketAxisTitle(bucket) },
        { label: `${countLabel} (count)`, numeric: true, wrapHeader: true },
        { label: 'Positive (count)', numeric: true },
        { label: 'Positivity (%)', numeric: true },
        { label: '95% confidence interval (%)', numeric: true, wrapHeader: true },
        { label: 'Note' },
      ],
      rows: allPoints.map((point) => [
        point.partial
          ? `${bucketCell(bucket, point.period)} (part ${unit}, ${point.partial})`
          : bucketCell(bucket, point.period),
        formatValue(point.tests, 'count'),
        hasData(point) ? formatValue(point.positives, 'count') : NO_VALUE,
        hasData(point) ? rateText(point) : NO_VALUE,
        intervalText(point),
        !hasData(point) ? `No ${nNoun}` : lowConfidence(point) ? 'Low confidence' : '',
      ]),
    }),
    notes: allPoints.some(hasData) ? notes : [NO_DATA_NOTE],
    // Data, but only in part periods: no empty grid, a line saying why (S2.8b UI review).
    ...(points.length === 0 && allPoints.some(hasData) ? { textOnly: [NEEDS_WHOLE_WEEK] } : {}),
    footnotes: allPoints
      .filter((point) => point.partial)
      .map((point) => {
        const when = `${bucketLong(bucket, point.period)} (${point.partial})`
        if (!hasData(point)) return `${when}, not plotted: no ${nNoun}.`
        const interval = bandOk(point) ? ` (95% confidence interval ${intervalText(point)})` : ''
        return `${when}, not plotted: ${rateText(point)}${interval} from ${formatValue(point.tests, 'count')} ${point.tests === 1 ? nNoun.replace(/s$/, '') : nNoun}.`
      }),
  }
}

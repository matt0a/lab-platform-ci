import type { LineSeriesOption, ScatterSeriesOption } from 'echarts/charts'

import { formatDate, formatDateRange, formatDateTime, formatDayMonth } from '@/lib/format'
import { guyanaToday } from '@/lib/timeRange'

import {
  axisTitle,
  chartNumber,
  decimalsByLot,
  storedDecimals,
  storedNumber,
  withUnit,
  lotPrecision,
  zScoreText,
  MINUS,
  GRID,
  hoveredIndex,
  LEGEND,
  tooltipHtml,
  valueAxis,
  type ChartGeometry,
  type ChartPlacement,
  type ChartSpec,
} from './chartSpec'
import { CHART_PALETTE, CHART_TOKENS } from './chartTokens'
import {
  LABEL_HEIGHT_PX,
  labelWidth,
  layoutRuleLabels,
  type Box,
  type LabelKind,
  type HLine,
  type Marker,
  type Segment as LineSegment,
  type VLine,
} from './ruleLabelLayout'

/*
 * Levey-Jennings chart (ui-standards "Charts", lab-qc-statistics "Westgard
 * rules"): control readings in run order against the lot's target mean and
 * ±1/2/3 SD. Reject rules win over the 1-2s warning for the marker; the label
 * lists every rule the reading broke.
 */

export interface QcLot {
  lot: string
  /** Lab-set target mean and SD for this lot and level. */
  mean: number
  sd: number
}

export interface QcReading {
  id: string
  /** UTC instant of the run. */
  measuredAt: string
  value: number
  lot: string
  /** Westgard rules this reading completed, as stored by the API ("1-2s", "2-2s"). */
  rules: readonly string[]
  /**
   * The z-score as the API computed it (full precision, against the lot's
   * targets). Shown as given; only when absent is it computed here.
   */
  z?: number
  /** The verdict of the reading's run (all of its levels), when known. */
  runStatus?: RunStatus
  /** The run's review: NONE, OPEN (needs a corrective action) or CLOSED. */
  reviewState?: ReviewState
  /** The run's review is OPEN again after a corrective action closed it (a later reject rule). */
  reopened?: boolean
}

export type RunStatus = 'ACCEPTED' | 'WARNING' | 'REJECTED'
export type ReviewState = 'NONE' | 'OPEN' | 'CLOSED'

export interface LeveyJenningsInput {
  /** "Glucose". */
  analyte: string
  /** "Level 2". */
  levelName: string
  unit: string
  /** Display precision of the analyte (glucose 1). */
  decimals: number
  /**
   * Decimals of each lot's values (by lot name), from all of the lot's
   * readings, so a value reads the same on every page and period (S2.9a UI
   * review, round 4). Without it, the readings drawn decide.
   */
  lotDecimals?: ReadonlyMap<string, number>
  lots: readonly QcLot[]
  /** In run order. */
  readings: readonly QcReading[]
  /**
   * First day of the chart's time range (`yyyy-MM-dd`, Guyana). The x-axis
   * starts at the first reading, so when that falls on a later day a note
   * says so: "Readings start 26 May 2026." (S2.16).
   */
  rangeFirstDay?: string
}

/** "Readings start 26 May 2026." */
export function readingsStartNote(firstReadingAt: string): string {
  return `Readings start ${formatDate(firstReadingAt)}.`
}

/** Westgard rules that reject a run, in display order. */
export const REJECT_RULES = ['1-3s', '2-2s', 'R-4s', '4-1s', '10x'] as const
/** Rules that only warn. */
export const WARNING_RULES = ['1-2s'] as const

export type Severity = 'reject' | 'warning' | 'none'

/**
 * Severity and label of a reading's rules. Any rule that is not a warning
 * counts as reject (an unknown rule must not look harmless). The label lists
 * reject rules first, then warnings: "2-2s, 1-2s".
 */
export function classifyRules(rules: readonly string[]): { severity: Severity; label: string } {
  const warnings = rules.filter((rule) => (WARNING_RULES as readonly string[]).includes(rule))
  const rejects = rules
    .filter((rule) => !(WARNING_RULES as readonly string[]).includes(rule))
    .sort((a, b) => rank(a) - rank(b))
  const severity: Severity =
    rejects.length > 0 ? 'reject' : warnings.length > 0 ? 'warning' : 'none'
  return { severity, label: [...rejects, ...warnings].join(', ') }
}

const OUTCOME: Readonly<Record<Severity, string>> = {
  reject: 'Reject',
  warning: 'Warning',
  none: 'Pass',
}

function rank(rule: string): number {
  const index = (REJECT_RULES as readonly string[]).indexOf(rule)
  return index === -1 ? REJECT_RULES.length : index
}

export const READINGS_NAME = 'Control readings'
export const MEAN_NAME = 'Mean'
export const REJECT_NAME = 'Reject rule'
export const WARNING_NAME = 'Warning rule (1-2s)'
export const LOT_CHANGE_NAME = 'Lot change'
export const REOPENED_NAME = 'Reopened review (ring)'
/** The shaded, labelled stretches of flagged runs (not a legend entry: the label says what it is). */
export const STREAK_NAME = 'Rule stretch'
/** The rule labels, placed once the chart is laid out (not a legend entry). */
export const RULE_LABELS_NAME = 'Rule labels'
export const RULE_LABELS_ID = 'rule-labels'
/** Shown under the chart only when some rule labels found no clear position. */
export function leftOffNote(count: number): string {
  return count === 1
    ? '1 rule label is left off where it would overlap; every rule break is in the Readings table.'
    : `${count} rule labels are left off where they would overlap; every rule break is in the Readings table.`
}

/** Dash patterns (px on, px off). ±3 SD uses a long dash so it differs from ±2 SD by more than colour. */
export const DASH: number[] = [4, 4]
export const LONG_DASH: number[] = [10, 4]

/** The SD limit lines: style per ui-standards reference.md "QC lines". */
export const LIMITS = [
  {
    k: 0,
    name: MEAN_NAME,
    colour: CHART_TOKENS.text,
    labelColour: CHART_TOKENS.text,
    type: 'solid',
    width: 1,
  },
  {
    k: 1,
    name: '±1 SD',
    colour: CHART_TOKENS.borderStrong,
    labelColour: CHART_TOKENS.muted,
    type: DASH,
    width: 1,
  },
  {
    k: 2,
    name: '±2 SD',
    colour: CHART_TOKENS.warning,
    labelColour: CHART_TOKENS.warning,
    type: DASH,
    width: 1,
  },
  {
    k: 3,
    name: '±3 SD',
    colour: CHART_TOKENS.error,
    labelColour: CHART_TOKENS.error,
    type: LONG_DASH,
    width: 1,
  },
] as const

/** The reject marker, shared with the kit limit chart (S3.13 U4b2). */
export const REJECT_MARKER = { symbol: 'diamond', size: 13, colour: CHART_TOKENS.error } as const
const WARNING_MARKER = { symbol: 'triangle', size: 12, colour: CHART_TOKENS.warning } as const
const READING_MARKER_SIZE = 5
const SEVERITY_COLOUR: Readonly<Record<Severity, string>> = {
  reject: CHART_TOKENS.error,
  warning: CHART_TOKENS.warning,
  none: CHART_TOKENS.error,
}
/** Labels are placed in this order: reject rules first, then warnings, then Reopened. */
const SEVERITY_ORDER: Readonly<Record<Severity, number>> = { reject: 0, warning: 1, none: 2 }
/** A ring around every reading of a reopened run, wider than the rule markers it surrounds. */
export const REOPENED_RING = { size: 22, colour: CHART_TOKENS.error } as const

/** Flagged runs in a row labelled once for the whole stretch (S2.9a: the glucose shift). */
const MIN_STREAK = 3

/**
 * A white halo round every rule label, so a label stays readable where it
 * crosses a limit line or the readings line (S2.9a UI review).
 */
export const LABEL_HALO = { textBorderColor: CHART_TOKENS.surface, textBorderWidth: 3 } as const

/** A stretch of flagged runs is shaded lightly in the reject colour, behind everything. */
const STREAK_SHADE_OPACITY = 0.08

/** Room on the right for the "+2 SD 15.8" labels. */
const RIGHT_LABEL_SPACE = 96

interface Segment {
  lot: QcLot
  first: number
  last: number
}

/** Consecutive readings of the same lot; a lot change starts a new segment. */
function segments(input: LeveyJenningsInput): Segment[] {
  const lots = new Map(input.lots.map((lot) => [lot.lot, lot]))
  const result: Segment[] = []
  input.readings.forEach((reading, index) => {
    const lot = lots.get(reading.lot)
    if (!lot) throw new RangeError(`No targets for QC lot ${reading.lot}`)
    if (!(lot.sd > 0)) throw new RangeError(`QC lot ${lot.lot} has no usable SD`)
    const current = result.at(-1)
    if (current && current.lot.lot === reading.lot) current.last = index
    else result.push({ lot, first: index, last: index })
  })
  return result
}

/** At most this many run labels on the x-axis. */
const MAX_RUN_LABELS = 12

/** Whole run numbers to label: every run, or every k-th so at most 12 labels fit. */
export function runTicks(runs: number): number[] {
  const step = Math.max(1, Math.ceil(runs / MAX_RUN_LABELS))
  return Array.from({ length: Math.ceil(runs / step) }, (_, i) => i * step)
}

/** First and last index of each stretch of at least `minLength` flagged runs in a row. */
export function violationStretches(
  flagged: readonly boolean[],
  minLength = MIN_STREAK,
): { first: number; last: number }[] {
  const result: { first: number; last: number }[] = []
  let start = 0
  for (let index = 0; index <= flagged.length; index++) {
    if (index < flagged.length && flagged[index]) continue
    if (index - start >= minLength) result.push({ first: start, last: index - 1 })
    start = index + 1
  }
  return result
}

/**
 * Readings that belong to a stretch of at least three flagged readings in a
 * row (a 4-1s or 10x shift flags every reading from the 4th or 10th on).
 * Their markers stay; their rule names are written once, horizontally, above
 * the stretch ("4-1s, 10x: 24 Oct – 5 Nov"), since a label per marker would
 * run into its neighbours.
 */
export function violationStreaks(flagged: readonly boolean[], minLength = MIN_STREAK): boolean[] {
  const result = flagged.map(() => false)
  for (const { first, last } of violationStretches(flagged, minLength)) {
    result.fill(true, first, last + 1)
  }
  return result
}

const RUN_STATUS_WORDS: Readonly<Record<RunStatus, string>> = {
  ACCEPTED: 'accepted',
  WARNING: 'warning',
  REJECTED: 'rejected',
}

/** "Run rejected, review open", "Run rejected, review reopened", "Run accepted". */
export function runVerdictText(reading: QcReading): string | null {
  if (!reading.runStatus) return null
  const review = reading.reopened
    ? ', review reopened'
    : reading.reviewState === 'OPEN'
      ? ', review open'
      : reading.reviewState === 'CLOSED'
        ? ', review closed'
        : ''
  return `Run ${RUN_STATUS_WORDS[reading.runStatus]}${review}`
}

/**
 * The label of a stretch of flagged runs: every rule broken in it (reject
 * rules first) and its Guyana dates, "4-1s, 10x: 24 Oct – 5 Nov".
 */
export function stretchLabel(readings: readonly QcReading[], first: number, last: number): string {
  const rules = [...new Set(readings.slice(first, last + 1).flatMap((reading) => reading.rules))]
  const dates = formatDateRange(readings[first].measuredAt, readings[last].measuredAt, {
    withYear: false,
  })
  return `${classifyRules(rules).label}: ${dates}`
}

/**
 * Decimals for a lot's limit labels: the chart's, or as many as the lot's SD
 * needs (at most 3), so a small SD reads exactly, "+1 SD 2.62" and
 * "−1 SD 2.38", not 2.6 and 2.4 (S2.15b UI review).
 */
export function limitDecimals(sd: number, decimals: number): number {
  for (let places = decimals; places < 3; places += 1) {
    if (Math.abs(Number(sd.toFixed(places)) - sd) < 1e-9) return places
  }
  return Math.max(decimals, 3)
}

/**
 * Decimals for a lot's target SD written out ("SD 0.030" for creatinine): one
 * more than the chart's or as many as the SD needs, and never fewer than it
 * was set with, so a stored target is never rounded. The chart's Targets note
 * and the QC entry hint both use it, so the two read alike (S3.6).
 */
export function targetSdDecimals(sd: number, decimals: number): number {
  return Math.max(decimals + 1, limitDecimals(sd, decimals), storedDecimals(sd))
}

/**
 * Decimals for a lot's targets in the chart's Targets note: the mean with the
 * limit labels' decimals ("mean 2.50", as "Mean 2.50" on the chart; S2.15b UI
 * review) and never fewer than it was set with; the SD as `targetSdDecimals`.
 */
export function targetDecimals(
  mean: number,
  sd: number,
  decimals: number,
): { mean: number; sd: number } {
  return {
    mean: Math.max(limitDecimals(sd, decimals), storedDecimals(mean)),
    sd: targetSdDecimals(sd, decimals),
  }
}

function limitLabel(k: number, sign: 1 | -1, value: string): string {
  if (k === 0) return `Mean ${value}`
  return `${sign > 0 ? '+' : MINUS}${k} SD ${value}`
}

export function leveyJenningsChart(input: LeveyJenningsInput): ChartSpec {
  const { analyte, levelName, unit, decimals, readings } = input
  const parts = segments(input)
  const lotOf = (index: number) => parts.find((p) => index >= p.first && index <= p.last)!.lot
  // The API's z-score where given, so the chart, its table and the page's tables agree.
  const zOf = (index: number) => {
    const given = readings[index].z
    if (given !== undefined) return given
    const lot = lotOf(index)
    return (readings[index].value - lot.mean) / lot.sd
  }
  const inSegment = (part: Segment, index: number) => index >= part.first && index <= part.last

  const series: (LineSeriesOption | ScatterSeriesOption)[] = []

  /*
   * The x-axis is the run number (0, 1, 2, ...), labelled with each run's
   * date. Each lot's limit lines run from half a run before its first reading
   * to half a run after its last, so a lot with a single reading still has
   * visible mean and SD lines, and a lot change falls between two runs.
   */
  const start = (part: Segment) => part.first - 0.5
  const end = (part: Segment) => part.last + 0.5
  /*
   * Only the current (last) lot's lines are labelled, outside the plot on the
   * right. Earlier lots' lines step at the lot change with no label inside the
   * plot, where labels would collide with rule labels and the readings line
   * (S2.9a UI review, round 2); the Targets note above the chart gives every
   * lot's mean and SD.
   */

  // SD limit lines: one series per lot, sign and limit; same-named series share a legend entry.
  parts.forEach((part, partIndex) => {
    const isLast = partIndex === parts.length - 1
    for (const limit of LIMITS) {
      for (const sign of limit.k === 0 ? ([1] as const) : ([1, -1] as const)) {
        const level = part.lot.mean + sign * limit.k * part.lot.sd
        // The last lot's lines carry their label on the right: "+2 SD 16.1".
        const label = {
          show: true,
          position: 'right' as const,
          distance: 6,
          formatter: limitLabel(
            limit.k,
            sign,
            chartNumber(level, limitDecimals(part.lot.sd, decimals)),
          ),
          color: limit.labelColour,
          fontSize: 12,
          // Labels inherit the item opacity, which is 0 for the hidden symbol.
          opacity: 1,
        }
        series.push({
          name: limit.name,
          type: 'line',
          data: [
            [start(part), level],
            isLast ? { value: [end(part), level], label } : [end(part), level],
          ],
          color: limit.colour,
          lineStyle: { color: limit.colour, type: limit.type, width: limit.width },
          // ECharts hangs item labels on symbols: a 1px transparent one.
          symbol: 'circle',
          symbolSize: 1,
          showSymbol: true,
          itemStyle: { color: limit.colour, opacity: 0 },
          silent: true,
          tooltip: { show: false },
          // The value labels sit right of the plot area; do not clip them away.
          clip: false,
          z: 1,
        })
      }
    }
  })

  // Readings: a thin connecting line per lot (sequences reset at a lot change).
  for (const part of parts) {
    series.push({
      name: READINGS_NAME,
      type: 'line',
      data: readings.flatMap((reading, index) =>
        inSegment(part, index) ? [[index, reading.value]] : [],
      ),
      color: CHART_PALETTE[0],
      lineStyle: { color: CHART_PALETTE[0], width: 1, type: 'solid' },
      itemStyle: { color: CHART_PALETTE[0], opacity: 1 },
      symbol: 'circle',
      symbolSize: 5,
      showSymbol: true,
      smooth: false,
      z: 2,
    })
  }

  // Violation markers, drawn over the readings. Their labels are placed once the chart is
  // laid out (see `place` below), in the "rule labels" series.
  const classified = readings.map((reading) => classifyRules(reading.rules))
  const flagged = classified.map((c) => c.severity !== 'none')
  const streaks = violationStreaks(flagged)
  // In a stretch the markers carry no label of their own: the stretch is labelled once.
  const labelText = (index: number) =>
    readings[index].reopened ? `${classified[index].label} (reopened)` : classified[index].label
  /**
   * The label drawn on the chart: a rejected reading shows only its reject
   * rules ("2-2s"); the 1-2s it also broke is in the tooltip, the tables and
   * the summary (S2.9a UI review, round 4; D57).
   */
  const chartLabelText = (index: number) => {
    const rejects = readings[index].rules.filter((rule) => rule !== '1-2s')
    const text = rejects.length > 0 ? classifyRules(rejects).label : classified[index].label
    return readings[index].reopened ? `${text} (reopened)` : text
  }
  const markers = (severity: Severity) =>
    readings.flatMap((reading, index) =>
      classified[index].severity === severity
        ? [{ value: [index, reading.value], name: labelText(index) }]
        : [],
    )
  for (const [name, marker, severity] of [
    [REJECT_NAME, REJECT_MARKER, 'reject'],
    [WARNING_NAME, WARNING_MARKER, 'warning'],
  ] as const) {
    series.push({
      name,
      type: 'scatter',
      data: markers(severity),
      color: marker.colour,
      // Scatter series default to 80% opacity, which would fade the marker and
      // its label below 4.5:1; both are fully opaque.
      itemStyle: { color: marker.colour, opacity: 1 },
      symbol: marker.symbol,
      symbolSize: marker.size,
      label: { show: false },
      z: 4,
    })
  }

  /*
   * Stretches of three or more flagged runs (the glucose shift): a light
   * shade behind the stretch, labelled once, horizontally, at the bottom of the
   * plot (top for a stretch below the mean) with every rule broken in it and
   * its dates: "4-1s, 10x: 24 Oct – 5 Nov".
   */
  const stretches = violationStretches(flagged)
  /** Most of the stretch's readings lie above the mean. */
  const stretchAbove = (first: number, last: number) => {
    let above = 0
    for (let index = first; index <= last; index++) if (zOf(index) >= 0) above++
    return above * 2 >= last - first + 1
  }
  series.push({
    name: STREAK_NAME,
    type: 'line',
    data: [],
    color: CHART_TOKENS.error,
    symbol: 'none',
    markArea: {
      silent: true,
      animation: false,
      itemStyle: { color: CHART_TOKENS.error, opacity: STREAK_SHADE_OPACITY },
      label: {
        show: true,
        color: CHART_TOKENS.error,
        fontSize: 12,
        fontWeight: 600,
        opacity: 1,
        ...LABEL_HALO,
      },
      data: stretches.map(({ first, last }) => [
        {
          xAxis: first - 0.5,
          name: stretchLabel(readings, first, last),
          // On the side of the plot away from the stretch's readings (a shift up is
          // labelled at the bottom), clear of them and of the warnings above them.
          label: stretchAbove(first, last)
            ? { position: 'insideBottom' as const, distance: 8 }
            : { position: 'insideTop' as const, distance: 28 },
        },
        { xAxis: last + 0.5 },
      ]),
    },
    z: 0,
  })

  // Reopened runs: a ring around each of their readings, under the rule marker.
  const reopened = readings.flatMap((reading, index) =>
    reading.reopened
      ? [
          {
            value: [index, reading.value],
            name: 'Reopened',
          },
        ]
      : [],
  )
  if (reopened.length > 0) {
    series.push({
      name: REOPENED_NAME,
      type: 'scatter',
      data: reopened,
      color: REOPENED_RING.colour,
      symbol: 'circle',
      symbolSize: REOPENED_RING.size,
      itemStyle: {
        color: 'transparent',
        borderColor: REOPENED_RING.colour,
        borderWidth: 1.5,
        opacity: 1,
      },
      label: { show: false },
      tooltip: { show: false },
      z: 3,
    })
  }

  /*
   * Rule labels: one per flagged reading outside a stretch ("1-2s",
   * "1-3s, 1-2s (reopened)"), and "Reopened" for a reopened run's reading that
   * broke no rule itself. Drawn by an invisible series of their own, hidden
   * until `place` has found each a clear position on the laid-out chart
   * (S2.9a UI review, round 3). Reject labels are placed first.
   */
  const labelRequests = readings
    .flatMap((reading, index) => {
      if (flagged[index] && !streaks[index]) {
        const severity = classified[index].severity
        return [
          {
            index,
            text: chartLabelText(index),
            severity,
            // A reopened run's label is never left off, even when this level only broke the
            // 1-2s and the run's reject came from its other level (Codex S2.9a, round 5).
            kind: (reading.reopened
              ? 'reopened'
              : severity === 'reject'
                ? 'reject'
                : 'warning') as LabelKind,
            colour: SEVERITY_COLOUR[severity],
          },
        ]
      }
      if (reading.reopened && !flagged[index]) {
        return [
          {
            index,
            text: 'Reopened',
            severity: 'none' as const,
            kind: 'reopened' as LabelKind,
            colour: CHART_TOKENS.error,
          },
        ]
      }
      return []
    })
    .sort((a, b) => SEVERITY_ORDER[a.severity] - SEVERITY_ORDER[b.severity] || a.index - b.index)
  const ruleLabelData = (placed?: ReadonlyMap<number, { x: number; y: number }>) =>
    labelRequests.map((request) => {
      const reading = readings[request.index]
      const at = placed?.get(request.index)
      return {
        value: [request.index, reading.value],
        name: request.text,
        label: at
          ? {
              show: true,
              position: 'inside' as const,
              // From the reading's point to the centre of its placed box, in pixels.
              offset: [at.x, at.y],
              color: request.colour,
            }
          : { show: false },
      }
    })
  series.push({
    id: RULE_LABELS_ID,
    name: RULE_LABELS_NAME,
    type: 'scatter',
    data: ruleLabelData(),
    // ECharts hangs item labels on symbols: a 1px transparent one at each reading.
    symbol: 'circle',
    symbolSize: 1,
    itemStyle: { color: CHART_TOKENS.text, opacity: 0 },
    label: {
      show: false,
      formatter: '{b}',
      fontSize: 12,
      fontWeight: 600,
      align: 'center',
      verticalAlign: 'middle',
      opacity: 1,
      ...LABEL_HALO,
    },
    silent: true,
    tooltip: { show: false },
    z: 5,
  })

  /** Pixel geometry of the laid-out chart, then a clear position for each label (or none). */
  const place = ({ toPixel, plot }: ChartGeometry): ChartPlacement => {
    const at = (x: number, y: number) => toPixel(x, y)
    const lines: HLine[] = parts.flatMap((part) =>
      LIMITS.flatMap((limit) =>
        (limit.k === 0 ? [1] : [1, -1]).map((sign) => {
          const level = part.lot.mean + sign * limit.k * part.lot.sd
          return { x1: at(start(part), level)[0], x2: at(end(part), level)[0], y: at(0, level)[1] }
        }),
      ),
    )
    const radius = (index: number) =>
      readings[index].reopened
        ? REOPENED_RING.size / 2
        : classified[index].severity === 'reject'
          ? REJECT_MARKER.size / 2
          : classified[index].severity === 'warning'
            ? WARNING_MARKER.size / 2
            : READING_MARKER_SIZE / 2
    const points = readings.map((reading, index) => at(index, reading.value))
    const markerList: Marker[] = points.map(([x, y], index) => ({ x, y, r: radius(index) }))
    const segmentList: LineSegment[] = parts.flatMap((part) => {
      const result: LineSegment[] = []
      for (let index = part.first; index < part.last; index++) {
        const [x1, y1] = points[index]
        const [x2, y2] = points[index + 1]
        result.push({ x1, y1, x2, y2 })
      }
      return result
    })
    const textBox = (left: number, centreY: number, text: string): Box => ({
      left,
      right: left + labelWidth(text),
      top: centreY - LABEL_HEIGHT_PX / 2,
      bottom: centreY + LABEL_HEIGHT_PX / 2,
    })
    const centredBox = (centreX: number, centreY: number, text: string): Box => {
      const width = labelWidth(text)
      return textBox(centreX - width / 2, centreY, text)
    }
    const fixed: Box[] = []
    const last = parts.at(-1)
    if (last) {
      // The SD values on the right of the current lot's lines.
      for (const limit of LIMITS) {
        for (const sign of limit.k === 0 ? ([1] as const) : ([1, -1] as const)) {
          const level = last.lot.mean + sign * limit.k * last.lot.sd
          const [x, y] = at(end(last), level)
          const text = limitLabel(
            limit.k,
            sign,
            chartNumber(level, limitDecimals(last.lot.sd, decimals)),
          )
          fixed.push(textBox(x + 4, y, text))
        }
      }
    }
    // Lot names: the first just inside the plot's top-left corner, the others above each change.
    parts.forEach((part, partIndex) => {
      const [x] = at(start(part), 0)
      const text = `Lot ${part.lot.lot}`
      fixed.push(
        partIndex === 0 ? textBox(x + 2, plot.top + 18, text) : centredBox(x, plot.top - 2, text),
      )
    })
    // Stretch labels, at the bottom (or top) of their stretch.
    for (const { first, last: lastIndex } of stretches) {
      const [x1] = at(first - 0.5, 0)
      const [x2] = at(lastIndex + 0.5, 0)
      const text = stretchLabel(readings, first, lastIndex)
      const y = stretchAbove(first, lastIndex)
        ? plot.bottom - 8 - LABEL_HEIGHT_PX / 2
        : plot.top + 28 + LABEL_HEIGHT_PX / 2
      fixed.push(centredBox((x1 + x2) / 2, y, text))
    }
    // Lot changes: the dotted line between two lots, over the plot's height (S2.16).
    const dividers: VLine[] = parts.slice(1).map((part) => ({
      x: at(start(part), 0)[0],
      y1: plot.top,
      y2: plot.bottom,
    }))
    const result = layoutRuleLabels({
      plot,
      lines,
      dividers,
      markers: markerList,
      segments: segmentList,
      fixed,
      labels: labelRequests.map((request) => ({
        index: request.index,
        text: request.text,
        kind: request.kind,
        marker: markerList[request.index],
      })),
    })
    const offsets = new Map(
      result.placed.map((placement) => {
        const [x, y] = points[placement.index]
        return [placement.index, { x: placement.x - x, y: placement.y - y }]
      }),
    )
    const colourOf = new Map(labelRequests.map((request) => [request.index, request.colour]))
    const leftOffRejects = result.leftOff.filter(
      (index) => labelRequests.find((request) => request.index === index)?.kind !== 'warning',
    ).length
    return {
      option: {
        series: [
          {
            id: RULE_LABELS_ID,
            type: 'scatter',
            data: ruleLabelData(offsets),
            // A 1 px leader line in the rule's colour to a label more than 8 px from its marker.
            markLine: {
              silent: true,
              animation: false,
              symbol: 'none',
              label: { show: false },
              data: result.placed.flatMap((placement) =>
                placement.leader
                  ? [
                      [
                        {
                          x: placement.leader.x1,
                          y: placement.leader.y1,
                          lineStyle: {
                            color: colourOf.get(placement.index),
                            width: 1,
                            type: 'solid' as const,
                          },
                        },
                        { x: placement.leader.x2, y: placement.leader.y2 },
                      ],
                    ]
                  : [],
              ),
            },
          },
        ],
      },
      notes: result.leftOff.length > 0 ? [leftOffNote(result.leftOff.length)] : [],
      attributes: {
        'labels-left-off': String(result.leftOff.length),
        'reject-labels-left-off': String(leftOffRejects),
        'reject-labels': String(result.placed.filter((p) => p.kind !== 'warning').length),
      },
    }
  }

  // Lot boundaries: a labelled vertical line between the last run of one lot and the first of the next.
  series.push({
    name: LOT_CHANGE_NAME,
    type: 'line',
    data: [],
    color: CHART_TOKENS.muted,
    lineStyle: { color: CHART_TOKENS.muted, type: 'dotted', width: 1 },
    symbol: 'none',
    markLine: {
      silent: true,
      symbol: 'none',
      animation: false,
      lineStyle: { color: CHART_TOKENS.muted, type: 'dotted', width: 1 },
      label: { show: true, position: 'end', color: CHART_TOKENS.text, fontSize: 12 },
      data: [
        // The first lot is named at its start, with no line (the y-axis is there).
        ...parts.slice(0, 1).map((first) => ({
          xAxis: start(first),
          lineStyle: { opacity: 0 },
          // The label would inherit the hidden line's opacity 0; keep it fully opaque.
          // Just inside the plot's top-left corner, clear of the y-axis title above it.
          label: {
            formatter: `Lot ${first.lot.lot}`,
            align: 'left' as const,
            offset: [6, 18],
            opacity: 1,
          },
        })),
        ...parts.slice(1).map((part) => ({
          xAxis: start(part),
          label: { formatter: `Lot ${part.lot.lot}` },
        })),
      ],
    },
  })

  const yTitle = axisTitle(analyte, unit)

  // Targets of the lots on the chart, or of the configured lots when there are no readings yet.
  const shownLots =
    parts.length > 0
      ? parts
          .map((part) => part.lot)
          .filter((lot, i, all) => all.findIndex((l) => l.lot === lot.lot) === i)
      : input.lots
  const notes: string[] = []
  if (readings.length === 0) {
    notes.push('No QC readings in this range. Record a reading or choose a longer range.')
  } else if (
    input.rangeFirstDay &&
    guyanaToday(new Date(readings[0].measuredAt)) > input.rangeFirstDay
  ) {
    notes.push(readingsStartNote(readings[0].measuredAt))
  }
  if (shownLots.length > 0) {
    notes.push(
      `Targets: ${shownLots
        .map((lot) => {
          const places = targetDecimals(lot.mean, lot.sd, decimals)
          // Written from each target's decimal digits: padded, never rounded (S3.6 review).
          return `lot ${lot.lot} mean ${withUnit(storedNumber(lot.mean, places.mean), unit)}, SD ${withUnit(storedNumber(lot.sd, places.sd), unit)}`
        })
        .join('; ')}.`,
    )
  }
  const zText = zScoreText
  // Readings as recorded, padded to the lot's precision so the decimals line up (S2.9a UI
  // review, rounds 3-4).
  const drawnDecimals = decimalsByLot(readings, decimals)
  const shownValue = (reading: QcReading) =>
    chartNumber(
      reading.value,
      lotPrecision(input.lotDecimals?.get(reading.lot), drawnDecimals.get(reading.lot), decimals),
    )

  /*
   * The short description for screen readers (S2.9a UI review, round 2): the
   * period, the targets, each stretch of rules and every other reading that
   * broke one. The full readings are in the data table.
   */
  const day = (index: number) => formatDate(readings[index].measuredAt)
  const subject = `${analyte} ${levelName.toLowerCase()}`
  const summary = [
    readings.length === 0
      ? `${subject}: no control readings in this range.`
      : `${subject}: ${readings.length} control ${readings.length === 1 ? 'reading' : 'readings'}, ${day(0)} to ${day(readings.length - 1)}.`,
    ...notes.filter((note) => note.startsWith('Targets: ')),
    stretches.length > 0
      ? `Runs of rule breaks: ${stretches.map(({ first, last }) => stretchLabel(readings, first, last)).join('; ')}.`
      : '',
    (() => {
      const singles = readings.flatMap((_, index) =>
        flagged[index] && !streaks[index] ? [`${classified[index].label} on ${day(index)}`] : [],
      )
      if (readings.length === 0) return ''
      return singles.length > 0
        ? `Other rule breaks: ${singles.join('; ')}.`
        : stretches.length > 0
          ? ''
          : 'No rules broken.'
    })(),
  ]
    .filter(Boolean)
    .join(' ')

  return {
    place,
    summary,
    option: {
      grid: { ...GRID, right: RIGHT_LABEL_SPACE },
      legend: {
        ...LEGEND,
        // Line-only entries: the icon shows the line style without a marker.
        data: [
          { name: READINGS_NAME },
          ...LIMITS.map((limit) => ({ name: limit.name, itemStyle: { opacity: 0 } })),
          { name: REJECT_NAME },
          { name: WARNING_NAME },
          ...(reopened.length > 0 ? [{ name: REOPENED_NAME }] : []),
          { name: LOT_CHANGE_NAME, itemStyle: { opacity: 0 } },
        ],
      },
      tooltip: {
        trigger: 'item',
        formatter: (params: unknown) => {
          const index = hoveredIndex(params)
          const reading = readings[index]
          if (!reading) return ''
          const lines = [
            `${analyte} ${levelName.toLowerCase()}: ${shownValue(reading)}${unit ? ` ${unit}` : ''} (z ${zText(zOf(index))})`,
            `Lot ${reading.lot}`,
          ]
          if (classified[index].label) lines.push(`Rules: ${classified[index].label}`)
          const verdict = runVerdictText(reading)
          if (verdict) lines.push(verdict)
          return tooltipHtml(formatDateTime(reading.measuredAt), lines)
        },
      },
      xAxis: {
        type: 'value',
        min: -0.5,
        max: Math.max(readings.length, 1) - 0.5,
        name: 'Run (in date order)',
        nameLocation: 'middle',
        nameGap: 32,
        axisLine: { show: true },
        axisTick: { show: true, customValues: runTicks(readings.length) },
        splitLine: { show: false },
        axisLabel: {
          hideOverlap: true,
          // Labels sit on whole run numbers (ECharts would put ticks on the
          // half-runs at the axis ends); each shows that run's date.
          customValues: runTicks(readings.length),
          formatter: (value: number) =>
            Number.isInteger(value) && readings[value]
              ? formatDayMonth(readings[value].measuredAt)
              : '',
        },
      },
      yAxis: valueAxis(yTitle, {
        scale: true,
        boundaryGap: ['8%', '8%'],
        labelDecimals: decimals,
      }),
      series,
    },
    table: {
      columns: [
        { label: 'Run date and time' },
        { label: 'Lot' },
        { label: yTitle, numeric: true },
        { label: 'z-score', numeric: true },
        { label: 'Rules' },
        { label: 'Outcome' },
      ],
      rows: readings.map((reading, index) => [
        formatDateTime(reading.measuredAt),
        reading.lot,
        shownValue(reading),
        zText(zOf(index)),
        classified[index].label,
        `${OUTCOME[classified[index].severity]}${reading.reopened ? ', review reopened' : ''}`,
      ]),
    },
    notes,
  }
}

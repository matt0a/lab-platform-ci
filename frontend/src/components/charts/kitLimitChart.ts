import type { LineSeriesOption, ScatterSeriesOption } from 'echarts/charts'

import { formatDate, formatDateTime, formatDayMonth } from '@/lib/format'
import { guyanaToday } from '@/lib/timeRange'

import {
  axisTitle,
  chartNumber,
  decimalsByLot,
  GRID,
  hoveredIndex,
  LEGEND,
  lotPrecision,
  NO_VALUE,
  recordedNumber,
  tooltipHtml,
  valueAxis,
  type ChartSpec,
} from './chartSpec'
import { CHART_PALETTE, CHART_TOKENS } from './chartTokens'
import {
  LABEL_HALO,
  LONG_DASH,
  LOT_CHANGE_NAME,
  READINGS_NAME,
  readingsStartNote,
  REJECT_MARKER,
  REOPENED_NAME,
  REOPENED_RING,
  runTicks,
  runVerdictText,
  type QcReading,
  type RunStatus,
} from './leveyJenningsChart'

/*
 * Kit limit control chart (plan S3.13 U4b2, D107): an ELISA control's
 * readings in run order against the kit's one fixed limit (valid strictly
 * below or above it). No target mean, no SD lines, no z-scores and no
 * Westgard rules: a reading outside the limit (KIT_LIMIT, decided by the
 * server) takes the reject marker and the label "Kit limit". A separate
 * builder, so the Levey-Jennings chart and its label layout stay as they are.
 */

/** The side of the limit a valid reading lies on, strictly. */
export type LimitSide = 'below' | 'above'

export interface KitLimitLot {
  lot: string
  side: LimitSide
  value: number
}

/** A control reading; a limit control has no z-score. */
export type KitLimitReading = Omit<QcReading, 'z'>

export interface KitLimitInput {
  /** "HIV Ag/Ab ELISA". */
  analyte: string
  /** "Antigen positive control". */
  controlName: string
  /** "Optical density": the y-axis title before the unit. */
  quantity: string
  /** "OD". */
  unit: string
  /** The lot's display decimals (3 for optical densities). */
  decimals: number
  /** Decimals of each lot's values (by lot name), from all of the lot's readings. */
  lotDecimals?: ReadonlyMap<string, number>
  lots: readonly KitLimitLot[]
  /** In run order. */
  readings: readonly KitLimitReading[]
  /** First day of the chart's range (`yyyy-MM-dd`, Guyana): a later first reading is noted. */
  rangeFirstDay?: string
}

/** The rule a limit control breaks (lab-qc-statistics, "Kit limit (ELISA controls)"). */
export const KIT_LIMIT_RULE = 'KIT_LIMIT'
/** The legend entry of the reject markers. */
export const OUTSIDE_NAME = 'Outside kit limit'
/** The label on a reading outside the limit. */
export const OUTSIDE_LABEL = 'Kit limit'

/**
 * A kit limit as written everywhere (chart, page, run form; S3.13 U4b
 * review): at least the lot's display decimals, and never fewer than the
 * limit was recorded with, so a lot without display decimals still reads
 * 0.15, never 0 (`recordedNumber`).
 */
export function kitLimitNumber(value: number, displayDecimals: number | null | undefined): string {
  return recordedNumber(value, displayDecimals ?? 0)
}

/** "above 0.900". */
function sideText(lot: KitLimitLot, decimals: number): string {
  return `${lot.side} ${kitLimitNumber(lot.value, decimals)}`
}

/** The legend entry of the limit line: "Kit limit (valid above 0.900 OD)". */
export function kitLimitName(lot: KitLimitLot, unit: string, decimals: number): string {
  return `Kit limit (valid ${sideText(lot, decimals)}${unit ? ` ${unit}` : ''})`
}

/** The label on the right of the limit line: "Kit limit 0.900". */
export function kitLimitLabel(lot: KitLimitLot, decimals: number): string {
  return `Kit limit ${kitLimitNumber(lot.value, decimals)}`
}

/** A control name inside a sentence: "Antigen positive control" becomes "antigen positive control"; "HIV …" stays. */
export function controlInSentence(name: string): string {
  return /^[A-Z][a-z]/.test(name) ? `${name.charAt(0).toLowerCase()}${name.slice(1)}` : name
}

const RUN_STATUS_TEXT: Readonly<Record<RunStatus, string>> = {
  ACCEPTED: 'Accepted',
  WARNING: 'Warning',
  REJECTED: 'Rejected',
}

/** Steps a padded axis end is rounded to, so its tick labels are round numbers. */
function niceStep(span: number): number {
  const raw = span / 5
  const magnitude = 10 ** Math.floor(Math.log10(raw))
  const factor = [1, 2, 5, 10].find((candidate) => candidate * magnitude >= raw) ?? 10
  return factor * magnitude
}

/**
 * The y range: the limit and every reading, with at least 10% of their span
 * as padding on each side, rounded out to a round step (the tick interval,
 * so every tick label is a round number); never below 0 when nothing is (an
 * optical density is not negative). `decimals`: the step's own decimals.
 */
export function kitLimitRange(
  limits: readonly number[],
  values: readonly number[],
): { min: number; max: number; step: number; decimals: number } {
  const all = [...limits, ...values]
  const low = Math.min(...all)
  const high = Math.max(...all)
  const span = high - low > 0 ? high - low : Math.max(Math.abs(high), 0.1)
  const padding = span * 0.1
  const step = niceStep(span + 2 * padding)
  const min = Math.floor((low - padding) / step) * step
  const max = Math.ceil((high + padding) / step) * step
  const round = (value: number) => Number(value.toFixed(10))
  const decimals = Math.max(0, -Math.floor(Math.log10(step) + 1e-9))
  return {
    min: round(low >= 0 ? Math.max(0, min) : min),
    max: round(max),
    step: round(step),
    decimals,
  }
}

interface Segment {
  lot: KitLimitLot
  first: number
  last: number
}

function segments(input: KitLimitInput): Segment[] {
  const lots = new Map(input.lots.map((lot) => [lot.lot, lot]))
  const result: Segment[] = []
  input.readings.forEach((reading, index) => {
    const lot = lots.get(reading.lot)
    if (!lot) throw new RangeError(`No kit limit for QC lot ${reading.lot}`)
    const current = result.at(-1)
    if (current && current.lot.lot === reading.lot) current.last = index
    else result.push({ lot, first: index, last: index })
  })
  return result
}

export function kitLimitChart(input: KitLimitInput): ChartSpec {
  const { analyte, controlName, quantity, unit, decimals, readings } = input
  const parts = segments(input)
  // The limit described: the current (last) lot's, or the configured lot's while there are no readings.
  const current = parts.at(-1)?.lot ?? input.lots.at(-1)
  if (!current) throw new RangeError('A kit limit chart needs a lot with its kit limit')
  const limitOf = (index: number) =>
    parts.find((part) => index >= part.first && index <= part.last)!.lot
  const outside = readings.map((reading) => reading.rules.includes(KIT_LIMIT_RULE))
  const drawnDecimals = decimalsByLot(readings, decimals)
  const shownValue = (reading: KitLimitReading) =>
    chartNumber(
      reading.value,
      lotPrecision(input.lotDecimals?.get(reading.lot), drawnDecimals.get(reading.lot), decimals),
    )
  const withUnit = (text: string) => (unit ? `${text} ${unit}` : text)
  const limitName = kitLimitName(current, unit, decimals)
  const start = (part: Segment) => part.first - 0.5
  const end = (part: Segment) => part.last + 0.5

  const series: (LineSeriesOption | ScatterSeriesOption)[] = []

  // The kit limit: one dashed line per lot, labelled on the right for the current lot.
  parts.forEach((part, partIndex) => {
    const label = {
      show: true,
      position: 'right' as const,
      distance: 6,
      formatter: kitLimitLabel(part.lot, decimals),
      color: CHART_TOKENS.error,
      fontSize: 12,
      // Labels inherit the item opacity, which is 0 for the hidden symbol.
      opacity: 1,
    }
    const isLast = partIndex === parts.length - 1
    series.push({
      name: limitName,
      type: 'line',
      data: [
        [start(part), part.lot.value],
        isLast ? { value: [end(part), part.lot.value], label } : [end(part), part.lot.value],
      ],
      color: CHART_TOKENS.error,
      lineStyle: { color: CHART_TOKENS.error, type: LONG_DASH, width: 1 },
      symbol: 'circle',
      symbolSize: 1,
      showSymbol: true,
      itemStyle: { color: CHART_TOKENS.error, opacity: 0 },
      silent: true,
      tooltip: { show: false },
      clip: false,
      z: 1,
    })
  })

  // Readings: a thin connecting line per lot.
  for (const part of parts) {
    series.push({
      name: READINGS_NAME,
      type: 'line',
      data: readings.flatMap((reading, index) =>
        index >= part.first && index <= part.last ? [[index, reading.value]] : [],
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

  // Readings outside the limit: the reject marker with "Kit limit", on the side away from the line.
  series.push({
    name: OUTSIDE_NAME,
    type: 'scatter',
    data: readings.flatMap((reading, index) =>
      outside[index]
        ? [
            {
              value: [index, reading.value],
              name: reading.reopened ? `${OUTSIDE_LABEL} (reopened)` : OUTSIDE_LABEL,
              label: {
                // Valid above the limit: an outside reading lies below it, so its label goes under it.
                position: limitOf(index).side === 'above' ? ('bottom' as const) : ('top' as const),
              },
            },
          ]
        : [],
    ),
    color: REJECT_MARKER.colour,
    itemStyle: { color: REJECT_MARKER.colour, opacity: 1 },
    symbol: REJECT_MARKER.symbol,
    symbolSize: REJECT_MARKER.size,
    label: {
      show: true,
      formatter: '{b}',
      distance: 8,
      color: CHART_TOKENS.error,
      fontSize: 12,
      fontWeight: 600,
      opacity: 1,
      ...LABEL_HALO,
    },
    z: 4,
  })

  // Reopened runs: a ring around each of their readings, under the marker.
  const reopened = readings.flatMap((reading, index) =>
    reading.reopened ? [{ value: [index, reading.value], name: 'Reopened' }] : [],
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

  // A lot change: a labelled dotted line between the last run of one lot and the first of the next.
  if (parts.length > 1) {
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
        data: parts.slice(1).map((part) => ({
          xAxis: start(part),
          label: { formatter: `Lot ${part.lot.lot}` },
        })),
      },
    })
  }

  // "Optical density (OD)"; the quantity alone when the lot has no unit (never "Value ()").
  const yTitle = unit ? axisTitle(quantity, unit) : quantity
  const range = kitLimitRange(
    input.lots.map((lot) => lot.value),
    readings.map((reading) => reading.value),
  )

  const notes: string[] = []
  if (readings.length === 0) {
    notes.push('No QC readings in this range. Record a reading or choose a longer range.')
  } else if (
    input.rangeFirstDay &&
    guyanaToday(new Date(readings[0].measuredAt)) > input.rangeFirstDay
  ) {
    notes.push(readingsStartNote(readings[0].measuredAt))
  }

  const subject = `${analyte} ${controlInSentence(controlName)}`
  const day = (index: number) => formatDate(readings[index].measuredAt)
  const outsideDays = readings.flatMap((reading, index) =>
    outside[index] ? [`${withUnit(shownValue(reading))} on ${day(index)}`] : [],
  )
  const summary = [
    readings.length === 0
      ? `${subject}: no control readings in this range.`
      : `${subject}: ${readings.length} control ${readings.length === 1 ? 'reading' : 'readings'}, ${day(0)} to ${day(readings.length - 1)}.`,
    `Valid ${withUnit(sideText(current, decimals))} (kit limit).`,
    readings.length === 0
      ? ''
      : outsideDays.length > 0
        ? `Outside the kit limit: ${outsideDays.join('; ')}.`
        : 'Every reading is within the kit limit.',
  ]
    .filter(Boolean)
    .join(' ')

  return {
    summary,
    option: {
      grid: { ...GRID, right: 96 },
      legend: {
        ...LEGEND,
        data: [
          { name: READINGS_NAME },
          // Line-only entry: the icon shows the dashed line without a marker.
          { name: limitName, itemStyle: { opacity: 0 } },
          { name: OUTSIDE_NAME },
          ...(reopened.length > 0 ? [{ name: REOPENED_NAME }] : []),
          ...(parts.length > 1 ? [{ name: LOT_CHANGE_NAME, itemStyle: { opacity: 0 } }] : []),
        ],
      },
      tooltip: {
        trigger: 'item',
        formatter: (params: unknown) => {
          const index = hoveredIndex(params)
          const reading = readings[index]
          if (!reading) return ''
          const lot = limitOf(index)
          const lines = [
            `${controlName}: ${withUnit(shownValue(reading))}`,
            outside[index]
              ? `Outside the kit limit (must be ${withUnit(sideText(lot, decimals))})`
              : `Within the kit limit (must be ${withUnit(sideText(lot, decimals))})`,
          ]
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
          customValues: runTicks(readings.length),
          formatter: (value: number) =>
            Number.isInteger(value) && readings[value]
              ? formatDayMonth(readings[value].measuredAt)
              : '',
        },
      },
      yAxis: {
        ...valueAxis(yTitle, { min: range.min, max: range.max, labelDecimals: range.decimals }),
        interval: range.step,
      },
      series,
    },
    table: {
      columns: [
        { label: 'Run' },
        { label: unit || 'Value', numeric: true },
        { label: 'Kit limit' },
        { label: 'Run status' },
      ],
      rows: readings.map((reading, index) => [
        formatDateTime(reading.measuredAt),
        shownValue(reading),
        outside[index] ? 'Outside' : 'Within',
        reading.runStatus
          ? `${RUN_STATUS_TEXT[reading.runStatus]}${reading.reopened ? ', review reopened' : ''}`
          : NO_VALUE,
      ]),
    },
    notes,
  }
}

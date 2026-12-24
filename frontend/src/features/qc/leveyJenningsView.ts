import type { TestDefinition } from '@/api/entry'
import type { QcLeveyJennings, QcLeveyJenningsPoint, QcLot, QcWindow } from '@/api/qc'
import { kitLimitNumber, type KitLimitInput } from '@/components/charts/kitLimitChart'
import type { LeveyJenningsInput } from '@/components/charts/leveyJenningsChart'
import { formatDate, formatDateRange } from '@/lib/format'
import { guyanaToday } from '@/lib/timeRange'

import { unknownControlType } from './qcDisplay'

/*
 * From the Levey-Jennings API (S2.6b) to the chart and table (S2.9a). The
 * page charts one control lot. When the period asked for runs past either
 * end of the lot's period of use, the lot of the same level on that side is
 * charted with it: in run order, each lot against its own targets, with a
 * labelled lot change between them (plan S2.7 decision).
 */

/** Lots of the same level whose readings belong on the chart: those whose boundary falls inside the window. */
export function neighbourLotIds(chart: QcLeveyJennings, window: QcWindow): string[] {
  const from = Date.parse(window.from)
  const to = Date.parse(window.to)
  return chart.boundaries.flatMap((boundary) => {
    if (!boundary.otherLotId) return []
    const at = Date.parse(boundary.at)
    // The change happened within the period: before it (STARTED) or after it (ENDED) the
    // other lot was in use. A period wholly outside the lot's use charts no other lot.
    return from < at && at < to ? [boundary.otherLotId] : []
  })
}

/** One reading on the chart, with the lot it was read on. */
export interface ChartReading {
  point: QcLeveyJenningsPoint
  lot: QcLot
}

/** Every reading of the charted lots, in run order (time, then reading id, as the API orders them). */
export function chartReadings(charts: readonly QcLeveyJennings[]): ChartReading[] {
  return charts
    .flatMap((chart) => chart.points.map((point) => ({ point, lot: chart.lot })))
    .sort(
      (a, b) =>
        Date.parse(a.point.measuredAt) - Date.parse(b.point.measuredAt) ||
        (a.point.readingId < b.point.readingId
          ? -1
          : a.point.readingId > b.point.readingId
            ? 1
            : 0),
    )
}

/** A numeric lot's chart (a Levey-Jennings chart): its target mean and SD lines are set. */
export type NumericChart = QcLeveyJennings & {
  limits: NonNullable<QcLeveyJennings['limits']>
}

/**
 * True for a numeric lot's chart with its limits (S3.13 U4b1a). A limit
 * lot's chart (an ELISA control: `limits` null, a kit limit, no z-scores)
 * is not a Levey-Jennings chart and never reaches `chartInput`.
 */
export function isNumericChart(chart: QcLeveyJennings): chart is NumericChart {
  return chart.lot.controlType === 'numeric' && chart.limits !== null
}

/** A limit lot's chart (a kit limit chart, S3.13 U4b2): its kit limit is set. */
export type LimitChart = QcLeveyJennings & {
  kitLimit: NonNullable<QcLeveyJennings['kitLimit']>
}

/** True for a limit lot's chart with its kit limit (an ELISA control). */
export function isLimitChart(chart: QcLeveyJennings): chart is LimitChart {
  return chart.lot.controlType === 'limit' && chart.kitLimit !== null
}

/**
 * Which chart a lot's answer draws (exhaustive, S3.13 U4b2): a numeric lot
 * with its limits the Levey-Jennings chart; a limit lot with its kit limit
 * the kit limit chart; anything else none (a kit control has no chart, and
 * an answer missing its lines is never drawn as either).
 */
export function chartKind(chart: QcLeveyJennings): 'levey-jennings' | 'kit-limit' | null {
  switch (chart.lot.controlType) {
    case 'numeric':
      return isNumericChart(chart) ? 'levey-jennings' : null
    case 'limit':
      return isLimitChart(chart) ? 'kit-limit' : null
    case 'categorical':
      return null
    default:
      return unknownControlType(chart.lot.controlType)
  }
}

/** The quantity a unit measures, for the y-axis title: "Optical density" for OD. */
const QUANTITY_OF_UNIT: Readonly<Record<string, string>> = { OD: 'Optical density' }

/** "Optical density (OD)": a limit control's value, by its lot's unit. */
export function limitValueTitle(lot: Pick<QcLot, 'unit'>): string {
  const unit = lot.unit ?? ''
  const quantity = QUANTITY_OF_UNIT[unit] ?? 'Value'
  return unit ? `${quantity} (${unit})` : quantity
}

/** The kit limit chart's input: each lot's limit and every reading with its run's verdict. Limit charts only. */
export function kitLimitInput(
  test: Pick<TestDefinition, 'name'>,
  charts: readonly QcLeveyJennings[],
  /** Decimals of each lot's values, by lot id (`wholeLotDecimals`). */
  lotDecimals?: ReadonlyMap<string, number>,
): KitLimitInput {
  const limits = charts.filter(isLimitChart)
  if (limits.length !== charts.length || limits.length === 0) {
    throw new Error('A kit limit chart needs limit lots with their kit limit')
  }
  const lot = limits[0]!.lot
  const unit = lot.unit ?? ''
  return {
    analyte: test.name,
    controlName: lot.controlName ?? `Level ${lot.level}`,
    quantity: QUANTITY_OF_UNIT[unit] ?? 'Value',
    unit,
    // Without display decimals, values and the limit read as recorded (kitLimitNumber).
    decimals: lot.displayDecimals ?? 0,
    lotDecimals: lotDecimals
      ? new Map(
          limits.flatMap((chart) => {
            const places = lotDecimals.get(chart.lot.id)
            return places === undefined ? [] : [[chart.lot.lotNo, places] as const]
          }),
        )
      : undefined,
    lots: limits.map((chart) => ({
      lot: chart.lot.lotNo,
      side: chart.kitLimit.side,
      value: chart.kitLimit.value,
    })),
    readings: chartReadings(limits).map(({ point, lot: readingLot }) => ({
      id: point.readingId,
      measuredAt: point.measuredAt,
      value: point.value,
      lot: readingLot.lotNo,
      rules: point.violations,
      runStatus: point.runStatus,
      reviewState: point.reviewState,
      reopened: point.reopened,
    })),
  }
}

/**
 * The page description of a limit lot's chart: "Control chart of lot
 * HIVE-2611 against the kit's limit (valid above 0.900 OD). In use since …"
 */
export function kitLimitDescription(lot: QcLot, limit: NonNullable<QcLeveyJennings['kitLimit']>) {
  const value = kitLimitNumber(limit.value, lot.displayDecimals)
  return `Control chart of lot ${lot.lotNo} against the kit's limit (valid ${limit.side} ${value}${lot.unit ? ` ${lot.unit}` : ''}). ${lotPeriodText(lot)}`
}

/** The chart builder's input: the lots' targets and every reading with its run's verdict. Numeric charts only. */
export function chartInput(
  test: Pick<TestDefinition, 'name' | 'unit' | 'displayDecimals'>,
  level: number,
  charts: readonly QcLeveyJennings[],
  /** Decimals of each lot's values, by lot id (`wholeLotDecimals`). */
  lotDecimals?: ReadonlyMap<string, number>,
): LeveyJenningsInput {
  const numeric = charts.filter(isNumericChart)
  if (numeric.length !== charts.length) {
    throw new Error('A Levey-Jennings chart needs numeric lots with target mean and SD')
  }
  const lots = numeric.map((chart) => ({
    lot: chart.lot.lotNo,
    mean: chart.limits.mean,
    sd: chart.limits.sd,
  }))
  return {
    analyte: test.name,
    levelName: `Level ${level}`,
    unit: test.unit ?? '',
    decimals: test.displayDecimals ?? 2,
    lotDecimals: lotDecimals
      ? new Map(
          charts.flatMap((chart) => {
            const places = lotDecimals.get(chart.lot.id)
            return places === undefined ? [] : [[chart.lot.lotNo, places] as const]
          }),
        )
      : undefined,
    lots,
    readings: chartReadings(charts).map(({ point, lot }) => ({
      id: point.readingId,
      measuredAt: point.measuredAt,
      value: point.value,
      lot: lot.lotNo,
      rules: point.violations,
      z: point.zScore ?? undefined,
      runStatus: point.runStatus,
      reviewState: point.reviewState,
      reopened: point.reopened,
    })),
  }
}

/** The lot's last day of use (its end is exclusive), in Guyana time. */
function lastDay(validTo: string): string {
  return guyanaToday(new Date(Date.parse(validTo) - 1))
}

/** "In use since 21 Aug 2026." or "In use 21 May – 20 Aug 2026." */
export function lotPeriodText(lot: Pick<QcLot, 'validFrom' | 'validTo'>): string {
  if (!lot.validTo) return `In use since ${formatDate(lot.validFrom)}.`
  const first = guyanaToday(new Date(lot.validFrom))
  const last = lastDay(lot.validTo)
  return `In use ${formatDateRange(first, last < first ? first : last)}.`
}

/**
 * Whether a lot belongs in the level switch of `current`'s chart: the
 * test's lots of the same control type, for a numeric level or a limit
 * control (S3.13 U4b1b); a kit control has no chart and so no switch.
 */
function sameChartKind(lot: QcLot, current: QcLot): boolean {
  switch (current.controlType) {
    case 'numeric':
    case 'limit':
      return lot.controlType === current.controlType
    case 'categorical':
      return false
    default:
      return unknownControlType(current.controlType)
  }
}

/**
 * For the level switch: the lot of each control level of the test that was
 * in use alongside `current` (the one overlapping its period of use most),
 * by level. `current` stands for its own level.
 */
export function levelLots(lots: readonly QcLot[], current: QcLot): QcLot[] {
  const end = (lot: QcLot) => (lot.validTo ? Date.parse(lot.validTo) : Number.POSITIVE_INFINITY)
  const overlap = (lot: QcLot) =>
    Math.min(end(lot), end(current)) -
    Math.max(Date.parse(lot.validFrom), Date.parse(current.validFrom))
  const byLevel = new Map<number, QcLot>()
  for (const lot of lots) {
    if (!sameChartKind(lot, current) || lot.level == null || lot.test !== current.test) continue
    if (lot.level === current.level) continue
    if (overlap(lot) <= 0) continue
    const best = byLevel.get(lot.level)
    if (!best || overlap(lot) > overlap(best)) byLevel.set(lot.level, lot)
  }
  if (current.level != null) byLevel.set(current.level, current)
  return [...byLevel.entries()].sort(([a], [b]) => a - b).map(([, lot]) => lot)
}

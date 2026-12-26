import type { DashboardChart, MetricResult } from '@/api/dashboard'
import { inPeriod } from '@/lib/format'

import { partWeek, withWeekReason } from './rateSpec'
import { formatValue, type ChartSpec } from '@/components/charts/chartSpec'
import {
  P90_NAME,
  turnaroundChart,
  type TurnaroundPoint,
} from '@/components/charts/turnaroundChart'

/*
 * The dashboard's turnaround chart (plan S2.8b, ui-standards "Turnaround:
 * median line + P90 line, hours"). The config names the median
 * (`results.tat_median` by week); the P90 comes from the metric API for the
 * same period, test and grouping, so the chart shows both lines. The API
 * answers in minutes; the chart shows hours. A period or point with no
 * released result is a gap, never a zero.
 */

/** There is something to draw: some result was released in the period. */
export function hasTurnaroundData(result: MetricResult): boolean {
  return (result.value.duration?.n ?? 0) > 0
}

export function turnaroundEmptyText(dateRange: string): string {
  return `No results released ${inPeriod(dateRange)}. Choose another time range.`
}

/**
 * Points by period: n and the median from the median series, the P90 from
 * the P90 series matched by period (a missing one is a gap). By week, part
 * weeks and the current week carry their coverage: stated, not plotted (S2.7).
 */
export function turnaroundPoints(
  median: MetricResult,
  p90: MetricResult | undefined,
  today: string,
): TurnaroundPoint[] {
  const weekly = median.groupBy === 'week'
  const p90ByKey = new Map((p90?.series ?? []).map((point) => [point.key, point.value.duration]))
  return median.series.map((point) => ({
    ...(weekly && partWeek(point, today) ? { partial: partWeek(point, today) } : {}),
    period: point.key,
    results: point.value.duration?.n ?? 0,
    medianMinutes: point.value.duration?.minutes ?? null,
    p90Minutes: p90ByKey.get(point.key)?.minutes ?? null,
  }))
}

interface TurnaroundSpecInput {
  chart: DashboardChart
  /** The median's figures (from the dashboard answer). */
  median: MetricResult
  /** The P90's figures for the same period, when loaded. */
  p90: MetricResult | undefined
  /** The P90 could not be loaded: the median is drawn alone. */
  p90Failed: boolean
  /** Today in Guyana, `yyyy-MM-dd`: its week is "so far". */
  today: string
}

export function turnaroundSpec({
  chart,
  median,
  p90,
  p90Failed,
  today,
}: TurnaroundSpecInput): ChartSpec {
  const spec = turnaroundChart({
    bucket: chart.groupBy === 'week' ? 'week' : 'day',
    points: turnaroundPoints(median, p90Failed ? undefined : p90, today),
    p90: !p90Failed,
  })
  // No whole week to plot: the period's own figures come first (S2.8b UI review).
  return spec.textOnly
    ? {
        ...spec,
        textOnly: [
          turnaroundLine(median, p90Failed ? undefined : p90),
          ...withWeekReason(spec.textOnly, median),
        ],
      }
    : spec
}

const hoursText = (minutes: number | null | undefined) =>
  minutes == null ? 'no data' : formatValue(minutes / 60, 'hours', 1)

/**
 * Turnaround over the whole period in words: "Turnaround for the whole
 * period: median 21.6 hours, 90th percentile (P90) 50.2 hours, from 320
 * results released." The P90 is left out when it could not be loaded.
 */
export function turnaroundLine(median: MetricResult, p90: MetricResult | undefined): string {
  const duration = median.value.duration
  const n = duration?.n ?? 0
  if (n === 0) return 'Turnaround for the whole period: no results released.'
  const figures = [
    `median ${hoursText(duration?.minutes)}`,
    ...(p90 ? [`${P90_NAME} ${hoursText(p90.value.duration?.minutes)}`] : []),
  ]
  return `Turnaround for the whole period: ${figures.join(', ')}, from ${formatValue(n, 'count')} ${n === 1 ? 'result' : 'results'} released.`
}

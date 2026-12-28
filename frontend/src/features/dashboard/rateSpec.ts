import type { DashboardChart, MetricPoint, MetricResult } from '@/api/dashboard'
import { formatPercent, inPeriod } from '@/lib/format'
import { inclusiveDays } from '@/lib/timeRange'
import { formatValue, NEEDS_WHOLE_WEEK, type ChartSpec } from '@/components/charts/chartSpec'
import { positivityChart, type PositivityPoint } from '@/components/charts/positivityChart'
import { rateBarChart, type RateBar } from '@/components/charts/rateBarChart'

/*
 * Chart specs for the dashboard's rate charts (plan S2.8b), from the API's
 * series (Wilson interval from the server, lab-qc-statistics):
 * - `results.positivity_rate` by day or week: the rate as a line with its 95%
 *   interval as a light band; a gap where n = 0, hollow markers and a note
 *   where n < 30 (S2.7 builder);
 * - `results.positivity_rate` or `results.abnormal_rate` by test or region:
 *   bars, with the interval as a line on each when the config asks (`ci`).
 * n is what the rate is counted over: eligible results for positivity
 * (equivocal ones are left out), all results for the abnormal rate.
 */

const POSITIVITY = {
  seriesName: 'Positivity',
  numeratorLabel: 'Positive',
  denominatorLabel: 'Eligible results',
} as const
const ABNORMAL = {
  seriesName: 'Abnormal results',
  numeratorLabel: 'Abnormal',
  denominatorLabel: 'Results',
} as const

const rateOf = (point: MetricPoint) => point.value.rate

/** There is something to draw: some result was counted in the period. */
export function hasRateData(result: MetricResult): boolean {
  return (result.value.rate?.denominator ?? 0) > 0
}

/** "No eligible results in 1 Jan – 31 Jan 2025. Choose another time range." */
export function rateEmptyText(chart: DashboardChart, dateRange: string): string {
  const noun = chart.metric === 'results.positivity_rate' ? 'eligible results' : 'results'
  return `No ${noun} ${inPeriod(dateRange)}. Choose another time range.`
}

/**
 * The coverage of a part week (S2.7 rule for weekly charts: only whole
 * Monday-to-Sunday weeks are plotted): "3 of 7 days", "4 of 7 days, so far"
 * for this week; undefined for a whole week that is over.
 */
export function partWeek(point: MetricPoint, today: string): string | undefined {
  const first = point.firstDay ?? point.key
  const last = point.lastDay ?? point.key
  const days = inclusiveDays(first, last)
  const soFar = first <= today && today <= last
  return days < 7 || soFar ? `${days} of 7 days${soFar ? ', so far' : ''}` : undefined
}

/**
 * The series of a day- or week-grouped positivity rate, as the positivity
 * chart takes it. Part weeks carry their coverage (`partial`): stated, not plotted.
 */
export function positivityPoints(result: MetricResult, today: string): PositivityPoint[] {
  const weekly = result.groupBy === 'week'
  return result.series.map((point) => {
    const rate = rateOf(point)
    const partial = weekly ? partWeek(point, today) : undefined
    return {
      ...(partial ? { partial } : {}),
      period: point.key,
      tests: rate?.denominator ?? 0,
      positives: rate?.numerator ?? 0,
      rate: rate?.rate ?? null,
      lower: rate?.lower ?? null,
      upper: rate?.upper ?? null,
    }
  })
}

/** A positivity rate by day or week, with its band. */
export function positivitySpec(
  chart: DashboardChart,
  result: MetricResult,
  seriesName: string,
  testName: string,
  today: string,
): ChartSpec {
  const spec = positivityChart({
    testName,
    seriesName,
    countLabel: POSITIVITY.denominatorLabel,
    bucket: chart.groupBy === 'week' ? 'week' : 'day',
    points: positivityPoints(result, today),
  })
  // No whole week to plot: the period's own figure comes first (S2.8b UI review).
  return spec.textOnly
    ? {
        ...spec,
        textOnly: [positivityLine(seriesName, result), ...withWeekReason(spec.textOnly, result)],
      }
    : spec
}

/**
 * Why a weekly chart plots nothing when its one week has all seven days but
 * is not over yet (a 7-day range ending on a Sunday): "needs a whole week"
 * would contradict "7 of 7 days, so far" (S2.16 browser review).
 */
export const WEEK_NOT_OVER =
  'The weekly chart shows only weeks that are over, and this week is not over yet. Choose 30 days or more to see the weeks before it.'

/** The text-only lines with the reason that fits the period's weeks. */
export function withWeekReason(lines: readonly string[], result: MetricResult): string[] {
  const allSevenDays =
    result.series.length > 0 &&
    result.series.every(
      (point) => inclusiveDays(point.firstDay ?? point.key, point.lastDay ?? point.key) === 7,
    )
  return lines.map((line) => (line === NEEDS_WHOLE_WEEK && allSevenDays ? WEEK_NOT_OVER : line))
}

// The tiles' rounding rule, so the period line and the tile agree (S3.6).
const percentText = (proportion: number) => formatPercent(proportion)

/**
 * The positivity of the whole period in words: "Dengue NS1 positivity for
 * the whole period: 12.6% (95% confidence interval 7.4% to 20.8%), from 95
 * eligible results."
 */
export function positivityLine(seriesName: string, result: MetricResult): string {
  const rate = result.value.rate
  if (!rate || rate.rate == null || rate.denominator === 0) {
    return `${seriesName} for the whole period: no eligible results.`
  }
  const interval =
    rate.lower != null && rate.upper != null
      ? ` (95% confidence interval ${percentText(rate.lower)} to ${percentText(rate.upper)})`
      : ''
  const n = rate.denominator
  return `${seriesName} for the whole period: ${percentText(rate.rate)}${interval}, from ${formatValue(n, 'count')} eligible ${n === 1 ? 'result' : 'results'}.`
}

/** The bars of a rate by test or region: the category's name, its counts and interval. */
export function rateBars(result: MetricResult): RateBar[] {
  return result.series.map((point) => {
    const rate = rateOf(point)
    return {
      category: point.label ?? point.key,
      denominator: rate?.denominator ?? 0,
      numerator: rate?.numerator ?? 0,
      rate: rate?.rate ?? null,
      lower: rate?.lower ?? null,
      upper: rate?.upper ?? null,
    }
  })
}

/** A positivity or abnormal rate by test or region. */
export function rateBarSpec(chart: DashboardChart, result: MetricResult): ChartSpec {
  const names = chart.metric === 'results.positivity_rate' ? POSITIVITY : ABNORMAL
  return rateBarChart({
    ...names,
    categoryTitle: chart.groupBy === 'region' ? 'Region' : 'Test',
    ci: chart.ci,
    bars: rateBars(result),
  })
}

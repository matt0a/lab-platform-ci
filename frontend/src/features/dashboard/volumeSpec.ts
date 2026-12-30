import type { DashboardChart, MetricResult } from '@/api/dashboard'
import { barChart, type Bar } from '@/components/charts/barChart'
import type { ChartSpec } from '@/components/charts/chartSpec'
import type { DatedValue } from '@/components/charts/lineChart'
import {
  comparisonBeforeData,
  volumeChart,
  volumeComparison,
} from '@/components/charts/volumeChart'
import { inclusiveDays } from '@/lib/timeRange'

/*
 * Chart specs for the dashboard's volume charts (`results.volume`, plan
 * S2.8a), from the API's series:
 * - grouped by day: the S2.7 volume chart (daily up to 31 days, whole Monday
 *   weeks beyond), against the same weekdays a whole number of weeks earlier;
 * - grouped by region or test: bars per category;
 * - grouped by week: bars per week, part weeks stated, not drawn.
 */

/** Daily counts from a day-grouped `results.volume` series. */
export function dailyCounts(result: MetricResult): DatedValue[] {
  return result.series.map((point) => ({ date: point.key, value: point.value.count }))
}

/** The comparison period to fetch for a day-grouped volume chart. */
export function volumeComparisonWindow(result: MetricResult, today?: string) {
  return volumeComparison(result.range.firstDay, result.range.lastDay, today)
}

/**
 * The note naming the chart's own comparison window. It differs on purpose
 * from the KPIs' (the immediately preceding period): whole weeks keep
 * weekdays lined up (S2.7), and saying so explains the difference.
 */
export function comparisonNote(result: MetricResult, today?: string): string {
  const { name, windowLabel, bucket, shiftDays } = volumeComparisonWindow(result, today)
  // The tiles compare with the days just before; a weekly chart whose whole-week shift is
  // longer names other dates, and says why (S2.16). That sentence already says the shift is
  // by whole weeks, so the note stays one line at 1366 px (S2.16 browser review).
  if (bucket === 'week' && shiftDays !== result.range.days) {
    return `Dashed line: ${name} (${windowLabel}). ${WHOLE_WEEKS_NOTE}`
  }
  return `Dashed line: ${name} (${windowLabel}), shifted by whole weeks so weekdays line up.`
}

/** Ends a weekly chart's comparison note when its dates differ from the tiles' (S2.16). */
export const WHOLE_WEEKS_NOTE =
  'The chart compares whole weeks, so its dates differ from the figures above.'

/**
 * The title for a day-grouped chart: a range longer than 31 days is drawn
 * per week, so "Tests completed per day" becomes "Tests completed per week".
 */
export function volumeTitle(chart: DashboardChart, result: MetricResult): string {
  if (chart.groupBy !== 'day') return chart.title
  const bucket = volumeComparisonWindow(result).bucket
  return bucket === 'week' ? chart.title.replace(/ per day$/, ' per week') : chart.title
}

interface VolumeSpecInput {
  chart: DashboardChart
  result: MetricResult
  /** Series name: "Tests completed", "Dengue NS1 tests". */
  seriesName: string
  /** Day-grouped charts only: daily counts of the comparison window, if loaded. */
  comparison?: MetricResult
  /**
   * Day-grouped charts only: a comparison is drawn, or about to be (state its
   * window in a note). False when it could not be loaded.
   */
  withComparison?: boolean
  /** Today in Guyana, `yyyy-MM-dd`: its count is "so far". */
  today: string
}

export function volumeSpec({
  chart,
  result,
  seriesName,
  comparison,
  withComparison = false,
  today,
}: VolumeSpecInput): ChartSpec {
  if (chart.groupBy === 'day') {
    const spec = volumeChart({
      seriesName,
      quantity: 'Tests',
      unit: 'count',
      from: result.range.firstDay,
      to: result.range.lastDay,
      daily: dailyCounts(result),
      comparisonDaily: comparison ? dailyCounts(comparison) : undefined,
      today,
      // Where the data starts, for both series: the API's, never read from a series (S2.16).
      dataFrom: result.dataFrom,
    })
    // No dashed line when the comparison window lies before the data, or there is no stored
    // data at all (dataFrom null): the chart says so instead, as the tile does.
    const drawn =
      withComparison &&
      !comparisonBeforeData(volumeComparisonWindow(result, today), result.dataFrom)
    return drawn ? { ...spec, notes: [...spec.notes, comparisonNote(result, today)] } : spec
  }
  if (chart.groupBy === 'week') {
    const bars: Bar[] = result.series.map((point) => {
      const first = point.firstDay ?? point.key
      const last = point.lastDay ?? point.key
      const days = inclusiveDays(first, last)
      const soFar = first <= today && today <= last
      const partial = days < 7 || soFar
      return {
        category: point.key,
        value: point.value.count,
        partial,
        incomplete: partial ? `${days} of 7 days${soFar ? ', so far' : ''}` : undefined,
      }
    })
    return barChart({ seriesName, quantity: 'Tests per week', unit: 'count', bucket: 'week', bars })
  }
  const categoryTitle = chart.groupBy === 'region' ? 'Region' : 'Test'
  return barChart({
    seriesName,
    quantity: 'Tests',
    unit: 'count',
    bucket: 'category',
    categoryTitle,
    bars: result.series.map((point) => ({
      category: point.label ?? point.key,
      value: point.value.count,
    })),
  })
}

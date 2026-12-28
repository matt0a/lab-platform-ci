import { formatNumber, formatPercent } from '@/lib/format'

import { LOW_CONFIDENCE_N } from './positivityChart'

/*
 * KPI wording (ui-standards "KPI" and copy rules, lab-qc-statistics "Period
 * comparison"): counts change in percent ("up 12.0%"), rates in percentage
 * points ("up 4.2 pts"), durations in hours ("down 0.4 hours"), always with the
 * comparison window ("vs 18 Sep – 17 Oct"). Rounded for display only.
 */

/**
 * - `count`: a whole number; change in percent of the previous value.
 * - `rate`: a proportion 0–1 shown as a percentage; change in points.
 * - `hours`: a duration in hours, 1 decimal; change in hours.
 */
export type KpiKind = 'count' | 'rate' | 'hours'

/** No previous value to compare with: "No data for 18 Sep – 17 Oct to compare." */
export function noDataToCompare(comparisonLabel: string): string {
  return `No data for ${comparisonLabel} to compare.`
}

export function formatKpiValue(kind: KpiKind, value: number): string {
  if (kind === 'rate') return formatPercent(value)
  if (kind === 'hours') return formatNumber(value, 1)
  return formatNumber(value)
}

/**
 * Below this previous count a change is given from the count, not in percent
 * (S2.8a UI review): "up from 3", never "up 18,866.7%". The same 30 as the
 * rule for comparing rates and turnaround.
 */
export const SMALL_PREVIOUS_COUNT = LOW_CONFIDENCE_N

/**
 * "up 4.2 pts vs 18 Sep – 17 Oct", "down 12.0% vs ...", "no change vs ...".
 * A count that was small (under 30, 0 included) changes "from" it: "up from 3
 * vs ...", "down from 4 vs ...". Only a missing previous value has no
 * comparison: "No data for 18 Sep – 17 Oct to compare." The test-volume tiles
 * (dashboard and hub, `kpiTile`) pass a previous count of 0 as missing
 * (S2.15b): the API answers a window before the data begins with 0, so for
 * them a rise from an empty window also reads "No data ... to compare." Other
 * counts keep "up from 0".
 */
export function describeChange(
  kind: KpiKind,
  current: number,
  previous: number | null | undefined,
  comparisonLabel: string,
): string {
  if (previous == null) return noDataToCompare(comparisonLabel)
  const vs = `vs ${comparisonLabel}`
  if (kind === 'count' && previous < SMALL_PREVIOUS_COUNT) {
    if (current === previous) return `no change ${vs}`
    return `${current > previous ? 'up' : 'down'} from ${formatNumber(previous)} ${vs}`
  }
  let change: number
  let suffix: string
  if (kind === 'rate') {
    change = (current - previous) * 100
    suffix = ' pts'
  } else if (kind === 'count') {
    change = ((current - previous) / previous) * 100
    suffix = '%'
  } else {
    change = current - previous
    suffix = ' hours'
  }
  // Compare at display precision, so "0.0" is always "no change".
  const shown = formatNumber(Math.abs(change), 1)
  if (Number(shown) === 0) return `no change ${vs}`
  return `${change > 0 ? 'up' : 'down'} ${shown}${suffix} ${vs}`
}

/** "Low confidence: based on 18 tests." when 0 < n < 30, otherwise null. */
export function lowConfidenceNote(n: number | undefined, noun = 'tests'): string | null {
  if (n == null || n <= 0 || n >= LOW_CONFIDENCE_N) return null
  const singular = noun.endsWith('s') ? noun.slice(0, -1) : noun
  return `Low confidence: based on ${formatNumber(n)} ${n === 1 ? singular : noun}.`
}

/** "95% confidence interval 27.0% to 35.9%." for a rate's Wilson interval (proportions 0–1). */
export function intervalText(lower: number, upper: number): string {
  return `95% confidence interval ${formatPercent(lower)} to ${formatPercent(upper)}.`
}

/** A rate or turnaround change between periods with fewer than 30 results each (S2.8a UI review). */
export const TOO_FEW_TO_COMPARE = 'Too few results to compare.'

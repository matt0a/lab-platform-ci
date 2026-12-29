import type {
  DashboardChart,
  DashboardKpi,
  DashboardQcSection,
  DepartmentDashboard,
  MetricRange,
  MetricResult,
  MetricValue,
} from '@/api/dashboard'
import type { components } from '@/api/schema'
import type { KpiKind } from '@/components/charts/kpiText'
import { needsYear } from '@/components/charts/volumeChart'
import { formatDate, formatDateRange } from '@/lib/format'
import { presetFiguresText, type TimeRangeSearch } from '@/lib/timeRange'

export type QcStatusFigures = components['schemas']['MetricQcStatus']

/*
 * Turns the dashboard API answer into what the page shows (plan S2.8a). Pure
 * functions, so each case is tested without rendering. The page shows the
 * server's periods (`range`, `previousRange`), not ones worked out in the
 * browser, so the labels always match the figures.
 */

/** A KPI tile with a number: `results.*` metrics. */
export interface FigureTile {
  type: 'figure'
  label: string
  kind: KpiKind
  value: number | null
  unit?: string
  /** Undefined when the KPI is not compared; null when the previous period has no value. */
  previous?: number | null
  n?: number
  /** n in the previous period: rates and turnaround compare only at 30 on both sides. */
  previousN?: number
  nNoun?: string
  emptyText?: string
  interval?: { lower: number; upper: number } | null
  /**
   * Said instead of the change, for a test count whose period or comparison
   * window starts before the data does (S2.16): "Data starts 1 Nov 2026."
   */
  changeText?: string
}

/** A QC KPI while QC results are being prepared: state only, never a count or a status. */
export interface QcUnavailableTile {
  type: 'qc-unavailable'
  label: string
}

/** A QC KPI the user may not read (no QC_READ in the department, S2.10a): never "being prepared". */
export interface QcNotPermittedTile {
  type: 'qc-not-permitted'
  label: string
}

export interface QcStatusTile {
  type: 'qc-status'
  label: string
  status: QcStatusFigures
}

export type KpiTile = FigureTile | QcUnavailableTile | QcNotPermittedTile | QcStatusTile

const MINUTES_PER_HOUR = 60

const hours = (value: MetricValue | null | undefined): number | null => {
  const minutes = value?.duration?.minutes
  return minutes == null ? null : minutes / MINUTES_PER_HOUR
}

/**
 * One KPI tile, or null for a metric this page does not show as a tile
 * (`qc.violations` and `qc.precision` have their own QC screens, S2.9).
 */
export function kpiTile(kpi: DashboardKpi): KpiTile | null {
  const { label } = kpi
  if (kpi.metric.startsWith('qc.')) {
    if (kpi.qc?.state === 'NOT_PERMITTED') return { type: 'qc-not-permitted', label }
    // The readiness contract (S2.5): an unavailable section is never shown as passing or zero.
    if (!kpi.qc || !kpi.qc.available || !kpi.qc.result) return { type: 'qc-unavailable', label }
    const status = kpi.qc.result.value.qcStatus
    return kpi.metric === 'qc.status' && status ? { type: 'qc-status', label, status } : null
  }
  const result = kpi.result
  if (!result) return null
  const compared = kpi.compare
  switch (result.metric) {
    case 'results.volume':
      return volumeTile(label, result, compared)
    case 'results.positivity_rate':
    case 'results.abnormal_rate': {
      const rate = result.value.rate
      return {
        type: 'figure',
        label,
        kind: 'rate',
        value: rate?.rate ?? null,
        previous: compared ? (result.previous?.rate?.rate ?? null) : undefined,
        n: rate?.denominator ?? 0,
        previousN: compared ? (result.previous?.rate?.denominator ?? 0) : undefined,
        // Positivity counts eligible results only (equivocal ones are left out), so a
        // period can have tests and still none to count: say exactly that.
        ...(result.metric === 'results.positivity_rate'
          ? { nNoun: 'eligible results', emptyText: 'No eligible results' }
          : {}),
        interval:
          kpi.ci && rate && rate.lower != null && rate.upper != null
            ? { lower: rate.lower, upper: rate.upper }
            : null,
      }
    }
    case 'results.tat_median':
    case 'results.tat_p90':
      return {
        type: 'figure',
        label,
        kind: 'hours',
        unit: 'hours',
        value: hours(result.value),
        previous: compared ? hours(result.previous) : undefined,
        n: result.value.duration?.n ?? 0,
        previousN: compared ? (result.previous?.duration?.n ?? 0) : undefined,
        nNoun: 'results',
        emptyText: 'No results released',
      }
    default:
      return null
  }
}

/** "Data starts 26 May 2026." */
export function dataStartsText(dataFrom: string): string {
  return `Data starts ${formatDate(dataFrom)}.`
}

/** "Data starts 26 May 2026, so there is no full earlier period to compare." */
export function noFullEarlierPeriodText(dataFrom: string): string {
  return `Data starts ${formatDate(dataFrom)}, so there is no full earlier period to compare.`
}

/**
 * A test-count tile (dashboard and hub), decided from where the data starts:
 * the API's `dataFrom`, the first day with a stored result for the department
 * and the selected test (S2.16). The API answers days before it with 0, which
 * is not "no tests were done".
 * - Current window wholly before it: the tile's existing no-data state.
 * - Current window straddling it: the count with "Data starts <date>." only.
 * - Otherwise, compared: a comparison window ending before it is "No data for
 *   … to compare."; one straddling it makes no comparison and says why; one
 *   wholly on or after it is compared, so a real rise from 0 reads as a rise.
 * Without `dataFrom` (no stored result) a comparison count of 0 is no data to
 * compare with (S2.15b).
 */
function volumeTile(label: string, result: MetricResult, compared: boolean): FigureTile {
  const tile: FigureTile = { type: 'figure', label, kind: 'count', value: result.value.count }
  const before = result.previous?.count ?? null
  const { dataFrom } = result
  if (dataFrom == null) {
    return { ...tile, previous: compared ? (before === 0 ? null : before) : undefined }
  }
  const { firstDay, lastDay } = result.range
  if (lastDay < dataFrom) return { ...tile, previous: compared ? null : undefined }
  if (firstDay < dataFrom)
    return { ...tile, previous: undefined, changeText: dataStartsText(dataFrom) }
  if (!compared) return { ...tile, previous: undefined }
  const window = result.previousRange
  if (!window || window.lastDay < dataFrom) return { ...tile, previous: null }
  if (window.firstDay < dataFrom) {
    return { ...tile, previous: undefined, changeText: noFullEarlierPeriodText(dataFrom) }
  }
  return { ...tile, previous: before }
}

export function kpiTiles(dashboard: DepartmentDashboard): KpiTile[] {
  return dashboard.kpis.map(kpiTile).filter((tile): tile is KpiTile => tile !== null)
}

/**
 * How the dashboard draws a configured chart (plan S2.8a, S2.8b):
 * - `volume`: `results.volume`, any grouping;
 * - `positivity`: `results.positivity_rate` by day or week, with its band;
 * - `rate-bars`: `results.positivity_rate` or `results.abnormal_rate` by test or region;
 * - `turnaround`: `results.tat_median` by day or week, with the P90 beside it;
 * - `qc-violations`: `qc.violations` by test, under the QC section contract (S2.5).
 */
export type DashboardChartKind =
  'volume' | 'positivity' | 'rate-bars' | 'turnaround' | 'qc-violations'

export type DashboardChartEntry =
  | {
      kind: Exclude<DashboardChartKind, 'qc-violations'>
      chart: DashboardChart
      result: MetricResult
    }
  | {
      kind: 'qc-violations'
      chart: DashboardChart
      /** The QC section: figures, or only its state (being prepared, not permitted). */
      qc: DashboardQcSection | null
    }

const OVER_TIME = new Set(['day', 'week'])
const BY_CATEGORY = new Set(['test', 'region'])

export function chartKind(chart: DashboardChart): DashboardChartKind | null {
  const groupBy = chart.groupBy ?? ''
  if (chart.metric === 'results.volume') return 'volume'
  if (chart.metric === 'results.positivity_rate' && OVER_TIME.has(groupBy)) return 'positivity'
  if (
    (chart.metric === 'results.positivity_rate' || chart.metric === 'results.abnormal_rate') &&
    BY_CATEGORY.has(groupBy)
  ) {
    return 'rate-bars'
  }
  if (chart.metric === 'results.tat_median' && OVER_TIME.has(groupBy)) return 'turnaround'
  if (chart.metric === 'qc.violations' && groupBy === 'test') return 'qc-violations'
  return null
}

/**
 * The charts the dashboard draws, in the config's order. A QC chart is
 * always listed, with its QC section (its state is shown when there are no
 * figures); a results chart without figures is left out.
 */
export function dashboardCharts(dashboard: DepartmentDashboard): DashboardChartEntry[] {
  return dashboard.charts.flatMap((chart): DashboardChartEntry[] => {
    const kind = chartKind(chart)
    if (kind === 'qc-violations') return [{ kind, chart, qc: chart.qc }]
    return kind && chart.result ? [{ kind, chart, result: chart.result }] : []
  })
}

/**
 * The name of a positivity line: the KPI's own label for the same rate
 * ("Dengue NS1 positivity"), else "<test name> positivity".
 */
export function positivitySeriesName(
  dashboard: DepartmentDashboard,
  chart: DashboardChart,
  testNames: ReadonlyMap<string, string>,
): string {
  const kpi = dashboard.kpis.find(
    (entry) => entry.metric === chart.metric && (entry.test ?? null) === (chart.test ?? null),
  )
  if (kpi) return kpi.label
  return chart.test ? `${testNames.get(chart.test) ?? chart.test} positivity` : 'Positivity'
}

/** `18 Oct – 16 Nov 2026`. */
export function rangeLabel(range: Pick<MetricRange, 'firstDay' | 'lastDay'>): string {
  return formatDateRange(range.firstDay, range.lastDay)
}

/**
 * The comparison period for "vs ..." wording: `18 Sep – 17 Oct`, with its
 * year when that is not the year of the range compared or this year (S2.8a
 * UI review): "vs 1 Dec – 31 Dec 2024", never a month that seems to come.
 */
export function comparisonLabel(previous: MetricRange, range: MetricRange, today: string): string {
  return formatDateRange(previous.firstDay, previous.lastDay, {
    withYear: needsYear(previous.lastDay, range.lastDay, today),
  })
}

/**
 * Said once under the counts when their period ends today (S2.16): the
 * figures are not changed, only read with care.
 */
export const TODAY_COUNTS_NOTE =
  'Counts include today, which is not over yet, so they may still go up.'

/** The period of the figures on screen ends today (Guyana): counts may still go up. */
export function endsToday(range: Pick<MetricRange, 'lastDay'>, today: string): boolean {
  return range.lastDay === today
}

/** The period, saying when it includes today: "21 Oct – 19 Nov 2026, today so far". */
export function periodLabel(range: MetricRange, today: string): string {
  const label = rangeLabel(range)
  return range.firstDay <= today && today <= range.lastDay ? `${label}, today so far` : label
}

/**
 * The name of a volume chart's series: the KPI's own label for the same
 * count ("Dengue NS1 tests"), so the page uses one name for one thing (S2.8a
 * UI review); otherwise the test's name, or "Tests completed".
 */
export function chartSeriesName(
  dashboard: DepartmentDashboard,
  chart: DashboardChart,
  testNames: ReadonlyMap<string, string>,
): string {
  const kpi = dashboard.kpis.find(
    (entry) => entry.metric === chart.metric && (entry.test ?? null) === (chart.test ?? null),
  )
  if (kpi) return kpi.label
  return chart.test ? `${testNames.get(chart.test) ?? chart.test} tests` : 'Tests completed'
}

/**
 * While new figures load, the old ones stay on screen: name their period, and
 * the one coming (S2.8a UI review), so "320" is never read as the new count.
 * "Showing 13 Nov – 19 Nov 2026 while the 90-day figures load."
 */
export function loadingText(shown: MetricRange, requested: TimeRangeSearch): string {
  const coming =
    requested.range === 'custom'
      ? requested.from && requested.to
        ? `the figures for ${formatDateRange(requested.from, requested.to)}`
        : 'the new figures'
      : presetFiguresText(requested.range)
  return `Showing ${rangeLabel(shown)} while ${coming} load.`
}

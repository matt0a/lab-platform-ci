import { useMemo, type ReactNode } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'

import type { DepartmentSummary, Me } from '@/api/auth'
import {
  departmentDashboardQueryOptions,
  hasUnavailableQc,
  isPreparing,
  periodQuery,
  preparingRetryMs,
  type DepartmentDashboard,
} from '@/api/dashboard'
import { useDepartmentTests } from '@/api/entry'
import { describeApiError } from '@/api/problem'
import { Kpi } from '@/components/charts/Kpi'
import { TimeRangePicker } from '@/components/charts/TimeRangePicker'
import { EmptyState } from '@/components/layout/EmptyState'
import { PageHeader } from '@/components/layout/PageHeader'
import { Alert } from '@/components/ui/alert'
import { Button, buttonVariants } from '@/components/ui/button'
import { canInDepartment } from '@/features/auth/access'
import { ExportDialog } from '@/features/exports/ExportDialog'
import { usePageReady } from '@/features/shell/pageReady'
import { formatDateTime } from '@/lib/format'
import { guyanaToday, METRICS_DATE_BOUNDS, type TimeRangeSearch } from '@/lib/timeRange'

import {
  chartSeriesName,
  comparisonLabel,
  dashboardCharts,
  endsToday,
  kpiTiles,
  loadingText,
  periodLabel,
  positivitySeriesName,
  rangeLabel,
  TODAY_COUNTS_NOTE,
  type DashboardChartEntry,
  type KpiTile,
} from './dashboardView'
import { toDashboardSearch } from './dashboardSearch'
import { FiguresUpdatingNote } from './FiguresUpdatingNote'
import { LatestResults } from './LatestResults'
import { QcKpi } from './QcKpi'
import { QcViolationsPanel } from './QcViolationsPanel'
import { RateChartPanel } from './RateChartPanel'
import { TurnaroundChartPanel } from './TurnaroundChartPanel'
import { VolumeChartPanel } from './VolumeChartPanel'

interface DashboardPageProps {
  department: DepartmentSummary
  me: Me
  /** The time range from the URL, parsed by `timeRangeSearchSchema`. */
  search: TimeRangeSearch
  /** Write a new time range to the URL (a new history entry). */
  onSearchChange: (next: TimeRangeSearch) => void
  /** The current time; injectable for tests. */
  now?: Date
}

/** Seconds, for "This page tries again in 10 seconds." */
const seconds = (ms: number) => Math.round(ms / 1000)

/**
 * `/d/$dept` (plan S2.8a, S2.8b): the department's dashboard, built from its
 * dashboard config: the time range (in the URL), the KPI row with the change
 * from the previous period, the volume, positivity, rate and turnaround
 * charts, and the latest results. Server data comes only through TanStack
 * Query; the periods shown are the server's. After the user's own save, the
 * figures are fetched again once they include it (S2.4b).
 */
export function DashboardPage({ department, me, search, onSearchChange, now }: DashboardPageProps) {
  const code = department.code
  const period = periodQuery(search)
  const dashboardQuery = useQuery(departmentDashboardQueryOptions(code, period))
  // RESULT_READ in this department: the results link, the latest results and the
  // department's tests (their API needs it). A Viewer (M3.4) reads the figures only.
  const canReadResults = canInDepartment(me, code, 'RESULT_READ')
  const testsQuery = useDepartmentTests(code, canReadResults)
  const testNames = useMemo(
    () => new Map((testsQuery.data ?? []).map((test) => [test.code, test.name])),
    [testsQuery.data],
  )
  const today = guyanaToday(now ?? new Date())

  // No "Enter result" for a department with no tests set up yet (Microbiology before its
  // culture test, S3b.3 UI review); it appears by itself once a test is configured. Only a
  // list that loaded empty and is not in error counts: a failed refresh keeps the old data.
  const canEnter =
    canInDepartment(me, code, 'RESULT_ENTER') &&
    !(testsQuery.isSuccess && testsQuery.data.length === 0)
  // Export is a secondary action (plan S3.2), only with EXPORT in this department.
  const canExport = canInDepartment(me, code, 'EXPORT')
  const actions = (
    <>
      {canExport ? <ExportDialog department={department} search={search} now={now} /> : null}
      {canReadResults ? (
        <Link
          to="/d/$dept/results"
          params={{ dept: code }}
          search={toDashboardSearch(search)}
          className={buttonVariants({ variant: 'secondary' })}
        >
          View results
        </Link>
      ) : null}
      {canEnter ? (
        <Link
          to="/d/$dept/results/new"
          params={{ dept: code }}
          className={buttonVariants({ variant: 'primary' })}
        >
          Enter result
        </Link>
      ) : null}
    </>
  )

  const error = dashboardQuery.error
  const dashboard = dashboardQuery.data
  // The page-ready marker (S2.11): this range's figures on screen, none of them being prepared.
  usePageReady(
    !error &&
      !!dashboard &&
      !dashboardQuery.isPlaceholderData &&
      (testsQuery.isSuccess || !canReadResults) &&
      !hasUnavailableQc(dashboard),
  )
  let body: ReactNode
  if (error && isPreparing(error)) {
    body = (
      <div className="flex max-w-(--form-max-width) flex-col items-start gap-4">
        <Alert variant="info" role="status" title="Statistics are being prepared">
          The figures are being brought up to date after a restart or a data load. This page tries
          again in {seconds(preparingRetryMs(error))} seconds.
        </Alert>
      </div>
    )
  } else if (error) {
    body = (
      <div className="flex max-w-(--form-max-width) flex-col items-start gap-4">
        <Alert variant="error" role="alert" title="The dashboard could not be loaded.">
          {describeApiError(error).errors[0]?.message}
        </Alert>
        <Button type="button" variant="secondary" onClick={() => void dashboardQuery.refetch()}>
          Try again
        </Button>
      </div>
    )
  } else if (!dashboard) {
    body = (
      <p role="status" className="text-sm text-muted">
        Loading the dashboard…
      </p>
    )
  } else {
    body = (
      <DashboardFigures
        code={code}
        departmentName={department.name}
        dashboard={dashboard}
        updating={dashboardQuery.isPlaceholderData}
        requested={search}
        updatedAt={dashboardQuery.dataUpdatedAt}
        testNames={testNames}
        today={today}
        canReadResults={canReadResults}
      />
    )
  }

  return (
    <>
      <title>{`Dashboard – ${department.name} – NPHRL Lab Data Platform`}</title>
      <PageHeader
        title={`${department.name} dashboard`}
        description={`Tests, turnaround and quality control in ${department.name}.`}
        actions={actions}
      />
      <div className="flex flex-col gap-6">
        <section aria-label="Time range">
          <TimeRangePicker
            value={search}
            onChange={onSearchChange}
            now={now}
            bounds={METRICS_DATE_BOUNDS}
          />
        </section>
        {body}
      </div>
    </>
  )
}

interface DashboardFiguresProps {
  code: string
  departmentName: string
  dashboard: DepartmentDashboard
  /** The figures are still those of the previous range while the new ones load. */
  updating: boolean
  /** The range the user asked for (in the URL), named while its figures load. */
  requested: TimeRangeSearch
  updatedAt: number
  testNames: ReadonlyMap<string, string>
  today: string
  /** RESULT_READ in this department: the latest results are listed. */
  canReadResults: boolean
}

function DashboardFigures({
  code,
  departmentName,
  dashboard,
  updating,
  requested,
  updatedAt,
  testNames,
  today,
  canReadResults,
}: DashboardFiguresProps) {
  const tiles = kpiTiles(dashboard)
  const charts = dashboardCharts(dashboard)
  const vs = comparisonLabel(dashboard.previousRange, dashboard.range, today)
  const range = rangeLabel(dashboard.range)

  if (dashboard.kpis.length === 0 && dashboard.charts.length === 0) {
    return (
      <EmptyState
        title={`No dashboard is set up for ${departmentName} yet.`}
        // A caller without RESULT_READ has no "View results" (M3-U2): no instruction for a button it lacks.
        description={
          canReadResults
            ? "Use View results to see the department's results."
            : 'Its figures will appear here once a dashboard is set up.'
        }
      />
    )
  }

  return (
    <div
      className="flex flex-col gap-6"
      data-slot="dashboard-figures"
      data-updating={updating ? 'true' : undefined}
    >
      <div className="flex flex-col gap-1">
        <p role="status" className="text-sm text-muted" data-slot="dashboard-updated">
          {/* Always the period of the figures on screen (S2.8a UI review): while the
              requested ones load, the old ones stay and are named as such. */}
          {updating
            ? loadingText(dashboard.range, requested)
            : `Figures for ${periodLabel(dashboard.range, today)}. Updated ${formatDateTime(updatedAt)}.`}
        </p>
        <FiguresUpdatingNote />
      </div>
      {tiles.length > 0 ? (
        <section aria-labelledby="dashboard-kpis" aria-busy={updating || undefined}>
          <h2 id="dashboard-kpis" className="sr-only">
            Key figures
          </h2>
          <div className="grid grid-cols-2 gap-4 lg:grid-cols-3 xl:grid-cols-5">
            {tiles.map((tile, index) => (
              <KpiTileView key={`${tile.label}-${index}`} tile={tile} vs={vs} range={range} />
            ))}
          </div>
          {/* Once for the row, not on each tile (S2.16), from the period of the figures on screen. */}
          {endsToday(dashboard.range, today) &&
          tiles.some((tile) => tile.type === 'figure' && tile.kind === 'count') ? (
            <p className="mt-3 text-sm text-muted" data-slot="today-note">
              {TODAY_COUNTS_NOTE}
            </p>
          ) : null}
        </section>
      ) : null}
      {charts.map((entry, index) => (
        <DashboardChartView
          key={`${entry.chart.title}-${index}`}
          code={code}
          dashboard={dashboard}
          entry={entry}
          testNames={testNames}
          today={today}
          updating={updating}
        />
      ))}
      {canReadResults ? (
        <LatestResults department={code} range={dashboard.range} search={requested} />
      ) : null}
    </div>
  )
}

interface DashboardChartViewProps {
  code: string
  dashboard: DepartmentDashboard
  entry: DashboardChartEntry
  testNames: ReadonlyMap<string, string>
  today: string
  updating: boolean
}

/** One configured chart, drawn by the panel for its kind. */
function DashboardChartView({
  code,
  dashboard,
  entry,
  testNames,
  today,
  updating,
}: DashboardChartViewProps) {
  if (entry.kind === 'qc-violations') {
    return (
      <QcViolationsPanel
        chart={entry.chart}
        qc={entry.qc}
        range={dashboard.range}
        updating={updating}
      />
    )
  }
  const { kind, chart, result } = entry
  if (kind === 'volume') {
    return (
      <VolumeChartPanel
        department={code}
        chart={chart}
        result={result}
        seriesName={chartSeriesName(dashboard, chart, testNames)}
        today={today}
        updating={updating}
      />
    )
  }
  if (kind === 'turnaround') {
    return (
      <TurnaroundChartPanel
        department={code}
        chart={chart}
        result={result}
        today={today}
        updating={updating}
      />
    )
  }
  return (
    <RateChartPanel
      chart={chart}
      result={result}
      shape={kind === 'positivity' ? 'positivity' : 'bars'}
      seriesName={positivitySeriesName(dashboard, chart, testNames)}
      testName={(chart.test && testNames.get(chart.test)) || chart.test || 'All tests'}
      today={today}
      updating={updating}
    />
  )
}

export function KpiTileView({ tile, vs, range }: { tile: KpiTile; vs: string; range: string }) {
  if (tile.type === 'qc-unavailable')
    return <QcKpi label={tile.label} state="preparing" rangeLabel={range} />
  if (tile.type === 'qc-not-permitted')
    return <QcKpi label={tile.label} state="not-permitted" rangeLabel={range} />
  if (tile.type === 'qc-status') {
    return <QcKpi label={tile.label} state={tile.status} rangeLabel={range} />
  }
  return (
    <Kpi
      label={tile.label}
      kind={tile.kind}
      value={tile.value}
      unit={tile.unit}
      previous={tile.previous}
      comparisonLabel={vs}
      n={tile.n}
      previousN={tile.previousN}
      nNoun={tile.nNoun}
      emptyText={tile.emptyText}
      interval={tile.interval}
      changeText={tile.changeText}
    />
  )
}

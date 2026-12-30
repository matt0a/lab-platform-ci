import { useEffect, useMemo, useState, type ReactNode } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'

import type { DepartmentSummary, Me } from '@/api/auth'
import {
  amrAntibiogramQueryOptions,
  amrChartQueryOptions,
  amrDashboardQueryOptions,
  amrOrganismsQueryOptions,
  isFacilityNotFound,
  type AmrChartQuery,
} from '@/api/amr'
import {
  isPreparing,
  periodQuery,
  preparingRetryMs,
  type DepartmentDashboard,
} from '@/api/dashboard'
import { activeFacilitiesQueryOptions, useDepartmentTests } from '@/api/entry'
import { describeApiError } from '@/api/problem'
import { TimeRangePicker } from '@/components/charts/TimeRangePicker'
import { EmptyState } from '@/components/layout/EmptyState'
import { PageHeader } from '@/components/layout/PageHeader'
import { Alert } from '@/components/ui/alert'
import { Button, buttonVariants } from '@/components/ui/button'
import { canInDepartment } from '@/features/auth/access'
import { toDashboardSearch } from '@/features/dashboard/dashboardSearch'
import { endsToday, periodLabel, TODAY_COUNTS_NOTE } from '@/features/dashboard/dashboardView'
import { FiguresUpdatingNote } from '@/features/dashboard/FiguresUpdatingNote'
import { ExportDialog, type ExportFacility } from '@/features/exports/ExportDialog'
import { usePageReady } from '@/features/shell/pageReady'
import { formatDateTime } from '@/lib/format'
import {
  guyanaToday,
  METRICS_DATE_BOUNDS,
  resolveTimeRange,
  type TimeRangeSearch,
} from '@/lib/timeRange'

import { AmrCharts } from './AmrCharts'
import { AmrKpi } from './AmrKpi'
import { AntibiogramSection } from './AntibiogramSection'
import {
  isFacilityCode,
  resistanceFromUrl,
  specimenFromUrl,
  type ResistanceValue,
  type SpecimenValue,
} from './amrSearch'
import {
  amrLoadingText,
  amrTiles,
  contaminationReference,
  CULTURE_TILE_HEIGHT,
  dashboardFacility,
  FACILITY_CULTURE_TILE_HEIGHT,
  facilityPhrase,
  facilityShown,
  settleDelay,
} from './amrView'
import { FacilityFilter } from './FacilityFilter'

interface AmrDashboardPageProps {
  department: DepartmentSummary
  me: Me
  /** The time range from the URL. */
  search: TimeRangeSearch
  /** The facility text from the URL; null for every facility. */
  facility: string | null
  /** Write a new time range to the URL, keeping the facility. */
  onSearchChange: (next: TimeRangeSearch) => void
  /**
   * Write a new facility to the URL, keeping the time range (null: every
   * facility); `replace` replaces the current history entry.
   */
  onFacilityChange: (next: string | null, options: { replace: boolean }) => void
  /** The resistance tab of the charts, from the URL (ESBL when absent; S3b.9c). */
  resistance?: ResistanceValue
  /** Write a new resistance tab to the URL, keeping the rest (replaces the history entry). */
  onResistanceChange?: (next: ResistanceValue) => void
  /** The organisms chart's specimen tab, from the URL (all specimens when absent; S3b.15). */
  specimen?: SpecimenValue
  /** Write a new specimen tab to the URL, keeping the rest (replaces the history entry). */
  onSpecimenChange?: (next: SpecimenValue) => void
  /** The current time; injectable for tests. */
  now?: Date
}

/** The series the charts draw (plan S3b.9c). */
const CHARTS = {
  month: { metric: 'amr.priority_resistance', groupBy: 'month' },
  facility: { metric: 'amr.priority_resistance', groupBy: 'facility' },
  specimen: { metric: 'amr.positivity', groupBy: 'specimen' },
} as const satisfies Record<string, AmrChartQuery>

/** Seconds, for "This page tries again in 10 seconds." */
const seconds = (ms: number) => Math.round(ms / 1000)

/**
 * `/d/micro` (plan S3b.9b): the Microbiology dashboard. The time range and
 * the facility ("All facilities" by default) live in the URL; the KPI row
 * shows cultures, blood cultures positive and possibly contaminated, and the
 * priority resistance shares, each with the counts behind it, as the API
 * gives them (S3b.9a). Same states as the other dashboards (S2.8a/b):
 * loading, being prepared, error with a retry, empty; the old figures stay,
 * named, while new ones load. Figures only: nothing names, ranks or
 * recommends an antibiotic (D51); only organisms are ranked. Below the KPI
 * rows (S3b.9c, S3b.15): positivity by specimen beside the top organisms by
 * specimen, the organisms over time, then priority resistance by month and
 * facility, asked for at the same time as the KPIs. One `amr.organisms`
 * request serves the organisms table and every tab of its chart. Last, the
 * antibiogram (S3b.13): one `amr.antibiogram` request per range and facility,
 * percent susceptible in the API's fixed order, figures only.
 */
export function AmrDashboardPage({
  department,
  me,
  search,
  facility,
  onSearchChange,
  onFacilityChange,
  resistance = 'esbl',
  onResistanceChange,
  specimen = 'all',
  onSpecimenChange,
  now,
}: AmrDashboardPageProps) {
  const code = department.code
  const period = periodQuery(search)
  // The facility whose figures are asked for: the URL's, once it has settled (see settleDelay).
  const [requested, setRequested] = useState(facility)
  // Text that cannot be a facility code is never sent: it is shown as not found straight away.
  const malformed = requested != null && !isFacilityCode(requested)
  const dashboardQuery = useQuery({
    ...amrDashboardQueryOptions(code, period, requested),
    enabled: !malformed,
  })
  /*
   * The all-facilities figures for the same period, beside a facility's
   * contamination rate (S3b.9d, D76): the query "All facilities" makes, asked
   * for alongside the facility's (never after it). Its loading, failing or
   * being prepared changes nothing else on the page.
   */
  const referenceWanted = requested != null && !malformed
  const referenceQuery = useQuery({
    ...amrDashboardQueryOptions(code, period, null),
    enabled: referenceWanted,
  })
  // The charts' series, asked for alongside the KPIs, for the same range and facility.
  const chartQuery = (chart: AmrChartQuery) => ({
    ...amrChartQueryOptions(code, chart, period, requested),
    enabled: !malformed,
  })
  const monthQuery = useQuery(chartQuery(CHARTS.month))
  const facilityChartQuery = useQuery(chartQuery(CHARTS.facility))
  const specimenQuery = useQuery(chartQuery(CHARTS.specimen))
  // The organisms table and chart (S3b.15): one request per range and facility; a tab sends none.
  const organismsQuery = useQuery({
    ...amrOrganismsQueryOptions(code, period, requested),
    enabled: !malformed,
  })
  // The antibiogram (plan S3b.13): one request per range and facility, like the organisms.
  const antibiogramQuery = useQuery({
    ...amrAntibiogramQueryOptions(code, period, requested),
    enabled: !malformed,
  })
  const facilitiesQuery = useQuery(activeFacilitiesQueryOptions())
  const facilityNames = useMemo(
    () => new Map((facilitiesQuery.data ?? []).map((entry) => [entry.code, entry.name])),
    [facilitiesQuery.data],
  )
  // RESULT_READ in this department: the results link and the department's tests (their API
  // needs it). A Viewer (main-application plan M3.4) reads the figures only.
  const canReadResults = canInDepartment(me, code, 'RESULT_READ')
  const testsQuery = useDepartmentTests(code, canReadResults)
  const today = guyanaToday(now ?? new Date())

  const canEnter =
    canInDepartment(me, code, 'RESULT_ENTER') &&
    !(testsQuery.isSuccess && testsQuery.data.length === 0)
  // EXPORT in the route's department (plan S3b.12): depends only on `me`, so the button is
  // there from the first frame, in every state, and the header never moves.
  const canExport = canInDepartment(me, code, 'EXPORT')
  const error = dashboardQuery.error
  const dashboard = dashboardQuery.data
  const notFound = requested != null && (malformed || (error != null && isFacilityNotFound(error)))
  /*
   * The export follows the URL's facility, the user's choice, also while it
   * settles (S3b.12). Text that is not a code, or a code the API answered as
   * not found, blocks the export with the page's "Facility not found"; a new
   * code still settling is exported as chosen (the API's 404 is handled in
   * the dialog). Names come from `GET /facilities` (facilityText), never from
   * the dashboard's on-screen phrase: an export never carries its word joiner.
   */
  const exportFacilityNotFound =
    facility != null && (!isFacilityCode(facility) || (facility === requested && notFound))
  const exportFacility: ExportFacility | null =
    facility == null
      ? null
      : exportFacilityNotFound
        ? { code: facilityShown(facility), name: null }
        : { code: facility, name: facilityNames.get(facility) ?? null }
  const actions = (
    <>
      {canExport ? (
        <ExportDialog
          variant="cultures"
          department={department}
          search={search}
          facility={exportFacility}
          facilityNotFound={exportFacilityNotFound}
          now={now}
        />
      ) : null}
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

  /*
   * The page-ready marker (S2.11), under the dashboards' rules: this range's
   * and this facility's figures on screen, the KPIs and every chart's series
   * in (none of them the previous ones kept while new ones load, none failed
   * or being prepared), and never on "Facility not found" or an error.
   */
  const chartsSettled = [
    monthQuery,
    facilityChartQuery,
    specimenQuery,
    organismsQuery,
    antibiogramQuery,
  ].every((query) => query.data !== undefined && !query.isPlaceholderData && query.error == null)
  // With a facility, the all-facilities answer has settled too: in (not an older one kept), or
  // failed, or being prepared (an error as well), so it never holds the marker back for good.
  const referenceSettled =
    !referenceWanted ||
    (referenceQuery.data !== undefined && !referenceQuery.isPlaceholderData) ||
    referenceQuery.error != null
  usePageReady(
    !notFound &&
      !error &&
      !!dashboard &&
      !dashboardQuery.isPlaceholderData &&
      Object.is(facility, requested) &&
      (testsQuery.isSuccess || !canReadResults) &&
      chartsSettled &&
      referenceSettled,
  )
  useEffect(() => {
    if (Object.is(facility, requested)) return undefined
    const timer = setTimeout(() => setRequested(facility), settleDelay(facility, notFound))
    return () => clearTimeout(timer)
  }, [facility, requested, notFound])
  let body: ReactNode
  if (notFound) {
    const shown = facilityShown(requested)
    const what =
      shown === 'no code'
        ? 'The address names a facility but gives no code.'
        : `No facility on the list has the code “${shown}”.`
    body = (
      <EmptyState
        title="Facility not found"
        description={`${what} It may be mistyped or no longer offered. Choose a facility from the list, or show the figures for all facilities.`}
        action={
          <Link
            to="/d/$dept"
            params={{ dept: code }}
            search={{
              ...toDashboardSearch(search),
              facility: undefined,
              resistance: resistanceFromUrl(resistance),
              specimen: specimenFromUrl(specimen),
            }}
            className={buttonVariants({ variant: 'secondary' })}
          >
            Show all facilities
          </Link>
        }
      />
    )
  } else if (error && isPreparing(error)) {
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
      <AmrFigures
        departmentName={department.name}
        dashboard={dashboard}
        facilitySelected={facility != null || requested != null}
        // Null unless both answers are for the same period (see contaminationReference).
        reference={referenceWanted ? contaminationReference(referenceQuery.data, dashboard) : null}
        updating={dashboardQuery.isPlaceholderData || facility !== requested}
        updatedAt={dashboardQuery.dataUpdatedAt}
        facilityNames={facilityNames}
        today={today}
        canReadResults={canReadResults}
        charts={
          <AmrCharts
            month={monthQuery}
            facility={facilityChartQuery}
            specimen={specimenQuery}
            organisms={organismsQuery}
            specimenTab={specimen}
            onSpecimenTabChange={onSpecimenChange}
            settling={facility !== requested}
            requestedFacility={requested}
            requestedRange={resolveTimeRange(search, now ?? new Date()).label}
            resistance={resistance}
            onResistanceChange={onResistanceChange}
            facilityNames={facilityNames}
          />
        }
        antibiogram={
          <AntibiogramSection
            antibiogram={antibiogramQuery}
            updating={antibiogramQuery.isPlaceholderData || facility !== requested}
            requestedPhrase={facilityPhrase(requested, facilityNames)}
            requestedRange={resolveTimeRange(search, now ?? new Date()).label}
            facilityNames={facilityNames}
          />
        }
      />
    )
  }

  return (
    <>
      <title>{`Dashboard – ${department.name} – NPHRL Lab Data Platform`}</title>
      <PageHeader
        title={`${department.name} dashboard`}
        description="Cultures, organisms and priority resistance, for all facilities or one."
        actions={actions}
      />
      <div className="flex flex-col gap-6">
        <section aria-label="Filters" className="flex flex-col gap-3">
          <TimeRangePicker
            value={search}
            onChange={onSearchChange}
            now={now}
            bounds={METRICS_DATE_BOUNDS}
          />
          <FacilityFilter
            value={facility}
            facilities={facilitiesQuery.data}
            listFailed={facilitiesQuery.isError && !facilitiesQuery.data}
            notFound={notFound}
            onChange={onFacilityChange}
          />
        </section>
        {body}
      </div>
    </>
  )
}

interface AmrFiguresProps {
  departmentName: string
  dashboard: DepartmentDashboard
  /**
   * The URL names a facility, or the facility asked for is still one (S3b.9d):
   * the culture row takes the larger reserve at once on choosing a facility,
   * before any figure for it arrives, and keeps it on clearing until the
   * facility's figures (and their line) give way to all facilities' (one tick
   * later), so the row moves once and the line never shows at the smaller height.
   */
  facilitySelected: boolean
  /** The all-facilities line for the contamination tile (S3b.9d), or null. */
  reference: string | null
  /** The figures are still those of the previous range or facility while the new ones load. */
  updating: boolean
  updatedAt: number
  facilityNames: ReadonlyMap<string, string>
  today: string
  /** The charts below the KPI row (S3b.9c). */
  charts: ReactNode
  /** The antibiogram, the last section of the page (S3b.13). */
  antibiogram: ReactNode
  /** RESULT_READ in this department: only then does the empty state point at "View results" (M3-U2). */
  canReadResults: boolean
}

function AmrFigures({
  departmentName,
  dashboard,
  facilitySelected,
  reference,
  updating,
  updatedAt,
  facilityNames,
  today,
  charts,
  antibiogram,
  canReadResults,
}: AmrFiguresProps) {
  const { cultures, resistance } = amrTiles(dashboard, reference)
  if (cultures.length === 0 && resistance.length === 0) {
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
  // The figures' own facility and period (the API's), so the line always matches them.
  const figuresFacility = dashboardFacility(dashboard)
  const shownFacility = facilityPhrase(figuresFacility, facilityNames)
  // What to do without figures is said in each tile it concerns (browser review, S3b.9c).
  // The counts' period ends today: they may still go up (S2.16, as on the dashboards and hub).
  const todayNote =
    endsToday(dashboard.range, today) && cultures.some((tile) => tile.type === 'count')
  return (
    <div
      className="flex flex-col gap-6"
      data-slot="dashboard-figures"
      data-updating={updating ? 'true' : undefined}
    >
      <div className="flex flex-col gap-1">
        <p role="status" className="text-sm text-muted" data-slot="dashboard-updated">
          {updating
            ? amrLoadingText(dashboard.range, shownFacility)
            : `Figures for ${periodLabel(dashboard.range, today)}, ${shownFacility}. Updated ${formatDateTime(updatedAt)}.`}
        </p>
        <FiguresUpdatingNote />
      </div>
      {cultures.length > 0 ? (
        <section
          aria-labelledby="amr-cultures"
          aria-busy={updating || undefined}
          className="flex flex-col gap-3"
        >
          <h2 id="amr-cultures" className="text-lg text-text">
            Cultures
          </h2>
          <div className="grid grid-cols-2 gap-4 lg:grid-cols-3 xl:grid-cols-5">
            {/* One height per choice (S3b.9d): the line arriving never moves the page. */}
            {cultures.map((tile) => (
              <AmrKpi
                key={tile.label}
                tile={tile}
                height={facilitySelected ? FACILITY_CULTURE_TILE_HEIGHT : CULTURE_TILE_HEIGHT}
              />
            ))}
          </div>
          {/* Outside any status region, so it is not announced on every update (S2.16). */}
          {todayNote ? (
            <p className="text-sm text-muted" data-slot="today-note">
              {TODAY_COUNTS_NOTE}
            </p>
          ) : null}
        </section>
      ) : null}
      {resistance.length > 0 ? (
        <section
          aria-labelledby="amr-resistance"
          aria-busy={updating || undefined}
          className="flex flex-col gap-3"
        >
          <div className="flex flex-col gap-1">
            <h2 id="amr-resistance" className="text-lg text-text">
              Priority resistance
            </h2>
            <p className="max-w-(--form-max-width) text-sm text-muted">
              Share of screened isolates with each resistance, counting each patient’s first isolate
              of an organism in the period. A share is shown from 30 screened isolates; isolates not
              screened are left out of it.
            </p>
          </div>
          <div className="grid grid-cols-2 gap-4 lg:grid-cols-3 xl:grid-cols-5">
            {resistance.map((tile) => (
              <AmrKpi key={tile.phenotype} tile={tile} />
            ))}
          </div>
        </section>
      ) : null}
      {charts}
      {antibiogram}
    </div>
  )
}

import { Suspense, useId, useMemo, useState, type ReactNode } from 'react'
import { useQueries, useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { ArrowLeft } from 'lucide-react'

import type { DepartmentSummary } from '@/api/auth'
import { isPreparing } from '@/api/dashboard'
import { useDepartmentTests } from '@/api/entry'
import { describeApiError, isApiError } from '@/api/problem'
import {
  leveyJenningsQueryOptions,
  qcLotsQueryOptions,
  type QcLeveyJennings,
  type QcLotBoundary,
} from '@/api/qc'
import { ChartErrorBoundary, type ChartFailure } from '@/components/charts/ChartErrorBoundary'
import { ChartFrame } from '@/components/charts/ChartFrame'
import { CHART_HEIGHTS } from '@/components/charts/chartSize'
import { axisTitle, type ChartSpec } from '@/components/charts/chartSpec'
import { controlInSentence, kitLimitChart } from '@/components/charts/kitLimitChart'
import { LazyEChart } from '@/components/charts/LazyEChart'
import { leveyJenningsChart } from '@/components/charts/leveyJenningsChart'
import { TimeRangePicker } from '@/components/charts/TimeRangePicker'
import { EmptyState } from '@/components/layout/EmptyState'
import { PageHeader } from '@/components/layout/PageHeader'
import { Alert } from '@/components/ui/alert'
import { Button, buttonVariants } from '@/components/ui/button'
import { toDashboardSearch } from '@/features/dashboard/dashboardSearch'
import { NotFoundContent } from '@/features/shell/NotFoundContent'
import { usePageReady } from '@/features/shell/pageReady'
import { formatDate, inPeriod } from '@/lib/format'
import { reloadPage } from '@/lib/reloadPage'
import type { TimeRangeSearch } from '@/lib/timeRange'
import { cn } from '@/lib/utils'

import { ControlLevelSwitch } from './ControlLevelSwitch'
import { LeveyJenningsReadings } from './LeveyJenningsReadings'
import {
  chartInput,
  chartKind,
  chartReadings,
  kitLimitDescription,
  kitLimitInput,
  levelLots,
  limitValueTitle,
  lotPeriodText,
  neighbourLotIds,
} from './leveyJenningsView'
import { QcPreparingNotice } from './QcPreparingNotice'
import {
  chartSearchForRun,
  chartState,
  chartWindow,
  lotPeriodSearch,
  type ChartOrigin,
} from './qcSearch'
import { useFreshAfterPreparing } from './useFreshAfterPreparing'
import { useWholeLots, wholeLotDecimals } from './useWholeLots'

interface LeveyJenningsPageProps {
  department: DepartmentSummary
  /** Internal id of the control lot (a numeric level or a limit control). */
  lotId: string
  /** The chart's time range from the URL. */
  search: TimeRangeSearch
  /** Write a new time range to the URL (a new history entry). */
  onSearchChange: (next: TimeRangeSearch) => void
  /** Where the chart was opened from, if not the QC runs list: the back link returns there. */
  back?: ChartOrigin
  /** The current time; injectable for tests. */
  now?: Date
}

/**
 * The figures drawn: the lot's chart data and its neighbours', for one
 * period, and every reading of those lots (for each lot's precision).
 */
interface Drawn {
  charts: readonly QcLeveyJennings[]
  wholeLots: readonly QcLeveyJennings[]
  rangeLabel: string
  /** First day of the period, `yyyy-MM-dd`: a later first reading is noted under the chart. */
  rangeFrom: string
}

const sameList = (a: readonly unknown[], b: readonly unknown[]) =>
  a.length === b.length && a.every((item, index) => item === b[index])

const sameDrawn = (a: Drawn | null, b: Drawn | null) =>
  !!a &&
  !!b &&
  a.rangeLabel === b.rangeLabel &&
  a.rangeFrom === b.rangeFrom &&
  sameList(a.charts, b.charts) &&
  sameList(a.wholeLots, b.wholeLots)

const quietLink = 'text-sm text-primary underline underline-offset-2 hover:no-underline'
const panel = 'm-0 flex min-w-0 flex-col gap-3 rounded-md border border-border bg-surface p-4'

/**
 * `/d/$dept/qc/$lot` (plan S2.9a): the Levey-Jennings chart of one control
 * lot over the time range in the URL, built to ui-standards: the mean solid,
 * ±1/2/3 SD dashed and labelled on the right, rule markers (reject rules in
 * preference to warnings) labelled with the rule names, reopened runs
 * ringed, a legend, and the readings as a table under the chart. When the
 * period runs past the lot's start or end, the lot of the same level on that
 * side is charted with it, each against its own targets, with the lot
 * change marked (S2.7). While QC results are being prepared (503) the page
 * says so and asks again; nothing from an earlier answer is shown.
 * A limit control's lot (an ELISA control, S3.13 U4b2) is drawn on the same
 * route as a kit limit chart: its one dashed limit line, readings outside it
 * marked "Kit limit", no mean, SD lines or z-scores.
 */
export function LeveyJenningsPage({
  department,
  lotId,
  search,
  onSearchChange,
  back: origin,
  now,
}: LeveyJenningsPageProps) {
  const at = now ?? new Date()
  const code = department.code
  const { resolved, window } = chartWindow(search, at)
  const chartTitleId = useId()
  const readingsId = useId()
  const readingsTableId = useId()
  const summaryId = useId()

  const testsQuery = useDepartmentTests(code)
  const mainOptions = leveyJenningsQueryOptions(code, lotId, window)
  const mainQuery = useQuery(mainOptions)
  const main = mainQuery.data
  // The API finds the lot among all of the caller's departments: another department's lot is not here.
  const elsewhere = !!main && main.department !== code
  /*
   * A numeric lot draws the Levey-Jennings chart, a limit lot (an ELISA
   * control: no target mean or SD, a kit limit) the kit limit chart (S3.13
   * U4b2). Anything else has no chart: "Page not found", and nothing more of
   * it is asked for.
   */
  const kind = main ? chartKind(main) : null
  const notCharted = !!main && kind === null
  const charted = !!main && !elsewhere && !notCharted
  const neighbourOptions = (charted ? neighbourLotIds(main, window) : []).map((id) =>
    leveyJenningsQueryOptions(code, id, window),
  )
  const neighbourQueries = useQueries({ queries: neighbourOptions })
  // Every reading of the lots drawn, for each lot's precision (S2.9a UI review, round 4).
  const wholeLots = useWholeLots(code, charted ? [lotId, ...neighbourLotIds(main, window)] : [])
  const lotsOptions = qcLotsQueryOptions(code, main?.test ?? '')
  const lotsQuery = useQuery({ ...lotsOptions, enabled: charted })

  /*
   * Everything drawn (the chart data, the neighbouring lot's, the lots of the
   * level switch) comes from successful answers given after the department's
   * latest QC 503, if any (Codex S2.9a, rounds 1-2). A failed re-read is shown
   * as an error with a retry, never filled in from an earlier answer.
   */
  const { isFresh, preparing } = useFreshAfterPreparing(code, [
    { key: mainOptions.queryKey, query: mainQuery },
    ...neighbourOptions.map((options, index) => ({
      key: options.queryKey,
      query: neighbourQueries[index]!,
    })),
    { key: lotsOptions.queryKey, query: lotsQuery },
    ...wholeLots.watched,
  ])
  const usable = (query: { isSuccess: boolean; data: unknown }) =>
    query.isSuccess && isFresh(query.data)
  const complete =
    charted &&
    usable(mainQuery) &&
    neighbourQueries.every(usable) &&
    usable(lotsQuery) &&
    wholeLots.queries.every(usable) &&
    testsQuery.isSuccess
  const current: Drawn | null = complete
    ? {
        charts: [main, ...neighbourQueries.map((query) => query.data as QcLeveyJennings)],
        wholeLots: wholeLots.queries.map((query) => query.data as QcLeveyJennings),
        rangeLabel: resolved.label,
        rangeFrom: resolved.from,
      }
    : null
  /*
   * The last complete set stays on screen (marked as updating) while another
   * period loads. React's "adjust state while rendering" pattern, guarded so
   * it settles in one extra render; `shown` keeps its identity between
   * renders, so the chart is not redrawn for nothing. A 503 drops it: what
   * comes back afterwards is drawn from answers given after the 503 only.
   */
  const [drawn, setDrawn] = useState<Drawn | null>(current)
  if (preparing && drawn) setDrawn(null)
  else if (!preparing && current && !sameDrawn(current, drawn)) setDrawn(current)
  // A set drawn before a later 503 is not shown again, even while another period loads.
  const shown =
    !preparing && drawn && [...drawn.charts, ...drawn.wholeLots].every((chart) => isFresh(chart))
      ? drawn
      : null

  const test = testsQuery.data?.find((definition) => definition.code === shown?.charts[0]?.test)
  const lotDecimals = useMemo(
    () =>
      shown && test
        ? new Map(
            shown.wholeLots.map((whole) => [
              whole.lot.id,
              // A limit control's decimals are its lot's (3 for optical densities).
              wholeLotDecimals(whole, whole.lot.displayDecimals ?? test.displayDecimals ?? 2),
            ]),
          )
        : undefined,
    [shown, test],
  )
  const shownKind = shown ? chartKind(shown.charts[0]!) : null
  const spec = useMemo((): ChartSpec | 'unusable' | null => {
    if (!shown || !test || shown.charts[0]?.lot.level == null) return null
    try {
      // The x-axis starts at the first reading: a later start than the period's is said (S2.16).
      return shownKind === 'kit-limit'
        ? kitLimitChart({
            ...kitLimitInput(test, shown.charts, lotDecimals),
            rangeFirstDay: shown.rangeFrom,
          })
        : leveyJenningsChart({
            ...chartInput(test, shown.charts[0].lot.level, shown.charts, lotDecimals),
            rangeFirstDay: shown.rangeFrom,
          })
    } catch {
      // A lot without usable targets (SD of 0) or kit limit: the API refuses those, but never
      // draw nonsense.
      return 'unusable'
    }
  }, [shown, shownKind, test, lotDecimals])

  const queries = [mainQuery, ...neighbourQueries, lotsQuery, ...wholeLots.queries]
  // Any failure other than "being prepared", the lots' included (Codex S2.9a, round 2).
  const retryable = [...queries, testsQuery]
  const failed = retryable.find((query) => query.error && !isPreparing(query.error))
  // The page-ready marker (S2.11): this range's chart and readings on screen, nothing being prepared.
  usePageReady(
    charted &&
      !preparing &&
      !failed &&
      current !== null &&
      shown !== null &&
      typeof spec === 'object' &&
      spec !== null &&
      chartReadings(shown.charts).length > 0,
  )

  // Back where the chart was opened from (S3.6): the alerts page, on the same tab, or the QC runs.
  const backClass =
    'mb-4 inline-flex items-center gap-1 text-sm text-primary underline underline-offset-2 hover:no-underline'
  const back = origin ? (
    <Link
      to="/alerts"
      search={origin === 'all-alerts' ? { state: 'all' } : {}}
      className={backClass}
    >
      <ArrowLeft aria-hidden="true" className="size-4" />
      Back to alerts
    </Link>
  ) : (
    <Link to="/d/$dept/qc" params={{ dept: code }} className={backClass}>
      <ArrowLeft aria-hidden="true" className="size-4" />
      Back to QC runs
    </Link>
  )
  const pageTitle = (heading: string) => (
    <title>{`${heading} – Quality control – ${department.name} – NPHRL Lab Data Platform`}</title>
  )

  // Unknown lot, another department's, a kit control or an answer without its lines (no chart):
  // "Page not found".
  if (
    elsewhere ||
    notCharted ||
    (isApiError(mainQuery.error) &&
      (mainQuery.error.status === 404 || mainQuery.error.status === 400))
  ) {
    return <NotFoundContent />
  }

  if (preparing || failed || !shown || !test) {
    let body: ReactNode
    if (preparing) {
      body = (
        <QcPreparingNotice
          error={preparing.query.error}
          checking={queries.some((query) => query.isFetching)}
          onRetry={() => {
            for (const query of queries) if (query.isError) void query.refetch()
          }}
        />
      )
    } else if (failed) {
      body = (
        <div className="flex max-w-(--form-max-width) flex-col items-start gap-4">
          <Alert variant="error" role="alert" title="The chart could not be loaded.">
            {describeApiError(failed.error).errors[0]?.message}
          </Alert>
          <Button
            type="button"
            variant="secondary"
            onClick={() => {
              for (const query of retryable) {
                if (query.isError) void query.refetch()
              }
            }}
          >
            Try again
          </Button>
        </div>
      )
    } else {
      body = (
        <p role="status" className="text-sm text-muted">
          Loading the chart…
        </p>
      )
    }
    const placeholder = kind === 'kit-limit' ? 'Control chart' : 'Levey-Jennings chart'
    return (
      <>
        {pageTitle(placeholder)}
        {back}
        <PageHeader title={placeholder} />
        {body}
      </>
    )
  }

  const lot = shown.charts[0]!.lot
  const level = lot.level ?? 0
  const limit = shown.charts[0]!.kitLimit
  const isKitLimit = shownKind === 'kit-limit' && limit !== null
  // "HIV Ag/Ab ELISA antigen positive control"; "Glucose level 2".
  const heading = isKitLimit
    ? `${test.name} ${controlInSentence(lot.controlName ?? `level ${level}`)}`
    : `${test.name} level ${level}`
  const unitTitle = isKitLimit ? limitValueTitle(lot) : axisTitle(test.name, test.unit ?? '')
  // "Control chart of lot HIVE-2611 against the kit's limit (valid above 0.900 OD). In use since …"
  const description = isKitLimit
    ? kitLimitDescription(lot, limit)
    : `Levey-Jennings chart of control lot ${lot.lotNo}. ${lotPeriodText(lot)}`
  // "HIV Ag/Ab ELISA antigen positive control readings"; "Glucose level 2 control readings".
  const chartTitle = isKitLimit ? `${heading} readings` : `${heading} control readings`
  const readings = chartReadings(shown.charts)
  const updating = current === null
  const wholePeriod = lotPeriodSearch(lot, at)
  const showsWholePeriod =
    !!wholePeriod &&
    search.range === 'custom' &&
    search.from === wholePeriod.from &&
    search.to === wholePeriod.to
  const wholePeriodLink =
    wholePeriod && !showsWholePeriod ? (
      <Link
        to="/d/$dept/qc/$lot"
        params={{ dept: code, lot: lot.id }}
        search={wholePeriod}
        state={chartState(origin)}
        className={quietLink}
      >
        Show the whole period this lot was in use
      </Link>
    ) : null
  // The level switch, from fresh lots only (they are part of what the page shows).
  const levels = lotsQuery.data && isFresh(lotsQuery.data) ? levelLots(lotsQuery.data, lot) : []
  const lotChanges = shown.charts[0]!.boundaries.filter((boundary) => boundary.otherLotId)

  let chart: ReactNode
  if (readings.length === 0) {
    chart = (
      <EmptyState
        title={`No QC readings for lot ${lot.lotNo} ${inPeriod(shown.rangeLabel)}.`}
        description="Choose a longer time range, or show the whole period this lot was in use."
        action={
          wholePeriod && !showsWholePeriod ? (
            <Link
              to="/d/$dept/qc/$lot"
              params={{ dept: code, lot: lot.id }}
              search={wholePeriod}
              state={chartState(origin)}
              className={buttonVariants({ variant: 'secondary' })}
            >
              Show the whole period
            </Link>
          ) : undefined
        }
      />
    )
  } else if (spec === 'unusable' || spec === null) {
    chart = (
      <section aria-labelledby={chartTitleId} className={panel} data-slot="chart-failed">
        <h2 id={chartTitleId} className="text-lg text-text">
          {chartTitle}
        </h2>
        <p className="text-sm text-text">
          {isKitLimit
            ? 'The chart could not be drawn: this lot has no usable kit limit. The readings are listed below.'
            : 'The chart could not be drawn: this lot has no usable target SD. The readings are listed below.'}
        </p>
      </section>
    )
  } else {
    const loading = (
      <ChartFrame
        titleId={chartTitleId}
        title={chartTitle}
        dateRange={shown.rangeLabel}
        headingLevel={2}
        notes={spec.notes}
        tableRow={false}
      >
        <div data-slot="chart-area" className={cn('flex w-full items-center', CHART_HEIGHTS.qc)}>
          <p role="status" className="text-sm text-muted">
            Loading the chart…
          </p>
        </div>
      </ChartFrame>
    )
    const chartFailed = (failure: ChartFailure) => (
      // Marked so the page is never reported ready on it (S2.11).
      <section aria-labelledby={chartTitleId} className={panel} data-slot="chart-failed">
        <h2 id={chartTitleId} className="text-lg text-text">
          {chartTitle}
        </h2>
        <p className="text-sm text-text">
          {failure === 'load'
            ? 'The chart could not be loaded. The readings are listed below.'
            : 'The chart could not be drawn. The readings are listed below.'}
        </p>
        {failure === 'load' ? (
          <Button
            type="button"
            variant="secondary"
            className="self-start"
            onClick={() => reloadPage()}
          >
            Reload the page
          </Button>
        ) : null}
      </section>
    )
    chart = (
      <ChartErrorBoundary fallback={chartFailed} resetKeys={[spec]}>
        {/* The chart's short description; the Readings table below is the full alternative. */}
        <p id={summaryId} className="sr-only" data-slot="lj-summary">
          {spec.summary} Every reading is in the Readings table below.
        </p>
        <Suspense fallback={loading}>
          <LazyEChart
            title={chartTitle}
            dateRange={shown.rangeLabel}
            spec={spec}
            headingLevel={2}
            size="qc"
            describedBy={summaryId}
            busy={updating}
            actions={
              updating ? (
                <p role="status" className="text-sm text-muted">
                  Updating the chart…
                </p>
              ) : undefined
            }
          />
        </Suspense>
      </ChartErrorBoundary>
    )
  }

  return (
    <>
      {pageTitle(heading)}
      {back}
      <PageHeader title={heading} description={description} />
      <div className="flex flex-col gap-6" data-slot="levey-jennings">
        <section aria-label="Chart settings" className="flex flex-col gap-4">
          <ControlLevelSwitch
            department={code}
            lots={levels}
            currentLotId={lot.id}
            search={toDashboardSearch(search)}
            back={origin}
          />
          <TimeRangePicker value={search} onChange={onSearchChange} now={now} />
          {wholePeriodLink || lotChanges.length > 0 ? (
            <ul className="m-0 flex list-none flex-col gap-1 p-0 text-sm text-text">
              {lotChanges.map((boundary) => (
                <LotChange
                  key={`${boundary.kind}-${boundary.at}`}
                  code={code}
                  lotNo={lot.lotNo}
                  boundary={boundary}
                  now={at}
                  back={origin}
                />
              ))}
              {wholePeriodLink ? <li>{wholePeriodLink}</li> : null}
            </ul>
          ) : null}
        </section>
        {chart}
        {readings.length > 0 ? (
          <section aria-labelledby={readingsId} className="flex flex-col gap-3">
            <h2 id={readingsId} className="text-lg text-text">
              Readings
            </h2>
            <LeveyJenningsReadings
              id={readingsTableId}
              readings={readings}
              valueTitle={unitTitle}
              decimals={(isKitLimit ? lot.displayDecimals : test.displayDecimals) ?? 2}
              lotDecimals={lotDecimals}
              kitLimit={isKitLimit}
              caption={`${heading} readings, ${shown.rangeLabel}, newest first, with each run's status, review and corrective actions.`}
            />
          </section>
        ) : null}
      </div>
    </>
  )
}

interface LotChangeProps {
  code: string
  /** The lot on screen. */
  lotNo: string
  boundary: QcLotBoundary
  now: Date
  /** Where the chart was opened from: the other lot's chart keeps it. */
  back: ChartOrigin | undefined
}

/** "Lot GLU-L2-2611 replaced lot GLU-L2-2608 on 20 Aug 2026." with a link to the other lot around the change. */
function LotChange({ code, lotNo, boundary, now, back }: LotChangeProps) {
  const other = boundary.otherLotNo ?? 'without a number'
  const [older, newer] = boundary.kind === 'STARTED' ? [other, lotNo] : [lotNo, other]
  return (
    <li>
      Lot {newer} replaced lot {older} on {formatDate(boundary.at)}.{' '}
      <Link
        to="/d/$dept/qc/$lot"
        params={{ dept: code, lot: boundary.otherLotId! }}
        search={chartSearchForRun(boundary.at, now)}
        state={chartState(back)}
        className={quietLink}
      >
        Open lot {other}
      </Link>
    </li>
  )
}

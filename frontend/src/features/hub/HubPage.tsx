import type { ReactNode } from 'react'
import { useQuery } from '@tanstack/react-query'

import { isPreparing, periodQuery, preparingRetryMs } from '@/api/dashboard'
import { hubQueryOptions, type Hub } from '@/api/hub'
import { isApiError, describeApiError } from '@/api/problem'
import { TimeRangePicker } from '@/components/charts/TimeRangePicker'
import { EmptyState } from '@/components/layout/EmptyState'
import { PageHeader } from '@/components/layout/PageHeader'
import { Alert } from '@/components/ui/alert'
import { Button } from '@/components/ui/button'
import {
  comparisonLabel,
  endsToday,
  loadingText,
  periodLabel,
  rangeLabel,
  TODAY_COUNTS_NOTE,
} from '@/features/dashboard/dashboardView'
import { NotFoundContent } from '@/features/shell/NotFoundContent'
import { usePageReady } from '@/features/shell/pageReady'
import { formatDateTime, inPeriod } from '@/lib/format'
import { guyanaToday, METRICS_DATE_BOUNDS, type TimeRangeSearch } from '@/lib/timeRange'

import { HubPanel } from './HubPanel'
import { hubIsEmpty, hubQcState } from './hubView'

interface HubPageProps {
  /** The time range from the URL, parsed by the dashboard's search schema. */
  search: TimeRangeSearch
  /** Write a new time range to the URL (a new history entry). */
  onSearchChange: (next: TimeRangeSearch) => void
  /** The current time; injectable for tests. */
  now?: Date
}

const seconds = (ms: number) => Math.round(ms / 1000)

/**
 * The panels in the order they are drawn (S3b.10, D80): the results panels
 * first, in the API's order, side by side on their shared rows, then the AMR
 * panel across the full width. A stable partition in DOM order, never CSS
 * `order`, so reading and focus order match the screen.
 */
function inPanelOrder(departments: Hub['departments']): Hub['departments'] {
  return [
    ...departments.filter((department) => department.kind !== 'AMR'),
    ...departments.filter((department) => department.kind === 'AMR'),
  ]
}

/**
 * `/hub` (plan S2.10b): every department the user may see, side by side,
 * for one period: tests completed, median turnaround and the positivity
 * where configured, each compared with the previous period, and the QC
 * status with the last rule violation; for Microbiology (S3b.10), its AMR
 * figures for every facility and no QC. Each panel leads to its department's
 * dashboard for the same period. The range lives in the URL, with the
 * dashboard's presets and date bounds; the periods shown are the server's.
 */
export function HubPage({ search, onSearchChange, now }: HubPageProps) {
  const hubQuery = useQuery(hubQueryOptions(periodQuery(search)))
  const today = guyanaToday(now ?? new Date())
  const error = hubQuery.error
  const hub = hubQuery.data
  // The page-ready marker (S2.11): this range's figures on screen, no QC section being prepared.
  // A department without QC (NOT_CONFIGURED, S3b.10) is never "being prepared", so never waited for.
  usePageReady(
    !error &&
      !!hub &&
      !hubQuery.isPlaceholderData &&
      hub.departments.every((department) => hubQcState(department.qc) !== 'preparing'),
  )

  // Refused by the server (no HUB_READ after all): the same page as any other address the user may not open.
  if (isApiError(error) && (error.status === 403 || error.status === 404)) {
    return <NotFoundContent />
  }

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
        <Alert variant="error" role="alert" title="The figures could not be loaded.">
          {describeApiError(error).errors[0]?.message}
        </Alert>
        <Button type="button" variant="secondary" onClick={() => void hubQuery.refetch()}>
          Try again
        </Button>
      </div>
    )
  } else if (!hub) {
    body = (
      <p role="status" className="text-sm text-muted">
        Loading the figures…
      </p>
    )
  } else {
    body = (
      <HubFigures
        hub={hub}
        updating={hubQuery.isPlaceholderData}
        requested={search}
        updatedAt={hubQuery.dataUpdatedAt}
        today={today}
      />
    )
  }

  return (
    <>
      <title>Director hub – NPHRL Lab Data Platform</title>
      <PageHeader
        title="Director hub"
        description="Each department's main figures, side by side."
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

interface HubFiguresProps {
  hub: Hub
  /** The figures are still those of the previous range while the new ones load. */
  updating: boolean
  /** The range the user asked for (in the URL), named while its figures load. */
  requested: TimeRangeSearch
  updatedAt: number
  today: string
}

function HubFigures({ hub, updating, requested, updatedAt, today }: HubFiguresProps) {
  if (hub.departments.length === 0) {
    return (
      <EmptyState
        title="No department dashboards are set up yet."
        description="Use Departments in the navigation to see each department's results."
      />
    )
  }
  const vs = comparisonLabel(hub.previousRange, hub.range, today)
  const range = rangeLabel(hub.range)
  // Nothing anywhere in the period: said once for the page, not on every tile (S2.10b UI review).
  const empty = hubIsEmpty(hub)
  return (
    <div
      className="flex flex-col gap-6"
      data-slot="hub-figures"
      data-updating={updating ? 'true' : undefined}
    >
      <div className="flex flex-col gap-1">
        <p role="status" className="text-sm text-muted" data-slot="hub-updated">
          {/* Always the period of the figures on screen: while the requested ones
              load, the old ones stay and are named as such (S2.8a UI review). */}
          {updating
            ? loadingText(hub.range, requested)
            : `Figures for ${periodLabel(hub.range, today)}. Updated ${formatDateTime(updatedAt)}.`}
        </p>
        {/* Once for the page, not in each panel, and outside the status region so it is not
            announced on every update (S2.16); from the period of the figures on screen. */}
        {/* Not above the hub-wide empty state: there are no counts to go up. */}
        {endsToday(hub.range, today) && !empty ? (
          <p className="text-sm text-muted" data-slot="today-note">
            {TODAY_COUNTS_NOTE}
          </p>
        ) : null}
      </div>
      {empty ? (
        <EmptyState
          title={`No tests, results or QC runs ${inPeriod(range)}.`}
          description="Choose another time range."
        />
      ) : null}
      <section aria-label="Departments" aria-busy={updating || undefined}>
        {/* Panels share the rows of this grid (each a three-row subgrid), so their tiles line up. */}
        <div className="grid grid-cols-1 gap-x-8 gap-y-8 xl:grid-cols-2">
          {inPanelOrder(hub.departments).map((department) => (
            <HubPanel
              key={department.department}
              department={department}
              requested={requested}
              comparisonLabel={vs}
              rangeLabel={range}
              hints={!empty}
            />
          ))}
        </div>
      </section>
    </div>
  )
}

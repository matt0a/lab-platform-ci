import { Suspense, useId, useMemo, useState, type ReactNode } from 'react'
import type { UseQueryResult } from '@tanstack/react-query'

import type { MetricRange, MetricResult } from '@/api/dashboard'
import { ChartErrorBoundary, type ChartFailure } from '@/components/charts/ChartErrorBoundary'
import { ChartFrame } from '@/components/charts/ChartFrame'
import { frameText, type ChartSpec } from '@/components/charts/chartSpec'
import { CHART_HEIGHTS, type ChartSize } from '@/components/charts/chartSize'
import { LazyEChart } from '@/components/charts/LazyEChart'
import { Button } from '@/components/ui/button'
import { reloadPage } from '@/lib/reloadPage'
import { cn } from '@/lib/utils'

import { rangeLabel } from './dashboardView'

/**
 * Any figures over one period: a metric's answer (`MetricResult`, the
 * default) or another metric family's with the same `range` (the AMR
 * metrics, S3b.9c).
 */
export interface RangedResult {
  range: Pick<MetricRange, 'firstDay' | 'lastDay'>
}

/**
 * What a chart is drawn from: the dashboard's figures and, for a chart that
 * needs a second request (the volume comparison, the turnaround P90), its
 * answer. `companionFailed`: that request failed, so the chart is drawn
 * without it and says so.
 */
export interface Drawn<R extends RangedResult = MetricResult> {
  result: R
  companion: R | undefined
  companionFailed: boolean
}

/** The second request of a chart, as its query reports it; null for a chart without one. */
export type Companion<R extends RangedResult = MetricResult> = Pick<
  UseQueryResult<R>,
  'data' | 'isError' | 'isSuccess' | 'isPlaceholderData'
> | null

interface ChartPanelProps<R extends RangedResult> {
  /** The figures of the period the page shows (from the dashboard answer). */
  result: R
  companion: Companion<R>
  /** The period has something to draw; otherwise the panel says so instead. */
  hasData: (result: R) => boolean
  /** "No tests in 1 Jan – 31 Jan 2025. Choose another time range." */
  emptyText: (dateRange: string) => string
  /** The chart's title for what is drawn ("… per week" over 31 days, …). */
  titleFor: (drawn: Drawn<R>) => string
  /** The chart spec for what is drawn. */
  build: (drawn: Drawn<R>) => ChartSpec
  /** Said under the chart when the second request failed. */
  companionFailedText?: string
  /** The page's figures are those of the previous period while the new ones load. */
  updating?: boolean
  /** Height of the drawing (default `default`). */
  size?: ChartSize
  /** Level of the chart's heading (default 2). */
  headingLevel?: 2 | 3
}

const panel = 'm-0 flex min-w-0 flex-col gap-3 rounded-md border border-border bg-surface p-4'

/**
 * One chart of the dashboard, drawn by the EChart wrapper (plan S2.8a, S2.8b).
 *
 * Nothing jumps when the period changes (S2.8a UI review): the chart drawn
 * for the last period stays, with its own title and dates, until the new
 * figures and their second request are both in. Before the first drawing,
 * the placeholder takes exactly the chart's rows (the same ChartFrame).
 *
 * One period per panel (S2.8a review): heading, dates, notes, chart, table
 * and messages all come either from the chart still drawn or from the
 * incoming figures, never a mix.
 * - Incoming period empty: its message at once, with its own title and dates
 *   (no second request is needed or made).
 * - Otherwise the newest complete set; until the incoming second request is
 *   in, the chart drawn before stays, but only a drawn chart (an empty
 *   period has none to keep), else the incoming period's placeholder.
 */
export function ChartPanel<R extends RangedResult = MetricResult>({
  result,
  companion,
  hasData,
  emptyText,
  titleFor,
  build,
  companionFailedText,
  updating = false,
  size = 'default',
  headingLevel = 2,
}: ChartPanelProps<R>) {
  const Heading = headingLevel === 2 ? 'h2' : 'h3'
  const headingId = useId()
  const titleId = useId()

  // The figures in hand now, once the second request for the same period is too.
  const companionReady =
    companion === null || companion.isError || (companion.isSuccess && !companion.isPlaceholderData)
  const current: Drawn<R> | null = companionReady
    ? {
        result,
        companion: companion && !companion.isError ? companion.data : undefined,
        companionFailed: companion?.isError ?? false,
      }
    : null
  // The last complete set, drawn until the next is complete. React's "adjust
  // state while rendering" pattern, guarded so it settles in one extra render.
  const [drawn, setDrawn] = useState<Drawn<R> | null>(current)
  if (
    current &&
    (current.result !== drawn?.result ||
      current.companion !== drawn?.companion ||
      current.companionFailed !== drawn?.companionFailed)
  ) {
    setDrawn(current)
  }
  const empty = !hasData(result)
  const retained = drawn && hasData(drawn.result) ? drawn : null
  // With the incoming set complete, `drawn` holds the same figures (set above) and keeps
  // its identity between renders, so the spec is rebuilt only when the figures change.
  const shown = empty ? null : current ? drawn : retained
  const shownResult = shown?.result ?? result
  // Before the first drawing: this period's figures, as if the second request will succeed.
  const provisionalInput: Drawn<R> = { result, companion: undefined, companionFailed: false }
  const title = titleFor(shown ?? provisionalInput)
  const dateRange = rangeLabel(shownResult.range)

  // `build` and `titleFor` come from the caller and change with its inputs; the spec is
  // rebuilt when what is drawn changes, which is what the chart and its reset keys follow.
  const spec = useMemo(() => (shown ? build(shown) : null), [shown, build])
  const provisional = useMemo(
    () => build({ result, companion: undefined, companionFailed: false }),
    [result, build],
  )

  /**
   * The chart's title and range with a message, when there is no chart to draw.
   * A failure is marked `chart-failed`, so the page is never reported ready (S2.11).
   */
  const textPanel = (content: ReactNode, failed = false) => (
    <section
      aria-labelledby={headingId}
      className={panel}
      data-slot={failed ? 'chart-failed' : undefined}
    >
      <div className="min-w-0">
        <Heading id={headingId} className="text-lg text-text">
          {title}
        </Heading>
        <p className="text-sm text-muted">{dateRange}</p>
      </div>
      {content}
    </section>
  )

  // While the chart code or the first second request loads: the chart's own frame and rows.
  const placeholderSpec = spec ?? provisional
  const loading = (
    <ChartFrame
      titleId={titleId}
      title={title}
      dateRange={dateRange}
      headingLevel={headingLevel}
      {...frameText(placeholderSpec)}
    >
      <div data-slot="chart-area" className={cn('flex w-full items-center', CHART_HEIGHTS[size])}>
        <p role="status" className="text-sm text-muted">
          Loading the chart…
        </p>
      </div>
    </ChartFrame>
  )

  /**
   * The chart failed. Code that could not be loaded comes back only with a
   * fresh page load, so that is offered; a failure while drawing these
   * figures clears when the figures or period change (S2.8a review).
   */
  const failed = (failure: ChartFailure) =>
    textPanel(
      failure === 'load' ? (
        <div className="flex flex-col items-start gap-2">
          <p className="text-sm text-text">The chart could not be loaded.</p>
          <p className="text-sm text-muted">
            The figures above are not affected. Reload the page to try again.
          </p>
          <Button type="button" variant="secondary" onClick={() => reloadPage()}>
            Reload the page
          </Button>
        </div>
      ) : (
        <div className="flex flex-col items-start gap-2">
          <p className="text-sm text-text">The chart could not be drawn.</p>
          <p className="text-sm text-muted">
            The figures above are not affected. Choose another time range to try again.
          </p>
        </div>
      ),
      true,
    )

  if (empty) {
    return textPanel(<p className="text-sm text-text">{emptyText(dateRange)}</p>)
  }
  if (!spec) return loading
  // The chart on screen is an older period's while the new figures or second request load.
  const busy = updating || current === null

  return (
    <div className="flex flex-col gap-2">
      <ChartErrorBoundary fallback={failed} resetKeys={[spec, title, dateRange]}>
        <Suspense fallback={loading}>
          <LazyEChart
            title={title}
            dateRange={dateRange}
            spec={spec}
            headingLevel={headingLevel}
            size={size}
            busy={busy}
            actions={
              busy ? (
                <p role="status" className="text-sm text-muted">
                  Updating the chart…
                </p>
              ) : undefined
            }
          />
        </Suspense>
      </ChartErrorBoundary>
      {shown?.companionFailed && companionFailedText ? (
        <p className="text-sm text-muted">{companionFailedText}</p>
      ) : null}
    </div>
  )
}

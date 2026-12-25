import { useId } from 'react'

import { describeApiError } from '@/api/problem'
import { ChartFrame } from '@/components/charts/ChartFrame'
import type { ReservedNoteLines } from '@/components/charts/chartSpec'
import { CHART_HEIGHTS, type ChartSize } from '@/components/charts/chartSize'
import { Button } from '@/components/ui/button'
import { cn } from '@/lib/utils'

import { OrganismsCard } from './OrganismsCard'

interface AmrChartStatusProps {
  /** The chart's or table's title for what is asked for. */
  title: string
  /** The range asked for: "20 Oct – 18 Nov 2026". */
  dateRange: string
  headingLevel: 2 | 3
  /**
   * A chart keeps its drawing's height and its note lines while it loads; the
   * organisms table keeps the loaded card's structure (OrganismsCard, browser review, S3b.9c);
   * the antibiogram's tables (plan S3b.13) take a plain bordered card, as the loaded section does.
   */
  kind: 'chart' | 'table' | 'tables'
  size?: ChartSize
  /** The note lines the drawn chart will take (RESISTANCE_NOTE_LINES, POSITIVITY_NOTE_LINES). */
  noteLines?: ReservedNoteLines
  /**
   * The fixed footnotes the drawn chart will take (the organisms chart's part-month note,
   * S3b.15), so nothing below moves when it arrives.
   */
  footnotes?: readonly string[]
  /** Set when the figures could not be loaded; otherwise they are loading. */
  error?: unknown
  onRetry?: () => void
}

/**
 * A chart or table of the Microbiology dashboard before its figures are in
 * (plan S3b.9c): its own frame, title and range with "Loading the chart…",
 * or, when the request failed, what happened and a way to try again. The
 * KPI tiles and the other charts are not affected.
 */
export function AmrChartStatus({
  title,
  dateRange,
  headingLevel,
  kind,
  size = 'default',
  noteLines,
  footnotes,
  error,
  onRetry,
}: AmrChartStatusProps) {
  const titleId = useId()
  const what = kind
  if (error !== undefined) {
    const Heading = headingLevel === 2 ? 'h2' : 'h3'
    const message = describeApiError(error).errors[0]?.message
    const content = (
      <>
        <div className="min-w-0">
          <Heading id={titleId} className="text-lg text-text">
            {title}
          </Heading>
          <p className="text-sm text-muted">{dateRange}</p>
        </div>
        <div className="flex flex-col items-start gap-2">
          <p className="text-sm text-text">The {what} could not be loaded.</p>
          {message ? <p className="text-sm text-muted">{message}</p> : null}
          <Button
            type="button"
            variant="secondary"
            aria-label={`Try again: ${title}`}
            onClick={onRetry}
          >
            Try again
          </Button>
        </div>
      </>
    )
    // The organisms table keeps its card's structure in every state (round 3).
    return kind === 'table' ? (
      <OrganismsCard aria-labelledby={titleId} data-slot="chart-failed">
        {content}
      </OrganismsCard>
    ) : (
      <section
        aria-labelledby={titleId}
        data-slot="chart-failed"
        className="m-0 flex min-w-0 flex-col gap-3 rounded-md border border-border bg-surface p-4"
      >
        {content}
      </section>
    )
  }
  if (kind === 'tables') {
    const Heading = headingLevel === 2 ? 'h2' : 'h3'
    return (
      <section
        aria-labelledby={titleId}
        data-slot="amr-antibiogram"
        className="m-0 flex min-w-0 flex-col gap-3 rounded-md border border-border bg-surface p-4"
      >
        <div className="min-w-0">
          <Heading id={titleId} className="text-lg text-text">
            {title}
          </Heading>
          <p className="text-sm text-muted">{dateRange}</p>
        </div>
        <p role="status" className="text-sm text-muted">
          Loading the tables…
        </p>
      </section>
    )
  }
  if (kind === 'table') {
    const Heading = headingLevel === 2 ? 'h2' : 'h3'
    return (
      <OrganismsCard aria-labelledby={titleId} data-slot="amr-top-organisms">
        <div className="min-w-0">
          <Heading id={titleId} className="text-lg text-text">
            {title}
          </Heading>
          <p className="text-sm text-muted">{dateRange}</p>
        </div>
        <p role="status" className="text-sm text-muted">
          Loading the table…
        </p>
      </OrganismsCard>
    )
  }
  return (
    <ChartFrame
      titleId={titleId}
      title={title}
      dateRange={dateRange}
      headingLevel={headingLevel}
      notes={[]}
      footnotes={footnotes}
      reservedNoteLines={noteLines}
    >
      <div data-slot="chart-area" className={cn('flex w-full items-center', CHART_HEIGHTS[size])}>
        <p role="status" className="text-sm text-muted">
          Loading the chart…
        </p>
      </div>
    </ChartFrame>
  )
}

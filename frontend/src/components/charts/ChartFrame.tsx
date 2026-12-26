import type { ReactNode } from 'react'

import { Button } from '@/components/ui/button'
import { cn } from '@/lib/utils'

import type { ReservedNoteLines } from './chartSpec'

interface ChartFrameProps {
  /** For `aria-labelledby`: the figure is named by its title. */
  titleId: string
  title: string
  dateRange: string
  headingLevel?: 2 | 3
  actions?: ReactNode
  /** Notes above the drawing (hollow markers, gaps, the comparison window). */
  notes: readonly string[]
  /** Values stated in words under the drawing (part weeks). */
  footnotes?: readonly string[]
  /** Keep room for this many note lines even when there are fewer (S2.16, S3b.9c). */
  reservedNoteLines?: ReservedNoteLines
  /** The drawing area, at a CHART_HEIGHTS height. */
  children: ReactNode
  /**
   * The "Show data table" row. Left out while the chart loads: the row is
   * then kept at its size but invisible, so it is neither seen nor reached
   * with Tab until there is a table to show. `false`: no row at all (the
   * page shows the chart's data in a table of its own).
   */
  tableRow?: ReactNode | false
  /** Older figures shown while new ones load: `aria-busy`. */
  busy?: boolean
  className?: string
}

/**
 * Minimum heights of the notes list: so many lines of its text (`lh`) and
 * the gaps between as many one-line notes, so a later note never pushes the
 * drawing down (S2.16; 2 and 5 for the AMR charts, S3b.9c; 1 for the
 * organisms-over-time chart's "Only N organisms" line, S3b.15).
 */
const RESERVED_NOTE_LINES: Readonly<Record<ReservedNoteLines, string>> = {
  1: 'min-h-[1lh]',
  2: 'min-h-[calc(2lh+0.25rem)]',
  3: 'min-h-[calc(3lh+0.5rem)]',
  5: 'min-h-[calc(5lh+1rem)]',
}

/**
 * The frame every chart is drawn in: title and date range, notes, the
 * drawing area, footnotes and the data table row, in that order. Shared by
 * the EChart wrapper and the placeholder shown while the chart code loads,
 * so both take exactly the same rows and nothing moves when the chart
 * arrives (S2.8a UI review). It never imports ECharts.
 */
export function ChartFrame({
  titleId,
  title,
  dateRange,
  headingLevel = 3,
  actions,
  notes,
  footnotes,
  reservedNoteLines,
  children,
  tableRow,
  busy,
  className,
}: ChartFrameProps) {
  const Heading = headingLevel === 2 ? 'h2' : 'h3'
  return (
    <figure
      data-slot="chart"
      aria-labelledby={titleId}
      aria-busy={busy || undefined}
      className={cn(
        'm-0 flex min-w-0 flex-col gap-3 rounded-md border border-border bg-surface p-4',
        className,
      )}
    >
      <figcaption className="flex items-start justify-between gap-4">
        <div className="min-w-0">
          <Heading id={titleId} className="text-lg text-text">
            {title}
          </Heading>
          <p className="text-sm text-muted">{dateRange}</p>
        </div>
        {actions ? <div className="flex shrink-0 items-center gap-2">{actions}</div> : null}
      </figcaption>

      {notes.length > 0 || reservedNoteLines ? (
        <ul
          data-slot="chart-notes"
          className={cn(
            'm-0 flex list-none flex-col gap-1 p-0 text-sm text-muted',
            reservedNoteLines && RESERVED_NOTE_LINES[reservedNoteLines],
          )}
        >
          {notes.map((note) => (
            <li key={note}>{note}</li>
          ))}
        </ul>
      ) : null}

      {children}

      {footnotes && footnotes.length > 0 ? (
        <ul
          data-slot="chart-footnotes"
          className="m-0 flex list-none flex-col gap-1 p-0 text-sm text-text"
        >
          {footnotes.map((footnote) => (
            <li key={footnote}>{footnote}</li>
          ))}
        </ul>
      ) : null}

      {tableRow === false ? null : (
        <div className="flex flex-col items-start gap-2">
          {tableRow ?? (
            <Button type="button" variant="quiet" className="invisible h-auto px-0" tabIndex={-1}>
              Show data table
            </Button>
          )}
        </div>
      )}
    </figure>
  )
}

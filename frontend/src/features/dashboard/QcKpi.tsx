import { useId, type ReactNode } from 'react'

import { KPI_TILE_FRAME, KPI_VALUE } from '@/components/charts/kpiTile'
import { Badge } from '@/components/ui/badge'
import { formatNumber, periodPreposition } from '@/lib/format'
import { cn } from '@/lib/utils'

import type { QcStatusFigures } from './dashboardView'

/** The wording required while QC results are being prepared (plan S2.5): never passing, never zero. */
export const QC_PREPARING_TEXT = 'Quality-control results are being prepared'

/** The wording for a user without QC_READ in the department (S2.10a): never "being prepared". */
export const QC_NOT_PERMITTED_TEXT =
  'You do not have access to quality-control results for this department.'

/**
 * - the run counts;
 * - `preparing`: QC results are being prepared (no counts, no status);
 * - `not-permitted`: the user may not read QC results here (no counts, no status).
 */
export type QcKpiState = QcStatusFigures | 'preparing' | 'not-permitted'

interface QcKpiProps {
  label: string
  state: QcKpiState
  /** The period, for the empty text: "18 Oct – 16 Nov 2026". */
  rangeLabel: string
  /**
   * One more line under the run counts, shown only with figures (the hub's
   * last violation, S2.10b): never while QC results are being prepared or not permitted.
   */
  note?: ReactNode
  /**
   * With no runs, say where none were recorded and "Choose another time
   * range." (default). False where the page says it once for every tile (the hub, S2.10b).
   */
  hint?: boolean
  className?: string
}

/** A number and its word kept on one line ("2 with warnings"), so a narrow tile never splits them. */
function Unbroken({ children }: { children: ReactNode }) {
  return <span className="whitespace-nowrap">{children}</span>
}

const runs = (count: number) => `${formatNumber(count)} ${count === 1 ? 'run' : 'runs'}`

/**
 * The QC status KPI: runs in the period by derived status, and runs whose
 * review is still open. Same card as the other KPI tiles (ui-standards
 * "KPI"); the status is a labelled badge, never colour alone. Short copy (S2.8a
 * UI review): the value, one line for the runs, one for open reviews, and the
 * badge says the status in a word without repeating the count. While QC
 * results are being prepared, or when the user may not read them, it shows
 * only that, with no counts or status.
 */
export function QcKpi({ label, state, rangeLabel, note, hint = true, className }: QcKpiProps) {
  const labelId = useId()
  let body: ReactNode
  if (state === 'preparing') {
    body = (
      <>
        <p className="text-base text-muted">{QC_PREPARING_TEXT}</p>
        <p className="text-sm text-muted">The figures will appear here when they are ready.</p>
      </>
    )
  } else if (state === 'not-permitted') {
    body = <p className="text-sm text-muted">{QC_NOT_PERMITTED_TEXT}</p>
  } else if (state.runs === 0) {
    body = (
      <>
        <p className="text-base text-muted">No QC runs</p>
        {hint ? (
          <p className="text-sm text-muted">
            None recorded {periodPreposition(rangeLabel)} <Unbroken>{rangeLabel}</Unbroken>. Choose
            another time range.
          </p>
        ) : null}
      </>
    )
  } else {
    body = (
      <>
        <p className="flex flex-wrap items-center gap-x-2 gap-y-1">
          <span className={KPI_VALUE}>
            {formatNumber(state.rejected)}
            <span className="text-base font-normal text-muted"> rejected</span>
          </span>
          <QcBadge status={state} />
        </p>
        <p className="text-sm text-muted">
          <Unbroken>of {runs(state.runs)}</Unbroken>,{' '}
          <Unbroken>{formatNumber(state.warning)} with warnings</Unbroken>.
        </p>
        <p className="text-sm text-muted">
          {state.reviewOpen === 0 ? (
            'None awaiting corrective action.'
          ) : (
            <>
              <Unbroken>{formatNumber(state.reviewOpen)} awaiting</Unbroken> corrective action.
            </>
          )}
        </p>
        {note ? <p className="text-sm text-muted">{note}</p> : null}
      </>
    )
  }
  return (
    <div
      role="group"
      aria-labelledby={labelId}
      data-slot="kpi"
      className={cn('flex flex-col gap-1', KPI_TILE_FRAME, className)}
    >
      <p id={labelId} className="min-h-10 text-sm font-semibold text-text">
        {label}
      </p>
      {body}
    </div>
  )
}

/** The runs' status in one word (ui-standards status badges: Pass, Warning, Reject). */
function QcBadge({ status }: { status: QcStatusFigures }) {
  if (status.rejected > 0) return <Badge variant="error">Reject</Badge>
  if (status.warning > 0) return <Badge variant="warning">Warning</Badge>
  return <Badge variant="success">Pass</Badge>
}

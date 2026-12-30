import {
  Table,
  TableBody,
  TableCaption,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import { chartNumber, decimalsByLot, lotPrecision, zScoreText } from '@/components/charts/chartSpec'
import { formatDate, formatDateTime } from '@/lib/format'

import type { ChartReading } from './leveyJenningsView'
import { rulesText } from './qcDisplay'
import { ReviewBadge } from './ReviewBadge'
import { RunStatusBadge } from './RunStatusBadge'

interface LeveyJenningsReadingsProps {
  /** The readings on the chart, in run order (oldest first); shown newest first. */
  readings: readonly ChartReading[]
  /** "Glucose (mmol/L)": the value column's header. */
  valueTitle: string
  decimals: number
  /** "Glucose level 2, 20 Oct – 18 Nov 2026". */
  caption: string
  /** The table's id: the chart points its accessible description at it. */
  id?: string
  /** Decimals of each lot's values, by lot id, from all of the lot's readings (`wholeLotDecimals`). */
  lotDecimals?: ReadonlyMap<string, number>
  /**
   * A limit control's readings (S3.13 U4b2): a "Kit limit" column (Within or
   * Outside, as the server judged it) instead of the z-score.
   */
  kitLimit?: boolean
}

/** Text that starts a table cell, in sentence case: "outside kit limit" becomes "Outside kit limit". */
function startOfCell(text: string): string {
  return /^[a-z]/.test(text) ? `${text.charAt(0).toUpperCase()}${text.slice(1)}` : text
}

const NONE = (
  <>
    <span aria-hidden="true" className="text-muted">
      –
    </span>
    <span className="sr-only">None</span>
  </>
)

/**
 * The readings on the Levey-Jennings chart as a table under it (plan S2.9a):
 * every reading on the chart (the chart's accessible description), newest
 * first, with each run's verdict and review as
 * labelled badges and the corrective actions recorded on it.
 */
export function LeveyJenningsReadings({
  readings,
  valueTitle,
  decimals,
  caption,
  id,
  lotDecimals,
  kitLimit = false,
}: LeveyJenningsReadingsProps) {
  const newestFirst = [...readings].reverse()
  // As recorded, padded to the lot's precision so the decimals line up (S2.9a UI review,
  // rounds 3-4); without it, the readings shown decide.
  const shownDecimals = decimalsByLot(
    readings.map(({ point, lot }) => ({ lot: lot.id, value: point.value })),
    decimals,
  )
  return (
    <Table id={id} zebra stickToPage containerClassName="rounded-md border border-border">
      <TableCaption className="px-3 pt-2">{caption}</TableCaption>
      <TableHeader>
        <TableRow>
          <TableHead>Measured (Guyana time)</TableHead>
          <TableHead>Lot</TableHead>
          {/* Long headers wrap ("White blood cell count (×10⁹/L)"), so the table fits at 1366 px (S2.15b UI review). */}
          <TableHead numeric className="min-w-28 whitespace-normal">
            {valueTitle}
          </TableHead>
          {kitLimit ? <TableHead>Kit limit</TableHead> : <TableHead numeric>z-score</TableHead>}
          <TableHead className="min-w-28 whitespace-normal">
            {kitLimit ? 'Rules broken (this control)' : 'Rules broken (this level)'}
          </TableHead>
          <TableHead>Run status</TableHead>
          <TableHead>Review</TableHead>
          <TableHead>Corrective action</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        {newestFirst.map(({ point, lot }) => (
          <TableRow key={point.readingId} data-slot="lj-reading">
            <TableHead scope="row" className="align-top font-normal whitespace-nowrap">
              {formatDateTime(point.measuredAt)}
            </TableHead>
            <TableCell className="whitespace-nowrap">{lot.lotNo}</TableCell>
            <TableCell numeric>
              {chartNumber(
                point.value,
                lotPrecision(lotDecimals?.get(lot.id), shownDecimals.get(lot.id), decimals),
              )}
            </TableCell>
            {kitLimit ? (
              <TableCell>{point.violations.includes('KIT_LIMIT') ? 'Outside' : 'Within'}</TableCell>
            ) : (
              <TableCell numeric>
                {/* No z-score (a limit control's reading, S3.13 U4b1a): the empty mark. */}
                {point.zScore == null ? NONE : zScoreText(point.zScore)}
              </TableCell>
            )}
            <TableCell>
              {point.violations.length > 0 ? (
                // The rule starts the cell: "Outside kit limit" (Westgard codes read as they are).
                startOfCell(rulesText(point.violations))
              ) : point.runStatus !== 'ACCEPTED' ? (
                // The run's verdict came from its other level: say so rather than "none".
                <span className="text-muted">
                  {kitLimit
                    ? 'None here; another control of the run'
                    : 'None here; another level of the run'}
                </span>
              ) : (
                NONE
              )}
            </TableCell>
            <TableCell>
              <RunStatusBadge status={point.runStatus} />
            </TableCell>
            <TableCell className="whitespace-nowrap">
              <ReviewBadge state={point.reviewState} reopened={point.reopened} />
            </TableCell>
            <TableCell className="max-w-80">
              {point.correctiveActions.length === 0 ? (
                NONE
              ) : (
                <ul className="m-0 flex list-none flex-col gap-2 p-0">
                  {point.correctiveActions.map((action) => (
                    <li key={action.id}>
                      <span className="block whitespace-pre-line">{action.action}</span>
                      <span className="block text-muted">
                        Recorded {formatDate(action.recordedAt)}
                      </span>
                    </li>
                  ))}
                </ul>
              )}
            </TableCell>
          </TableRow>
        ))}
      </TableBody>
    </Table>
  )
}

import type { ReactNode } from 'react'

import type { TestDefinition } from '@/api/entry'
import type { QcLot, QcReading, QcRun } from '@/api/qc'
import {
  Table,
  TableBody,
  TableCaption,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import {
  chartNumber,
  columnDecimals,
  lotPrecision,
  recordedNumber,
} from '@/components/charts/chartSpec'
import { formatDateTime } from '@/lib/format'
import { cn } from '@/lib/utils'

import { hasChart, readingName, rulesText, unknownControlType } from './qcDisplay'
import { ReviewBadge } from './ReviewBadge'
import { RunStatusBadge } from './RunStatusBadge'

interface QcRunsTableProps {
  runs: readonly QcRun[]
  /** The department's tests by code (name, unit, display decimals). */
  tests: ReadonlyMap<string, TestDefinition>
  /** The table's name: "QC runs in Haematology/Chemistry, newest first. …" */
  caption: ReactNode
  /** The link to a numeric or limit reading's chart, with `text` as its visible text. */
  renderChartLink: (run: QcRun, reading: QcReading, text: string) => ReactNode
  /** A kit control's coded reading in words ("NON_REACTIVE" → "Non-reactive"); the code if unknown. */
  codeText: (test: string, code: string) => string
  /** "Rules broken" (Westgard levels) or "Problems found" (kit controls only). */
  problemsTitle: string
  /**
   * Decimals of each numeric lot's values, by lot id, from all of the lot's
   * readings (`wholeLotDecimals`), so a reading shows the same decimals on
   * every page and filter (S2.9a UI review, round 4).
   */
  lotDecimals?: ReadonlyMap<string, number>
  /**
   * The lots of the readings on the page, by id (from the whole-lot
   * answers): a limit control's unit and decimals come from its lot
   * ("0.840 OD", S3.13 U4b1b), not from the test.
   */
  lots?: ReadonlyMap<string, QcLot>
  /**
   * The corrective-action control of a run whose review is open (S2.9b),
   * under its review badge; absent for users who may not record one.
   */
  renderReviewAction?: (run: QcRun) => ReactNode
}

/** An empty cell: a dash for the eye, "None" for screen readers. */
const NONE = (
  <>
    <span aria-hidden="true" className="text-muted">
      –
    </span>
    <span className="sr-only">None</span>
  </>
)

/**
 * One page of QC runs, newest first (ui-standards "Tables"): the run's time
 * as the row header, its control readings (each numeric level links to its
 * Levey-Jennings chart, each limit control to its kit limit chart), the
 * rules broken, and the run's status and review as labelled badges. Values
 * right-aligned with tabular numerals.
 */
export function QcRunsTable({
  runs,
  tests,
  caption,
  renderChartLink,
  codeText,
  problemsTitle,
  lotDecimals: wholeLots,
  lots,
  renderReviewAction,
}: QcRunsTableProps) {
  // Values as recorded, padded to the lot's precision so the decimals line up (S2.9a UI review,
  // rounds 3-4): the most of the whole lot's precision, this page's readings of the lot and the
  // test's display decimals, so a cached whole-lot answer never rounds a newer reading (Codex
  // round 5).
  const lotDecimals = new Map<string, number>()
  for (const run of runs) {
    const testDisplay = tests.get(run.test)?.displayDecimals ?? 0
    for (const reading of run.readings) {
      if (reading.valueNumeric == null) continue
      const display = lots?.get(reading.lotId)?.displayDecimals ?? testDisplay
      const shown = columnDecimals(
        [reading.valueNumeric],
        lotDecimals.get(reading.lotId) ?? display,
      )
      lotDecimals.set(reading.lotId, lotPrecision(wholeLots?.get(reading.lotId), shown, display))
    }
  }

  return (
    <Table zebra stickToPage containerClassName="rounded-md border border-border">
      <TableCaption className="px-3 pt-2">{caption}</TableCaption>
      <TableHeader>
        <TableRow>
          <TableHead>Run (Guyana time)</TableHead>
          <TableHead>Test</TableHead>
          <TableHead>Control readings</TableHead>
          <TableHead>{problemsTitle}</TableHead>
          <TableHead>Status</TableHead>
          <TableHead>Review</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        {runs.map((run) => {
          const test = tests.get(run.test)
          const flagged = run.readings.filter((reading) => reading.violations.length > 0)
          return (
            <TableRow key={run.id} data-slot="qc-run" data-run-id={run.id}>
              <TableHead scope="row" className="align-top font-normal whitespace-nowrap">
                {formatDateTime(run.runAt)}
              </TableHead>
              <TableCell className="whitespace-nowrap">{test?.name ?? run.test}</TableCell>
              <TableCell>
                {/*
                  Two columns sized to their content: each value stays next to its control, at any
                  width. Neither column shrinks below its narrowest content, so the cell is never
                  narrower than a value with its unit ("0.163 OD", kept on one line): the table
                  widens the cell, or a long control name wraps (S3.13 U4b browser review).
                */}
                <ul
                  data-slot="qc-readings"
                  className="m-0 grid list-none grid-cols-[minmax(min-content,max-content)_minmax(min-content,max-content)] gap-x-4 gap-y-1 p-0"
                >
                  {run.readings.map((reading) => {
                    const name = readingName(reading)
                    return (
                      <li key={reading.id} className="col-span-2 grid grid-cols-subgrid">
                        {/* "Level 1" stays whole; a control's name ("Antigen positive control") may wrap. */}
                        <span
                          data-slot="qc-reading-name"
                          className={cn(reading.controlType === 'numeric' && 'whitespace-nowrap')}
                        >
                          {hasChart(reading.controlType)
                            ? renderChartLink(run, reading, name)
                            : name}
                        </span>
                        <ReadingValue
                          reading={reading}
                          run={run}
                          test={test}
                          lot={lots?.get(reading.lotId)}
                          decimals={lotDecimals.get(reading.lotId)}
                          codeText={codeText}
                        />
                      </li>
                    )
                  })}
                </ul>
              </TableCell>
              <TableCell>
                {flagged.length === 0 ? (
                  NONE
                ) : (
                  <ul className="m-0 flex list-none flex-col gap-1 p-0">
                    {flagged.map((reading) => (
                      <li key={reading.id}>
                        {readingName(reading)}: {rulesText(reading.violations)}
                      </li>
                    ))}
                  </ul>
                )}
              </TableCell>
              <TableCell>
                <RunStatusBadge status={run.status} />
              </TableCell>
              <TableCell className="whitespace-nowrap">
                {run.reviewState === 'OPEN' && renderReviewAction ? (
                  <div className="flex flex-col items-start gap-2">
                    <ReviewBadge state={run.reviewState} />
                    {renderReviewAction(run)}
                  </div>
                ) : (
                  <ReviewBadge state={run.reviewState} />
                )}
              </TableCell>
            </TableRow>
          )
        })}
      </TableBody>
    </Table>
  )
}

interface ReadingValueProps {
  reading: QcReading
  run: QcRun
  test: TestDefinition | undefined
  /** The reading's lot, when known: a limit control's unit and decimals. */
  lot: QcLot | undefined
  /** The lot's decimals on this page. */
  decimals: number | undefined
  codeText: (test: string, code: string) => string
}

/**
 * A reading's value, by control type (exhaustive, S3.13 U4b1b): a numeric
 * level in the test's unit; a limit control's optical density in its lot's
 * unit ("0.840 OD"); a kit control's coded reading and what it should read.
 */
function ReadingValue({ reading, run, test, lot, decimals, codeText }: ReadingValueProps) {
  switch (reading.controlType) {
    case 'numeric':
      return (
        <span data-slot="qc-reading-value" className="text-right whitespace-nowrap">
          {chartNumber(reading.valueNumeric ?? 0, decimals ?? test?.displayDecimals ?? 0)}
          {test?.unit ? <span className="text-muted"> {test.unit}</span> : null}
        </span>
      )
    case 'limit':
      return (
        <span data-slot="qc-reading-value" className="text-right whitespace-nowrap">
          {/* As recorded when the lot's precision is not known (0.84, never 1). */}
          {decimals !== undefined
            ? chartNumber(reading.valueNumeric ?? 0, decimals)
            : recordedNumber(reading.valueNumeric ?? 0, lot?.displayDecimals ?? 0)}
          {lot?.unit ? <span className="text-muted"> {lot.unit}</span> : null}
        </span>
      )
    case 'categorical':
      return (
        // A kit control's reading, then what it should read (wraps on a narrow screen).
        <span>
          {codeText(run.test, reading.valueText ?? '–')}
          {reading.expectedValue ? (
            <span className="text-muted">
              {' '}
              (expected {codeText(run.test, reading.expectedValue)})
            </span>
          ) : null}
        </span>
      )
    default:
      return unknownControlType(reading.controlType)
  }
}

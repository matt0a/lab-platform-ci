import type { ReactNode } from 'react'

import type { TestDefinition } from '@/api/entry'
import type { QcLot, QcReading, QcRun } from '@/api/qc'
import {
  chartNumber,
  columnDecimals,
  lotPrecision,
  recordedNumber,
  zScoreText,
} from '@/components/charts/chartSpec'
import { Alert } from '@/components/ui/alert'

import { readingName, rulesText, unknownControlType } from './qcDisplay'
import { qcRunSubject } from './qcRunModel'
import { ReviewBadge } from './ReviewBadge'
import { RunStatusBadge } from './RunStatusBadge'

interface QcRunOutcomeProps {
  run: QcRun
  test: TestDefinition | undefined
  /** "Saved" for this save, "Saved earlier" for one found when the page opened. */
  heading: string
  /** A kit control's coded reading in words ("NEG" → "Negative"); the code if unknown. */
  codeText: (code: string) => string
  /**
   * Decimals of each numeric lot's values, by lot id, from all of the lot's
   * readings, so a value reads as in the runs list (5.620, not 5.62).
   */
  lotDecimals?: ReadonlyMap<string, number>
  /** The department's control lots: a limit control's unit and decimals ("0.840 OD", S3.13). */
  lots?: readonly QcLot[]
  /** Links under the readings (the QC runs list). */
  children?: ReactNode
  role?: 'status'
}

/**
 * A saved QC run and its verdict (plan S2.9b), as soon as the server has
 * evaluated it. The notice says first that the run was saved; the verdict is
 * carried by the status and review badges, as in the runs list, so a rejected
 * run never looks like a form error (S2.9b UI review). A rejected run is
 * saved but needs attention, so it never looks like a success either: it
 * takes the warning frame and icon, an accepted run (or one with a warning
 * only) the success frame and check (S3.6, S3.13 U4b browser review). Each
 * control reading follows with the rules it broke, so a 1-3s is seen on the
 * entry page without opening the list.
 */
export function QcRunOutcome({
  run,
  test,
  heading,
  codeText,
  lotDecimals,
  lots,
  children,
  role,
}: QcRunOutcomeProps) {
  const name = test?.name ?? run.test
  const display = test?.displayDecimals ?? 0
  /** A number as recorded, padded to its lot's precision when known; `places` the least decimals. */
  const valueText = (reading: QcReading, value: number, places: number) =>
    lotDecimals?.has(reading.lotId)
      ? chartNumber(
          value,
          lotPrecision(lotDecimals.get(reading.lotId), columnDecimals([value], places), places),
        )
      : recordedNumber(value, places)
  /** A reading's value by control type (exhaustive, S3.13 U4b1b). */
  const readingValue = (reading: QcReading): ReactNode => {
    switch (reading.controlType) {
      case 'numeric':
        if (reading.valueNumeric == null) break
        return (
          <span className="tabular-nums">
            {valueText(reading, reading.valueNumeric, display)}
            {test?.unit ? ` ${test.unit}` : ''}
            {reading.zScore != null ? ` (${zScoreText(reading.zScore)} SD)` : ''}
          </span>
        )
      case 'limit': {
        if (reading.valueNumeric == null) break
        // A limit control has no z-score; its unit and decimals are its lot's.
        const lot = lots?.find((candidate) => candidate.id === reading.lotId)
        return (
          <span className="tabular-nums">
            {valueText(reading, reading.valueNumeric, lot?.displayDecimals ?? display)}
            {lot?.unit ? ` ${lot.unit}` : ''}
          </span>
        )
      }
      case 'categorical':
        break
      default:
        return unknownControlType(reading.controlType)
    }
    return (
      <span>
        {codeText(reading.valueText ?? '–')}
        {reading.expectedValue ? ` (expected ${codeText(reading.expectedValue)})` : ''}
      </span>
    )
  }
  return (
    <Alert
      variant={run.status === 'REJECTED' ? 'warning' : 'success'}
      role={role}
      data-outcome="qc-run"
      title={`${heading}: ${qcRunSubject(name, run.runAt)}`}
    >
      <div className="flex flex-col gap-2">
        <p className="flex flex-wrap items-center gap-x-4 gap-y-1">
          <span className="inline-flex items-center gap-1">
            Status: <RunStatusBadge status={run.status} />
          </span>
          <span className="inline-flex items-center gap-1">
            Review: <ReviewBadge state={run.reviewState} />
          </span>
        </p>
        <ul className="m-0 flex list-none flex-col gap-1 p-0">
          {run.readings.map((reading) => (
            <li key={reading.id}>
              <span className="font-semibold">{readingName(reading)}:</span> {readingValue(reading)}
              {'. '}
              {reading.violations.length > 0
                ? `Rules broken: ${rulesText(reading.violations)}.`
                : 'No rules broken.'}
            </li>
          ))}
        </ul>
        {run.reviewState === 'OPEN' ? (
          <p>
            The run is rejected and its review is open. A lab head records the corrective action on
            the Quality control page.
          </p>
        ) : null}
        {children}
      </div>
    </Alert>
  )
}

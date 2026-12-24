import type { ReactNode } from 'react'

import type { Result } from '@/api/entry'
import { Alert } from '@/components/ui/alert'
import { Badge } from '@/components/ui/badge'
import { savedEarlierTitle } from '@/features/forms/earlierOutcomeText'
import type { FormModel } from '@/features/forms/formModel'
import { entryLines, flagLabel, flagVariant, resultText } from '@/features/results/resultDisplay'
import { formatDateTime } from '@/lib/format'

interface SavedResultNoticeProps {
  result: Result
  /** The form the result was entered on, for option labels; null if not loaded. */
  model: FormModel | null
  /** Display decimals of the test (numeric tests). */
  decimals: number | null
  /** Found by the recovery gate rather than saved just now. */
  earlier?: boolean
  /** `status` when it appears in response to something (recovery). */
  role?: 'status'
  /** An action under the notice, e.g. "Enter another test for NPHRL-261118-0001". */
  action?: ReactNode
}

/**
 * What was saved, as the server stored it: the test, the result in words and,
 * for measured values, the abnormal flags computed from the reference and
 * critical ranges. Qualitative results show their interpretation instead.
 */
export function SavedResultNotice({
  result,
  model,
  decimals,
  earlier = false,
  role,
  action,
}: SavedResultNoticeProps) {
  const text = resultText(result, model, decimals)
  const lines = entryLines(result.attributes, model)
  const subject = `${result.testName} for ${result.accessionNo}`
  return (
    <Alert
      variant="success"
      role={role}
      title={earlier ? savedEarlierTitle('result', subject) : `Result saved: ${subject}`}
    >
      <p>
        {text ? `${result.testName}: ${text}. ` : ''}Entered {formatDateTime(result.enteredAt)}.
      </p>
      {lines.length > 0 ? (
        // A culture's isolates, one line each (S3b.5).
        <ul data-slot="saved-entries" className="mt-1 flex list-none flex-col gap-0.5 p-0">
          {lines.map((line) => (
            <li key={line}>{line}</li>
          ))}
        </ul>
      ) : null}
      {result.resultType === 'numeric' || result.flags.length > 0 ? (
        <p className="mt-1 flex flex-wrap items-center gap-2">
          {result.flags.length === 0 ? (
            <span>No flags.</span>
          ) : (
            <>
              <span>Flags:</span>
              {result.flags.map((flag) => (
                <Badge key={flag} variant={flagVariant(flag)}>
                  {flagLabel(flag)}
                </Badge>
              ))}
            </>
          )}
        </p>
      ) : null}
      {action ? <div className="mt-2">{action}</div> : null}
    </Alert>
  )
}

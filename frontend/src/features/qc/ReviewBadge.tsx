import type { QcReviewState } from '@/api/qc'
import { Badge } from '@/components/ui/badge'

import { REVIEW_LABELS, REVIEW_VARIANTS } from './qcDisplay'

interface ReviewBadgeProps {
  state: QcReviewState
  /** The review is open again after a corrective action closed it. */
  reopened?: boolean
}

/**
 * A QC run's review: Open (a rejected run waiting for a corrective action),
 * Reopened, or Closed, as a labelled badge; "Not needed" as plain text for
 * runs that need no review.
 */
export function ReviewBadge({ state, reopened = false }: ReviewBadgeProps) {
  if (state === 'NONE') return <span className="text-muted">{REVIEW_LABELS.NONE}</span>
  return (
    <Badge variant={REVIEW_VARIANTS[state]}>
      {state === 'OPEN' && reopened ? 'Reopened' : REVIEW_LABELS[state]}
    </Badge>
  )
}

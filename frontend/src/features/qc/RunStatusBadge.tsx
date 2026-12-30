import type { QcRunStatus } from '@/api/qc'
import { Badge } from '@/components/ui/badge'

import { RUN_STATUS_LABELS, RUN_STATUS_VARIANTS } from './qcDisplay'

/** A QC run's verdict as a labelled badge: Accepted, Warning or Rejected (never colour alone). */
export function RunStatusBadge({ status }: { status: QcRunStatus }) {
  return <Badge variant={RUN_STATUS_VARIANTS[status]}>{RUN_STATUS_LABELS[status]}</Badge>
}

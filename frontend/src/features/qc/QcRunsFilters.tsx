import { useId } from 'react'

import type { TestDefinition } from '@/api/entry'
import { Label } from '@/components/ui/label'
import { Select } from '@/components/ui/select'

import { QC_REVIEWS, QC_STATUSES, type QcReviewKey, type QcStatusKey } from './qcSearch'

const STATUS_OPTIONS: Readonly<Record<QcStatusKey, string>> = {
  accepted: 'Accepted',
  warning: 'Warning',
  rejected: 'Rejected',
}

const REVIEW_OPTIONS: Readonly<Record<QcReviewKey, string>> = {
  open: 'Open (needs corrective action)',
  closed: 'Closed',
  none: 'Not needed',
}

interface QcRunsFiltersProps {
  tests: readonly TestDefinition[]
  test: string | undefined
  status: QcStatusKey | undefined
  review: QcReviewKey | undefined
  onTestChange: (test: string | undefined) => void
  onStatusChange: (status: QcStatusKey | undefined) => void
  onReviewChange: (review: QcReviewKey | undefined) => void
}

/**
 * Test, status and review filters of the QC runs list. Each applies as soon
 * as it changes (the list says how many runs match); all live in the URL.
 */
export function QcRunsFilters({
  tests,
  test,
  status,
  review,
  onTestChange,
  onStatusChange,
  onReviewChange,
}: QcRunsFiltersProps) {
  const id = useId()
  return (
    <div className="flex flex-wrap items-end gap-4" data-slot="qc-filters">
      <div className="flex w-80 flex-col gap-1">
        <Label htmlFor={`${id}-test`}>Test</Label>
        <Select
          id={`${id}-test`}
          value={test ?? ''}
          onChange={(event) => onTestChange(event.target.value || undefined)}
        >
          <option value="">All tests</option>
          {tests.map((definition) => (
            <option key={definition.code} value={definition.code}>
              {definition.unit ? `${definition.name} (${definition.unit})` : definition.name}
            </option>
          ))}
        </Select>
      </div>
      <div className="flex w-48 flex-col gap-1">
        <Label htmlFor={`${id}-status`}>Status</Label>
        <Select
          id={`${id}-status`}
          value={status ?? ''}
          onChange={(event) =>
            onStatusChange((event.target.value || undefined) as QcStatusKey | undefined)
          }
        >
          <option value="">All statuses</option>
          {QC_STATUSES.map((key) => (
            <option key={key} value={key}>
              {STATUS_OPTIONS[key]}
            </option>
          ))}
        </Select>
      </div>
      <div className="flex w-72 flex-col gap-1">
        <Label htmlFor={`${id}-review`}>Review</Label>
        <Select
          id={`${id}-review`}
          value={review ?? ''}
          onChange={(event) =>
            onReviewChange((event.target.value || undefined) as QcReviewKey | undefined)
          }
        >
          <option value="">All review states</option>
          {QC_REVIEWS.map((key) => (
            <option key={key} value={key}>
              {REVIEW_OPTIONS[key]}
            </option>
          ))}
        </Select>
      </div>
    </div>
  )
}

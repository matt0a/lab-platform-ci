import { useId } from 'react'

import type { TestDefinition } from '@/api/entry'
import { Label } from '@/components/ui/label'
import { Select } from '@/components/ui/select'
import { STATUSES, type StatusKey } from '@/features/results/resultsSearch'

const STATUS_OPTION_LABELS: Readonly<Record<StatusKey, string>> = {
  entered: 'Entered',
}

interface ResultsFiltersProps {
  /** The offered tests, and a retired test only while the URL names it (S2.15). */
  tests: readonly TestDefinition[]
  /** The test in use, or undefined for all tests. */
  test: string | undefined
  status: StatusKey | undefined
  onTestChange: (test: string | undefined) => void
  onStatusChange: (status: StatusKey | undefined) => void
}

/**
 * Test and status filters. Each applies as soon as it changes (the table
 * below says how many results match); both live in the URL.
 */
export function ResultsFilters({
  tests,
  test,
  status,
  onTestChange,
  onStatusChange,
}: ResultsFiltersProps) {
  const id = useId()
  return (
    <div className="flex flex-wrap items-end gap-4" data-slot="results-filters">
      {/* Wide enough for "Dengue NS1 antigen (no longer offered)" from an old address (S2.15). */}
      <div className="flex w-96 flex-col gap-1">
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
              {definition.retired ? ' (no longer offered)' : ''}
            </option>
          ))}
        </Select>
      </div>
      <div className="flex w-48 flex-col gap-1">
        <Label htmlFor={`${id}-status`}>Status</Label>
        <Select
          id={`${id}-status`}
          value={status ?? ''}
          onChange={(event) => onStatusChange((event.target.value || undefined) as StatusKey)}
        >
          <option value="">All statuses</option>
          {STATUSES.map((key) => (
            <option key={key} value={key}>
              {STATUS_OPTION_LABELS[key]}
            </option>
          ))}
        </Select>
      </div>
    </div>
  )
}

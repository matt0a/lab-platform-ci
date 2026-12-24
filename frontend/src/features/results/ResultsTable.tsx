import { useId, type ReactNode } from 'react'

import type { Result, TestDefinition } from '@/api/entry'
import { Badge } from '@/components/ui/badge'
import {
  SortableTableHead,
  Table,
  TableBody,
  TableCaption,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import type { FormModel } from '@/features/forms/formModel'
import {
  flagLabel,
  flagVariant,
  interpretationText,
  resultValue,
  STATUS_LABELS,
} from '@/features/results/resultDisplay'
import type { SortKey } from '@/features/results/resultsSearch'
import { formatDateTime } from '@/lib/format'

interface ResultsTableProps {
  results: readonly Result[]
  /** The department's tests by code (display decimals). */
  tests: ReadonlyMap<string, TestDefinition>
  /** Forms by test code (labels of coded values). */
  models: ReadonlyMap<string, FormModel>
  /** The received column's sort, with its control; left out, the column is a plain header (newest first). */
  sort?: SortKey
  onSort?: () => void
  /** The header sticks at the top of the content area (the Results page); default true. */
  stickToPage?: boolean
  /** The table's name: "Results received in 20 Oct – 18 Nov 2026, newest first." */
  caption: ReactNode
  /** The link that opens one result (its accession number as the text). */
  renderDetailLink: (result: Result) => ReactNode
  /**
   * Columns the tests in view can fill: Interpretation only with qualitative
   * tests, Flags only with numeric ones (flags come from reference ranges).
   */
  columns: { interpretation: boolean; flags: boolean }
  /**
   * The unit when every row has the same one (one numeric test in view): the
   * header reads "Value (mmol/L)" and the cells hold bare numbers, aligned.
   */
  valueUnit: string | null
}

/*
 * What the Released and Status columns mean (S2.8b, S2.15b UI reviews; S2.16).
 * Worded to hold for every row: in the MVP entering a result releases it
 * (D8), and Verified is not used, so it is not described.
 */
export const RELEASED_HELP =
  'When the result was released. Not released: the result has not been released yet.'
export const STATUS_HELP =
  'Entered: the result has been entered. In this version, entering a result also releases it, unless Released says Not released.'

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
 * One page of results (ui-standards "Tables"): sticky header, `<th scope>`,
 * the received column sortable with `aria-sort` (the API sorts by received
 * time only), values right-aligned with tabular numerals and their unit,
 * coded results and flags as text, dates in Guyana time. The header sticks
 * at the top of the content area (no row shows above it).
 */
export function ResultsTable({
  results,
  tests,
  models,
  sort,
  onSort,
  caption,
  renderDetailLink,
  columns,
  valueUnit,
  stickToPage = true,
}: ResultsTableProps) {
  const captionId = useId()
  const releasedHelpId = useId()
  const statusHelpId = useId()
  return (
    <Table
      zebra
      stickToPage={stickToPage}
      containerClassName="rounded-md border border-border"
      // Named by the caption alone; the column help under it describes the two headers.
      aria-labelledby={captionId}
    >
      <TableCaption className="px-3 pt-2">
        <span id={captionId}>{caption}</span>
        {/* What Released and Status mean (S2.16): seen under the caption, and each header's
            accessible description. */}
        <dl
          data-slot="results-column-help"
          className="m-0 mt-1 flex flex-wrap gap-x-4 gap-y-1 text-sm text-muted"
        >
          <div className="flex gap-1">
            <dt className="font-semibold text-text">Released</dt>
            <dd id={releasedHelpId} className="m-0">
              {RELEASED_HELP}
            </dd>
          </div>
          <div className="flex gap-1">
            <dt className="font-semibold text-text">Status</dt>
            <dd id={statusHelpId} className="m-0">
              {STATUS_HELP}
            </dd>
          </div>
        </dl>
      </TableCaption>
      <TableHeader>
        <TableRow>
          <TableHead>Accession number</TableHead>
          <TableHead>Test</TableHead>
          <TableHead numeric>{valueUnit ? `Value (${valueUnit})` : 'Value'}</TableHead>
          {columns.interpretation ? <TableHead>Interpretation</TableHead> : null}
          {columns.flags ? <TableHead>Flags</TableHead> : null}
          {sort && onSort ? (
            <SortableTableHead
              sortDirection={sort === 'received-asc' ? 'ascending' : 'descending'}
              onSort={onSort}
            >
              Received
            </SortableTableHead>
          ) : (
            <TableHead>Received</TableHead>
          )}
          <TableHead aria-describedby={releasedHelpId}>Released</TableHead>
          <TableHead aria-describedby={statusHelpId}>Status</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        {results.map((result) => {
          const model = models.get(result.test) ?? null
          const decimals = tests.get(result.test)?.displayDecimals ?? null
          const { value, unit } = resultValue(result, model, decimals)
          const interpretation = interpretationText(result, model)
          return (
            <TableRow key={result.id}>
              <TableHead scope="row" className="align-top font-normal whitespace-nowrap">
                {renderDetailLink(result)}
              </TableHead>
              <TableCell>{result.testName}</TableCell>
              <TableCell numeric>
                {value === null ? (
                  NONE
                ) : (
                  <>
                    {value}
                    {unit && unit !== valueUnit ? (
                      <span className="text-muted"> {unit}</span>
                    ) : null}
                  </>
                )}
              </TableCell>
              {columns.interpretation ? <TableCell>{interpretation ?? NONE}</TableCell> : null}
              {columns.flags ? (
                <TableCell>
                  {result.flags.length === 0 ? (
                    NONE
                  ) : (
                    <span className="flex flex-wrap gap-1">
                      {result.flags.map((flag) => (
                        <Badge key={flag} variant={flagVariant(flag)}>
                          {flagLabel(flag)}
                        </Badge>
                      ))}
                    </span>
                  )}
                </TableCell>
              ) : null}
              <TableCell className="whitespace-nowrap">
                {formatDateTime(result.receivedAt)}
              </TableCell>
              <TableCell className="whitespace-nowrap">
                {/* In words, muted, on one line, as the column help says (S2.16). */}
                {result.releasedAt ? (
                  formatDateTime(result.releasedAt)
                ) : (
                  <span className="text-muted">Not released</span>
                )}
              </TableCell>
              <TableCell>{STATUS_LABELS[result.status]}</TableCell>
            </TableRow>
          )
        })}
      </TableBody>
    </Table>
  )
}

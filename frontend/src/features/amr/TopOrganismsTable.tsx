import { useId, useMemo, useState } from 'react'

import type { AmrOrganismsResult } from '@/api/amr'
import {
  SortableTableHead,
  Table,
  TableBody,
  TableCaption,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
  type SortDirection,
} from '@/components/ui/table'
import { rangeLabel } from '@/features/dashboard/dashboardView'
import { formatNumber } from '@/lib/format'

import { TOP_ORGANISMS_TABLE_AREA } from './amrChartSpecs'
import {
  hasZeroUnderAll,
  ORGANISM_COUNTS_NOTE,
  organismCountsLine,
  organismTableEmptyText,
  organismTableRows,
  sortOrganismRows,
  ZERO_UNDER_ALL,
  type OrganismSortKey,
} from './organismView'
import { OrganismName } from './OrganismName'
import { OrganismsCard } from './OrganismsCard'

interface TopOrganismsTableProps {
  result: AmrOrganismsResult
  /** "Top organisms, all facilities", for the figures shown. */
  title: string
  /** The table shows the previous range's or facility's figures while new ones load. */
  updating: boolean
}

/**
 * The count columns' header cells and cells: 8 px side padding, and beside the positivity card
 * at 1280 to 1535 px (1366×768) the columns take only their narrowest width (`w-px`), so
 * "All specimens" wraps onto two lines and the organism names keep one line where they can
 * (S3b.15 UI review: Organism 169 px at 1366 and ten of 21 names in two lines; now 215 px and
 * five). From 1536 px every column fits on one line, as before.
 */
const COUNT_HEAD = 'xl:max-2xl:w-px'
const COUNT_CELL = 'px-2'

/** The count columns, in order (plan S3b.15). */
const COUNT_COLUMNS: readonly { key: Exclude<OrganismSortKey, 'name'>; label: string }[] = [
  { key: 'all', label: 'All specimens' },
  { key: 'blood', label: 'Blood' },
  { key: 'urine', label: 'Urine' },
]

/**
 * The top organisms (plan S3b.9c, S3b.15): each organism with first isolates
 * under all specimens, blood or urine in the period, most first across all
 * specimens as the API orders them; every column sorts, ties by name. Names
 * in italics (taxonomic convention). Counts only: no share is worked out
 * here, and no antibiotic is named (D51). The counts line takes every figure
 * from the answer's totals.
 */
export function TopOrganismsTable({ result, title, updating }: TopOrganismsTableProps) {
  const titleId = useId()
  const noteId = useId()
  const [sort, setSort] = useState<{ key: OrganismSortKey; direction: SortDirection }>({
    key: 'all',
    direction: 'descending',
  })
  const listed = useMemo(() => organismTableRows(result), [result])
  const rows = useMemo(
    () =>
      sortOrganismRows(
        listed,
        sort.key,
        sort.direction === 'ascending' ? 'ascending' : 'descending',
      ),
    [listed, sort],
  )
  const dateRange = rangeLabel(result.range)
  const direction = (key: OrganismSortKey): SortDirection =>
    sort.key === key ? sort.direction : 'none'
  const toggle = (key: OrganismSortKey) =>
    setSort((current) =>
      current.key === key
        ? {
            key,
            direction: current.direction === 'ascending' ? 'descending' : 'ascending',
          }
        : { key, direction: key === 'name' ? 'ascending' : 'descending' },
    )

  return (
    <OrganismsCard
      aria-labelledby={titleId}
      aria-busy={updating || undefined}
      data-slot="amr-top-organisms"
    >
      <div className="flex items-start justify-between gap-4">
        <div className="min-w-0">
          <h2 id={titleId} className="text-lg text-text">
            {title}
          </h2>
          <p className="text-sm text-muted">{dateRange}</p>
        </div>
        {updating ? (
          <p role="status" className="shrink-0 text-sm text-muted">
            Updating the table…
          </p>
        ) : null}
      </div>
      {listed.length === 0 ? (
        <p className="text-sm text-text">{organismTableEmptyText(result, dateRange)}</p>
      ) : (
        <>
          <p data-slot="amr-organisms-counts" className="text-sm text-muted">
            {organismCountsLine(result)}
          </p>
          {/* The rest of the card's height: the table scrolls inside it, under its sticky header. */}
          <Table containerClassName={TOP_ORGANISMS_TABLE_AREA} aria-describedby={noteId}>
            <TableCaption className="sr-only">
              {title}, {dateRange}
            </TableCaption>
            <TableHeader>
              <TableRow>
                <SortableTableHead sortDirection={direction('name')} onSort={() => toggle('name')}>
                  Organism
                </SortableTableHead>
                {COUNT_COLUMNS.map((column) => (
                  <SortableTableHead
                    key={column.key}
                    numeric
                    narrow
                    className={COUNT_HEAD}
                    sortDirection={direction(column.key)}
                    onSort={() => toggle(column.key)}
                  >
                    {column.label}
                  </SortableTableHead>
                ))}
              </TableRow>
            </TableHeader>
            <TableBody>
              {rows.map((row) => (
                <TableRow key={row.code}>
                  <TableHead scope="row" className="font-normal whitespace-normal">
                    <OrganismName name={row.name} />
                  </TableHead>
                  {COUNT_COLUMNS.map((column) => (
                    <TableCell key={column.key} numeric className={COUNT_CELL}>
                      {formatNumber(row[column.key])}
                    </TableCell>
                  ))}
                </TableRow>
              ))}
            </TableBody>
          </Table>
          {/* What the figures count, under the table (S3b.15 UI review), and why a 0 can show. */}
          <p id={noteId} data-slot="amr-organisms-note" className="text-sm text-muted">
            {ORGANISM_COUNTS_NOTE}
            {hasZeroUnderAll(listed) ? (
              <>
                {' '}
                <span data-slot="amr-organisms-zero">{ZERO_UNDER_ALL}</span>
              </>
            ) : null}
          </p>
        </>
      )}
    </OrganismsCard>
  )
}

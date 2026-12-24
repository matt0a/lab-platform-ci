import { useEffect, useId, useState, type ReactNode } from 'react'

import type { AmrAntibiogramResult } from '@/api/amr'
import {
  Table,
  TableBody,
  TableCaption,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import { rangeLabel } from '@/features/dashboard/dashboardView'
import { cn } from '@/lib/utils'

import { AmrChartStatus } from './AmrChartStatus'
import {
  ANTIBIOGRAM_DESCRIPTION,
  ANTIBIOGRAM_HEADING,
  ANTIBIOTIC_CELL_PADDING,
  ANTIBIOTIC_COLUMN_REM,
  antibiogramEmptyText,
  antibiogramNote,
  antibiogramNoteSentences,
  antibiogramTables,
  antibiogramTableWidthRem,
  FIRST_ISOLATES_CELL_PADDING,
  FIRST_ISOLATES_COLUMN_REM,
  FIRST_ISOLATES_HEADER,
  ILLUSTRATIVE_PANEL_LINE,
  ORGANISM_COLUMN_REM,
  ORGANISM_HEADER,
  shortRangeLine,
  sourcesLine,
  type AntibiogramCellText,
  type AntibiogramTable,
  type TextRun,
} from './antibiogramView'
import { facilityPhrase } from './amrView'
import { OrganismName } from './OrganismName'

/** The `amr.antibiogram` query, as the page holds it. */
export interface AntibiogramQuery {
  data: AmrAntibiogramResult | undefined
  error: unknown
  isPlaceholderData: boolean
  refetch: () => unknown
}

interface AntibiogramSectionProps {
  antibiogram: AntibiogramQuery
  /** The figures on screen are an older range's or facility's while the new ones load. */
  updating: boolean
  /** The facility asked for, as the page says it (`facilityPhrase`), before any figures. */
  requestedPhrase: string
  /** The range asked for, before any figures. */
  requestedRange: string
  facilityNames: ReadonlyMap<string, string>
}

/** The section's card: a 1 px border and 16 px padding, as the top-organisms card (no shadow). */
const CARD = 'm-0 flex min-w-0 flex-col gap-4 rounded-md border border-border bg-surface p-4'

/**
 * The antibiogram (plan S3b.13, "The view on /d/micro"): percent susceptible per organism and
 * antibiotic, one table per organism group with a panel, in the API's fixed order. Figures
 * only (D51, D71, D73, D75): no sort control, no `aria-sort`, no colour, weight, icon or
 * highlight tied to a figure or an AWaRe group; every percentage has the same tone; a cell
 * under 30 tested says "Too few" with its count. Antibiotic names appear only in their name
 * slots (`data-slot="antibiogram-agent-name"`): the hidden header names and the key.
 * Loading, failure and the old figures kept while new ones load are those of the other AMR
 * sections (`AmrChartStatus`).
 */
export function AntibiogramSection({
  antibiogram,
  updating,
  requestedPhrase,
  requestedRange,
  facilityNames,
}: AntibiogramSectionProps) {
  if (!antibiogram.data) {
    return (
      <AmrChartStatus
        title={ANTIBIOGRAM_HEADING}
        dateRange={`${requestedRange}, ${requestedPhrase}`}
        headingLevel={2}
        kind="tables"
        error={antibiogram.error ?? undefined}
        onRetry={() => void antibiogram.refetch()}
      />
    )
  }
  return (
    <AntibiogramFigures
      result={antibiogram.data}
      updating={updating}
      facilityNames={facilityNames}
    />
  )
}

interface AntibiogramFiguresProps {
  result: AmrAntibiogramResult
  updating: boolean
  facilityNames: ReadonlyMap<string, string>
}

function AntibiogramFigures({ result, updating, facilityNames }: AntibiogramFiguresProps) {
  const headingId = useId()
  const tables = antibiogramTables(result)
  const emptyText = antibiogramEmptyText(result)
  const shortRange = shortRangeLine(result)
  return (
    <section
      aria-labelledby={headingId}
      aria-busy={updating || undefined}
      data-slot="amr-antibiogram"
      className={CARD}
    >
      <div className="flex items-start justify-between gap-4">
        <div className="min-w-0">
          <h2 id={headingId} className="text-lg text-text">
            {ANTIBIOGRAM_HEADING}
          </h2>
          {/* The figures' own period and facility (the API's), so old ones are never misread. */}
          <p data-slot="antibiogram-scope" className="text-sm text-muted">
            {rangeLabel(result.range)}, {facilityPhrase(result.facility, facilityNames)}
          </p>
        </div>
        {updating ? (
          <p role="status" className="shrink-0 text-sm text-muted">
            Updating the tables…
          </p>
        ) : null}
      </div>
      <div className="flex max-w-(--form-max-width) flex-col gap-2 text-sm text-muted">
        <p data-slot="antibiogram-description">{ANTIBIOGRAM_DESCRIPTION}</p>
        {result.illustrativePanel ? (
          <p data-slot="illustrative-panel">{ILLUSTRATIVE_PANEL_LINE}</p>
        ) : null}
        <p data-slot="antibiogram-sources">{sourcesLine(result)}</p>
      </div>
      {emptyText != null ? (
        <p data-slot="antibiogram-empty" className="text-sm text-text">
          {[emptyText, ...antibiogramNoteSentences(result)].join(' ')}
        </p>
      ) : (
        <>
          {shortRange != null ? (
            <p data-slot="antibiogram-short-range" className="text-sm text-text">
              {shortRange}
            </p>
          ) : null}
          <div className="flex flex-col gap-6">
            {tables.map((table) => (
              <AntibiogramTableBlock key={table.id} table={table} />
            ))}
          </div>
          <p data-slot="antibiogram-note" className="max-w-(--form-max-width) text-sm text-muted">
            {antibiogramNote(result)}
          </p>
        </>
      )}
    </section>
  )
}

/** Runs of text, italic exactly where they say (never re-italicised by guesswork). */
function Runs({ runs }: { runs: readonly TextRun[] }) {
  return (
    <>
      {runs.map((run, index) =>
        run.italic ? <i key={index}>{run.text}</i> : <span key={index}>{run.text}</span>,
      )}
    </>
  )
}

/** One table (or, for a group without organisms, its caption and the empty text), then its key. */
function AntibiogramTableBlock({ table }: { table: AntibiogramTable }) {
  const caption: ReactNode = (
    <>
      <Runs runs={table.caption} />
      {table.captionSuffix}
    </>
  )
  return (
    <div data-slot="antibiogram-table" className="flex flex-col gap-2">
      {table.emptyText != null ? (
        <>
          <h3 className="text-base font-semibold text-text">{caption}</h3>
          <p data-slot="antibiogram-group-empty" className="text-sm text-text">
            <Runs runs={table.emptyText} />
          </p>
        </>
      ) : (
        <FiguresTable table={table} caption={caption} />
      )}
      {/* At most as wide as its table (U5 browser review); its columns fill that width only. */}
      <ul
        data-slot="antibiogram-key"
        aria-label={`Key, ${table.captionText}`}
        className="grid grid-cols-[repeat(auto-fill,minmax(16rem,1fr))] gap-x-6 gap-y-0.5 text-sm text-text"
        style={{ maxWidth: rem(antibiogramTableWidthRem(table.columns.length)) }}
      >
        {table.keyLines.map((line) => (
          <li key={line.code} data-slot="antibiogram-key-line">
            <span className="inline-block w-10 font-semibold">{line.code}</span>{' '}
            <span data-slot="antibiogram-agent-name">{line.name}</span>{' '}
            <span className="text-muted">{line.aware}</span>
            {line.urineOnly ? (
              <>
                {' '}
                <span className="text-muted">{line.urineOnly}</span>
              </>
            ) : null}
          </li>
        ))}
      </ul>
    </div>
  )
}

/**
 * True while the element is narrower than its content: the table then scrolls sideways
 * inside it (below the `xl` width), and the region becomes focusable with a name. Worked out
 * again when the wrapper or the table inside it changes size, and when the columns change
 * (`content`; U5 review): a new range or facility can add or drop an older version's column
 * and change the table's width while the wrapper keeps its own, and a new observer reports at
 * once. jsdom has no layout and no ResizeObserver, so there it never scrolls.
 */
function useScrollsSideways(content: string) {
  const [element, setElement] = useState<HTMLDivElement | null>(null)
  const [scrolls, setScrolls] = useState(false)
  useEffect(() => {
    if (!element || typeof ResizeObserver === 'undefined') return undefined
    const observer = new ResizeObserver(() => {
      setScrolls(element.scrollWidth > element.clientWidth + 1)
    })
    observer.observe(element)
    const table = element.querySelector('table')
    if (table) observer.observe(table)
    return () => observer.disconnect()
  }, [element, content])
  return [setElement, scrolls] as const
}

const rem = (value: number) => `${value}rem`

function FiguresTable({ table, caption }: { table: AntibiogramTable; caption: ReactNode }) {
  const [regionRef, scrolls] = useScrollsSideways(
    table.columns.map((column) => column.code).join(' '),
  )
  return (
    <div
      ref={regionRef}
      data-slot="antibiogram-scroll"
      role={scrolls ? 'region' : undefined}
      aria-label={scrolls ? table.captionText : undefined}
      tabIndex={scrolls ? 0 : undefined}
      className="overflow-x-auto focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-focus"
    >
      {/* Fixed layout and widths (plan "Width budget at 1366"); no sort control, no aria-sort. */}
      <Table
        className="table-fixed"
        style={{ width: rem(antibiogramTableWidthRem(table.columns.length)) }}
      >
        <TableCaption className="text-text">
          <h3 className="text-base font-semibold text-text">{caption}</h3>
        </TableCaption>
        <colgroup>
          <col data-slot="antibiogram-col" style={{ width: rem(ORGANISM_COLUMN_REM) }} />
          <col data-slot="antibiogram-col" style={{ width: rem(FIRST_ISOLATES_COLUMN_REM) }} />
          {table.columns.map((column) => (
            <col
              key={column.code}
              data-slot="antibiogram-col"
              style={{ width: rem(ANTIBIOTIC_COLUMN_REM) }}
            />
          ))}
        </colgroup>
        <TableHeader>
          <TableRow>
            <TableHead className="whitespace-normal">{ORGANISM_HEADER}</TableHead>
            <TableHead numeric className={cn(FIRST_ISOLATES_CELL_PADDING, 'whitespace-normal')}>
              {FIRST_ISOLATES_HEADER}
            </TableHead>
            {table.columns.map((column) => (
              <TableHead key={column.code} numeric className={ANTIBIOTIC_CELL_PADDING}>
                {/*
                 * Read as "Ciprofloxacin, CIP, Watch" from one hidden line (the name first, in
                 * its slot); the two lines drawn (the code over the AWaRe word) are not read.
                 */}
                <span data-slot="antibiogram-header-name" className="sr-only">
                  <span data-slot="antibiogram-agent-name">{column.name}</span>
                  {`, ${column.code}, ${column.aware}`}
                </span>
                <span aria-hidden="true">
                  <span className="block font-semibold">{column.code}</span>
                  <span className="block text-xs font-normal text-muted">{column.aware}</span>
                </span>
              </TableHead>
            ))}
          </TableRow>
        </TableHeader>
        <TableBody>
          {table.rows.map((row) => (
            <TableRow key={row.code}>
              {/* Top-aligned like every cell, so a wrapped name starts on the figures' line. */}
              <TableHead scope="row" className="align-top font-normal whitespace-normal">
                <OrganismName name={row.name} />
              </TableHead>
              <TableCell
                numeric
                data-slot="antibiogram-first-isolates"
                className={FIRST_ISOLATES_CELL_PADDING}
              >
                {row.firstIsolates}
              </TableCell>
              {row.cells.map((cell) => (
                <TableCell
                  key={cell.antibiotic}
                  data-slot="antibiogram-cell"
                  data-state={cell.state}
                  className={cn(ANTIBIOTIC_CELL_PADDING, 'text-right')}
                >
                  <CellLines cell={cell} />
                </TableCell>
              ))}
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </div>
  )
}

/**
 * A cell's two lines as drawn (a figure never wraps; "Too few" and "No results" may wrap at
 * their space), hidden from screen readers, which hear its accessible text instead. One tone
 * per state, never per figure.
 */
function CellLines({ cell }: { cell: AntibiogramCellText }) {
  const [first, second] = cell.lines
  const figure = cell.state === 'PERCENT' && !cell.muted
  return (
    <>
      <span aria-hidden="true">
        <span
          data-slot="antibiogram-cell-value"
          className={cn('block', figure ? 'whitespace-nowrap text-text' : 'text-muted')}
        >
          {first}
        </span>
        {second != null ? (
          <span data-slot="antibiogram-cell-count" className="block whitespace-nowrap text-muted">
            {second}
          </span>
        ) : null}
      </span>
      <span className="sr-only">{cell.accessibleText}</span>
    </>
  )
}

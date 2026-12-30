import * as React from 'react'
import { ArrowDown, ArrowUp, ArrowUpDown } from 'lucide-react'

import { cn } from '@/lib/utils'

/*
 * shadcn Table restyled to NPHRL tokens (ui-standards "Tables"):
 * - sticky header (sticks to the nearest scrolling ancestor: the app shell's
 *   content area, or the container when `containerClassName` sets a max height).
 *   In the content area, pass `stickToPage`: the header then sticks at the
 *   area's top edge rather than below its padding, so no row shows above it
 *   (the shell keeps --table-header-clearance clear for focused rows);
 * - `<th scope>` on every header cell, sortable headers expose `aria-sort`;
 * - numeric cells right-aligned (tabular numerals come from body);
 * - optional zebra rows in --subtle; 1px --border-subtle row dividers.
 * `border-separate` keeps header borders visible while the header is stuck.
 */

type TableProps = React.ComponentProps<'table'> & {
  /** Alternate row background (--subtle). */
  zebra?: boolean
  /**
   * The table scrolls with the app shell's content area (not its own
   * container): the sticky header sticks at the area's top edge, over its padding.
   */
  stickToPage?: boolean
  /** Classes for the wrapping div, e.g. `max-h-96 overflow-auto` for an internal scroll. */
  containerClassName?: string
}

function Table({
  className,
  zebra = false,
  stickToPage = false,
  containerClassName,
  ...props
}: TableProps) {
  return (
    <div data-slot="table-container" className={cn('w-full', containerClassName)}>
      <table
        data-slot="table"
        data-zebra={zebra}
        data-stick-to-page={stickToPage}
        className={cn(
          'group/table w-full border-separate border-spacing-0 text-sm text-text',
          className,
        )}
        {...props}
      />
    </div>
  )
}

function TableCaption({ className, ...props }: React.ComponentProps<'caption'>) {
  return (
    <caption
      data-slot="table-caption"
      className={cn('caption-top pb-2 text-left text-sm text-muted', className)}
      {...props}
    />
  )
}

function TableHeader({ className, ...props }: React.ComponentProps<'thead'>) {
  return <thead data-slot="table-header" className={className} {...props} />
}

function TableBody({ className, ...props }: React.ComponentProps<'tbody'>) {
  return <tbody data-slot="table-body" className={className} {...props} />
}

function TableRow({ className, ...props }: React.ComponentProps<'tr'>) {
  return (
    <tr
      data-slot="table-row"
      className={cn(
        'transition-colors group-data-[zebra=true]/table:even:bg-subtle data-[state=selected]:bg-primary-subtle',
        className,
      )}
      {...props}
    />
  )
}

type TableHeadProps = React.ComponentProps<'th'> & {
  /** Right-align (numeric columns). */
  numeric?: boolean
}

function TableHead({ className, scope = 'col', numeric = false, ...props }: TableHeadProps) {
  const isColumnHeader = scope === 'col' || scope === 'colgroup'
  return (
    <th
      data-slot="table-head"
      scope={scope}
      className={cn(
        'px-3 py-2 align-bottom font-semibold whitespace-nowrap',
        isColumnHeader
          ? 'sticky top-0 z-10 border-b border-border-strong bg-surface group-data-[stick-to-page=true]/table:top-[calc(-1*var(--content-padding))]'
          : 'border-b border-border-subtle text-left',
        numeric ? 'text-right' : 'text-left',
        className,
      )}
      {...props}
    />
  )
}

export type SortDirection = 'ascending' | 'descending' | 'none'

type SortableTableHeadProps = Omit<TableHeadProps, 'scope' | 'onClick'> & {
  /** Current sort of this column; `none` when another column is sorted. */
  sortDirection: SortDirection
  /** Called when the header button is activated (click, Enter or Space). */
  onSort: () => void
  /**
   * A narrow column (opt-in): 8 px side padding instead of 12, and the label may wrap onto a
   * second line when the table gives the column less than its one-line width (the
   * top-organisms counts, S3b.15 UI review). Pair its cells with `px-2`.
   */
  narrow?: boolean
}

const sortIcons = { ascending: ArrowUp, descending: ArrowDown, none: ArrowUpDown } as const

/**
 * Column header with a sort button. `aria-sort` is set only on the sorted
 * column (WAI-ARIA sortable table pattern); the button name is the column label.
 */
function SortableTableHead({
  sortDirection,
  onSort,
  numeric = false,
  narrow = false,
  children,
  className,
  ...props
}: SortableTableHeadProps) {
  const Icon = sortIcons[sortDirection]
  return (
    <TableHead
      numeric={numeric}
      aria-sort={sortDirection === 'none' ? undefined : sortDirection}
      className={cn('p-0', narrow && 'whitespace-normal', className)}
      {...props}
    >
      <button
        type="button"
        onClick={onSort}
        data-slot="table-sort-button"
        className={cn(
          'inline-flex w-full cursor-pointer items-center gap-1 px-3 py-2 font-semibold whitespace-nowrap text-text transition-colors hover:bg-subtle focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-focus',
          numeric ? 'justify-end' : 'justify-start',
          narrow && ['px-2 whitespace-normal', numeric ? 'text-right' : 'text-left'],
        )}
      >
        {children}
        <Icon
          aria-hidden="true"
          className={cn('size-4', sortDirection === 'none' ? 'text-muted' : 'text-primary')}
        />
      </button>
    </TableHead>
  )
}

type TableCellProps = React.ComponentProps<'td'> & {
  /** Right-align (numbers). */
  numeric?: boolean
}

function TableCell({ className, numeric = false, ...props }: TableCellProps) {
  return (
    <td
      data-slot="table-cell"
      className={cn(
        'border-b border-border-subtle px-3 py-2 align-top',
        numeric && 'text-right whitespace-nowrap',
        className,
      )}
      {...props}
    />
  )
}

export {
  SortableTableHead,
  Table,
  TableBody,
  TableCaption,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
}

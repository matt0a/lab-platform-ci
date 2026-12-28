import { useState } from 'react'
import { render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { describe, expect, it } from 'vitest'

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
} from './table'

function SortableExample() {
  const [direction, setDirection] = useState<SortDirection>('none')
  return (
    <Table zebra>
      <TableCaption>Glucose results</TableCaption>
      <TableHeader>
        <TableRow>
          <TableHead>Patient code</TableHead>
          <SortableTableHead
            numeric
            sortDirection={direction}
            onSort={() => setDirection((d) => (d === 'ascending' ? 'descending' : 'ascending'))}
          >
            Glucose (mmol/L)
          </SortableTableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        <TableRow>
          <TableHead scope="row">P-7F3K9Q</TableHead>
          <TableCell numeric>5.4</TableCell>
        </TableRow>
        <TableRow>
          <TableHead scope="row">P-2M8R4T</TableHead>
          <TableCell numeric>7.9</TableCell>
        </TableRow>
      </TableBody>
    </Table>
  )
}

describe('Table', () => {
  it('sticks the header at the content area edge only when asked to', () => {
    const header = (
      <TableHeader>
        <TableRow>
          <TableHead>Test</TableHead>
        </TableRow>
      </TableHeader>
    )
    const { rerender } = render(<Table>{header}</Table>)
    expect(screen.getByRole('table')).toHaveAttribute('data-stick-to-page', 'false')
    rerender(<Table stickToPage>{header}</Table>)
    expect(screen.getByRole('table')).toHaveAttribute('data-stick-to-page', 'true')
    expect(screen.getByRole('columnheader', { name: 'Test' })).toHaveClass(
      'top-0',
      'group-data-[stick-to-page=true]/table:top-[calc(-1*var(--content-padding))]',
    )
  })

  it('is a captioned table with column and row headers', () => {
    render(<SortableExample />)
    const table = screen.getByRole('table', { name: 'Glucose results' })
    const columnHeaders = within(table).getAllByRole('columnheader')
    expect(columnHeaders.map((th) => th.getAttribute('scope'))).toEqual(['col', 'col'])
    expect(within(table).getByRole('rowheader', { name: 'P-7F3K9Q' })).toHaveAttribute(
      'scope',
      'row',
    )
  })

  it('has a sticky header and optional zebra rows', () => {
    render(<SortableExample />)
    const header = screen.getByRole('columnheader', { name: 'Patient code' })
    expect(header).toHaveClass('sticky', 'top-0', 'bg-surface')
    expect(screen.getByRole('table')).toHaveAttribute('data-zebra', 'true')
    expect(screen.getAllByRole('row')[1]).toHaveClass(
      'group-data-[zebra=true]/table:even:bg-subtle',
    )
  })

  it('right-aligns numeric cells and headers', () => {
    render(<SortableExample />)
    expect(screen.getByRole('cell', { name: '5.4' })).toHaveClass('text-right')
    expect(screen.getByRole('columnheader', { name: 'Glucose (mmol/L)' })).toHaveClass('text-right')
  })

  it('sorts from the keyboard and exposes aria-sort only on the sorted column', async () => {
    const user = userEvent.setup()
    render(<SortableExample />)
    const header = screen.getByRole('columnheader', { name: 'Glucose (mmol/L)' })
    const button = within(header).getByRole('button', { name: 'Glucose (mmol/L)' })
    expect(header).not.toHaveAttribute('aria-sort')
    expect(screen.getByRole('columnheader', { name: 'Patient code' })).not.toHaveAttribute(
      'aria-sort',
    )

    await user.tab()
    expect(button).toHaveFocus()
    await user.keyboard('{Enter}')
    expect(header).toHaveAttribute('aria-sort', 'ascending')
    await user.keyboard(' ')
    expect(header).toHaveAttribute('aria-sort', 'descending')
  })

  it('keeps a sortable header on one line with 12 px padding unless it is narrow', () => {
    render(
      <Table>
        <TableHeader>
          <TableRow>
            <SortableTableHead sortDirection="none" onSort={() => {}}>
              Organism
            </SortableTableHead>
            <SortableTableHead numeric narrow sortDirection="none" onSort={() => {}}>
              All specimens
            </SortableTableHead>
          </TableRow>
        </TableHeader>
      </Table>,
    )
    const plain = screen.getByRole('columnheader', { name: 'Organism' })
    expect(plain).toHaveClass('whitespace-nowrap')
    expect(within(plain).getByRole('button')).toHaveClass('px-3', 'whitespace-nowrap')
    expect(within(plain).getByRole('button')).not.toHaveClass('px-2')
    expect(within(plain).getByRole('button')).not.toHaveClass('whitespace-normal')

    const narrow = screen.getByRole('columnheader', { name: 'All specimens' })
    expect(narrow).toHaveClass('whitespace-normal', 'text-right')
    expect(narrow).not.toHaveClass('whitespace-nowrap')
    const button = within(narrow).getByRole('button', { name: 'All specimens' })
    expect(button).toHaveClass('px-2', 'whitespace-normal', 'text-right', 'justify-end')
    expect(button).not.toHaveClass('px-3')
    expect(button).not.toHaveClass('whitespace-nowrap')
  })
})

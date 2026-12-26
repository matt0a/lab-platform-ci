import { useState } from 'react'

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
  type SortDirection,
} from '@/components/ui/table'
import { formatDateTime, formatNumber } from '@/lib/format'

type Flag = 'NORMAL' | 'HIGH' | 'LOW'

interface ExampleRow {
  accessionNo: string
  patientCode: string
  value: number
  flag: Flag
  receivedAt: string
}

/** Synthetic glucose results: patient codes only, no names. */
const rows: readonly ExampleRow[] = [
  {
    accessionNo: 'NPHRL-261116-0001',
    patientCode: 'P-7F3K9Q',
    value: 5.4,
    flag: 'NORMAL',
    receivedAt: '2026-11-16T12:05:00Z',
  },
  {
    accessionNo: 'NPHRL-261116-0002',
    patientCode: 'P-2M8R4T',
    value: 7.85,
    flag: 'HIGH',
    receivedAt: '2026-11-16T13:41:00Z',
  },
  {
    accessionNo: 'NPHRL-261116-0003',
    patientCode: 'P-9K1W6Z',
    value: 3.2,
    flag: 'LOW',
    receivedAt: '2026-11-16T15:18:00Z',
  },
  {
    accessionNo: 'NPHRL-261116-0004',
    patientCode: 'P-4H7N2C',
    value: 12.06,
    flag: 'HIGH',
    receivedAt: '2026-11-16T18:32:00Z',
  },
  {
    accessionNo: 'NPHRL-261117-0001',
    patientCode: 'P-6D3J8V',
    value: 4.95,
    flag: 'NORMAL',
    receivedAt: '2026-11-17T03:59:00Z',
  },
  {
    accessionNo: 'NPHRL-261117-0002',
    patientCode: 'P-8B5Q1X',
    value: 6.1,
    flag: 'NORMAL',
    receivedAt: '2026-11-17T04:00:00Z',
  },
]

const flagBadges: Record<Flag, { label: string; variant: 'neutral' | 'warning' | 'error' }> = {
  NORMAL: { label: 'Normal', variant: 'neutral' },
  HIGH: { label: 'High', variant: 'warning' },
  LOW: { label: 'Low', variant: 'warning' },
}

type SortKey = 'value' | 'receivedAt'

export function ExampleResultsTable() {
  const [sort, setSort] = useState<{ key: SortKey; direction: 'ascending' | 'descending' }>({
    key: 'receivedAt',
    direction: 'descending',
  })

  const directionOf = (key: SortKey): SortDirection => (sort.key === key ? sort.direction : 'none')
  const toggle = (key: SortKey) =>
    setSort((current) => ({
      key,
      direction:
        current.key === key && current.direction === 'ascending' ? 'descending' : 'ascending',
    }))

  const sorted = [...rows].sort((a, b) => {
    const order =
      sort.key === 'value' ? a.value - b.value : a.receivedAt.localeCompare(b.receivedAt)
    return sort.direction === 'ascending' ? order : -order
  })

  return (
    <Table zebra containerClassName="max-h-72 overflow-auto rounded-md border border-border">
      <TableCaption className="px-3 pt-2">
        Glucose results, synthetic examples. Showing 1–6 of 6.
      </TableCaption>
      <TableHeader>
        <TableRow>
          <TableHead>Accession number</TableHead>
          <TableHead>Patient code</TableHead>
          <SortableTableHead
            numeric
            sortDirection={directionOf('value')}
            onSort={() => toggle('value')}
          >
            Glucose (mmol/L)
          </SortableTableHead>
          <TableHead>Flag</TableHead>
          <SortableTableHead
            sortDirection={directionOf('receivedAt')}
            onSort={() => toggle('receivedAt')}
          >
            Received
          </SortableTableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        {sorted.map((row) => (
          <TableRow key={row.accessionNo}>
            <TableHead scope="row" className="font-normal">
              {row.accessionNo}
            </TableHead>
            <TableCell>{row.patientCode}</TableCell>
            <TableCell numeric>{formatNumber(row.value, 1)}</TableCell>
            <TableCell>
              <Badge variant={flagBadges[row.flag].variant}>{flagBadges[row.flag].label}</Badge>
            </TableCell>
            <TableCell className="whitespace-nowrap">{formatDateTime(row.receivedAt)}</TableCell>
          </TableRow>
        ))}
      </TableBody>
    </Table>
  )
}

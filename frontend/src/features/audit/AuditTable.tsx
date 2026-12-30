import type { ReactNode } from 'react'

import type { AuditEvent } from '@/api/audit'
import {
  Table,
  TableBody,
  TableCaption,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from '@/components/ui/table'
import { formatDateTime } from '@/lib/format'

import { ACTOR_KIND_LABELS, actionText, entityText } from './auditDisplay'

interface AuditTableProps {
  events: readonly AuditEvent[]
  /** "Audit records, newest first." */
  caption: ReactNode
  /** Row index offset of this page, for stable keys across pages. */
  first: number
}

/** A missing value: a dash for the eye, words for screen readers. */
function missing(words: string) {
  return (
    <>
      <span aria-hidden="true" className="text-muted">
        –
      </span>
      <span className="sr-only">{words}</span>
    </>
  )
}

/**
 * One page of the audit log (plan S3.5, ui-standards "Tables"): when, who
 * (role login; "System" for automatic work; "User not shown" for a user this
 * reader may not see named, M3.7a), what, the kind of record and the
 * department. Metadata only: the API never returns changed values or
 * record ids, so none can appear here.
 */
export function AuditTable({ events, caption, first }: AuditTableProps) {
  return (
    <Table zebra stickToPage containerClassName="rounded-md border border-border">
      {/* The row count above the table already says what it lists; the caption is for screen readers. */}
      <TableCaption className="sr-only">{caption}</TableCaption>
      <TableHeader>
        <TableRow>
          <TableHead>Time (Guyana)</TableHead>
          <TableHead>User</TableHead>
          <TableHead>Action</TableHead>
          <TableHead>Record type</TableHead>
          <TableHead>Department</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        {events.map((event, index) => (
          // Rows carry no id (metadata only); their place in the whole list is stable for a page.
          <TableRow key={first + index} data-slot="audit-event">
            <TableHead scope="row" className="font-normal whitespace-nowrap">
              {formatDateTime(event.occurredAt)}
            </TableHead>
            <TableCell className="whitespace-nowrap">
              {event.actorKind === 'USER' ? (
                event.actor
              ) : (
                <span className="text-muted">{ACTOR_KIND_LABELS[event.actorKind]}</span>
              )}
            </TableCell>
            <TableCell>{actionText(event.action)}</TableCell>
            <TableCell className="whitespace-nowrap">{entityText(event.entityType)}</TableCell>
            <TableCell>{event.department?.name ?? missing('No department')}</TableCell>
          </TableRow>
        ))}
      </TableBody>
    </Table>
  )
}

import { Fragment, type ReactNode } from 'react'

import type { Notification } from '@/api/notifications'
import { Badge } from '@/components/ui/badge'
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
import { cn } from '@/lib/utils'

import { ruleLabel, testLabel } from './alertText'

interface AlertsTableProps {
  alerts: readonly Notification[]
  /** For screen readers; the row count above the table says the same to the eye. */
  caption: string
  /** The control the alert is about, when known: "level 1", "negative control". */
  controlOf: (alert: Notification) => string | undefined
  /** The link to the alert's subject (a QC run's chart or runs, a result), or null when there is none to open. */
  renderSubjectLink: (alert: Notification) => ReactNode
  /** The "Acknowledge" control of an open alert. */
  renderAcknowledge: (alert: Notification) => ReactNode
  /** The rule column's heading for this reader: "Rule", "Rule or finding" or "Finding" (S3b.11). */
  ruleHeading?: string
  /**
   * Whether the reader can get QC alerts at all. Without (Microbiology only, S3b.11 UI review)
   * the QC run column, which would always be empty, is left out. It depends on the reader, not
   * on the rows, so no column moves between the Open and All tabs.
   */
  showRunColumn?: boolean
}

/** An empty cell: a dash for the eye, "None" for screen readers. */
const NONE = (
  <>
    <span aria-hidden="true" className="text-muted">
      –
    </span>
    <span className="sr-only">None</span>
  </>
)

/** A name that may break after a slash ("Haematology/" + "Chemistry") rather than overflow. */
function breakable(name: string): ReactNode {
  const parts = name.split('/')
  return parts.map((part, index) => (
    <Fragment key={index}>
      {part}
      {index < parts.length - 1 ? (
        <>
          /<wbr />
        </>
      ) : null}
    </Fragment>
  ))
}

/*
 * Column widths (S3.4 UI review, round 2): fixed layout, so no column moves
 * between the Open and All tabs. Times, rule, status and actions get the
 * room their content needs; Department and Test share the rest and wrap.
 * At 1366×768 the content area is 1,078 px; these fixed columns take 840,
 * leaving Department and Test about 119 px each ("Haematology/" needs 92 + 24).
 */
const WIDTHS = {
  raised: 'w-41', // "21 Nov 2026, 07:30" on one line (140 px) and the cell's padding
  rule: 'w-28', // "R-4s"; "Kit control mismatch" on two lines (S3.4 UI review, round 3)
  run: 'w-41',
  status: 'w-36', // "Acknowledged" badge, the time (small, 115 px) on one line under it
  actions: 'w-64', // link slot (96 px) + "Acknowledge" (120 px), 12 px apart
}

/** The link's slot: as wide as the longest link text, so the Acknowledge buttons line up. */
const LINK_SLOT = 'w-24 shrink-0'

/**
 * One page of the user's alerts, newest first (ui-standards "Alert/notification
 * list"): when it was raised as the row header, the department, the test and
 * its control ("level 1", "negative control"), the rule and the QC run's
 * time, its status as a labelled badge (Open, or Acknowledged with the time
 * under it), and the actions on one line: a link to what the alert is about
 * and, while open, "Acknowledge".
 */
export function AlertsTable({
  alerts,
  caption,
  controlOf,
  renderSubjectLink,
  renderAcknowledge,
  ruleHeading = 'Rule',
  showRunColumn = true,
}: AlertsTableProps) {
  return (
    <Table
      zebra
      stickToPage
      className="table-fixed"
      containerClassName="rounded-md border border-border"
    >
      <TableCaption className="sr-only">{caption}</TableCaption>
      <TableHeader>
        <TableRow>
          <TableHead aria-sort="descending" className={WIDTHS.raised}>
            Raised (Guyana time)
          </TableHead>
          <TableHead>Department</TableHead>
          <TableHead>Test</TableHead>
          <TableHead className={WIDTHS.rule}>{ruleHeading}</TableHead>
          {showRunColumn ? (
            <TableHead className={WIDTHS.run}>QC run (Guyana time)</TableHead>
          ) : null}
          <TableHead className={WIDTHS.status}>Status</TableHead>
          <TableHead className={WIDTHS.actions}>Actions</TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        {alerts.map((alert) => {
          const link = renderSubjectLink(alert)
          const open = alert.state === 'OPEN'
          return (
            <TableRow
              key={alert.id}
              data-slot="alert-row"
              data-alert-id={alert.id}
              data-run-id={alert.subject.runId ?? undefined}
              // A result alert's internal id (a CRE culture, S3b.11), never an identifier (D37).
              data-result-id={alert.subject.resultId ?? undefined}
            >
              <TableHead scope="row" className="align-top font-normal whitespace-nowrap">
                {formatDateTime(alert.createdAt)}
              </TableHead>
              <TableCell>{breakable(alert.department.name)}</TableCell>
              <TableCell>{testLabel(alert, controlOf(alert)) ?? NONE}</TableCell>
              <TableCell>{ruleLabel(alert.ruleCode)}</TableCell>
              {showRunColumn ? (
                <TableCell className="whitespace-nowrap">
                  {alert.subject.type === 'QC_RUN' && alert.subject.runAt
                    ? formatDateTime(alert.subject.runAt)
                    : NONE}
                </TableCell>
              ) : null}
              <TableCell>
                {open ? (
                  <Badge variant="error">Open</Badge>
                ) : (
                  <span className="flex flex-col items-start gap-1">
                    <Badge variant="neutral">Acknowledged</Badge>
                    {alert.acknowledgedAt ? (
                      <span className="text-xs whitespace-nowrap text-muted">
                        {formatDateTime(alert.acknowledgedAt)}
                      </span>
                    ) : null}
                  </span>
                )}
              </TableCell>
              <TableCell>
                {/* One line, its text level with the other cells' (the button is taller than a line). */}
                <div className={cn('flex items-center gap-3 whitespace-nowrap', open && '-my-1.5')}>
                  <span className={LINK_SLOT}>{link ?? (open ? null : NONE)}</span>
                  {open ? renderAcknowledge(alert) : null}
                </div>
              </TableCell>
            </TableRow>
          )
        })}
      </TableBody>
    </Table>
  )
}

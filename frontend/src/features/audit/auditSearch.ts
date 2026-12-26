import { z } from 'zod'

import type { AuditAction, AuditEventsQuery } from '@/api/audit'
import { CURSOR, rowNumber } from '@/features/results/resultsSearch'
import { isCalendarDate } from '@/lib/format'

/*
 * The audit log page's state in the URL (plan S3.5): `department` (a code),
 * `action`, `from` and `to` (Guyana calendar days, both inclusive), and the
 * page as `cursor` and the display-only `row` (main-application plan M1.15,
 * Amendment 5: `row` is never sent and means nothing without a `cursor`;
 * `from` stays the first day and the two keys are parsed independently).
 * Everything is optional: `/admin/audit` is the newest 50 records of every
 * department and of none. A value the page cannot use is dropped and the
 * default applies, so an odd address never shows an error page; a `to`
 * before `from` drops both days.
 */

/**
 * Every audited action (the API's `AuditAction`), in the order the filter lists them: the changes,
 * the export, the sign-ins and session ends (M3.10) and the refused sign-ins (M3.11b), the reference
 * lists loaded at start-up (M6.1c), the files loaded (S5.10h; an action that is not a read goes
 * just before the reads, E101), the patient-level reads (M4.5), then the two purges last: old audit
 * records (M4.2), then old working records (M4.16a). Not the API's enum order: the purges stay last
 * and the reads just before them, as the tests of M4.2, M4.5 and M4.16a pin.
 */
export const AUDIT_ACTIONS = [
  'SAMPLE_REGISTERED',
  'RESULT_RECORDED',
  'QC_MEASUREMENT_RECORDED',
  'QC_RUN_REJECT_RULES_ADDED',
  'QC_RUN_REJECTION_CLEARED',
  'QC_RUN_REOPENED',
  'QC_CORRECTIVE_ACTION_RECORDED',
  'NOTIFICATION_ACKNOWLEDGED',
  'EXPORT_CREATED',
  'SIGNED_IN',
  'SIGNED_OUT',
  'SIGN_IN_REFUSED',
  'REFERENCE_RELEASE_LOADED',
  'IMPORT_BATCH_STAGED',
  'SAMPLE_VIEWED',
  'SAMPLE_LOOKED_UP',
  'RESULTS_LISTED',
  'RESULT_VIEWED',
  'AUDIT_PURGED',
  'RETENTION_PURGED',
] as const satisfies readonly AuditAction[]

/** Rows per page (fixed by the API). */
export const AUDIT_PAGE_SIZE = 50

/** The days the API accepts. */
export const FIRST_DAY = '2000-01-01'
export const LAST_DAY = '2999-12-31'

/** Department codes: lower case, digits and hyphens (`haem-chem`). */
const DEPARTMENT_CODE = /^[a-z][a-z0-9-]{0,39}$/

export interface AuditSearch {
  department?: string
  action?: AuditAction
  /** `yyyy-MM-dd`, inclusive. */
  from?: string
  /** `yyyy-MM-dd`, inclusive. */
  to?: string
  /** The API's position of the page; absent: the first page. */
  cursor?: string
  /** Display-only estimate of the page's first row (1 or more); only with a `cursor`. */
  row?: number
  /** Offset paging's key before M1.15: read only so that an old address loses it. */
  page?: never
}

/** A day the API accepts: a real `yyyy-MM-dd` date from 2000 to 2999. */
export function isAuditDay(value: string): boolean {
  return isCalendarDate(value) && value >= FIRST_DAY && value <= LAST_DAY
}

const day = z
  .string()
  .refine((value) => isAuditDay(value))
  .optional()
  .catch(undefined)

/**
 * Each field falls back on its own. Invalid values become `undefined` (not
 * left out), because TanStack Router merges the raw search params under the
 * validated ones.
 */
export const auditSearchSchema = z
  .object({
    department: z.unknown().optional(),
    action: z.unknown().optional(),
    from: z.unknown().optional(),
    to: z.unknown().optional(),
    cursor: z.unknown().optional(),
    row: z.unknown().optional(),
    page: z.unknown().optional(),
  })
  .catch({})
  .transform((raw): AuditSearch => {
    const parsed = z
      .object({
        department: z.string().regex(DEPARTMENT_CODE).optional().catch(undefined),
        action: z.enum(AUDIT_ACTIONS).optional().catch(undefined),
        from: day,
        to: day,
        cursor: z.string().regex(CURSOR).optional().catch(undefined),
        row: rowNumber.optional().catch(undefined),
      })
      .parse(raw)
    // A row number means something only beside the cursor it was counted for.
    const search: AuditSearch = {
      ...parsed,
      row: parsed.cursor === undefined ? undefined : parsed.row,
      page: undefined,
    }
    if (search.from && search.to && search.to < search.from) {
      return { ...search, from: undefined, to: undefined }
    }
    return search
  })

/**
 * The URL state as API query parameters. The page is the `cursor` alone (none:
 * the first page); `row` is never read here.
 */
export function toAuditQuery(search: AuditSearch): AuditEventsQuery {
  return {
    ...(search.department ? { department: search.department } : {}),
    ...(search.action ? { action: search.action } : {}),
    ...(search.from ? { from: search.from } : {}),
    ...(search.to ? { to: search.to } : {}),
    ...(search.cursor ? { cursor: search.cursor } : {}),
  }
}

/** True if any filter is set (the page is not part of the filters). */
export function isFiltered(search: AuditSearch): boolean {
  return Boolean(search.department || search.action || search.from || search.to)
}

/** New filters start again at the first page, without `cursor` and `row`. */
export function withAuditFilters(
  search: AuditSearch,
  filters: Pick<AuditSearch, 'department' | 'action' | 'from' | 'to'>,
): AuditSearch {
  return {
    ...search,
    department: filters.department || undefined,
    action: filters.action || undefined,
    from: filters.from || undefined,
    to: filters.to || undefined,
    cursor: undefined,
    row: undefined,
  }
}

/**
 * Search params for another page: its `cursor` and, when the position is
 * known, its `row`; without a cursor, the first page (no `row` either).
 */
export function withAuditPlace(
  search: AuditSearch,
  place: { cursor?: string; row?: number },
): AuditSearch {
  return {
    ...search,
    cursor: place.cursor,
    row: place.cursor === undefined ? undefined : place.row,
  }
}

import { z } from 'zod'

import type { NotificationState } from '@/api/notifications'
import { CURSOR, rowNumber } from '@/features/results/resultsSearch'

/*
 * The alerts page's state in the URL (plan S3.4, §2.9): `state=all` for the
 * All tab (Open when absent), and the page as `cursor` and the display-only
 * `row` (main-application plan M1.16, Amendment 5: `row` is never sent and
 * means nothing without a `cursor`). Defaults are left out, so `/alerts` is
 * the first page of open alerts. A value the page cannot use is dropped and
 * the default applies.
 */

export interface AlertsSearch {
  /** Absent: the Open tab. */
  state?: 'all'
  /** The API's position of the page; absent: the first page. */
  cursor?: string
  /** Display-only estimate of the page's first row (1 or more); only with a `cursor`. */
  row?: number
  /** Offset paging's key before M1.16: read only so that an old address loses it. */
  page?: never
}

/**
 * Each field falls back on its own. Invalid values become `undefined` (not
 * left out), because TanStack Router merges the raw search params under the
 * validated ones.
 */
export const alertsSearchSchema = z
  .object({
    state: z.unknown().optional(),
    cursor: z.unknown().optional(),
    row: z.unknown().optional(),
    page: z.unknown().optional(),
  })
  .catch({})
  .transform((raw): AlertsSearch => {
    const parsed = z
      .object({
        state: z.literal('all').optional().catch(undefined),
        cursor: z.string().regex(CURSOR).optional().catch(undefined),
        row: rowNumber.optional().catch(undefined),
      })
      .parse(raw)
    return {
      ...parsed,
      // A row number means something only beside the cursor it was counted for.
      row: parsed.cursor === undefined ? undefined : parsed.row,
      page: undefined,
    }
  })

/** The tab the URL stands for. */
export function stateOf(search: AlertsSearch): NotificationState {
  return search.state ?? 'open'
}

/** Search params for a tab: back to its first page, without `cursor` and `row`. */
export function withState(state: NotificationState): AlertsSearch {
  return { state: state === 'all' ? 'all' : undefined, cursor: undefined, row: undefined }
}

/**
 * Search params for another page of the same tab: its `cursor` and, when the
 * position is known, its `row`; without a cursor, the tab's first page.
 */
export function withPlace(
  search: AlertsSearch,
  place: { cursor?: string; row?: number },
): AlertsSearch {
  return {
    ...search,
    cursor: place.cursor,
    row: place.cursor === undefined ? undefined : place.row,
  }
}

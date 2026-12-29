import { useState } from 'react'

import type { CursorPlace } from '@/features/results/cursorPlace'

/*
 * What the cursor pager describes on a list screen (main-application plan
 * M1.14 to M1.16, Amendment 5): the rows on screen, never the address being
 * loaded. While a new answer is on its way the screen keeps the previous rows,
 * so it needs to know where those rows were asked for, and whether they belong
 * to the address's list at all. Shared by the results, QC runs, audit log and
 * alerts screens.
 *
 * Amendment 12, Change 2: while a request is pending, the screen keeps the
 * previous answer on screen as what it was when it was answered (rows, the
 * first page's empty state, or "No more records."), so the last settled answer
 * is kept whole: its data, its place, its list and what the screen needs to
 * draw it again (`meta`, such as the empty state's words for the filters it was
 * answered under).
 */

/** The last answer that settled for its address, kept to be drawn as it was. */
export interface SettledAnswer<T, M> {
  data: T
  place: CursorPlace
  list: string
  meta: M | undefined
}

/** Where the rows on screen are, and whether the pager's steps may lead anywhere from them. */
export interface CursorView<T, M> {
  /** Where the rows on screen were asked for; null when that is not known. */
  shownPlace: CursorPlace | null
  /**
   * The rows on screen belong to another list than the address's (a filter,
   * the range, the sort or the page size changed, and the new answer is on its
   * way): their cursors would lead into the old list under the new settings and
   * skip rows without a word, so the steps go nowhere until the new answer
   * settles. Only the cursor differing (the next page loading) keeps the steps
   * of the rows on screen.
   */
  stepsDisabled: boolean
  /** The last settled answer (the current one while it is current), or null before any. */
  last: SettledAnswer<T, M> | null
}

/** The kind of an answer as the screen draws it. */
export type AnswerKind = 'rows' | 'empty' | 'no-more'

/**
 * Rows; a first page (no cursor) with none: the screen's own empty state; a
 * cursor answered with none: "No more records." (Amendment 5).
 */
export function kindOf(items: readonly unknown[], place: CursorPlace | null): AnswerKind {
  if (items.length > 0) return 'rows'
  return place?.cursor === undefined ? 'empty' : 'no-more'
}

/**
 * The view of a cursor-paged list. `data` is the answer on screen; `current`
 * says it is the settled answer for the address (not rows kept while the next
 * answer loads); `place` is the address's cursor and row; `list` names the
 * address's request apart from the cursor (every parameter but the cursor,
 * never the display-only row); `meta`, what the screen needs to draw that
 * answer again, compared by value. The last answer for the address is kept
 * with its place, list and meta, set during render ("adjust state when a prop
 * changes").
 */
export function useCursorView<T, M = undefined>(
  data: T | undefined,
  current: boolean,
  place: CursorPlace,
  list: string,
  meta?: M,
): CursorView<T, M> {
  const [settled, setSettled] = useState<SettledAnswer<T, M> | null>(null)
  if (
    current &&
    data !== undefined &&
    (settled === null ||
      settled.data !== data ||
      settled.list !== list ||
      settled.place.cursor !== place.cursor ||
      settled.place.row !== place.row ||
      JSON.stringify(settled.meta) !== JSON.stringify(meta))
  ) {
    setSettled({ data, place: { cursor: place.cursor, row: place.row }, list, meta })
  }
  // Rows kept on screen are the last settled answer's; otherwise their place is not known.
  const held = !current && settled !== null && settled.data === data ? settled : null
  return {
    shownPlace: current ? { cursor: place.cursor, row: place.row } : (held?.place ?? null),
    stepsDisabled: !current && held?.list !== list,
    last: settled,
  }
}

/** A list request apart from where in it: every parameter but the cursor, as one string. */
export function listOf(query: object): string {
  return JSON.stringify({ ...query, cursor: undefined })
}

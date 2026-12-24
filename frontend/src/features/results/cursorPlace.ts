import { isApiError } from '@/api/problem'
import { problemFieldErrors } from '@/components/form/fieldErrors'
import { formatNumber } from '@/lib/format'

/*
 * Where a page of a cursor-paged list is (main-application plan M1.14,
 * Amendment 5): the API pages by keyset cursor, each answer carrying the
 * cursor of the page after it and of the page before it (null at each end).
 * A page is reached by its cursor alone; the URL's `row` is a display-only
 * estimate of its first row's position, checked here against the answer on
 * screen and never used to fetch. Plain functions, used by the pager
 * (`CursorPagination`) and the screens that show its summary line.
 */

/** The parts of a list answer the pager reads. */
export interface CursorAnswer {
  /** Rows on screen. */
  itemCount: number
  /** Rows matching the filters (counted without the cursor). */
  totalItems: number
  /** The answer's page size. */
  size: number
  nextCursor: string | null
  previousCursor: string | null
}

/** The parts of a list page the API answers that the pager reads. */
interface CursorPageAnswer {
  items: readonly unknown[]
  totalItems: number
  size: number
  nextCursor: string | null
  previousCursor: string | null
}

/** An API page (results, QC runs, audit log) as the pager reads it. */
export function answerOf(data: CursorPageAnswer): CursorAnswer {
  return {
    itemCount: data.items.length,
    totalItems: data.totalItems,
    size: data.size,
    // An answer without the fields (an older fake or proxy) has no other page, never a link to page 1.
    nextCursor: data.nextCursor ?? null,
    previousCursor: data.previousCursor ?? null,
  }
}

/** Where a page is: its cursor (none: the first page) and the display-only row. */
export interface CursorPlace {
  cursor?: string
  row?: number
}

/** The list's noun for the summary line: "result" or "results". */
export interface SummaryNoun {
  one: string
  other: string
  /** Words after the noun, before the full stop: ", newest first" (QC runs, the audit log). */
  after?: string
}

/**
 * The position of the answer's first row, or null when it is not known.
 *
 * Known (Amendment 5): the first page (no cursor) is at 1; a cursor page at
 * its `row`, if that is a whole number of 1 or more and the rows on screen fit
 * under the answer's total from there. And (Amendment 10, Change 1) only while
 * the answer's cursors agree with it, where "last" is the position plus the
 * rows shown minus 1: (a) at 1 there is no `previousCursor`, or (b) above 1
 * there is one; (c) with a `nextCursor`, "last" is below the total; (d)
 * without one, "last" is the total. A present cursor proves a row on its side;
 * a null one proves nothing (a boundary that cannot be written into a cursor,
 * or a row committed between the reads of one answer), so the cursors only
 * ever withdraw a position, never give one. Anything else is unknown, never
 * clamped or corrected: a place that is not known at all (`null`) is unknown
 * too.
 */
export function cursorPosition(place: CursorPlace | null, answer: CursorAnswer): number | null {
  if (place === null) return null
  let position = 1
  if (place.cursor !== undefined) {
    const row = place.row
    if (row === undefined || !Number.isSafeInteger(row) || row < 1) return null
    if (row > answer.totalItems || row + answer.itemCount - 1 > answer.totalItems) return null
    position = row
  }
  const last = position + answer.itemCount - 1
  // (a) and (b): a page before this one exactly when the position is above 1.
  if ((position === 1) !== (answer.previousCursor === null)) return null
  // (c): with a page after this one, the last row is below the total.
  if (answer.nextCursor !== null && !(last < answer.totalItems)) return null
  // (d): without one, the last row is the total, exactly: never above it (M1-U6 Codex round 2).
  if (answer.nextCursor === null && last !== answer.totalItems) return null
  return position
}

/**
 * The pager's short form of the position (Amendment 10, Change 2): "51 to 100
 * of 2,047" at a known position, "50 shown of 2,047" at an unknown one
 * (Amendment 12, Change 3: it names what it counts, so it does not read like a
 * page number), nothing without rows. The total is always the answer's own.
 */
export function cursorShortLine(place: CursorPlace | null, answer: CursorAnswer): string | null {
  if (answer.itemCount === 0) return null
  const total = formatNumber(answer.totalItems)
  const position = cursorPosition(place, answer)
  if (position === null) return `${formatNumber(answer.itemCount)} shown of ${total}`
  return `${formatNumber(position)} to ${formatNumber(position + answer.itemCount - 1)} of ${total}`
}

/**
 * The summary line for the answer on screen: "Showing 51 to 100 of 1,234
 * results." at a known position, "Showing 50 of 1,234 results." at an unknown
 * one, and none without rows. The total is always the answer's own.
 */
export function cursorSummary(
  place: CursorPlace | null,
  answer: CursorAnswer,
  noun: SummaryNoun,
): string | null {
  if (answer.itemCount === 0) return null
  const of = `of ${formatNumber(answer.totalItems)} ${answer.totalItems === 1 ? noun.one : noun.other}${noun.after ?? ''}.`
  const position = cursorPosition(place, answer)
  if (position === null) return `Showing ${formatNumber(answer.itemCount)} ${of}`
  const last = position + answer.itemCount - 1
  return `Showing ${formatNumber(position)} to ${formatNumber(last)} ${of}`
}

/** The page after this one: its cursor, and its row when this position is known. */
export function nextPlace(place: CursorPlace | null, answer: CursorAnswer): CursorPlace | null {
  if (answer.nextCursor === null) return null
  const position = cursorPosition(place, answer)
  return position === null
    ? { cursor: answer.nextCursor }
    : { cursor: answer.nextCursor, row: position + answer.itemCount }
}

/**
 * The page before this one: its cursor, and its row when this position is
 * known and the row would be 1 or more (one page size back).
 */
export function previousPlace(place: CursorPlace | null, answer: CursorAnswer): CursorPlace | null {
  if (answer.previousCursor === null) return null
  const position = cursorPosition(place, answer)
  const row = position === null ? undefined : position - answer.size
  return row === undefined || row < 1
    ? { cursor: answer.previousCursor }
    : { cursor: answer.previousCursor, row }
}

/**
 * The API refused the address's cursor (malformed, or written by another
 * version): a 400 with a field error on `cursor` (`KeysetCursor`). A screen
 * then starts again at its first page; it is not an error to show. A 400 on
 * any other field (a page sent with a cursor, a bad filter) is not this.
 */
export function isCursorRefusal(error: unknown): boolean {
  return (
    isApiError(error) &&
    error.status === 400 &&
    problemFieldErrors(error.problem).some((item) => item.field === 'cursor')
  )
}

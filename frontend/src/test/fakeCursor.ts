/*
 * Keyset cursors for the fake backends (main-application plan M1.14), in the
 * API's own text form (`KeysetCursor`): unpadded base64url of
 * {"v":1,"dir":"after"|"before","at":<instant>,"id":<uuid>}. A cursor is only
 * a position: the time and id of a boundary row, and which side to read.
 * Synthetic rows only.
 */

export type CursorDirection = 'after' | 'before'

export interface FakeCursor {
  dir: CursorDirection
  /** The boundary row's time, as the API writes it (ISO-8601, UTC). */
  at: string
  id: string
}

/**
 * The API's validation answer (`Problems.invalid`, backend `shared/Problems.java`): its title and
 * detail are fixed texts (`Problems.INVALID_TITLE`, `Problems.INVALID_DETAIL`), whatever the field.
 * `NoOffsetPagingRequestsTest` checks both against the backend's constants (code review of unit
 * M1-U7, round 1, finding 2).
 */
export const INVALID_TITLE = 'Invalid request'
export const INVALID_DETAIL = 'Check the highlighted fields.'

/** One field error of a validation answer. */
export interface FieldError {
  field: string
  message: string
}

/**
 * The API's 400 validation answer with these field errors (Problem Details: type, title, status,
 * detail and the `errors` list), the one envelope every keyset fake answers its refusals with: the
 * Vitest test backends and, through `e2e/support/offsetPage.ts`, the browser tests' fakes.
 */
export function invalidRequest(errors: readonly FieldError[]) {
  return {
    type: 'about:blank',
    title: INVALID_TITLE,
    status: 400,
    detail: INVALID_DETAIL,
    errors: [...errors],
  }
}

/** The API's refusal of a malformed cursor: a 400 with one field error on `cursor` (`KeysetCursor`). */
export const CURSOR_REFUSAL = invalidRequest([
  { field: 'cursor', message: 'is not a valid position in this list' },
])

/** The API's text for a page number (`KeysetCursor.OFFSET_PAGE_REFUSED`, M1.19). */
const OFFSET_PAGE_MESSAGE =
  'is no longer accepted; page through the list with cursor (nextCursor or previousCursor)'

/**
 * The API's field error for the removed page number (`KeysetCursor.OFFSET_PAGE`
 * and `OFFSET_PAGE_REFUSED`, M1.19): one fixed text on all four keyset lists.
 */
export const OFFSET_PAGE_REFUSED = { field: 'page', message: OFFSET_PAGE_MESSAGE } as const

/**
 * The API's refusal of a page number (main-application plan, Amendment 17):
 * its field error when `params` carry the parameter at all, with any value,
 * an empty one included; null otherwise. Every fake of the four keyset lists
 * (results, QC runs, notifications, audit events) asks this right after its
 * own 401 and 403 checks, as the API orders them, and before any interceptor,
 * custom or held answer; it answers 400 with the error.
 */
export function refusedOffsetPage(params: URLSearchParams): typeof OFFSET_PAGE_REFUSED | null {
  return params.has(OFFSET_PAGE_REFUSED.field) ? OFFSET_PAGE_REFUSED : null
}

/** The API's whole 400 answer to a page number: `invalidRequest` with its one field error. */
export const OFFSET_PAGE_PROBLEM = invalidRequest([OFFSET_PAGE_REFUSED])

function toBase64Url(text: string): string {
  const bytes = new TextEncoder().encode(text)
  let binary = ''
  for (const byte of bytes) binary += String.fromCharCode(byte)
  return btoa(binary).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '')
}

function fromBase64Url(text: string): string | null {
  if (!/^[A-Za-z0-9_-]+$/.test(text)) return null
  try {
    const binary = atob(text.replace(/-/g, '+').replace(/_/g, '/'))
    return new TextDecoder('utf-8', { fatal: true }).decode(
      Uint8Array.from(binary, (char) => char.charCodeAt(0)),
    )
  } catch {
    return null
  }
}

/** The cursor's text, as the API would write it. */
export function encodeFakeCursor(cursor: FakeCursor): string {
  return toBase64Url(
    JSON.stringify({ v: 1, dir: cursor.dir, at: new Date(cursor.at).toISOString(), id: cursor.id }),
  )
}

/** The cursor written as `text`, or null for anything the API would refuse. */
export function decodeFakeCursor(text: string): FakeCursor | null {
  const json = fromBase64Url(text)
  if (json === null) return null
  let document: unknown
  try {
    document = JSON.parse(json)
  } catch {
    return null
  }
  if (typeof document !== 'object' || document === null) return null
  const { v, dir, at, id } = document as Record<string, unknown>
  if (v !== 1 || (dir !== 'after' && dir !== 'before')) return null
  if (typeof at !== 'string' || Number.isNaN(Date.parse(at)) || typeof id !== 'string') return null
  return { dir, at, id }
}

/** A row's sort key: its time and its id (the tie-break), as the API orders lists. */
export interface Keyed {
  at: string
  id: string
}

/** Compare two keys in a list's order (oldest first when `ascending`). */
export function compareKeys(a: Keyed, b: Keyed, ascending: boolean): number {
  const byTime = Date.parse(a.at) - Date.parse(b.at)
  const order = byTime !== 0 ? byTime : a.id < b.id ? -1 : a.id > b.id ? 1 : 0
  return ascending ? order : -order
}

/** One page of a list, read as the API reads it. */
export interface FakeWindow<T> {
  items: T[]
  nextCursor: string | null
  previousCursor: string | null
}

/**
 * One page of `sorted` (already in the list's order): from `offset` without a
 * cursor, else the `size` rows after or before the cursor's row. A side with no
 * more rows has no cursor; an empty page has neither.
 */
export function readWindow<T>(
  sorted: readonly T[],
  keyOf: (row: T) => Keyed,
  ascending: boolean,
  size: number,
  position: { cursor: FakeCursor } | { offset: number },
): FakeWindow<T> {
  let start: number
  let end: number
  if ('offset' in position) {
    start = Math.min(position.offset, sorted.length)
    end = Math.min(start + size, sorted.length)
  } else {
    const boundary = { at: position.cursor.at, id: position.cursor.id }
    if (position.cursor.dir === 'after') {
      start = sorted.findIndex((row) => compareKeys(keyOf(row), boundary, ascending) > 0)
      if (start < 0) start = sorted.length
      end = Math.min(start + size, sorted.length)
    } else {
      let before = sorted.findIndex((row) => compareKeys(keyOf(row), boundary, ascending) >= 0)
      if (before < 0) before = sorted.length
      end = before
      start = Math.max(0, end - size)
    }
  }
  const items = sorted.slice(start, end)
  if (items.length === 0) return { items, nextCursor: null, previousCursor: null }
  const first = keyOf(items[0]!)
  const last = keyOf(items.at(-1)!)
  return {
    items,
    nextCursor: end < sorted.length ? encodeFakeCursor({ dir: 'after', ...last }) : null,
    previousCursor: start > 0 ? encodeFakeCursor({ dir: 'before', ...first }) : null,
  }
}

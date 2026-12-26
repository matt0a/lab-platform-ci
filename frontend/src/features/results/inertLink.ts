import type { MouseEvent } from 'react'

import { EXACT_ONLY } from '@/features/results/resultsSearch'

/*
 * The paging links of a cursor-paged list (main-application plan Amendment 12, Change 2; M1-U6
 * Codex round 3).
 *
 * A temporarily unavailable link: while a request is pending, the pager's steps and "Go to the
 * first page" of the answer kept on screen stay the SAME anchor (one that has focus keeps it) but
 * can do nothing at all. The router's own `disabled` renders it without an `href`, so neither a
 * click, Enter, a modified or middle click nor the browser's "Open link in new tab" has anywhere
 * to go, with `role="link"` and `aria-disabled="true"` (an anchor without an address has no link
 * role of its own); `tabIndex` 0 keeps it in the tab order. It never claims to be the current
 * page: its destination is given a hash the address never has, and the hash is compared. A step at
 * an end of the list is something else: a `span` that cannot take focus (Amendment 10, Change 4).
 *
 * An available paging link is current only when its whole address (path and search) is the
 * address shown, which a step never is.
 */

/** Never in an address of these screens: a pending link's destination is never the current page. */
const PENDING_HASH = 'pending-step'
const NEVER_CURRENT = { ...EXACT_ONLY, includeHash: true } as const

/** Props for a router `Link` that is a paging control, temporarily unavailable while `disabled`. */
export function pagingLinkProps(disabled: boolean) {
  return disabled
    ? { disabled: true, tabIndex: 0, hash: PENDING_HASH, activeOptions: NEVER_CURRENT }
    : { activeOptions: EXACT_ONLY }
}

/**
 * A click that navigates in this tab: the main button without a modifier. Ctrl, Cmd, Shift and
 * Alt clicks (new tab, new window, download) leave this page where it is, so they ask for no focus
 * (M1-U6 Codex round 3, as the audit log already checks).
 */
export const isSameTabClick = (event: MouseEvent) =>
  event.button === 0 &&
  !event.ctrlKey &&
  !event.metaKey &&
  !event.shiftKey &&
  !event.altKey &&
  !event.defaultPrevented

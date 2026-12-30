import { useEffect, useRef } from 'react'

/*
 * Focus after a page link on a cursor-paged list (main-application plan
 * Amendment 10, Change 5; M1-U6 Codex round 2, finding 3): once the answer the
 * link leads to is on screen, focus moves to it (the row count, "No more
 * records." or the empty state's heading). The request remembers its
 * destination, so a page step still loading when the user does something else
 * (a filter, the page size, Back or Forward) is dropped: the replacement answer
 * never takes focus from the control the user is on. The audit log keeps its
 * own request of the same kind (it also serves submits and Try again).
 */

interface FocusRequest {
  /** The request the link leads to. */
  key: string
  /** The request on screen when the link was pressed. */
  from: string
  /** The address has reached `key` (the navigation happened). */
  reached: boolean
}

/**
 * `currentKey` names the address's request; `settled` says its answer is the
 * one drawn; `target` finds the element to focus. Returns `focusAnswerFor`,
 * called from a link's click with the request it leads to.
 */
export function useAnswerFocus(
  currentKey: string,
  settled: boolean,
  target: () => HTMLElement | null,
): (key: string) => void {
  const request = useRef<FocusRequest | null>(null)
  // After every render: the answer may be drawn a render after it settles.
  useEffect(() => {
    const pending = request.current
    if (!pending) return
    if (pending.key !== currentKey) {
      // Still on the address it was asked from (the navigation is on its way), or superseded.
      if (pending.reached || currentKey !== pending.from) request.current = null
      return
    }
    pending.reached = true
    if (!settled) return
    const element = target()
    if (!element) return
    request.current = null
    element.focus()
  })
  return (key: string) => {
    request.current = { key, from: currentKey, reached: false }
  }
}

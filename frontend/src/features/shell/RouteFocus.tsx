import { useEffect, useRef } from 'react'
import { useRouterState } from '@tanstack/react-router'

/**
 * After every page change (a new pathname, including after sign-in and
 * sign-out), move focus to the page's main landmark so keyboard and
 * screen-reader users start at the new content, as on a full page load.
 * The first page load keeps the browser's default focus, and a page that has
 * already focused its own first field (entry forms) keeps that focus.
 */
export function RouteFocus() {
  const pathname = useRouterState({ select: (state) => state.resolvedLocation?.pathname })
  const previous = useRef(pathname)

  useEffect(() => {
    if (pathname === undefined || pathname === previous.current) return
    const first = previous.current === undefined
    previous.current = pathname
    if (first) return
    const main = document.getElementById('main-content')
    // A page that has already put focus on its first field keeps it (entry forms).
    const active = document.activeElement
    if (main && active && active !== main && main.contains(active)) return
    main?.focus({ preventScroll: true })
  }, [pathname])

  return null
}

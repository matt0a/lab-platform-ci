import { useQueryClient } from '@tanstack/react-query'
import { useLayoutEffect, useState, type ReactNode } from 'react'

import { mainContentReady, PageReadyContext } from './pageReady'

const MAIN_ID = 'main-content'

/**
 * Sets or removes `data-ready="true"` on `#main-content` (rules in `pageReady.ts`); renders nothing.
 * "Nothing fetching" is read live from the query client whenever the cache or the main content
 * changes, never from the last render, so the marker cannot appear in the moment before a child's
 * query starts (S2.11 review).
 */
function MainReadyMarker({ pageReady }: { pageReady: boolean }) {
  const queryClient = useQueryClient()
  useLayoutEffect(() => {
    const main = document.getElementById(MAIN_ID)
    if (!main) return
    const update = () => {
      if (pageReady && queryClient.isFetching() === 0 && mainContentReady(main)) {
        if (main.dataset.ready !== 'true') main.dataset.ready = 'true'
      } else if (main.dataset.ready !== undefined) {
        delete main.dataset.ready
      }
    }
    update()
    if (!pageReady) return
    // Charts draw, panels finish and queries settle after the page's own data arrived.
    const observer = new MutationObserver(update)
    observer.observe(main, {
      subtree: true,
      childList: true,
      attributes: true,
      attributeFilter: ['data-ready', 'data-slot', 'aria-busy', 'role'],
    })
    const unsubscribe = queryClient.getQueryCache().subscribe(update)
    return () => {
      observer.disconnect()
      unsubscribe()
      delete main.dataset.ready
    }
  }, [pageReady, queryClient])
  return null
}

/** Wraps the signed-in pages, inside the shell's `#main-content`, so they can report readiness. */
export function PageReadyProvider({ children }: { children: ReactNode }) {
  const [pageReady, setPageReady] = useState(false)
  return (
    <PageReadyContext value={setPageReady}>
      {children}
      <MainReadyMarker pageReady={pageReady} />
    </PageReadyContext>
  )
}

import {
  createContext,
  useContext,
  useLayoutEffect,
  type Dispatch,
  type SetStateAction,
} from 'react'

/*
 * The page-ready marker (plan S2.11): `data-ready="true"` on the main content
 * (`#main-content`) once the page shows real data, so the browser timing can
 * measure navigation start to a usable page. `PageReadyProvider` sets it only
 * when all of these hold:
 *
 * - the page says its data is on screen (`usePageReady(true)`): never while it
 *   loads, on an error, while statistics or QC results are being prepared, or
 *   while older figures are shown for a new range;
 * - no query is fetching (all queries settled);
 * - in the main content every chart area is drawn (`data-ready="true"` from the
 *   chart wrapper), no chart failed (`data-slot="chart-failed"`: could not be
 *   loaded or drawn), and nothing is busy (`aria-busy`) or an error (`role="alert"`).
 *
 * Pages that never call `usePageReady` never get the marker. It is removed as
 * soon as any condition stops holding (another page, a new range, a refetch).
 */

export const PageReadyContext = createContext<Dispatch<SetStateAction<boolean>> | null>(null)

/** True when the main content's own parts are finished: charts drawn, none failed, nothing busy, no error shown. */
export function mainContentReady(main: Element): boolean {
  for (const area of main.querySelectorAll('[data-slot="chart-area"]')) {
    if (area.getAttribute('data-ready') !== 'true') return false
  }
  return (
    main.querySelector('[data-slot="chart-failed"]') === null &&
    main.querySelector('[aria-busy="true"]') === null &&
    main.querySelector('[role="alert"]') === null
  )
}

/** Tell the shell whether this page's data is on screen (see the rules above). */
export function usePageReady(ready: boolean) {
  const setReady = useContext(PageReadyContext)
  // Layout effects, so a page left behind never leaves a stale marker under the next one.
  useLayoutEffect(() => {
    if (!setReady) return
    setReady(ready)
    return () => setReady(false)
  }, [setReady, ready])
}

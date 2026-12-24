import { useEffect, useRef, type MouseEvent } from 'react'
import { useQueryClient, type Query, type QueryClient } from '@tanstack/react-query'
import { Link, useRouter } from '@tanstack/react-router'

import type { ShellLinkProps } from '@/components/layout/AppShell'

import { isCurrentPage, isEntryFormPage } from './currentPage'

interface ShellRouterLinkProps extends ShellLinkProps {
  /**
   * What is on screen now (address and navigation, `SignedInLayout`), read at the click and
   * again when the refresh ends (M1.4, review round 1). Without it a refresh says nothing.
   */
  currentScreen?: () => string
  /** A refresh of this screen has really come back: every answer new and successful (M1.4). */
  onRefreshed?: (screen: string) => void
}

/**
 * The query has an answer from a fetch that ended at or after `since`: a success, nothing
 * fetching, paused or waiting to be fetched again. A request paused offline leaves the old
 * `dataUpdatedAt` and `fetchStatus: 'paused'`; a cancelled fetch that puts the old data back
 * restores the old `dataUpdatedAt` and `isInvalidated: true`; a failure is `status: 'error'`.
 */
function answeredSince(query: Query, since: number): boolean {
  const { status, fetchStatus, isInvalidated, dataUpdatedAt } = query.state
  return status === 'success' && fetchStatus === 'idle' && !isInvalidated && dataUpdatedAt >= since
}

/**
 * The queries the screen is using now: active (an enabled observer), and neither disabled nor
 * static. The same filter as the library's own refetch, so a disabled query never counts.
 */
function onScreen(queryClient: QueryClient): Query[] {
  return queryClient
    .getQueryCache()
    .findAll({ type: 'active' })
    .filter((query) => !query.isDisabled() && !query.isStatic())
}

/**
 * How long the screen must stay quiet (no query event, nothing loading) before deciding. A
 * heuristic, enough for a page to render the answers and run its effects in normal use. Its
 * limit: a page that enables a new request more than this long after its last query event (a
 * very slow render) is decided before that request exists, so the message can come a moment
 * before that request's answer.
 */
const SETTLE_QUIET_MS = 100
/** The longest a refresh is watched, counted from the click; after it, nothing is said. */
const SETTLE_LIMIT_MS = 30_000

interface SettleWatch {
  queryClient: QueryClient
  /** The queries the refresh asked for again (on screen at the click). */
  refreshed: readonly Query[]
  clickedAt: number
  /** The screen is still the one clicked on (`currentScreen`). */
  sameScreen: () => boolean
  /** Everything on screen settled with new, successful answers: say it. */
  settled: () => void
}

/**
 * After the refresh's own requests have come back (M1.4, review round 2): wait until the screen
 * has settled, then decide once. A refresh can enable or mount further queries (the results page
 * asks for its rows only once the test list has loaded), so the decision looks at what the screen
 * uses at that moment, not only at what was refreshed.
 *
 * Every query cache event (a query added, updated, observed, enabled or disabled; the cache calls
 * its listeners synchronously) restarts a quiet period of `SETTLE_QUIET_MS`, which in normal use
 * gives the page time to render the answers and run its effects, where a page enables a new
 * query (see the limit stated at the constant). At the end of a quiet period:
 * - another screen: stop, say nothing;
 * - anything on screen paused (offline): stop, say nothing;
 * - anything on screen loading or about to load: keep waiting (its end is a cache event);
 * - otherwise stop, and say it only if every query refreshed and every query on screen at that
 *   moment has a new, successful answer (`answeredSince`): a failure, or anything answered before
 *   the click, says nothing. A query the page enables only after this moment is not seen.
 * It always ends: by that decision, by `SETTLE_LIMIT_MS` after the click (a poll that keeps
 * fetching, or a query that never starts, cannot hold it for ever), or by the returned `stop`
 * (a new refresh from the link, or the link leaving the page). Ending removes the cache listener
 * and both timers, so a later poll can never say it again.
 */
function watchUntilSettled(watch: SettleWatch): () => void {
  let ended = false
  let quiet: ReturnType<typeof setTimeout> | undefined
  const listeners: { unsubscribe?: () => void } = {}
  const limit = setTimeout(
    () => stop(),
    Math.max(0, SETTLE_LIMIT_MS - (Date.now() - watch.clickedAt)),
  )
  function stop() {
    if (ended) return
    ended = true
    clearTimeout(quiet)
    clearTimeout(limit)
    listeners.unsubscribe?.()
  }
  function decide() {
    if (ended) return
    if (!watch.sameScreen()) return stop()
    const shown = onScreen(watch.queryClient)
    if (shown.some((query) => query.state.fetchStatus === 'paused')) return stop()
    if (
      shown.some((query) => query.state.fetchStatus !== 'idle' || query.state.status === 'pending')
    )
      return
    const answered = [...watch.refreshed, ...shown].every((query) =>
      answeredSince(query, watch.clickedAt),
    )
    stop()
    if (answered) watch.settled()
  }
  function restartQuiet() {
    if (ended) return
    clearTimeout(quiet)
    quiet = setTimeout(decide, SETTLE_QUIET_MS)
  }
  listeners.unsubscribe = watch.queryClient.getQueryCache().subscribe(restartQuiet)
  restartQuiet()
  return stop
}

/**
 * AppShell links rendered as router Links (client-side navigation, preloading).
 * The shell decides which item is current; the router's own active marking is
 * limited to an exact match, which the shell's `current` already covers.
 *
 * A link to the page already shown (S3.6, found in S3.7) does not navigate:
 * the page stays as it is (its URL with range, facility or tab, its scroll
 * position, focus and any typed values) and its active queries are asked for
 * again, so a figure saved meanwhile by someone else appears. The rows on
 * screen stay until the new answers arrive; the pages' own "updating" signs
 * apply. Entry forms are left alone (see `isEntryFormPage`). Mutations are
 * never run again, and polling keeps its own interval. A click with a
 * modifier key or another button keeps the browser's behaviour (new tab).
 * Enter on the focused link is a click, so it does the same.
 *
 * M1.4 (C17), with review rounds 1 to 3: one refresh at a time from a link;
 * clicks while its requests are on their way do nothing. An accepted click
 * asks again even for a query whose request is already on its way: the
 * library cancels one with data and sends a new one, and the link does the
 * same for a first load (no data yet), so the answers are read after the
 * click. "Page refreshed" is said (`onRefreshed`) only when the screen is
 * still the one clicked on (same address, no navigation since) and, once the
 * screen has settled (`watchUntilSettled`), every query refreshed and every
 * query the screen uses at that moment has a new, successful answer
 * (`answeredSince`): not offline, not after a cancelled refresh, not after a
 * failure (the page's own notice speaks then), and not while a request the
 * refresh led to is still loading, as far as the quiet period can see (a page
 * that starts one later than `SETTLE_QUIET_MS` after its last query event can
 * be announced a moment early). Focus stays where it is.
 */
export function ShellRouterLink({
  href,
  className,
  children,
  currentScreen,
  onRefreshed,
  ...rest
}: ShellRouterLinkProps) {
  const router = useRouter()
  const queryClient = useQueryClient()
  /** A refresh started from this link is still on its way. */
  const refreshing = useRef(false)
  /** Stops the wait for the screen to settle after this link's last refresh (if it still runs). */
  const stopWaiting = useRef<(() => void) | null>(null)
  /** The link is on the page; a refresh that ends after it has left starts no wait. */
  const mounted = useRef(false)
  useEffect(() => {
    mounted.current = true
    return () => {
      mounted.current = false
      stopWaiting.current?.()
      stopWaiting.current = null
    }
  }, [])

  const refreshIfCurrent = (event: MouseEvent<HTMLAnchorElement>) => {
    if (event.button !== 0 || event.metaKey || event.altKey || event.ctrlKey || event.shiftKey) {
      return
    }
    // Read at the click, not at the last render: the page the user is on now.
    const pathname = router.state.location.pathname
    if (!isCurrentPage(href, pathname)) return
    // The router's Link skips a click whose default is prevented: no navigation.
    event.preventDefault()
    if (isEntryFormPage(pathname)) return
    // One refresh at a time: a click while one is on its way adds nothing (M1.4).
    if (refreshing.current) return
    refreshing.current = true
    // A new refresh replaces the wait of the one before: only the latest can be said.
    stopWaiting.current?.()
    stopWaiting.current = null
    const screen = currentScreen?.()
    const clickedAt = Date.now()
    // The queries the invalidation below asks for again (the library's own refetch filter).
    const refreshed = onScreen(queryClient)
    // A first load still on its way (no data yet) would be joined, not restarted, by that
    // refetch, even with the library's default `cancelRefetch`: its answer could predate the
    // click (M1.4, review round 3). Cancel it silently first, as the library itself does for a
    // query with data: the state stays as it is (no error, nothing reverted, still loading), the
    // refetch below sends a new request, and whoever waited on the old one gets the new answer.
    for (const query of refreshed) {
      if (query.state.data === undefined && query.state.fetchStatus === 'fetching') {
        void query.cancel({ silent: true })
      }
    }
    queryClient
      .invalidateQueries({ type: 'active' }, { throwOnError: true })
      .then(
        () => {
          if (screen === undefined || !mounted.current) return
          // Then wait for what the screen needs now, including what the refresh enabled.
          stopWaiting.current = watchUntilSettled({
            queryClient,
            refreshed,
            clickedAt,
            sameScreen: () => currentScreen?.() === screen,
            settled: () => onRefreshed?.(screen),
          })
        },
        () => undefined,
      )
      .finally(() => {
        // The guard covers the refresh's requests; the wait after them never blocks a click.
        refreshing.current = false
      })
  }

  return (
    <Link
      to={href}
      className={className}
      aria-current={rest['aria-current']}
      aria-label={rest['aria-label']}
      activeOptions={{ exact: true, includeSearch: false }}
      onClick={refreshIfCurrent}
    >
      {children}
    </Link>
  )
}

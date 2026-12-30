import { useEffect, useSyncExternalStore } from 'react'
import { hashKey, useQueryClient, type QueryKey } from '@tanstack/react-query'

import { isQcPreparing, qcFreshness } from '@/lib/qcFreshness'

/** A query the page draws from, with its key. */
export interface WatchedQuery {
  key: QueryKey
  query: {
    data: unknown
    error: unknown
    isSuccess: boolean
    isPlaceholderData?: boolean
    fetchStatus: string
  }
}

/**
 * The QC freshness rule on a page (Codex S2.9a review, rounds 1-2): after a
 * QC 503 in the department, nothing answered before it may be shown again
 * until it has been read again (`lib/qcFreshness`, which keeps the rule with
 * the query cache, so it holds across navigation and remounts).
 *
 * Returns `isFresh(data)`, for the page to draw only from fresh data
 * (placeholders included), and the watched query answering 503, if any.
 * Once no watched query answers 503, every watched query whose answer is
 * from before the department's latest 503 is asked again, in whatever order
 * the answers come back; a failure of such a re-read is the page's to show
 * (as an error with a retry), never a reason to fall back on the old answer.
 */
export function useFreshAfterPreparing(department: string, watched: readonly WatchedQuery[]) {
  const queryClient = useQueryClient()
  const tracker = qcFreshness(queryClient)
  // Re-render when a 503 anywhere in the cache moves a department's generation on.
  useSyncExternalStore(tracker.subscribe, tracker.version)

  const isFresh = (data: unknown): boolean => tracker.isFresh(department, data)
  const preparing = watched.find(({ query }) => query.error && isQcPreparing(query.error))

  const stale = preparing
    ? ''
    : watched
        .filter(
          ({ query }) =>
            query.isSuccess &&
            !query.isPlaceholderData &&
            query.fetchStatus !== 'fetching' &&
            !isFresh(query.data),
        )
        .map(({ key }) => hashKey(key))
        .join('\n')

  useEffect(() => {
    if (!stale) return
    for (const hash of stale.split('\n')) {
      // A query key hash is the key as JSON (object keys sorted): the same key again.
      void queryClient.refetchQueries({ queryKey: JSON.parse(hash) as QueryKey, exact: true })
    }
  }, [stale, queryClient])

  return { isFresh, preparing }
}

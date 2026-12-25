import type { QueryClient, QueryKey } from '@tanstack/react-query'

import { isApiError } from '@/api/problem'

/*
 * QC freshness, kept with the query cache (Codex S2.9a review, rounds 1-2).
 *
 * While QC results are being prepared, every QC read answers 503. The
 * backfill that is running may change verdicts, so after a 503 in a
 * department no QC answer of that department given before it may be shown
 * again, on any QC page, until it has been read again: not after leaving the
 * page and coming back, not from the cache within its freshness window, not
 * as the placeholder of a list being refiltered.
 *
 * The tracker counts each department's 503s (its "preparing generation")
 * and stamps the data of every successful QC answer with the generation it
 * arrived in. Data is fresh only while its stamp is the department's current
 * generation. It lives as long as the QueryClient (one per session), so it
 * holds across remounts and navigation; sign-out clears the cache with it.
 */

/** QC query keys: ['departments', <code>, 'qc', ...] (api/qc.ts qcKeys). */
function qcDepartment(key: QueryKey): string | null {
  return key[0] === 'departments' && typeof key[1] === 'string' && key[2] === 'qc' ? key[1] : null
}

/** A 503 from a QC read: "QC results are being prepared". */
export function isQcPreparing(error: unknown): boolean {
  return isApiError(error) && error.status === 503
}

export interface QcFreshness {
  /** The data came in a successful QC answer of `department` after its latest 503. */
  isFresh(department: string, data: unknown): boolean
  /** For useSyncExternalStore: notified when a department's generation moves on. */
  subscribe(listener: () => void): () => void
  /** Changes whenever any department's generation moves on. */
  version(): number
}

const trackers = new WeakMap<QueryClient, QcFreshness>()

/** The QueryClient's tracker, created (and attached to its cache) on first use. */
export function qcFreshness(client: QueryClient): QcFreshness {
  let tracker = trackers.get(client)
  if (!tracker) {
    tracker = createTracker(client)
    trackers.set(client, tracker)
  }
  return tracker
}

function createTracker(client: QueryClient): QcFreshness {
  const generations = new Map<string, number>()
  /** Data object → the generation of the answer it came in. */
  const stamps = new WeakMap<object, number>()
  /**
   * Query → the generation when its current request was sent. An answer to a
   * request sent before a 503 counts as from before it, even if it arrives after.
   */
  const sentAt = new WeakMap<object, number>()
  const listeners = new Set<() => void>()
  let version = 0
  const generation = (department: string) => generations.get(department) ?? 0

  client.getQueryCache().subscribe((event) => {
    if (event.type !== 'updated') return
    const department = qcDepartment(event.query.queryKey)
    if (!department) return
    const { action, query } = event
    if (action.type === 'fetch') {
      sentAt.set(query, generation(department))
    } else if (action.type === 'error' && isQcPreparing(action.error)) {
      generations.set(department, generation(department) + 1)
      version++
      for (const listener of listeners) listener()
    } else if (action.type === 'success') {
      // Data put in by the app itself (setQueryData) is current; an answer is as old as its request.
      const stamp = action.manual
        ? generation(department)
        : (sentAt.get(query) ?? generation(department))
      // The data as stored (structural sharing may keep an equal earlier object: restamp it).
      const data: unknown = query.state.data
      if (data !== null && typeof data === 'object') stamps.set(data, stamp)
    }
  })

  return {
    isFresh: (department, data) =>
      data !== null && typeof data === 'object' && stamps.get(data) === generation(department),
    subscribe: (listener) => {
      listeners.add(listener)
      return () => {
        listeners.delete(listener)
      }
    },
    version: () => version,
  }
}

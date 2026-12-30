import { useEffect, useState } from 'react'
import {
  hashKey,
  keepPreviousData,
  queryOptions,
  useMutation,
  useQueryClient,
  type QueryClient,
  type QueryKey,
} from '@tanstack/react-query'

import { api } from './client'
import { isApiError, toApiError } from './problem'
import type { components } from './schema'
import { sessionStore } from './session'

export type Notification = components['schemas']['Notification']
export type NotificationPage = components['schemas']['NotificationPage']
export type NotificationSubject = components['schemas']['NotificationSubject']
export type NotificationSummary = components['schemas']['NotificationSummary']

/**
 * One page of the list as the page holds it: the API's answer, stamped with
 * when its request was sent (epoch ms) and which list it is. A refresh
 * counts as confirmed only with an answer to a request sent after it began
 * (S3.4 code review, round 3); rows kept on screen while another tab loads
 * are labelled by the tab they came from (S3.6 review).
 */
export interface ListedPage extends NotificationPage {
  requestedAt: number
  state: NotificationState
}

/** Which notifications a list shows: the open ones, or every one. */
export type NotificationState = 'open' | 'all'

/**
 * The header's open count and the alerts list ask again this often (plan
 * S3.4: polling, no live indicator). Also after acknowledging.
 */
export const NOTIFICATIONS_POLL_MS = 60_000

/*
 * Notifications belong to the signed-in user, not to one department: their
 * keys sit apart from the per-department keys. The whole cache is cleared
 * when a session ends, so nothing of one user is shown to the next.
 */
export const notificationKeys = {
  all: () => ['notifications'] as const,
  summary: () => [...notificationKeys.all(), 'summary'] as const,
  lists: () => [...notificationKeys.all(), 'list'] as const,
  /**
   * A tab's page by its cursor (M1.16); never the display-only row. The first page keeps the
   * key it had under page numbers (0), so references to it elsewhere stay valid.
   */
  list: (state: NotificationState, cursor: string | undefined) =>
    [...notificationKeys.lists(), state, cursor ?? 0] as const,
}

/** Thrown instead of asking the API once the session has ended. */
class NoSessionError extends Error {
  constructor() {
    super('The session has ended.')
    this.name = 'NoSessionError'
  }
}

/**
 * Never ask for a user's data without their session (S3.4 review: no
 * unauthenticated polls or retries). Every query the alerts screens own
 * calls this first.
 */
export function requireSession() {
  if (!sessionStore.hasSession()) throw new NoSessionError()
}

/**
 * Whether the notification queries may run: true until the session ends.
 * The moment it ends (sign-out, a 401, expiry) they stop and any request in
 * flight is cancelled, without waiting for a navigation that is still
 * running to finish (SessionWatcher clears the caches only after it).
 */
export function useNotificationsEnabled(): boolean {
  const queryClient = useQueryClient()
  const [enabled, setEnabled] = useState(() => sessionStore.hasSession())
  useEffect(
    () =>
      sessionStore.onEnd(() => {
        setEnabled(false)
        void queryClient.cancelQueries({ queryKey: notificationKeys.all() })
      }),
    [queryClient],
  )
  return enabled
}

/** `GET /notifications/summary`: how many of the user's notifications are open. */
export function notificationSummaryQueryOptions() {
  return queryOptions({
    queryKey: notificationKeys.summary(),
    queryFn: async ({ signal }): Promise<NotificationSummary> => {
      requireSession()
      const { data, error, response } = await api.GET('/api/v1/notifications/summary', {
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    refetchInterval: NOTIFICATIONS_POLL_MS,
  })
}

/**
 * `GET /notifications?state=&cursor=` (50 per page, newest first; no cursor:
 * the first page; M1.16 pages by cursor, and the API refuses a page number
 * since M1.19). Another tab or page keeps the old rows on
 * screen (marked as updating) until the new ones arrive.
 */
export function notificationsQueryOptions(state: NotificationState, cursor: string | undefined) {
  return queryOptions({
    queryKey: notificationKeys.list(state, cursor),
    queryFn: async ({ signal }): Promise<ListedPage> => {
      requireSession()
      const requestedAt = Date.now()
      const { data, error, response } = await api.GET('/api/v1/notifications', {
        params: { query: cursor ? { state, cursor } : { state } },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return { ...data, requestedAt, state }
    },
    refetchInterval: NOTIFICATIONS_POLL_MS,
    placeholderData: keepPreviousData,
  })
}

/** `POST /notifications/{id}/acknowledge`. Idempotent on the server. Throws ApiError/NetworkError. */
export async function acknowledgeNotification(id: string): Promise<Notification> {
  requireSession()
  const { data, error, response } = await api.POST('/api/v1/notifications/{id}/acknowledge', {
    params: { path: { id } },
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

/** Change one notification in every cached list (or drop it, for `null`). */
function updateCachedLists(
  queryClient: QueryClient,
  id: string,
  next: (notification: Notification) => Notification | null,
) {
  queryClient.setQueriesData<ListedPage>({ queryKey: notificationKeys.lists() }, (page) =>
    page
      ? {
          ...page,
          items: page.items.flatMap((item) => {
            if (item.id !== id) return [item]
            const changed = next(item)
            return changed ? [changed] : []
          }),
        }
      : page,
  )
}

/** Resolves once the query under `key` is no longer fetching (at once if it is not, or not cached). */
function settled(queryClient: QueryClient, key: QueryKey): Promise<void> {
  return new Promise((resolve) => {
    let unsubscribe = () => {}
    const check = () => {
      if (queryClient.getQueryState(key)?.fetchStatus !== 'fetching') {
        unsubscribe()
        resolve()
        return true
      }
      return false
    }
    if (check()) return
    unsubscribe = queryClient.getQueryCache().subscribe(() => void check())
  })
}

/**
 * Mark every notification query stale and ask again, now, for the ones on
 * screen (the open tab's list and the header's count). Every request is left
 * to finish on its own: one failing early (the count) never cuts the wait
 * for the others short. Then waits for the list on screen at that moment
 * (`displayed`) to settle as well, as it may be another tab's by then.
 *
 * True only when that list, still the one on screen once it has settled,
 * holds an answer to a request sent after the refresh began: a failure, a
 * cancelled request (which puts the older answer back), a list still on its
 * way, another list on screen by then, or none on screen is not a refresh.
 */
export async function refreshNotifications(
  queryClient: QueryClient,
  displayed: () => QueryKey | undefined,
): Promise<boolean> {
  const since = Date.now()
  await queryClient.invalidateQueries({ queryKey: notificationKeys.all(), refetchType: 'none' })
  // Without throwOnError, refetchQueries waits for every request to settle and never rejects.
  await queryClient.refetchQueries({ queryKey: notificationKeys.all(), type: 'active' })
  const key = displayed()
  if (!key) return false
  await settled(queryClient, key)
  // The user may have moved to another tab or page while this list settled; its answer then says
  // nothing about the list on screen, which may still be loading (S3.4 code review, round 4).
  const now = displayed()
  if (!now || hashKey(now) !== hashKey(key)) return false
  const state = queryClient.getQueryState<ListedPage>(key)
  return (
    state?.status === 'success' &&
    state.fetchStatus === 'idle' &&
    (state.data?.requestedAt ?? Number.NEGATIVE_INFINITY) >= since
  )
}

/** A confirmed acknowledgement, and whether the lists on screen were then read again. */
export interface Acknowledged {
  notification: Notification
  refreshed: boolean
}

/** An acknowledgement that failed (`cause`), and whether the lists on screen were then read again. */
export class AcknowledgeFailed extends Error {
  readonly cause: unknown
  readonly refreshed: boolean
  constructor(cause: unknown, refreshed: boolean) {
    super('The notification could not be acknowledged.')
    this.name = 'AcknowledgeFailed'
    this.cause = cause
    this.refreshed = refreshed
  }
}

/**
 * Acknowledge one notification. The server's answer is written into the
 * cached lists at once, so a confirmed acknowledgement shows (Acknowledged,
 * no button) even if the refresh that follows fails; a 404 (not, or no
 * longer, the user's) drops it from them. Then the lists and the header's
 * count on screen are asked for again, and the outcome says whether the list
 * on screen by then (`displayed`, whichever tab) got a new answer (S3.4
 * review: "The list has been updated" only after a real refresh).
 */
export function useAcknowledgeNotification(displayed: () => QueryKey | undefined) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: async (notification: Notification): Promise<Acknowledged> => {
      let updated: Notification
      try {
        updated = await acknowledgeNotification(notification.id)
      } catch (error) {
        if (isApiError(error) && error.status === 404) {
          updateCachedLists(queryClient, notification.id, () => null)
        }
        throw new AcknowledgeFailed(error, await refreshNotifications(queryClient, displayed))
      }
      updateCachedLists(queryClient, updated.id, () => updated)
      return {
        notification: updated,
        refreshed: await refreshNotifications(queryClient, displayed),
      }
    },
  })
}

import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { useQueries, useQueryClient } from '@tanstack/react-query'

import { dashboardKeys } from '@/api/dashboard'
import { isApiError } from '@/api/problem'
import {
  projectionKeys,
  projectionStatusQueryOptions,
  type ProjectionStatus,
} from '@/api/projections'

import {
  PROJECTION_POLL_MS,
  PROJECTION_SLOW_POLL_MS,
  PROJECTION_WAIT_MS,
  SaveRefreshContext,
  type SaveRefresh,
} from './saveRefresh'

interface TrackedSave {
  eventId: string
  /** When the save was followed (epoch ms). */
  savedAt: number
}

interface SaveRefreshProviderProps {
  department: string
  children: ReactNode
}

/** A save the API no longer knows (404) or will not tell this user about (403): stop asking. */
const isGone = (error: unknown) =>
  isApiError(error) && (error.status === 404 || error.status === 403)

/** Nothing more to learn about a save: its figures are in, or the API does not know it. */
const isSettled = (state: { data?: ProjectionStatus; error: unknown } | undefined) =>
  state != null && (state.data?.status === 'DONE' || isGone(state.error))

/**
 * Follows the user's own saves in one department while they stay on its
 * pages (plan S2.4b, S2.8b): each save's `/projections/{eventId}` is asked
 * every 2 s; when DONE, the department's dashboard queries are fetched
 * again. A save still PENDING after 30 s gets the dashboard fetched again
 * anyway, "Figures updating" on the dashboard, and a check every 30 s until
 * it is DONE. Server state stays in TanStack Query; this only remembers
 * which saves to ask about and which passed their 30 s.
 *
 * A save is followed until it is settled (DONE, or unknown to the API) or
 * the user leaves the department: there is no limit on pending saves, and
 * a new save never pushes out one still pending (Codex S2.8b round 1).
 * Settled saves are dropped when the next save is followed.
 */
export function SaveRefreshProvider({ department, children }: SaveRefreshProviderProps) {
  const queryClient = useQueryClient()
  const [saves, setSaves] = useState<TrackedSave[]>([])
  // Saves that passed their 30 s (whether or not they are in the figures by now).
  const [late, setLate] = useState<ReadonlySet<string>>(() => new Set())

  const track = useCallback(
    (eventId: string) => {
      const savedAt = Date.now()
      setSaves((list) => {
        if (list.some((save) => save.eventId === eventId)) return list
        // Saves already settled have nothing more to say; every pending one stays.
        const open = list.filter(
          (save) =>
            !isSettled(
              queryClient.getQueryState<ProjectionStatus>(
                projectionKeys.status(department, save.eventId),
              ),
            ),
        )
        return [...open, { eventId, savedAt }]
      })
    },
    [queryClient, department],
  )

  const statuses = useQueries({
    queries: saves.map((save) => ({
      ...projectionStatusQueryOptions(department, save.eventId),
      // Never served from the cache: each check asks the server.
      staleTime: 0,
      refetchInterval: (query: { state: { data?: ProjectionStatus; error: unknown } }) =>
        isSettled(query.state)
          ? false
          : Date.now() - save.savedAt < PROJECTION_WAIT_MS
            ? PROJECTION_POLL_MS
            : PROJECTION_SLOW_POLL_MS,
    })),
  })
  const settled = saves.map((_, index) => {
    const status = statuses[index]
    return status ? isSettled({ data: status.data, error: status.error }) : false
  })
  // Saves whose settling has already fetched the figures again (each does so once).
  const refreshed = useRef(new Set<string>())

  const refreshFigures = useCallback(
    () => void queryClient.invalidateQueries({ queryKey: dashboardKeys.all(department) }),
    [queryClient, department],
  )

  // Each save that settles fetches the figures again, once (a stable key of the settled ones).
  const settledIds = saves
    .filter((_, index) => settled[index])
    .map((save) => save.eventId)
    .join(' ')
  useEffect(() => {
    const fresh = settledIds.split(' ').filter((id) => id && !refreshed.current.has(id))
    if (fresh.length === 0) return
    fresh.forEach((id) => refreshed.current.add(id))
    refreshFigures()
  }, [settledIds, refreshFigures])

  // The 30 s mark of each save still pending: fetch the figures again and say they are updating.
  const waitingIds = saves
    .filter((save, index) => !settled[index] && !late.has(save.eventId))
    .map((save) => `${save.eventId}@${save.savedAt}`)
    .join(' ')
  useEffect(() => {
    if (!waitingIds) return
    const timers = waitingIds.split(' ').map((entry) => {
      const [eventId, savedAt] = entry.split('@') as [string, string]
      return setTimeout(
        () => {
          setLate((before) => new Set([...before, eventId]))
          refreshFigures()
        },
        Math.max(0, Number(savedAt) + PROJECTION_WAIT_MS - Date.now()),
      )
    })
    return () => timers.forEach(clearTimeout)
  }, [waitingIds, refreshFigures])

  const lateSaves = saves.filter((save, index) => !settled[index] && late.has(save.eventId))
  const updatingSince =
    lateSaves.length === 0 ? null : Math.min(...lateSaves.map((save) => save.savedAt))

  const value = useMemo<SaveRefresh>(() => ({ track, updatingSince }), [track, updatingSince])
  return <SaveRefreshContext.Provider value={value}>{children}</SaveRefreshContext.Provider>
}

import { useEffect } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { useRouter } from '@tanstack/react-router'

import { sessionStore } from '@/api/session'

/**
 * Reacts when the session ends (sign-out, a 401 from the API, or the expiry
 * timer): it re-runs the current route guards, which send the user to
 * `/login` (with "Your session has ended. Sign in again." unless they signed
 * out), and then clears the query and mutation caches so nothing from this
 * user (data, submitted values, the token) is left in memory. If a navigation is already running, it waits for it first.
 */
export function SessionWatcher() {
  const router = useRouter()
  const queryClient = useQueryClient()

  useEffect(() => {
    const leave = () => {
      void router.invalidate().finally(() => {
        // Only after the guarded pages are gone, so nothing refetches with no token.
        // Both caches: queries hold the user's data, mutations their submitted values.
        if (!sessionStore.hasSession()) queryClient.clear()
      })
    }
    return sessionStore.onEnd(() => {
      if (router.state.isLoading) {
        const unsubscribe = router.subscribe('onResolved', () => {
          unsubscribe()
          leave()
        })
      } else {
        leave()
      }
    })
  }, [router, queryClient])

  return null
}

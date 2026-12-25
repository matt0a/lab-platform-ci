import type { QueryClient } from '@tanstack/react-query'
import { redirect, type ParsedLocation } from '@tanstack/react-router'

import { meQueryOptions, type Me } from '@/api/auth'
import { isApiError } from '@/api/problem'
import { sessionStore } from '@/api/session'

import { loginSearchFor } from './loginSearch'

interface GuardArgs {
  context: { queryClient: QueryClient }
  location: Pick<ParsedLocation, 'href'>
}

/**
 * Auth guard for every signed-in page (`beforeLoad` of the `_authenticated`
 * layout). No live session → `/login` with a safe return path. Otherwise it
 * loads `/me` (cached, revalidated when stale) and hands it to child routes;
 * a 401 there means the token is no longer accepted, so the session ends and
 * the user signs in again.
 */
export async function requireSession({ context, location }: GuardArgs): Promise<{ me: Me }> {
  if (!sessionStore.hasSession()) {
    throw redirect({ to: '/login', search: loginSearchFor(location, sessionStore.takeEndReason()) })
  }
  try {
    const me = await context.queryClient.ensureQueryData({
      ...meQueryOptions(),
      revalidateIfStale: true,
    })
    return { me }
  } catch (error) {
    if (isApiError(error) && error.status === 401) {
      sessionStore.end('unauthorized')
      sessionStore.takeEndReason()
      throw redirect({ to: '/login', search: loginSearchFor(location, 'unauthorized') })
    }
    throw error
  }
}

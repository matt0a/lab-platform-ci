import { QueryClient } from '@tanstack/react-query'

import { isApiError } from '@/api/problem'

import { qcFreshness } from './qcFreshness'

/**
 * Retry a failed query once, but never for a 4xx answer: the request was
 * refused (signed out, no access, not found), and asking again changes nothing.
 */
export function shouldRetry(failureCount: number, error: unknown): boolean {
  if (isApiError(error) && error.status >= 400 && error.status < 500) return false
  return failureCount < 1
}

/** One QueryClient per app (and per test) so cached server state never leaks between them. */
export function createQueryClient(): QueryClient {
  const client = new QueryClient({
    defaultOptions: {
      queries: {
        staleTime: 30_000,
        retry: shouldRetry,
        refetchOnWindowFocus: false,
      },
      mutations: {
        retry: false,
      },
    },
  })
  // From the first query on, so every QC 503 counts, whichever page saw it (S2.9a review).
  qcFreshness(client)
  return client
}

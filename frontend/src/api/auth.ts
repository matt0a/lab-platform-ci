import {
  queryOptions,
  useMutation,
  useQuery,
  useQueryClient,
  type QueryClient,
} from '@tanstack/react-query'

import { api } from './client'
import { announceSignedIn } from './identity'
import { toApiError } from './problem'
import type { components } from './schema'
import { sessionStore } from './session'

export type LoginRequest = components['schemas']['LoginRequest']
export type LoginResponse = components['schemas']['LoginResponse']
export type Me = components['schemas']['MeResponse']
export type DepartmentSummary = components['schemas']['DepartmentSummary']

export const meQueryKey = ['me'] as const
export const loginMutationKey = ['login'] as const

/** `GET /api/v1/me`: who is signed in, their role, permissions and departments. */
export function meQueryOptions() {
  return queryOptions({
    queryKey: meQueryKey,
    queryFn: async ({ signal }): Promise<Me> => {
      const { data, error, response } = await api.GET('/api/v1/me', { signal })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      // Stores holding a user's work drop anything of another user at once.
      announceSignedIn(data.username)
      return data
    },
  })
}

export function useMe() {
  return useQuery(meQueryOptions())
}

/**
 * Drop every cached query and every finished mutation. Used when a session
 * starts (nothing from a previous user may carry over) and, through
 * `queryClient.clear()`, when one ends. Pending mutations are left to finish:
 * the login that is starting the session is one of them.
 */
export function clearCachedState(queryClient: QueryClient) {
  queryClient.getQueryCache().clear()
  const mutations = queryClient.getMutationCache()
  for (const mutation of mutations.getAll()) {
    if (mutation.state.status !== 'pending') mutations.remove(mutation)
  }
}

/**
 * `POST /api/v1/auth/login`. On success the session starts (token in memory
 * and sessionStorage) and any cached server state from before is dropped.
 *
 * The request holds the password and the answer holds the token, so the
 * mutation must not linger in the mutation cache: `gcTime: 0`, and each
 * settled login is removed right after its callbacks have run. Callers should
 * also `reset()` the hook once it settles so its result drops both values.
 */
export function useLogin() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationKey: loginMutationKey,
    gcTime: 0,
    mutationFn: async (body: LoginRequest): Promise<LoginResponse> => {
      const { data, error, response } = await api.POST('/api/v1/auth/login', { body })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    onSuccess: (data) => {
      // Nothing cached for a previous user may survive into this session.
      clearCachedState(queryClient)
      sessionStore.start({ accessToken: data.accessToken, expiresAt: data.expiresAt })
      announceSignedIn(data.user.username)
    },
    onSettled: () => {
      // Still "pending" while its own callbacks run; remove it once they are done.
      setTimeout(() => {
        const mutations = queryClient.getMutationCache()
        for (const mutation of mutations.findAll({ mutationKey: loginMutationKey })) {
          if (mutation.state.status !== 'pending') mutations.remove(mutation)
        }
      }, 0)
    },
  })
}

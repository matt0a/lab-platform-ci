import { queryOptions } from '@tanstack/react-query'

import { api } from './client'
import { entryKeys } from './entry'
import { toApiError } from './problem'
import type { components } from './schema'

export type ProjectionStatus = components['schemas']['ProjectionStatus']

/*
 * Whether one saved result has reached the department's figures (plan
 * S2.4b): `GET /projections/{eventId}` answers PENDING until the rollup that
 * includes the save has committed, then DONE. The key sits under the
 * department, like everything else the department's pages ask for.
 */
export const projectionKeys = {
  status: (department: string, eventId: string) =>
    [...entryKeys.department(department), 'projection', eventId] as const,
}

/** `GET /projections/{eventId}`: PENDING or DONE. Another department's or an unknown id: 404. */
export function projectionStatusQueryOptions(department: string, eventId: string) {
  return queryOptions({
    queryKey: projectionKeys.status(department, eventId),
    queryFn: async ({ signal }): Promise<ProjectionStatus> => {
      const { data, error, response } = await api.GET('/api/v1/projections/{eventId}', {
        params: { path: { eventId } },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
  })
}

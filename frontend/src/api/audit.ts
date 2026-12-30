import { keepPreviousData, queryOptions } from '@tanstack/react-query'

import { api } from './client'
import { toApiError } from './problem'
import type { components, operations } from './schema'

export type AuditEvent = components['schemas']['AuditEvent']
export type AuditEventPage = components['schemas']['AuditEventPage']
export type AuditDepartment = components['schemas']['AuditEventDepartment']
/** Who acted, as the API states it (M3.7a): a named login, a user not shown to this reader, or no user. */
export type AuditActorKind = AuditEvent['actorKind']

/** Query parameters of `GET /audit-events` (operation `listAuditEvents`, plan S3.5). */
export type AuditEventsQuery = NonNullable<operations['listAuditEvents']['parameters']['query']>

/** The actions the audit log records, as the API's action filter accepts them. */
export type AuditAction = NonNullable<AuditEventsQuery['action']>

/*
 * The audit log is department-independent (D55): one key for every filter,
 * the days and the cursor (never the display-only row). Nothing in the app
 * writes to it from this screen, so nothing invalidates it; a new visit reads
 * it again.
 */
export const auditKeys = {
  all: ['audit-events'] as const,
  list: (query: AuditEventsQuery) => [...auditKeys.all, query] as const,
}

/**
 * `GET /audit-events?department=&action=&from=&to=&cursor=`: one page, newest
 * first, by cursor (M1.15; no cursor: the first page). The API refuses a page
 * number since M1.19.
 */
export function auditEventsQueryOptions(query: AuditEventsQuery) {
  return queryOptions({
    queryKey: auditKeys.list(query),
    queryFn: async ({ signal }): Promise<AuditEventPage> => {
      const { data, error, response } = await api.GET('/api/v1/audit-events', {
        params: { query },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    // New filters or a new page keep the old rows on screen (marked as updating) until the new ones arrive.
    placeholderData: keepPreviousData,
  })
}

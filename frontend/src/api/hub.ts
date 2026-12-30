import { keepPreviousData, queryOptions } from '@tanstack/react-query'

import { shouldRetry } from '@/lib/queryClient'

import { api } from './client'
import { isPreparing, preparingRetryMs, QC_PREPARING_POLL_MS, type PeriodQuery } from './dashboard'
import { toApiError } from './problem'
import type { components } from './schema'

export type Hub = components['schemas']['Hub']
export type HubDepartment = components['schemas']['HubDepartment']
export type HubPositivity = components['schemas']['HubPositivity']
export type HubQcSection = components['schemas']['HubQcSection']
export type HubQcViolation = components['schemas']['HubQcViolation']

/*
 * The Director hub (plan S2.10a/b) spans departments, so its keys sit apart
 * from the per-department keys. The period is part of every key; the whole
 * cache is cleared when the session ends.
 */
export const hubKeys = {
  all: () => ['hub'] as const,
  figures: (period: PeriodQuery) => [...hubKeys.all(), 'figures', period] as const,
}

/**
 * True when a department's QC section is waiting for QC results to be
 * prepared (S2.5). A section the user may not read (NOT_PERMITTED, S2.10a)
 * or of a department that configures no QC (NOT_CONFIGURED, S3b.10) is not
 * waiting: asking again would not change it.
 */
export function hasUnavailableHubQc(hub: Hub): boolean {
  return hub.departments.some(
    (department) =>
      !department.qc.available &&
      department.qc.state !== 'NOT_PERMITTED' &&
      department.qc.state !== 'NOT_CONFIGURED',
  )
}

function retryUnlessPreparing(failureCount: number, error: unknown): boolean {
  return isPreparing(error) ? false : shouldRetry(failureCount, error)
}

/**
 * `GET /hub`: every department the user may see, side by side, for one
 * period. Asks again by itself while statistics are being prepared (503,
 * after the server's `Retry-After`) and, more slowly, while QC sections are
 * being prepared. A new period keeps the old figures on screen (marked as
 * such) until the new ones arrive.
 */
export function hubQueryOptions(period: PeriodQuery) {
  return queryOptions({
    queryKey: hubKeys.figures(period),
    queryFn: async ({ signal }): Promise<Hub> => {
      const { data, error, response } = await api.GET('/api/v1/hub', {
        params: { query: period },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    retry: retryUnlessPreparing,
    refetchInterval: (query) => {
      const { status, error, data } = query.state
      if (status === 'error' && isPreparing(error)) return preparingRetryMs(error)
      return status === 'success' && data && hasUnavailableHubQc(data)
        ? QC_PREPARING_POLL_MS
        : false
    },
    placeholderData: keepPreviousData,
  })
}

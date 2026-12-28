import { keepPreviousData, queryOptions } from '@tanstack/react-query'

import type { RangePreset, TimeRangeSearch } from '@/lib/timeRange'
import { shouldRetry } from '@/lib/queryClient'

import { api } from './client'
import { entryKeys } from './entry'
import { isApiError, toApiError } from './problem'
import type { components, operations } from './schema'

export type DepartmentDashboard = components['schemas']['DepartmentDashboard']
export type DashboardKpi = components['schemas']['DashboardKpi']
export type DashboardChart = components['schemas']['DashboardChart']
export type DashboardQcSection = components['schemas']['DashboardQcSection']
export type MetricResult = components['schemas']['MetricResult']
export type MetricValue = components['schemas']['MetricValue']
export type MetricPoint = components['schemas']['MetricPoint']
export type MetricRange = components['schemas']['MetricRange']
export type MetricName = MetricResult['metric']

/** The period as the API takes it: a preset, or a custom `from`/`to` (Guyana calendar days). */
export type PeriodQuery =
  { range: RangePreset; from?: never; to?: never } | { range?: never; from: string; to: string }

/** The URL's time range as API parameters. A custom range without both dates is the default. */
export function periodQuery(search: TimeRangeSearch): PeriodQuery {
  if (search.range === 'custom') {
    return search.from && search.to ? { from: search.from, to: search.to } : { range: '30d' }
  }
  return { range: search.range }
}

/*
 * Dashboard keys sit under the department (entryKeys.department), so a save
 * in a department can invalidate its dashboard with its other data, and
 * nothing is shared between departments. The period is part of every key.
 */
export const dashboardKeys = {
  all: (department: string) => [...entryKeys.department(department), 'dashboard'] as const,
  dashboard: (department: string, period: PeriodQuery) =>
    [...dashboardKeys.all(department), 'figures', period] as const,
  metric: (department: string, query: MetricQuery) =>
    [...dashboardKeys.all(department), 'metric', query] as const,
}

/** Shortest and longest automatic wait while statistics are being prepared (503). */
export const PREPARING_RETRY_MIN_MS = 5_000
export const PREPARING_RETRY_MAX_MS = 60_000
const PREPARING_RETRY_DEFAULT_MS = 10_000

/** A 503 "Statistics are being prepared" (rollups being built, plan S2.4a/S2.5). */
export function isPreparing(error: unknown): boolean {
  return isApiError(error) && error.status === 503
}

/** How long to wait before asking again after a 503: the server's `Retry-After`, within bounds. */
export function preparingRetryMs(error: unknown): number {
  const seconds = isApiError(error) ? error.retryAfterSeconds : null
  const wanted = seconds == null ? PREPARING_RETRY_DEFAULT_MS : seconds * 1000
  return Math.min(PREPARING_RETRY_MAX_MS, Math.max(PREPARING_RETRY_MIN_MS, wanted))
}

/**
 * While statistics are being prepared the page asks again by itself after
 * the server's `Retry-After` (bounded), instead of the client's immediate retry.
 * Also used by the QC pages (S2.9a): QC results being prepared is a 503 too.
 */
export function retryUnlessPreparing(failureCount: number, error: unknown): boolean {
  return isPreparing(error) ? false : shouldRetry(failureCount, error)
}

/** `refetchInterval` while a query's last answer was a 503: the bounded `Retry-After`. */
export function pollWhilePreparing(state: { status: string; error: unknown }): number | false {
  return state.status === 'error' && isPreparing(state.error)
    ? preparingRetryMs(state.error)
    : false
}

/** How often the dashboard asks again while its QC sections are being prepared. */
export const QC_PREPARING_POLL_MS = 30_000

/**
 * True when a QC entry of the dashboard is waiting for QC results to be
 * prepared (S2.5). A section the user may not read (NOT_PERMITTED, S2.10a)
 * is not waiting: asking again would not change it.
 */
export function hasUnavailableQc(dashboard: DepartmentDashboard): boolean {
  return [...dashboard.kpis, ...dashboard.charts].some(
    (entry) =>
      entry.metric.startsWith('qc.') && !entry.qc?.available && entry.qc?.state !== 'NOT_PERMITTED',
  )
}

/**
 * `GET /departments/{code}/dashboard`: the configured KPIs and charts with
 * their figures. Asks again by itself while statistics are being prepared
 * (503) and, more slowly, while QC sections are being prepared.
 */
export function departmentDashboardQueryOptions(department: string, period: PeriodQuery) {
  return queryOptions({
    queryKey: dashboardKeys.dashboard(department, period),
    queryFn: async ({ signal }): Promise<DepartmentDashboard> => {
      const { data, error, response } = await api.GET('/api/v1/departments/{code}/dashboard', {
        params: { path: { code: department }, query: period },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    retry: retryUnlessPreparing,
    refetchInterval: (query) => {
      const preparing = pollWhilePreparing(query.state)
      if (preparing !== false) return preparing
      const data = query.state.data
      return query.state.status === 'success' && data && hasUnavailableQc(data)
        ? QC_PREPARING_POLL_MS
        : false
    },
    // A new range keeps the old figures on screen (marked as updating) until the new ones arrive.
    placeholderData: keepPreviousData,
  })
}

/** Query parameters of `GET /metrics/{metric}` used by the dashboard. */
export interface MetricQuery {
  metric: MetricName
  test?: string
  from: string
  to: string
  groupBy?: NonNullable<operations['getMetric']['parameters']['query']['groupBy']>
}

/** `GET /metrics/{metric}?department=&from=&to=...`: one metric over a custom period. */
export function metricQueryOptions(department: string, query: MetricQuery) {
  return queryOptions({
    queryKey: dashboardKeys.metric(department, query),
    queryFn: async ({ signal }): Promise<MetricResult> => {
      const { metric, ...rest } = query
      const { data, error, response } = await api.GET('/api/v1/metrics/{metric}', {
        params: { path: { metric }, query: { department, ...rest } },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    retry: retryUnlessPreparing,
    refetchInterval: (query) => pollWhilePreparing(query.state),
  })
}

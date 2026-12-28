import { keepPreviousData, queryOptions } from '@tanstack/react-query'

import { api } from './client'
import {
  dashboardKeys,
  pollWhilePreparing,
  retryUnlessPreparing,
  type DepartmentDashboard,
  type PeriodQuery,
} from './dashboard'
import { isApiError, toApiError } from './problem'
import type { components } from './schema'

export type AmrMetricResult = components['schemas']['AmrMetricResult']
export type AmrValue = components['schemas']['AmrValue']
export type AmrPhenotypeShare = components['schemas']['AmrPhenotypeShare']
export type AmrPoint = components['schemas']['AmrPoint']
export type AmrMetricName = AmrMetricResult['metric']
export type AmrOrganismsResult = components['schemas']['AmrOrganismsResult']
export type AmrSpecimenCounts = components['schemas']['AmrSpecimenCounts']
export type AmrOrganismMonth = components['schemas']['AmrOrganismMonth']
export type AmrOrganismCounts = components['schemas']['AmrOrganismCounts']
export type AmrTopFive = components['schemas']['AmrTopFive']
export type AmrAntibiogramResult = components['schemas']['AmrAntibiogramResult']
export type AmrAntibiogramPanel = components['schemas']['AmrAntibiogramPanel']
export type AmrAntibiogramLabelPart = components['schemas']['AmrAntibiogramLabelPart']
export type AmrAntibiogramAntibiotic = components['schemas']['AmrAntibiogramAntibiotic']
export type AmrAntibiogramRow = components['schemas']['AmrAntibiogramRow']
export type AmrAntibiogramCell = components['schemas']['AmrAntibiogramCell']

/*
 * The Microbiology (AMR) dashboard (plan S3b.9b): the same
 * `GET /departments/{code}/dashboard` as every department, with the facility
 * filter (`?facility=`, every facility when absent). Its KPIs carry their
 * figures in `amr`. The keys sit under the department's dashboard keys, so a
 * save in Microbiology refreshes them with the rest of its data.
 */
export const amrDashboardKeys = {
  dashboard: (department: string, period: PeriodQuery, facility: string | null) =>
    [...dashboardKeys.all(department), 'figures', period, { facility }] as const,
  chart: (department: string, chart: AmrChartQuery, period: PeriodQuery, facility: string | null) =>
    [...dashboardKeys.all(department), 'amr-chart', chart, period, { facility }] as const,
  organisms: (department: string, period: PeriodQuery, facility: string | null) =>
    [...dashboardKeys.all(department), 'amr-organisms', period, { facility }] as const,
  antibiogram: (department: string, period: PeriodQuery, facility: string | null) =>
    [...dashboardKeys.all(department), 'amr-antibiogram', period, { facility }] as const,
}

/**
 * `GET /metrics/amr.antibiogram?department=&facility=` (plan S3b.13): percent susceptible
 * per organism and antibiotic, one table per organism group with a panel, in the form's and
 * the reference list's fixed order. One request per range and facility (no grouping, no
 * specimen). Keyed by department, range and facility under the department's dashboard keys
 * (a save refreshes it); a new range or facility keeps the old answer on screen, marked as
 * updating, until the new one arrives. An unknown or inactive facility is a 404 (never retried).
 */
export function amrAntibiogramQueryOptions(
  department: string,
  period: PeriodQuery,
  facility: string | null,
) {
  return queryOptions({
    queryKey: amrDashboardKeys.antibiogram(department, period, facility),
    queryFn: async ({ signal }): Promise<AmrAntibiogramResult> => {
      const query =
        facility == null ? { department, ...period } : { department, ...period, facility }
      const { data, error, response } = await api.GET('/api/v1/metrics/amr.antibiogram', {
        params: { query },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    retry: retryUnlessPreparing,
    refetchInterval: (query) => pollWhilePreparing(query.state),
    placeholderData: keepPreviousData,
  })
}

/**
 * `GET /metrics/amr.organisms?department=&facility=` (plan S3b.15): first isolates per
 * organism by specimen group and by calendar month, for the top-organisms table and the
 * organisms-over-time chart. Every specimen group comes in one answer, so one request per
 * range and facility serves the table and every tab of the chart. Keyed by department,
 * range and facility under the department's dashboard keys (a save refreshes it); a new
 * range or facility keeps the old answer on screen, marked as updating, until the new one
 * arrives. An unknown or inactive facility is a 404 (never retried).
 */
export function amrOrganismsQueryOptions(
  department: string,
  period: PeriodQuery,
  facility: string | null,
) {
  return queryOptions({
    queryKey: amrDashboardKeys.organisms(department, period, facility),
    queryFn: async ({ signal }): Promise<AmrOrganismsResult> => {
      const query =
        facility == null ? { department, ...period } : { department, ...period, facility }
      const { data, error, response } = await api.GET('/api/v1/metrics/amr.organisms', {
        params: { query },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    retry: retryUnlessPreparing,
    refetchInterval: (query) => pollWhilePreparing(query.state),
    placeholderData: keepPreviousData,
  })
}

/**
 * The series a chart of the Microbiology dashboard draws (plan S3b.9c): the
 * metric and its grouping, as the API takes them (S3b.9a).
 */
export type AmrChartQuery =
  | { metric: 'amr.priority_resistance'; groupBy: 'month' | 'facility' }
  | { metric: 'amr.positivity'; groupBy: 'specimen' }
  | { metric: 'amr.top_organisms'; groupBy: 'organism' }

/**
 * `GET /metrics/amr.<name>?department=&groupBy=&facility=`: one chart's
 * series, nationally (no facility) or for one facility. Uncached on the
 * server, so a save shows at once; the key sits under the department's
 * dashboard keys, so the per-save refresh fetches it again. A new range or
 * facility keeps the old series on screen (marked as updating) until the
 * new one arrives.
 */
export function amrChartQueryOptions(
  department: string,
  chart: AmrChartQuery,
  period: PeriodQuery,
  facility: string | null,
) {
  return queryOptions({
    queryKey: amrDashboardKeys.chart(department, chart, period, facility),
    queryFn: async ({ signal }): Promise<AmrMetricResult> => {
      const base =
        facility == null ? { department, ...period } : { department, ...period, facility }
      const answer = await (() => {
        switch (chart.metric) {
          case 'amr.priority_resistance':
            return api.GET('/api/v1/metrics/amr.priority_resistance', {
              params: { query: { ...base, groupBy: chart.groupBy } },
              signal,
            })
          case 'amr.positivity':
            return api.GET('/api/v1/metrics/amr.positivity', {
              params: { query: { ...base, groupBy: chart.groupBy } },
              signal,
            })
          case 'amr.top_organisms':
            return api.GET('/api/v1/metrics/amr.top_organisms', {
              params: { query: { ...base, groupBy: chart.groupBy } },
              signal,
            })
        }
      })()
      const { data, error, response } = answer
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    retry: retryUnlessPreparing,
    refetchInterval: (query) => pollWhilePreparing(query.state),
    placeholderData: keepPreviousData,
  })
}

/**
 * `GET /departments/{code}/dashboard?facility=`: the AMR KPI row, nationally
 * (no facility) or for one facility. A new range or facility keeps the old
 * figures on screen (marked as updating) until the new ones arrive. An
 * unknown or inactive facility is a 404 (never retried).
 */
export function amrDashboardQueryOptions(
  department: string,
  period: PeriodQuery,
  facility: string | null,
) {
  return queryOptions({
    queryKey: amrDashboardKeys.dashboard(department, period, facility),
    queryFn: async ({ signal }): Promise<DepartmentDashboard> => {
      const { data, error, response } = await api.GET('/api/v1/departments/{code}/dashboard', {
        params: {
          path: { code: department },
          query: facility == null ? period : { ...period, facility },
        },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    retry: retryUnlessPreparing,
    refetchInterval: (query) => pollWhilePreparing(query.state),
    placeholderData: keepPreviousData,
  })
}

/**
 * The API's answer for a facility it does not offer: 404 (unknown or no
 * longer active, checked after access), or a 400 field error on `facility`
 * (a code longer than the API takes). Only meaningful when a facility was asked for.
 */
export function isFacilityNotFound(error: unknown): boolean {
  if (!isApiError(error)) return false
  if (error.status === 404) return true
  if (error.status !== 400) return false
  const errors = (error.problem as { errors?: unknown } | null)?.errors
  return (
    Array.isArray(errors) &&
    errors.some(
      (entry) =>
        typeof entry === 'object' &&
        entry !== null &&
        (entry as { field?: unknown }).field === 'facility',
    )
  )
}

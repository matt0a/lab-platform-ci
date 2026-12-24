import { keepPreviousData, queryOptions } from '@tanstack/react-query'

import { api } from './client'
import { entryKeys, type Result } from './entry'
import { ApiError, toApiError } from './problem'
import type { components, operations } from './schema'

export type ResultPage = components['schemas']['ResultPage']

/**
 * Query parameters of `GET /results` (operation `listResults`). The results
 * screen and the dashboard page by `cursor` (M1.14); the API refuses a page
 * number since M1.19.
 */
export type ListResultsParams = operations['listResults']['parameters']['query']

/*
 * Result keys sit under the department's `results` key, so saving a result
 * (which invalidates `entryKeys.results(department)`) refreshes the table and
 * the detail too. The list key holds every filter, the range and the page.
 */
export const resultKeys = {
  list: (department: string, query: ListResultsParams) =>
    [...entryKeys.results(department), 'list', query] as const,
  latest: (department: string, firstDay: string, lastDay: string) =>
    [...entryKeys.results(department), 'latest', firstDay, lastDay] as const,
  detail: (department: string, id: string) =>
    [...entryKeys.results(department), 'detail', id] as const,
}

/**
 * `GET /results?department=&test=&from=&to=&status=&cursor=&size=&sort=`: one
 * page, by cursor (M1.14; no cursor: the first page).
 */
export function resultsListQueryOptions(query: ListResultsParams) {
  return queryOptions({
    queryKey: resultKeys.list(query.department, query),
    queryFn: async ({ signal }): Promise<ResultPage> => {
      const { data, error, response } = await api.GET('/api/v1/results', {
        params: { query },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    // Changing a filter or page keeps the old rows on screen until the new ones arrive.
    placeholderData: keepPreviousData,
  })
}

/** How many results the dashboard lists (S2.8b); the Results page has the rest. */
export const LATEST_RESULTS = 10

/** A period of whole Guyana days, as the dashboard's figures carry it. */
export interface ResultsPeriod {
  firstDay: string
  lastDay: string
  /** UTC instants: start of the first day, start of the day after the last (exclusive). */
  from: string
  to: string
}

/** The latest results of a period, with the period they belong to (one period per panel). */
export interface LatestResults {
  period: ResultsPeriod
  page: ResultPage
}

/**
 * The newest results received in a period (S2.8b): the same `GET /results`
 * the Results page uses, so the dashboard shows nothing that page does not.
 * The answer carries its period, so a panel showing the previous answer
 * while the next loads names the right dates. Under the department's
 * results key: a save refreshes it.
 */
export function latestResultsQueryOptions(department: string, period: ResultsPeriod) {
  return queryOptions({
    queryKey: resultKeys.latest(department, period.firstDay, period.lastDay),
    queryFn: async ({ signal }): Promise<LatestResults> => {
      const { data, error, response } = await api.GET('/api/v1/results', {
        params: {
          query: {
            department,
            from: period.from,
            to: period.to,
            size: LATEST_RESULTS,
            sort: 'receivedAt,desc',
          },
        },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return { period, page: data }
    },
    placeholderData: keepPreviousData,
  })
}

/**
 * `GET /results/{id}`, limited to one department: the API answers for every
 * department the caller can see, so a result of another department is
 * treated exactly like an unknown one (a 404), and nothing about it is shown.
 */
export function resultQueryOptions(department: string, id: string) {
  return queryOptions({
    queryKey: resultKeys.detail(department, id),
    queryFn: async ({ signal }): Promise<Result> => {
      const { data, error, response } = await api.GET('/api/v1/results/{id}', {
        params: { path: { id } },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      if (data.department !== department) throw new ApiError(404, null, null)
      return data
    },
  })
}

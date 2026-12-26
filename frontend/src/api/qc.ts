import { keepPreviousData, queryOptions } from '@tanstack/react-query'

import { api } from './client'
import { pollWhilePreparing, retryUnlessPreparing } from './dashboard'
import { entryKeys, saveTimeout } from './entry'
import { toApiError } from './problem'
import type { components, operations } from './schema'

export type QcRun = components['schemas']['QcRun']
export type QcRunPage = components['schemas']['QcRunPage']
export type QcReading = components['schemas']['QcReading']
export type QcLot = components['schemas']['QcLot']
export type QcLeveyJennings = components['schemas']['QcLeveyJennings']
export type QcLeveyJenningsPoint = components['schemas']['QcLeveyJenningsPoint']
export type QcLotBoundary = components['schemas']['QcLotBoundary']
export type QcCorrectiveAction = components['schemas']['QcCorrectiveAction']
export type QcRunStatus = QcRun['status']
export type QcReviewState = QcRun['reviewState']

/** Query parameters of `GET /qc/runs` (S2.6a). The API has no date filter: newest first. */
export type QcRunsQuery = operations['listQcRuns']['parameters']['query']

/** `from` (inclusive) and `to` (exclusive) as UTC instants; Guyana midnights from the time range. */
export interface QcWindow {
  from: string
  to: string
}

/*
 * QC keys sit under the department (entryKeys.department), like the
 * dashboard's, so a QC save in S2.9b can invalidate everything QC of its
 * department at once and nothing is shared between departments. The window
 * is part of every Levey-Jennings key.
 */
export const qcKeys = {
  all: (department: string) => [...entryKeys.department(department), 'qc'] as const,
  runs: (query: QcRunsQuery) => [...qcKeys.all(query.department), 'runs', query] as const,
  lots: (department: string, test: string) => [...qcKeys.all(department), 'lots', test] as const,
  departmentLots: (department: string) => [...qcKeys.all(department), 'department-lots'] as const,
  leveyJennings: (department: string, lot: string, window: QcWindow) =>
    [...qcKeys.all(department), 'levey-jennings', lot, window] as const,
  wholeLot: (department: string, lot: string) =>
    [...qcKeys.all(department), 'levey-jennings', lot, 'whole-lot'] as const,
}

/*
 * Every QC read answers 503 "QC results are being prepared" (with
 * Retry-After) while the stored readings are evaluated after a restart or a
 * data load (S2.5 QC readiness contract). The queries then ask again by
 * themselves after that wait, and the pages show the calm "being prepared"
 * state, never the data of an earlier answer.
 */
const preparing = {
  retry: retryUnlessPreparing,
  refetchInterval: (query: { state: { status: string; error: unknown } }) =>
    pollWhilePreparing(query.state),
} as const

/**
 * `GET /qc/runs`: one page of a department's QC runs, newest first, by cursor
 * (M1.15; no cursor: the first page). The API refuses a page number since
 * M1.19.
 */
export function qcRunsQueryOptions(query: QcRunsQuery) {
  return queryOptions({
    queryKey: qcKeys.runs(query),
    queryFn: async ({ signal }): Promise<QcRunPage> => {
      const { data, error, response } = await api.GET('/api/v1/qc/runs', {
        params: { query },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    ...preparing,
    // New filters keep the old page on screen (marked as updating) until the new one arrives.
    placeholderData: keepPreviousData,
  })
}

/** `GET /qc/lots?department=&test=`: the control lots of one test. */
export function qcLotsQueryOptions(department: string, test: string) {
  return queryOptions({
    queryKey: qcKeys.lots(department, test),
    queryFn: async ({ signal }): Promise<QcLot[]> => {
      const { data, error, response } = await api.GET('/api/v1/qc/lots', {
        params: { query: { department, test } },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    ...preparing,
  })
}

/** `GET /qc/lots?department=`: the control lots of every test of the department (the QC run form). */
export function qcDepartmentLotsQueryOptions(department: string) {
  return queryOptions({
    queryKey: qcKeys.departmentLots(department),
    queryFn: async ({ signal }): Promise<QcLot[]> => {
      const { data, error, response } = await api.GET('/api/v1/qc/lots', {
        params: { query: { department } },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    ...preparing,
  })
}

/**
 * `GET /qc/levey-jennings?lot=&from=&to=`: one numeric lot's readings in the
 * window with their evaluation, the lot's limits and where it starts and
 * ends. The department is only part of the key: the API finds the lot among
 * all of the caller's departments, so the page checks the answer's department.
 */
export function leveyJenningsQueryOptions(department: string, lot: string, window: QcWindow) {
  return queryOptions({
    queryKey: qcKeys.leveyJennings(department, lot, window),
    queryFn: async ({ signal }): Promise<QcLeveyJennings> => {
      const { data, error, response } = await api.GET('/api/v1/qc/levey-jennings', {
        params: { query: { lot, from: window.from, to: window.to } },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    ...preparing,
  })
}

/**
 * `GET /qc/levey-jennings?lot=` with no range: every reading of the lot. The
 * pages read the lot's recorded precision from it, so a reading shows the
 * same decimals on every page, period and filter (S2.9a UI review, round 4).
 */
export function wholeLotQueryOptions(department: string, lot: string) {
  return queryOptions({
    queryKey: qcKeys.wholeLot(department, lot),
    queryFn: async ({ signal }): Promise<QcLeveyJennings> => {
      const { data, error, response } = await api.GET('/api/v1/qc/levey-jennings', {
        params: { query: { lot } },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    ...preparing,
  })
}

// ---- entry (plan S2.9b): QC runs and corrective actions, with S1.13b operation keys ----

export type CreateQcRunRequest = components['schemas']['CreateQcRunRequest']
export type QcCorrectiveActionRequest = components['schemas']['QcCorrectiveActionRequest']

/** A corrective action to record: the run whose open review it closes, and what was done. */
export interface CorrectiveActionBody {
  runId: string
  request: QcCorrectiveActionRequest
}

/** One `POST /qc/runs` attempt with the operation key as Idempotency-Key. Throws ApiError/NetworkError. */
export async function postQcRun(body: CreateQcRunRequest, key: string): Promise<QcRun> {
  const { data, error, response } = await api.POST('/api/v1/qc/runs', {
    params: { header: { 'Idempotency-Key': key } },
    body,
    signal: saveTimeout(),
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

/** One `POST /qc/runs/{id}/corrective-actions` attempt with the operation key. Throws ApiError/NetworkError. */
export async function postCorrectiveAction(
  body: CorrectiveActionBody,
  key: string,
): Promise<QcCorrectiveAction> {
  const { data, error, response } = await api.POST('/api/v1/qc/runs/{id}/corrective-actions', {
    params: { header: { 'Idempotency-Key': key }, path: { id: body.runId } },
    body: body.request,
    signal: saveTimeout(),
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

/** `GET /qc/runs/{id}` (internal id from an operation's resource link): the run's current verdict. */
export async function getQcRun(id: string): Promise<QcRun> {
  const { data, error, response } = await api.GET('/api/v1/qc/runs/{id}', {
    params: { path: { id } },
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

/** `GET /qc/corrective-actions/{id}` (internal id from an operation's resource link). */
export async function getQcCorrectiveAction(id: string): Promise<QcCorrectiveAction> {
  const { data, error, response } = await api.GET('/api/v1/qc/corrective-actions/{id}', {
    params: { path: { id } },
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

import { queryOptions, useQuery, type QueryClient } from '@tanstack/react-query'

import { api } from './client'
import { NetworkError, toApiError } from './problem'
import type { components } from './schema'

export type TestDefinition = components['schemas']['TestDefinition']
export type FormSchemaResponse = components['schemas']['FormSchema']
export type Sample = components['schemas']['Sample']
export type Result = components['schemas']['Result']
export type RegisterSampleRequest = components['schemas']['RegisterSampleRequest']
export type EnterResultRequest = components['schemas']['EnterResultRequest']

/*
 * Query keys start with the department, so everything about one department
 * can be invalidated together and nothing is shared between departments.
 */
export const entryKeys = {
  department: (department: string) => ['departments', department] as const,
  tests: (department: string) => ['departments', department, 'tests'] as const,
  formSchema: (department: string, test: string) =>
    ['departments', department, 'form-schema', test] as const,
  sample: (department: string, accessionNo: string) =>
    ['departments', department, 'samples', accessionNo] as const,
  results: (department: string) => ['departments', department, 'results'] as const,
}

/** `GET /departments/{code}/tests`: the department's tests and their current form versions. */
export function departmentTestsQueryOptions(department: string) {
  return queryOptions({
    queryKey: entryKeys.tests(department),
    queryFn: async ({ signal }): Promise<TestDefinition[]> => {
      const { data, error, response } = await api.GET('/api/v1/departments/{code}/tests', {
        params: { path: { code: department } },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
  })
}

/** `enabled: false` where the caller lacks RESULT_READ in the department (the endpoint's permission). */
export function useDepartmentTests(department: string, enabled = true) {
  return useQuery({ ...departmentTestsQueryOptions(department), enabled })
}

export type Department = components['schemas']['Department']
export type Facility = components['schemas']['Facility']

/*
 * Reference data for sample registration (plan S3b.3). Keys of their own,
 * outside `['departments', <code>]`, so a save that refreshes one
 * department's data never reloads them.
 */
export const registrationKeys = {
  departments: ['department-list'] as const,
  facilities: ['facilities', 'active'] as const,
}

/**
 * `GET /departments`: the caller's departments, each saying whether a sample
 * needs a facility and whether the department has QC configured (S3.6a: the
 * signed-in layout reads it too, for the Quality control link).
 */
export function departmentListQueryOptions() {
  return queryOptions({
    queryKey: registrationKeys.departments,
    queryFn: async ({ signal }): Promise<Department[]> => {
      const { data, error, response } = await api.GET('/api/v1/departments', { signal })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
  })
}

/** `GET /facilities`: the active facilities, ordered by name (offered at registration). */
export function activeFacilitiesQueryOptions() {
  return queryOptions({
    queryKey: registrationKeys.facilities,
    queryFn: async ({ signal }): Promise<Facility[]> => {
      const { data, error, response } = await api.GET('/api/v1/facilities', { signal })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
  })
}

export type AntibioticReference = components['schemas']['AntibioticReference']
export type AntibioticReferenceList = components['schemas']['AntibioticReferenceList']

/** The antibiotic reference list's key: outside every department, like the facility list. */
export const antibioticKeys = { list: ['antibiotics'] as const }

/**
 * `GET /config/antibiotics` (plan S3b.13): every antibiotic, active or not, with
 * its reference name, in the list's fixed order (which ranks nothing). The
 * names shown for recorded susceptibility results come from here by code. It
 * changes only with a deployment, so it is kept fresh for an hour.
 */
export function antibioticListQueryOptions() {
  return queryOptions({
    queryKey: antibioticKeys.list,
    queryFn: async ({ signal }): Promise<AntibioticReferenceList> => {
      const { data, error, response } = await api.GET('/api/v1/config/antibiotics', { signal })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
    staleTime: 60 * 60_000,
  })
}

/** `GET /departments/{code}/form-schema?test=`: the current form (schema, layout, version). */
export function formSchemaQueryOptions(department: string, test: string) {
  return queryOptions({
    queryKey: entryKeys.formSchema(department, test),
    queryFn: async ({ signal }): Promise<FormSchemaResponse> => {
      const { data, error, response } = await api.GET('/api/v1/departments/{code}/form-schema', {
        params: { path: { code: department }, query: { test } },
        signal,
      })
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data
    },
  })
}

export function useFormSchema(department: string, test: string | undefined) {
  return useQuery({ ...formSchemaQueryOptions(department, test ?? ''), enabled: !!test })
}

/**
 * `POST /samples/lookup {accessionNo}` (D37: identifiers never go in a URL),
 * limited to one department: the API answers for every department the caller
 * can see, so a sample of another department is treated exactly like no
 * sample (null), and nothing about it is shown. Not kept in the query cache.
 */
export function sampleLookupQueryOptions(department: string, accessionNo: string) {
  return queryOptions({
    queryKey: entryKeys.sample(department, accessionNo),
    queryFn: async ({ signal }): Promise<Sample | null> => {
      const { data, error, response } = await api.POST('/api/v1/samples/lookup', {
        body: { accessionNo },
        signal,
      })
      if (response.status === 404) return null
      if (error !== undefined || data === undefined) throw toApiError(response, error)
      return data.department === department ? data : null
    },
    // A sample registered a moment ago must be found: never serve an old "not found".
    staleTime: 0,
    gcTime: 0,
  })
}

export function lookUpSample(queryClient: QueryClient, department: string, accessionNo: string) {
  return queryClient.fetchQuery(sampleLookupQueryOptions(department, accessionNo))
}

/** `GET /samples/{id}` (internal id from an operation's resource link). */
export async function getSample(id: string): Promise<Sample> {
  const { data, error, response } = await api.GET('/api/v1/samples/{id}', {
    params: { path: { id } },
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

/** `GET /results/{id}` (internal id from an operation's resource link). */
export async function getResult(id: string): Promise<Result> {
  const { data, error, response } = await api.GET('/api/v1/results/{id}', {
    params: { path: { id } },
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

// ---- operations (plan S1.13b): server-issued keys for every create ----

export type Operation = components['schemas']['Operation']
export type OperationKind = Operation['kind']

/**
 * A key is used only if it arrived within this time of being asked for (plan
 * M1.5c, Amendment 4): it then arrives less than 10 s into its 20 s lease, and
 * a save sent with it ends at most 40 s after it was issued, inside another
 * window's 45 s wait.
 */
export const ISSUE_TIMEOUT_MS = 10_000

/** A signal that aborts after `ms` with a TimeoutError: the browser's own, or a timer where it has none. */
function timeoutSignal(ms: number): AbortSignal {
  if (typeof AbortSignal.timeout === 'function') return AbortSignal.timeout(ms)
  const controller = new AbortController()
  setTimeout(
    () => controller.abort(new DOMException('The operation timed out.', 'TimeoutError')),
    ms,
  )
  return controller.signal
}

/** Milliseconds since `start` by both clocks, whichever shows more. */
function elapsedSince(start: { monotonic: number; wall: number }): number {
  return Math.max(performance.now() - start.monotonic, Date.now() - start.wall)
}

/**
 * `POST /operations {kind, department}`: a new key; 409 while an earlier save is unresolved.
 *
 * A request that takes ISSUE_TIMEOUT_MS or longer ends as a NetworkError ("The
 * server could not be reached"), and its key, if one was issued, is never used:
 * the next recovery settles it. The abort timer alone is not the guarantee (a
 * browser may lack it or run it late), so the answer is also refused when the
 * time it took reaches the limit by either the monotonic clock (which can stand
 * still while the computer sleeps) or the wall clock (which can be set back).
 */
export async function issueOperation(kind: OperationKind, department: string): Promise<Operation> {
  const start = { monotonic: performance.now(), wall: Date.now() }
  const signal = timeoutSignal(ISSUE_TIMEOUT_MS)
  let answer
  try {
    answer = await api.POST('/api/v1/operations', { body: { kind, department }, signal })
  } catch (failure) {
    if (signal.aborted || elapsedSince(start) >= ISSUE_TIMEOUT_MS) throw new NetworkError()
    throw failure
  }
  if (elapsedSince(start) >= ISSUE_TIMEOUT_MS) throw new NetworkError()
  const { data, error, response } = answer
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

/** `GET /operations?department=&unacknowledged=true`: the caller's unresolved saves there. */
export async function listOperations(department: string): Promise<Operation[]> {
  const { data, error, response } = await api.GET('/api/v1/operations', {
    params: { query: { department, unacknowledged: true } },
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

/**
 * The longest a check of an operation or an abandon waits for its answer (M1-U2b
 * review round 1, privacy note 6); then it is aborted with a TimeoutError. A
 * timed-out check is no news, and the next one follows WAIT_POLL_MS (2 s) later,
 * so even with every check stalled a 45 s wait (WAIT_CAP_MS) still checks at 2,
 * 14, 26 and 38 s; the cap runs on its own timer and is never delayed by one. A
 * timed-out abandon is "Save status unknown", retried. The final abandon after
 * the cap or the cancel button therefore ends at most 10 s later: the same limit
 * as a key request (ISSUE_TIMEOUT_MS). A longer one, such as a create's 30 s,
 * would keep a form saying "Checking…" for up to 75 s after its wait began. An
 * abandon held behind a create that holds the operation's row lock (each lock
 * wait of a create is limited to 30 s on the server) may time out here first;
 * it is then retried, and the server's answer, not this limit, decides the outcome.
 */
export const OPERATION_TIMEOUT_MS = 10_000

export type LaterSaves = components['schemas']['LaterSaves']
export type LaterSave = components['schemas']['LaterSave']
/** The record a completed save created: its kind, internal id and path (never an accession number). */
export type OperationResource = NonNullable<Operation['resource']>

/**
 * `GET /operations/{key}/later-saves` (M1.6a, Amendment 8): for one of the
 * caller's cancelled saves, their completed saves of the same kind in the same
 * department since it was started, oldest first, at most five, and `more`.
 * Read-only. 404 when the key is not available to the caller (the same body in
 * every case); 409 when the save was not cancelled. Aborted after
 * OPERATION_TIMEOUT_MS, the limit of every other operation read.
 */
export async function listLaterSaves(key: string): Promise<LaterSaves> {
  const { data, error, response } = await api.GET('/api/v1/operations/{key}/later-saves', {
    params: { path: { key } },
    signal: timeoutSignal(OPERATION_TIMEOUT_MS),
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

/**
 * `GET /operations?department=&recentlyAbandoned=true&kind=` (M1.6a, Amendment
 * 8): the caller's saves of one kind in the department that were cancelled in
 * the last 30 minutes on the server's clock, acknowledged or not, oldest first,
 * at most 20. Metadata only. Aborted after OPERATION_TIMEOUT_MS.
 */
export async function listRecentlyAbandoned(
  department: string,
  kind: OperationKind,
): Promise<Operation[]> {
  const { data, error, response } = await api.GET('/api/v1/operations', {
    params: { query: { department, recentlyAbandoned: true, kind } },
    signal: timeoutSignal(OPERATION_TIMEOUT_MS),
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

/** `GET /operations/{key}`; aborted after OPERATION_TIMEOUT_MS. */
export async function getOperation(key: string): Promise<Operation> {
  const { data, error, response } = await api.GET('/api/v1/operations/{key}', {
    params: { path: { key } },
    signal: timeoutSignal(OPERATION_TIMEOUT_MS),
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

/**
 * `POST /operations/{key}/abandon`: ISSUED becomes ABANDONED (final); COMPLETED stays.
 * With `ifInactive` (M1.5b), a save whose window is still trying it (its lease is
 * active on the server's clock) is left as it is and answered ISSUED, `active: true`.
 * Aborted after OPERATION_TIMEOUT_MS. An abandon the server received before the
 * abort may still be applied there; abandoning again is harmless.
 */
export async function abandonOperation(
  key: string,
  options: { ifInactive?: boolean } = {},
): Promise<Operation> {
  const { data, error, response } = await api.POST('/api/v1/operations/{key}/abandon', {
    params: { path: { key }, query: options.ifInactive ? { ifInactive: true } : undefined },
    signal: timeoutSignal(OPERATION_TIMEOUT_MS),
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

/**
 * A heartbeat waits at most this long for its answer, one heartbeat interval
 * (`HEARTBEAT_INTERVAL_MS` in features/forms/heartbeats.ts, which this layer
 * does not import; a test keeps the two equal). With a stalled server the
 * heartbeats then never pile up ahead of the save's own retry.
 */
export const HEARTBEAT_TIMEOUT_MS = 5_000

/**
 * `POST /operations/{key}/heartbeat` (M1.5a): this window is still trying the
 * save, so its lease is renewed for 20 s on the server's clock. 204, no body.
 * Aborted after HEARTBEAT_TIMEOUT_MS (a TimeoutError, ignored by the caller like
 * any heartbeat error). A heartbeat the server received before the abort still
 * renews the lease there.
 */
export async function heartbeatOperation(key: string): Promise<void> {
  const { error, response } = await api.POST('/api/v1/operations/{key}/heartbeat', {
    params: { path: { key } },
    signal: timeoutSignal(HEARTBEAT_TIMEOUT_MS),
  })
  if (error !== undefined || !response.ok) throw toApiError(response, error)
}

/** `POST /operations/{key}/ack`: the outcome has been shown. */
export async function acknowledgeOperation(key: string): Promise<Operation> {
  const { data, error, response } = await api.POST('/api/v1/operations/{key}/ack', {
    params: { path: { key } },
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

/**
 * A save attempt that gets no answer within this time is abandoned and counts
 * as "no answer" (Save status unknown, retried with the same key).
 */
export const SAVE_TIMEOUT_MS = 30_000

/**
 * The abort signal of one save attempt (SAVE_TIMEOUT_MS), in every browser: a
 * timer stands in where `AbortSignal.timeout` is missing (M1.5c), because
 * another window's 45 s wait relies on a save ending within this limit.
 */
export function saveTimeout(): AbortSignal {
  return timeoutSignal(SAVE_TIMEOUT_MS)
}

/** One `POST /samples` attempt with the operation key as Idempotency-Key. Throws ApiError/NetworkError. */
export async function postSample(body: RegisterSampleRequest, key: string): Promise<Sample> {
  const { data, error, response } = await api.POST('/api/v1/samples', {
    params: { header: { 'Idempotency-Key': key } },
    body,
    signal: saveTimeout(),
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

/** One `POST /results` attempt with the operation key as Idempotency-Key. Throws ApiError/NetworkError. */
export async function postResult(body: EnterResultRequest, key: string): Promise<Result> {
  const { data, error, response } = await api.POST('/api/v1/results', {
    params: { header: { 'Idempotency-Key': key } },
    body,
    signal: saveTimeout(),
  })
  if (error !== undefined || data === undefined) throw toApiError(response, error)
  return data
}

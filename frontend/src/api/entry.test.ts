import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { announceSignedIn } from '@/api/identity'
import { clearEntryMemory, entryMemorySize } from '@/features/forms/entryMemory'
import { HEARTBEAT_INTERVAL_MS } from '@/features/forms/heartbeats'
import { saveApi } from '@/features/forms/saveApi'
import { retryDelayMs, SaveFlow, WAIT_POLL_MS, type SaveView } from '@/features/forms/saveFlow'
import { resultFixture, stubEntryBackend } from '@/test/entryBackend'
import {
  jsonResponse,
  problem,
  resetSession,
  sentRequests,
  signIn,
  stubFetch,
} from '@/test/fakeApi'
import { ME_FIXTURES } from '@/test/meFixtures'

import {
  abandonOperation,
  getOperation,
  heartbeatOperation,
  HEARTBEAT_TIMEOUT_MS,
  issueOperation,
  ISSUE_TIMEOUT_MS,
  listLaterSaves,
  listOperations,
  listRecentlyAbandoned,
  OPERATION_TIMEOUT_MS,
  postResult,
  SAVE_TIMEOUT_MS,
  saveTimeout,
  type EnterResultRequest,
  type LaterSaves,
  type Operation,
  type Result,
} from './entry'
import { ApiError, NetworkError } from './problem'

/*
 * The operation calls of plan M1.5c: the heartbeat, the conditional abandon,
 * the 10 s limit on a key request (an abort timer AND an elapsed-time check
 * on two clocks), and the 30 s limit on a create in every browser.
 */

/** The limits the plan sets (Amendment 4, "Timings"); written out so a wrong constant fails. */
const KEY_LIMIT_MS = 10_000
const CREATE_LIMIT_MS = 30_000
/** A heartbeat waits at most one heartbeat interval for its answer (M1-U2a review, privacy note 2). */
const HEARTBEAT_LIMIT_MS = 5_000
/** A check of an operation and an abandon wait at most this long (M1-U2b review round 1, privacy note 6). */
const OPERATION_LIMIT_MS = 10_000

const KEY = '0193b000-0000-7000-8000-0000000000c1'
const OWNER = 'haemchem.entry'
const DEPARTMENT = 'haem-chem'
const SUBJECT = 'Glucose for NPHRL-261118-0001'
const BODY: EnterResultRequest = {
  accessionNo: 'NPHRL-261118-0001',
  department: DEPARTMENT,
  test: 'glucose',
  formSchemaVersion: 1,
  attributes: { value: 7.2 },
}

const OPERATION: Operation = {
  key: KEY,
  kind: 'result',
  department: DEPARTMENT,
  status: 'ISSUED',
  issuedAt: '2026-11-18T12:00:01.000Z',
  resolvedAt: null,
  acknowledgedAt: null,
  statusCode: null,
  resource: null,
  active: true,
}

/**
 * Fake timers and both clocks (`Date`, `performance`), but not `setImmediate`,
 * which the platform's body streams use: a Response is still read without
 * advancing time.
 */
function useTestClock() {
  vi.useFakeTimers({
    toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date', 'performance'],
  })
}

/** The browser's own `AbortSignal.timeout`, run on the test's clock (Node's ignores fake timers). */
function browserTimeoutOnTestClock() {
  return vi.spyOn(AbortSignal, 'timeout').mockImplementation((ms: number) => {
    const controller = new AbortController()
    setTimeout(
      () => controller.abort(new DOMException('The operation timed out.', 'TimeoutError')),
      ms,
    )
    return controller.signal
  })
}

/** An abort timer that never fires: a browser that ran it late, or not at all. */
function abortTimerDisabled() {
  return vi.spyOn(AbortSignal, 'timeout').mockImplementation(() => new AbortController().signal)
}

const restore: (() => void)[] = []

/** A browser without `AbortSignal.timeout`. */
function withoutAbortSignalTimeout() {
  const original = Object.getOwnPropertyDescriptor(AbortSignal, 'timeout')!
  Object.defineProperty(AbortSignal, 'timeout', {
    value: undefined,
    configurable: true,
    writable: true,
  })
  restore.push(() => Object.defineProperty(AbortSignal, 'timeout', original))
}

/**
 * A fetch that answers only when released, and rejects with the signal's
 * reason when its request is aborted, as a browser's fetch does.
 */
function heldFetch(answer: () => Response) {
  const releases: (() => void)[] = []
  const fetch = stubFetch(
    (request) =>
      new Promise<Response>((resolve, reject) => {
        request.signal.addEventListener('abort', () => reject(request.signal.reason))
        releases.push(() => resolve(answer()))
      }),
  )
  return { fetch, release: () => releases.shift()?.() }
}

/** Follows a promise without awaiting it, so a test can see whether it has settled yet. */
function track<T>(promise: Promise<T>) {
  const state: { settled: boolean; value?: T; error?: unknown } = { settled: false }
  promise.then(
    (value) => Object.assign(state, { settled: true, value }),
    (error: unknown) => Object.assign(state, { settled: true, error }),
  )
  return state
}

/** Let every pending promise chain settle (no time passes). */
async function settle() {
  for (let round = 0; round < 5; round += 1) await vi.advanceTimersByTimeAsync(0)
}

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  for (const undo of restore.splice(0)) undo()
})

describe('heartbeatOperation (M1.5c)', () => {
  it('posts to the key’s heartbeat path with no body and resolves on the 204', async () => {
    const fetch = stubFetch(() => new Response(null, { status: 204 }))
    await expect(heartbeatOperation(KEY)).resolves.toBeUndefined()
    const [request] = sentRequests(fetch)
    expect(request!.method).toBe('POST')
    const url = new URL(request!.url)
    expect(url.pathname).toBe(`/api/v1/operations/${KEY}/heartbeat`)
    expect(url.search).toBe('')
    expect(await request!.text()).toBe('')
  })

  it('an error answer is an ApiError (the caller ignores it)', async () => {
    stubFetch(() => jsonResponse(404, problem(404, 'Not Found')))
    await expect(heartbeatOperation(KEY)).rejects.toMatchObject({ status: 404 })
    await expect(heartbeatOperation(KEY)).rejects.toBeInstanceOf(ApiError)
  })
})

describe('heartbeatOperation: a 5 s limit, so heartbeats never queue up behind a stalled server', () => {
  it('the limit is 5 s, the heartbeat interval', () => {
    expect(HEARTBEAT_TIMEOUT_MS).toBe(HEARTBEAT_LIMIT_MS)
    expect(HEARTBEAT_TIMEOUT_MS).toBe(HEARTBEAT_INTERVAL_MS)
  })

  it('uses AbortSignal.timeout with 5 s where the browser has it', async () => {
    const timeout = vi.spyOn(AbortSignal, 'timeout')
    stubFetch(() => new Response(null, { status: 204 }))
    await heartbeatOperation(KEY)
    expect(timeout).toHaveBeenCalledWith(HEARTBEAT_LIMIT_MS)
  })

  it.each([
    ['the browser’s AbortSignal.timeout', browserTimeoutOnTestClock],
    ['the fallback timer, where AbortSignal.timeout is missing', withoutAbortSignalTimeout],
  ])('a heartbeat left unanswered is aborted at 5 s, not before, by %s', async (_, timer) => {
    useTestClock()
    timer()
    const { fetch } = heldFetch(() => new Response(null, { status: 204 }))
    const beating = track(heartbeatOperation(KEY))
    await vi.advanceTimersByTimeAsync(HEARTBEAT_LIMIT_MS - 1)
    expect(beating.settled).toBe(false)
    expect(sentRequests(fetch)[0]!.signal.aborted).toBe(false)
    await vi.advanceTimersByTimeAsync(1)
    await settle()
    expect(sentRequests(fetch)[0]!.signal.aborted).toBe(true)
    expect(beating.settled).toBe(true)
    expect(beating.error).toMatchObject({ name: 'TimeoutError' })
    expect(sentRequests(fetch)).toHaveLength(1)
  })
})

describe('abandonOperation (M1.5c)', () => {
  it('sends ifInactive=true only when asked', async () => {
    const fetch = stubFetch(() => jsonResponse(200, { ...OPERATION, status: 'ABANDONED' }))
    await abandonOperation(KEY)
    await abandonOperation(KEY, { ifInactive: false })
    await abandonOperation(KEY, { ifInactive: true })
    const urls = sentRequests(fetch).map((request) => new URL(request.url))
    expect(urls.map((url) => url.pathname)).toEqual([
      `/api/v1/operations/${KEY}/abandon`,
      `/api/v1/operations/${KEY}/abandon`,
      `/api/v1/operations/${KEY}/abandon`,
    ])
    expect(urls.map((url) => url.search)).toEqual(['', '', '?ifInactive=true'])
  })

  it('answers the operation as the server left it (ISSUED and active for a save still being tried)', async () => {
    stubFetch(() => jsonResponse(200, OPERATION))
    await expect(abandonOperation(KEY, { ifInactive: true })).resolves.toEqual(OPERATION)
  })
})

describe('getOperation and abandonOperation: a 10 s limit, so a stalled server never holds a form (M1-U2b review round 1, privacy note 6)', () => {
  const calls: [string, () => Promise<Operation>][] = [
    ['a check (GET)', () => getOperation(KEY)],
    ['an unconditional abandon', () => abandonOperation(KEY)],
    ['a conditional abandon', () => abandonOperation(KEY, { ifInactive: true })],
  ]

  it('the limit is 10 s', () => {
    expect(OPERATION_TIMEOUT_MS).toBe(OPERATION_LIMIT_MS)
  })

  it.each(calls)(
    '%s uses AbortSignal.timeout with 10 s where the browser has it',
    async (_, call) => {
      const timeout = vi.spyOn(AbortSignal, 'timeout')
      stubFetch(() => jsonResponse(200, OPERATION))
      await call()
      expect(timeout).toHaveBeenCalledWith(OPERATION_LIMIT_MS)
    },
  )

  describe.each([
    ['the browser’s AbortSignal.timeout', browserTimeoutOnTestClock],
    ['the fallback timer, where AbortSignal.timeout is missing', withoutAbortSignalTimeout],
  ])('aborted by %s', (_, timer) => {
    it.each(calls)('%s left unanswered is aborted at 10 s, not before', async (__, call) => {
      useTestClock()
      timer()
      const { fetch } = heldFetch(() => jsonResponse(200, OPERATION))
      const running = track(call())
      await vi.advanceTimersByTimeAsync(OPERATION_LIMIT_MS - 1)
      expect(running.settled).toBe(false)
      expect(sentRequests(fetch)[0]!.signal.aborted).toBe(false)
      await vi.advanceTimersByTimeAsync(1)
      await settle()
      expect(sentRequests(fetch)[0]!.signal.aborted).toBe(true)
      expect(running.settled).toBe(true)
      // Not an answer: a check counts it as no news, an abandon as "Save status unknown".
      expect(running.error).toMatchObject({ name: 'TimeoutError' })
      expect(running.error).not.toBeInstanceOf(ApiError)
      expect(sentRequests(fetch)).toHaveLength(1)
    })
  })
})

describe('issueOperation: a key is used only if it arrived within ISSUE_TIMEOUT_MS (M1.5c)', () => {
  const issued = () => jsonResponse(201, OPERATION)

  it('the limits are 10 s for a key and 30 s for a create', () => {
    expect(ISSUE_TIMEOUT_MS).toBe(KEY_LIMIT_MS)
    expect(SAVE_TIMEOUT_MS).toBe(CREATE_LIMIT_MS)
  })

  it('a key answered within the limit is used', async () => {
    useTestClock()
    browserTimeoutOnTestClock()
    const { release } = heldFetch(issued)
    const issuing = track(issueOperation('result', DEPARTMENT))
    await vi.advanceTimersByTimeAsync(KEY_LIMIT_MS - 1)
    release()
    await settle()
    expect(issuing).toEqual({ settled: true, value: OPERATION })
  })

  it.each([
    ['the browser’s AbortSignal.timeout', browserTimeoutOnTestClock],
    ['the fallback timer, where AbortSignal.timeout is missing', withoutAbortSignalTimeout],
  ])(
    'the request is aborted at 10 s by %s and ends as a NetworkError; nothing else is sent',
    async (_, timer) => {
      useTestClock()
      timer()
      const { fetch } = heldFetch(issued)
      const issuing = track(issueOperation('result', DEPARTMENT))
      await vi.advanceTimersByTimeAsync(KEY_LIMIT_MS - 1)
      expect(issuing.settled).toBe(false)
      await vi.advanceTimersByTimeAsync(1)
      await settle()
      expect(issuing.settled).toBe(true)
      expect(issuing.error).toBeInstanceOf(NetworkError)
      expect(sentRequests(fetch).map((request) => new URL(request.url).pathname)).toEqual([
        '/api/v1/operations',
      ])
    },
  )

  it('an answer released at the deadline with the abort timer disabled is refused by the elapsed-time check', async () => {
    useTestClock()
    abortTimerDisabled()
    const { release } = heldFetch(issued)
    const issuing = track(issueOperation('result', DEPARTMENT))
    await vi.advanceTimersByTimeAsync(KEY_LIMIT_MS)
    release()
    await settle()
    expect(issuing.settled).toBe(true)
    expect(issuing.error).toBeInstanceOf(NetworkError)
  })

  it('without AbortSignal.timeout, a late answer is refused by the elapsed-time check too', async () => {
    withoutAbortSignalTimeout()
    let monotonic = 1_000
    let wall = Date.UTC(2026, 11, 4, 14, 0)
    vi.spyOn(performance, 'now').mockImplementation(() => monotonic)
    vi.spyOn(Date, 'now').mockImplementation(() => wall)
    const { fetch, release } = heldFetch(issued)
    const issuing = issueOperation('result', DEPARTMENT)
    await vi.waitFor(() => expect(fetch).toHaveBeenCalledTimes(1))
    monotonic += KEY_LIMIT_MS
    wall += KEY_LIMIT_MS
    release()
    await expect(issuing).rejects.toBeInstanceOf(NetworkError)
  })

  it.each([
    // A computer that slept: the monotonic clock stood still, the wall clock went on.
    ['only the wall clock passed the deadline (the monotonic clock stood still)', 0, KEY_LIMIT_MS],
    // A wall clock set back: only the monotonic clock shows the time that passed.
    [
      'only the monotonic clock passed the deadline (the wall clock was set back)',
      KEY_LIMIT_MS,
      -3_600_000,
    ],
  ])('the answer is refused when %s', async (_, monotonicStep, wallStep) => {
    abortTimerDisabled()
    let monotonic = 1_000
    let wall = Date.UTC(2026, 11, 4, 14, 0)
    vi.spyOn(performance, 'now').mockImplementation(() => monotonic)
    vi.spyOn(Date, 'now').mockImplementation(() => wall)
    const { fetch, release } = heldFetch(issued)
    const issuing = issueOperation('result', DEPARTMENT)
    await vi.waitFor(() => expect(fetch).toHaveBeenCalledTimes(1))
    monotonic += monotonicStep
    wall += wallStep
    release()
    await expect(issuing).rejects.toBeInstanceOf(NetworkError)
  })

  it('both clocks just under the deadline: the key is used', async () => {
    abortTimerDisabled()
    let monotonic = 1_000
    let wall = Date.UTC(2026, 11, 4, 14, 0)
    vi.spyOn(performance, 'now').mockImplementation(() => monotonic)
    vi.spyOn(Date, 'now').mockImplementation(() => wall)
    const { fetch, release } = heldFetch(issued)
    const issuing = issueOperation('result', DEPARTMENT)
    await vi.waitFor(() => expect(fetch).toHaveBeenCalledTimes(1))
    monotonic += KEY_LIMIT_MS - 1
    wall += KEY_LIMIT_MS - 1
    release()
    await expect(issuing).resolves.toEqual(OPERATION)
  })
})

describe('saveTimeout: the 30 s limit on a create exists in every browser (M1.5c)', () => {
  it('uses AbortSignal.timeout with 30 s where the browser has it', () => {
    const timeout = vi.spyOn(AbortSignal, 'timeout')
    saveTimeout()
    expect(timeout).toHaveBeenCalledWith(CREATE_LIMIT_MS)
  })

  it('with AbortSignal.timeout removed, a create is still aborted at 30 s', async () => {
    useTestClock()
    withoutAbortSignalTimeout()
    const signal = saveTimeout()
    expect(signal).toBeInstanceOf(AbortSignal)
    const { fetch } = heldFetch(() => jsonResponse(201, {}))
    const creating = track(postResult(BODY, KEY))
    await vi.advanceTimersByTimeAsync(CREATE_LIMIT_MS - 1)
    expect(creating.settled).toBe(false)
    expect(signal?.aborted).toBe(false)
    await vi.advanceTimersByTimeAsync(1)
    await settle()
    expect(signal?.aborted).toBe(true)
    expect(creating.settled).toBe(true)
    // As a browser's own time-out: not an answer, so the save stays "Save status unknown".
    expect(creating.error).toMatchObject({ name: 'TimeoutError' })
    expect(creating.error).not.toBeInstanceOf(ApiError)
    expect(sentRequests(fetch)[0]!.headers.get('Idempotency-Key')).toBe(KEY)
  })
})

describe('SaveFlow with the real API adapter: a key that came too late (M1.5c)', () => {
  type Saved = Result
  beforeEach(() => {
    useTestClock()
    resetSession()
    clearEntryMemory()
  })
  afterEach(() => {
    resetSession()
    clearEntryMemory()
  })

  function start() {
    const backend = stubEntryBackend({ me: ME_FIXTURES[OWNER] })
    signIn(`test-token-${OWNER}`)
    announceSignedIn(OWNER)
    const views: SaveView<Saved>[] = []
    const notSaved: { error: unknown; subject: string | null }[] = []
    const saved: unknown[] = []
    const restored: unknown[] = []
    const flow = new SaveFlow<EnterResultRequest, { form: string }, Saved>({
      owner: OWNER,
      kind: 'result',
      department: DEPARTMENT,
      api: saveApi.result(DEPARTMENT),
      onChange: (view) => views.push(view),
      onRestore: (snapshot) => restored.push(snapshot),
      onSaved: (data) => saved.push(data),
      onNotSaved: (error, subject) => notSaved.push({ error, subject }),
    })
    return { backend, flow, views, notSaved, saved, restored }
  }

  /** The stubbed fetch, made to reject on abort as a browser's does. */
  function abortable(backend: ReturnType<typeof stubEntryBackend>) {
    const inner = backend.fetch
    stubFetch(
      (request) =>
        new Promise<Response>((resolve, reject) => {
          request.signal.addEventListener('abort', () => reject(request.signal.reason))
          Promise.resolve(inner(request)).then(resolve, reject)
        }),
    )
  }

  it('a key answered after the deadline is never kept, heartbeated or used; "Not saved"; the next press recovers', async () => {
    abortTimerDisabled()
    const { backend, flow, notSaved, saved, restored } = start()
    flow.start()
    await settle()
    expect(flow.view).toMatchObject({ phase: 'idle', locked: false })

    backend.network.issue = ['hold']
    flow.submit(BODY, { form: 'typed values' }, SUBJECT)
    await settle()
    expect(flow.view).toMatchObject({ phase: 'saving', locked: true })
    await vi.advanceTimersByTimeAsync(KEY_LIMIT_MS)
    backend.release()
    await settle()

    // The server issued the key, but too late: this window never uses it.
    const [late] = backend.operations.operations()
    expect(late).toMatchObject({ status: 'ISSUED' })
    expect(flow.view).toMatchObject({ phase: 'not-saved', locked: false, subject: SUBJECT })
    expect(notSaved).toHaveLength(1)
    expect(notSaved[0]!.subject).toBe(SUBJECT)
    expect(notSaved[0]!.error).toBeInstanceOf(NetworkError)
    // The typed values stay in the form: nothing restored over them, nothing reported saved.
    expect(saved).toEqual([])
    expect(restored).toEqual([])
    expect(entryMemorySize().pending).toBe(0)
    await vi.advanceTimersByTimeAsync(60_000)
    expect(backend.heartbeats).toEqual([])
    expect(backend.creates).toEqual([])

    // The next press is refused a key while the late one is unresolved, and recovery settles it.
    // Changed in M1.5d (a named deviation: this test was written in M1.5c, after M1.5d's list of
    // twelve was fixed): as the M1.5c step says, the issued operation is "waited for until its
    // lease lapses, then abandoned". Its lease (from 10 s) lapsed at 30 s, so the conditional
    // abandon settles it at once, and no unconditional abandon is ever sent.
    const before = backend.calls.length
    flow.submit(BODY, { form: 'typed values' }, SUBJECT)
    await settle()
    expect(backend.calls.slice(before)).toEqual(['issue', 'list', 'abandon', 'ack'])
    const abandons = () =>
      sentRequests(backend.fetch)
        .map((request) => new URL(request.url))
        .filter((url) => url.pathname.endsWith('/abandon'))
    expect(abandons().map((url) => [url.pathname, url.search])).toEqual([
      [`/api/v1/operations/${late!.key}/abandon`, '?ifInactive=true'],
    ])
    expect(flow.view).toMatchObject({
      phase: 'not-saved',
      locked: false,
      subject: SUBJECT,
      earlier: [{ key: late!.key, status: 'abandoned' }],
    })
    expect(backend.operations.operations()[0]).toMatchObject({ status: 'ABANDONED' })

    // The user saves again, once.
    flow.submit(BODY, { form: 'typed values' }, SUBJECT)
    await settle()
    expect(flow.view).toMatchObject({ phase: 'saved', locked: false })
    expect(backend.results).toHaveLength(1)
    expect(backend.creates).toHaveLength(1)
    expect(backend.creates[0]!.key).not.toBe(late!.key)
    expect(backend.heartbeats).not.toContain(late!.key)
    expect(backend.heartbeats).toEqual([backend.creates[0]!.key])
    // No unconditional abandon in this scenario, not even past the 45 s cap of a wait.
    await vi.advanceTimersByTimeAsync(60_000)
    expect(abandons().filter((url) => url.search !== '?ifInactive=true')).toEqual([])
    expect(abandons()).toHaveLength(1)
    flow.dispose()
  })

  it('a 409 answered after the deadline is a NetworkError: "Not saved", values kept, no abandon on that press; the next press recovers', async () => {
    abortTimerDisabled()
    const { backend, flow, notSaved, saved, restored } = start()
    flow.start()
    await settle()
    expect(flow.view).toMatchObject({ phase: 'idle', locked: false })
    // Another session of the same user holds an unresolved save, so the key request is refused (409).
    const other = (backend.operations.issue(OWNER, 'result', DEPARTMENT).body as Operation).key

    backend.network.issue = ['hold']
    const before = backend.calls.length
    flow.submit(BODY, { form: 'typed values' }, SUBJECT)
    await settle()
    await vi.advanceTimersByTimeAsync(KEY_LIMIT_MS)
    backend.release()
    await settle()

    // The refusal came too late to be trusted as an answer: no answer at all, so no recovery on this press.
    expect(flow.view).toMatchObject({
      phase: 'not-saved',
      locked: false,
      subject: SUBJECT,
      refused: false,
      earlier: [],
    })
    expect(notSaved).toHaveLength(1)
    expect(notSaved[0]!.subject).toBe(SUBJECT)
    expect(notSaved[0]!.error).toBeInstanceOf(NetworkError)
    expect(notSaved[0]!.error).not.toBeInstanceOf(ApiError)
    // The typed values stay in the form: nothing restored over them, nothing reported saved.
    expect(saved).toEqual([])
    expect(restored).toEqual([])
    expect(entryMemorySize().pending).toBe(0)
    await vi.advanceTimersByTimeAsync(60_000)
    expect(backend.calls.slice(before)).toEqual(['issue'])
    expect(backend.operations.operations()).toMatchObject([{ key: other, status: 'ISSUED' }])
    expect(backend.creates).toEqual([])
    expect(backend.heartbeats).toEqual([])

    // The next press is refused in time, and recovery settles the other session's save
    // (its window stopped long ago: its lease has lapsed).
    const next = backend.calls.length
    flow.submit(BODY, { form: 'typed values' }, SUBJECT)
    await settle()
    expect(backend.calls.slice(next)).toEqual(['issue', 'list', 'abandon', 'ack'])
    expect(flow.view).toMatchObject({
      phase: 'not-saved',
      locked: false,
      subject: SUBJECT,
      refused: true,
      earlier: [{ key: other, status: 'abandoned' }],
    })
    expect(notSaved).toHaveLength(2)
    expect(notSaved[1]!.error).toBeInstanceOf(ApiError)
    expect(backend.operations.operations()[0]).toMatchObject({ key: other, status: 'ABANDONED' })

    // The user saves again, once.
    flow.submit(BODY, { form: 'typed values' }, SUBJECT)
    await settle()
    expect(flow.view).toMatchObject({ phase: 'saved', locked: false })
    expect(backend.results).toHaveLength(1)
    expect(backend.creates).toHaveLength(1)
    expect(backend.creates[0]!.key).not.toBe(other)
    expect(saved).toHaveLength(1)
    expect(restored).toEqual([])
    flow.dispose()
  })

  /**
   * Heartbeats that get no answer (a stalled server): each is recorded and
   * rejects only when its request is aborted. Every other request goes to the backend.
   */
  function heartbeatsUnanswered(backend: ReturnType<typeof stubEntryBackend>) {
    const inner = backend.fetch
    const sent: { aborted: boolean }[] = []
    stubFetch((request) => {
      if (!new URL(request.url).pathname.endsWith('/heartbeat')) return inner(request)
      const heartbeat = { aborted: false }
      sent.push(heartbeat)
      return new Promise<Response>((_, reject) => {
        request.signal.addEventListener('abort', () => {
          heartbeat.aborted = true
          reject(request.signal.reason)
        })
      })
    })
    return sent
  }

  it('a heartbeat left unanswered is aborted at 5 s, ignored without changing the view, and the next tick still sends one', async () => {
    browserTimeoutOnTestClock()
    const { backend, flow, views, notSaved, saved } = start()
    const sent = heartbeatsUnanswered(backend)
    flow.start()
    await settle()
    backend.network.create = ['hold']
    flow.submit(BODY, { form: 'typed values' }, SUBJECT)
    await settle()
    expect(flow.view).toMatchObject({ phase: 'saving', locked: true })
    // The heartbeat sent as the key arrived.
    expect(sent).toEqual([{ aborted: false }])
    const shown = views.length

    await vi.advanceTimersByTimeAsync(HEARTBEAT_LIMIT_MS - 1)
    expect(sent).toEqual([{ aborted: false }])
    await vi.advanceTimersByTimeAsync(1)
    await settle()
    // Aborted at 5 s; the tick at 5 s sent the next one all the same.
    expect(sent).toEqual([{ aborted: true }, { aborted: false }])
    expect(views.length).toBe(shown)
    expect(flow.view).toMatchObject({ phase: 'saving', locked: true })

    await vi.advanceTimersByTimeAsync(HEARTBEAT_LIMIT_MS)
    await settle()
    expect(sent).toEqual([{ aborted: true }, { aborted: true }, { aborted: false }])
    expect(views.length).toBe(shown)
    expect(notSaved).toEqual([])

    // The save itself decides the outcome.
    backend.release()
    await settle()
    expect(flow.view).toMatchObject({ phase: 'saved', locked: false })
    expect(saved).toHaveLength(1)
    expect(backend.results).toHaveLength(1)
    flow.dispose()
  })

  it('a key request aborted at 10 s sends no create and no heartbeat, and keeps nothing', async () => {
    browserTimeoutOnTestClock()
    const { backend, flow, notSaved } = start()
    abortable(backend)
    flow.start()
    await settle()
    backend.network.issue = ['hold']
    flow.submit(BODY, { form: 'typed values' }, SUBJECT)
    await settle()
    await vi.advanceTimersByTimeAsync(KEY_LIMIT_MS - 1)
    expect(flow.view).toMatchObject({ phase: 'saving', locked: true })
    await vi.advanceTimersByTimeAsync(1)
    await settle()
    expect(flow.view).toMatchObject({ phase: 'not-saved', locked: false, subject: SUBJECT })
    expect(notSaved.map((outcome) => outcome.error)).toEqual([expect.any(NetworkError)])
    expect(entryMemorySize().pending).toBe(0)
    await vi.advanceTimersByTimeAsync(60_000)
    expect(backend.creates).toEqual([])
    expect(backend.heartbeats).toEqual([])
    flow.dispose()
  })

  /**
   * Requests that get no answer (a stalled server) while `stalled` says so: each
   * is recorded and rejects only when its request is aborted. Every other
   * request goes to the backend.
   */
  function stallWhere(
    backend: ReturnType<typeof stubEntryBackend>,
    stalled: (request: Request) => boolean,
  ) {
    const inner = backend.fetch
    const sent: { aborted: boolean }[] = []
    stubFetch((request) => {
      if (!stalled(request)) return inner(request)
      const entry = { aborted: false }
      sent.push(entry)
      return new Promise<Response>((_, reject) => {
        request.signal.addEventListener('abort', () => {
          entry.aborted = true
          reject(request.signal.reason)
        })
      })
    })
    return sent
  }

  /** The abandons that reached the backend, by their query: conditional or not. */
  function abandonsReceived(backend: ReturnType<typeof stubEntryBackend>) {
    return sentRequests(backend.fetch)
      .map((request) => new URL(request.url))
      .filter((url) => url.pathname.endsWith('/abandon'))
      .map((url) => url.search)
  }

  it('a check left unanswered is aborted at 10 s and counts as no news; the next check follows 2 s later (M1-U2b review round 1, privacy note 6)', async () => {
    browserTimeoutOnTestClock()
    const { backend, flow, notSaved, saved, restored } = start()
    // Another window of this user is still sending a result: its lease is fresh.
    const other = (backend.operations.issue(OWNER, 'result', DEPARTMENT).body as Operation).key
    const checks = stallWhere(
      backend,
      (request) =>
        request.method === 'GET' && new URL(request.url).pathname === `/api/v1/operations/${other}`,
    )
    flow.start()
    await settle()
    expect(flow.view).toMatchObject({ phase: 'waiting', waitingFor: { key: other } })

    await vi.advanceTimersByTimeAsync(WAIT_POLL_MS)
    await settle()
    expect(checks).toEqual([{ aborted: false }])
    await vi.advanceTimersByTimeAsync(OPERATION_LIMIT_MS - 1)
    expect(checks).toEqual([{ aborted: false }])
    await vi.advanceTimersByTimeAsync(1)
    await settle()
    expect(checks).toEqual([{ aborted: true }])
    expect(flow.view).toMatchObject({ phase: 'waiting', locked: true, waitingFor: { key: other } })

    // No news: the next check 2 s after the aborted one.
    await vi.advanceTimersByTimeAsync(WAIT_POLL_MS - 1)
    expect(checks).toHaveLength(1)
    await vi.advanceTimersByTimeAsync(1)
    await settle()
    expect(checks).toEqual([{ aborted: true }, { aborted: false }])
    expect(flow.view).toMatchObject({ phase: 'waiting', locked: true })
    expect(notSaved).toEqual([])
    expect(saved).toEqual([])
    expect(restored).toEqual([])
    flow.dispose()
  })

  it('a final abandon left unanswered ends at 10 s as "Save status unknown"; its retry abandons at once, without waiting again (M1-U2b review round 1, privacy note 6)', async () => {
    browserTimeoutOnTestClock()
    const { backend, flow, views } = start()
    const other = (backend.operations.issue(OWNER, 'result', DEPARTMENT).body as Operation).key
    let stall = true
    const finals = stallWhere(backend, (request) => {
      const url = new URL(request.url)
      return (
        stall &&
        request.method === 'POST' &&
        url.pathname === `/api/v1/operations/${other}/abandon` &&
        url.search === ''
      )
    })
    flow.start()
    await settle()
    expect(flow.view).toMatchObject({ phase: 'waiting', waitingFor: { key: other } })
    await vi.advanceTimersByTimeAsync(3_000)
    await settle()

    flow.cancelEarlier()
    await settle()
    expect(finals).toEqual([{ aborted: false }])
    // No longer waiting: the waiting line and its button are not offered while the abandon runs.
    expect(flow.view).toMatchObject({ phase: 'checking', locked: true, waitingFor: null })
    await vi.advanceTimersByTimeAsync(OPERATION_LIMIT_MS - 1)
    expect(flow.view).toMatchObject({ phase: 'checking', locked: true })
    await vi.advanceTimersByTimeAsync(1)
    await settle()
    expect(finals).toEqual([{ aborted: true }])
    expect(flow.view).toMatchObject({ phase: 'unknown', locked: true })

    const before = views.length
    stall = false
    await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))
    await settle()
    expect(flow.view).toMatchObject({
      phase: 'idle',
      locked: false,
      earlier: [{ key: other, status: 'abandoned' }],
    })
    expect(views.slice(before).map((view) => view.phase)).not.toContain('waiting')
    // The conditional abandon at the start, then only the retry's unconditional one.
    expect(abandonsReceived(backend)).toEqual(['?ifInactive=true', ''])
    expect(finals).toHaveLength(1)
    expect(backend.operations.operations()[0]).toMatchObject({ key: other, status: 'ABANDONED' })
    expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull()
    flow.dispose()
  })
})

/*
 * Plan M1.6b (Amendment 8): the two reads of the check before a save that
 * follows an earlier save that was not made. The later saves of an anchor and
 * the recently cancelled saves of one kind, each with the 10 s limit of every
 * other operation read. Synthetic values only.
 */
const LATER: LaterSaves = {
  saves: [
    {
      savedAt: '2026-11-18T14:41:00Z',
      resource: {
        kind: 'result',
        id: '0193a1b2-0000-7000-8000-0000000000aa',
        href: '/api/v1/results/0193a1b2-0000-7000-8000-0000000000aa',
      },
    },
    { savedAt: '2026-11-18T14:42:00Z', resource: null },
  ],
  more: false,
}

describe('listLaterSaves and listRecentlyAbandoned (M1.6b, Amendment 8)', () => {
  it('listLaterSaves asks for one key’s later saves, with nothing else in the URL, and answers them as sent', async () => {
    const fetch = stubFetch(() => jsonResponse(200, LATER))
    await expect(listLaterSaves(KEY)).resolves.toEqual(LATER)
    const [request] = sentRequests(fetch)
    expect(request!.method).toBe('GET')
    const url = new URL(request!.url)
    expect(url.pathname).toBe(`/api/v1/operations/${KEY}/later-saves`)
    expect(url.search).toBe('')
  })

  it('listRecentlyAbandoned asks for one kind’s recently cancelled saves in the department, not the unresolved list', async () => {
    const abandoned = {
      ...OPERATION,
      status: 'ABANDONED',
      acknowledgedAt: '2026-11-18T12:00:03.000Z',
    }
    const fetch = stubFetch(() => jsonResponse(200, [abandoned]))
    await expect(listRecentlyAbandoned(DEPARTMENT, 'result')).resolves.toEqual([abandoned])
    const url = new URL(sentRequests(fetch)[0]!.url)
    expect(url.pathname).toBe('/api/v1/operations')
    expect(Object.fromEntries(url.searchParams)).toEqual({
      department: DEPARTMENT,
      recentlyAbandoned: 'true',
      kind: 'result',
    })
  })

  it('the unresolved list is asked as before: the department and unacknowledged=true, no kind', async () => {
    const fetch = stubFetch(() => jsonResponse(200, []))
    await listOperations(DEPARTMENT)
    const url = new URL(sentRequests(fetch)[0]!.url)
    expect(Object.fromEntries(url.searchParams)).toEqual({
      department: DEPARTMENT,
      unacknowledged: 'true',
    })
  })

  it.each([
    [404, 'Not Found'],
    [409, 'Save not cancelled'],
  ])('a %i answer of the later saves is an ApiError with its status', async (status, title) => {
    stubFetch(() => jsonResponse(status, problem(status, title)))
    await expect(listLaterSaves(KEY)).rejects.toBeInstanceOf(ApiError)
    await expect(listLaterSaves(KEY)).rejects.toMatchObject({ status })
  })

  it('a refused recently cancelled list is an ApiError with its status', async () => {
    stubFetch(() => jsonResponse(404, problem(404, 'Not Found')))
    await expect(listRecentlyAbandoned(DEPARTMENT, 'qc_run')).rejects.toMatchObject({ status: 404 })
  })

  it.each([
    ['sample', () => saveApi.sample(DEPARTMENT)],
    ['result', () => saveApi.result(DEPARTMENT)],
    ['qc_run', () => saveApi.qcRun(DEPARTMENT)],
    ['qc_corrective_action', () => saveApi.qcCorrectiveAction(DEPARTMENT)],
  ] as const)(
    'the %s form asks for its own kind’s recently cancelled saves and the later saves of the key it is given',
    async (kind, surface) => {
      const fetch = stubFetch((request) =>
        new URL(request.url).pathname.endsWith('/later-saves')
          ? jsonResponse(200, { saves: [], more: false })
          : jsonResponse(200, []),
      )
      const api = surface()
      await api.recentlyAbandoned!()
      await api.laterSaves!(KEY)
      const [recent, later] = sentRequests(fetch).map((request) => new URL(request.url))
      expect(recent!.searchParams.get('kind')).toBe(kind)
      expect(recent!.searchParams.get('department')).toBe(DEPARTMENT)
      expect(later!.pathname).toBe(`/api/v1/operations/${KEY}/later-saves`)
    },
  )

  it('a listed save’s record is read only through its own kind’s record GET', async () => {
    const fetch = stubFetch(() => jsonResponse(200, resultFixture()))
    const resource = LATER.saves[0]!.resource!
    await expect(saveApi.result(DEPARTMENT).fetchRecord!(resource)).resolves.toMatchObject({
      id: resource.id,
    })
    // A resource of another kind is not this form's record: nothing is asked.
    await expect(saveApi.sample(DEPARTMENT).fetchRecord!(resource)).resolves.toBeNull()
    expect(sentRequests(fetch).map((request) => new URL(request.url).pathname)).toEqual([
      `/api/v1/results/${resource.id}`,
    ])
  })
})

describe('the check’s two reads: a 10 s limit, so a stalled server never holds a form (M1.6b)', () => {
  const calls: [string, () => Promise<unknown>][] = [
    ['the later saves', () => listLaterSaves(KEY)],
    ['the recently cancelled list', () => listRecentlyAbandoned(DEPARTMENT, 'result')],
  ]

  it.each(calls)(
    '%s uses AbortSignal.timeout with 10 s where the browser has it',
    async (_, call) => {
      const timeout = vi.spyOn(AbortSignal, 'timeout')
      stubFetch(() => jsonResponse(200, { saves: [], more: false }))
      await call()
      expect(timeout).toHaveBeenCalledWith(OPERATION_LIMIT_MS)
    },
  )

  describe.each([
    ['the browser’s AbortSignal.timeout', browserTimeoutOnTestClock],
    ['the fallback timer, where AbortSignal.timeout is missing', withoutAbortSignalTimeout],
  ])('aborted by %s', (_, timer) => {
    it.each(calls)('%s left unanswered is aborted at 10 s, not before', async (__, call) => {
      useTestClock()
      timer()
      const { fetch } = heldFetch(() => jsonResponse(200, { saves: [], more: false }))
      const running = track(call())
      await vi.advanceTimersByTimeAsync(OPERATION_LIMIT_MS - 1)
      expect(running.settled).toBe(false)
      expect(sentRequests(fetch)[0]!.signal.aborted).toBe(false)
      await vi.advanceTimersByTimeAsync(1)
      await settle()
      expect(sentRequests(fetch)[0]!.signal.aborted).toBe(true)
      expect(running.settled).toBe(true)
      // Not an answer: the check shows its "could not check" choices, with "Try again".
      expect(running.error).toMatchObject({ name: 'TimeoutError' })
      expect(running.error).not.toBeInstanceOf(ApiError)
      expect(sentRequests(fetch)).toHaveLength(1)
    })
  })
})

describe('SaveFlow with the real API adapter: the check (M1.6b, Amendment 8)', () => {
  beforeEach(() => {
    useTestClock()
    resetSession()
    clearEntryMemory()
  })
  afterEach(() => {
    resetSession()
    clearEntryMemory()
  })

  it('a reload after a cancellation lists what was saved since, through the HTTP routes; discarding sends no save', async () => {
    const backend = stubEntryBackend({ me: ME_FIXTURES[OWNER] })
    signIn(`test-token-${OWNER}`)
    announceSignedIn(OWNER)
    // Before the reload: this save was cancelled from another window and acknowledged there...
    const anchor = backend.operations.issue(OWNER, 'result', DEPARTMENT).body as Operation
    backend.operations.abandon(OWNER, anchor.key)
    backend.operations.ack(OWNER, anchor.key)
    // ...and the other window then saved the result.
    const other = backend.operations.issue(OWNER, 'result', DEPARTMENT).body as Operation
    const stored = resultFixture({ id: '0193a1b2-0000-7000-8000-0000000000b7' })
    backend.operations.create(OWNER, other.key, 'result', DEPARTMENT, () => {
      backend.results.push(stored)
      return { status: 201, body: stored }
    })
    backend.operations.ack(OWNER, other.key)

    const discarded: number[] = []
    const flow = new SaveFlow<EnterResultRequest, { form: string }, Result>({
      owner: OWNER,
      kind: 'result',
      department: DEPARTMENT,
      api: saveApi.result(DEPARTMENT),
      checkpoint: true,
      onChange: () => undefined,
      onDiscarded: () => discarded.push(1),
    })
    flow.start()
    await settle()
    expect(flow.view).toMatchObject({ phase: 'idle', locked: false })
    // The complete log keeps the order; `calls` leaves the recently cancelled list out (M1.6d),
    // which is recorded apart, as heartbeats are.
    expect(backend.allCalls).toEqual(['list', 'recently-abandoned'])
    expect(backend.calls).toEqual(['list'])
    expect(backend.recentlyAbandoned).toEqual(['result'])

    flow.submit(BODY, { form: 'typed values' }, SUBJECT)
    await settle()
    expect(backend.allCalls).toEqual(['list', 'recently-abandoned', 'later-saves'])
    expect(backend.calls).toEqual(['list', 'later-saves'])
    expect(backend.recentlyAbandoned).toEqual(['result'])
    const paths = sentRequests(backend.fetch).map((request) => new URL(request.url).pathname)
    expect(paths).toContain(`/api/v1/operations/${anchor.key}/later-saves`)
    expect(paths).toContain(`/api/v1/results/${stored.id}`)
    expect(flow.view).toMatchObject({
      phase: 'confirming',
      locked: true,
      checkpoint: {
        since: anchor.issuedAt,
        saves: [{ record: { id: stored.id, accessionNo: stored.accessionNo } }],
        more: false,
        failure: null,
      },
    })

    flow.discardSave()
    await settle()
    expect(discarded).toEqual([1])
    expect(flow.view).toMatchObject({ phase: 'idle', locked: false })
    expect(backend.creates).toEqual([])
    expect(backend.allCalls).toEqual(['list', 'recently-abandoned', 'later-saves'])
    expect(backend.calls).toEqual(['list', 'later-saves'])
    expect(backend.recentlyAbandoned).toEqual(['result'])
    flow.dispose()
  })
})

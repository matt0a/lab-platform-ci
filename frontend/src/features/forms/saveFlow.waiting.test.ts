import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { SAVE_TIMEOUT_MS, type EnterResultRequest, type Operation, type Result } from '@/api/entry'
import { announceSignedIn } from '@/api/identity'
import { stubEntryBackend } from '@/test/entryBackend'
import { resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { CANCELLED, FAKE_LEASE_MS, FakeOperations, type FakeAnswer } from '@/test/fakeOperations'
import { ME_FIXTURES } from '@/test/meFixtures'

import { notSavedEarlierTitle } from './earlierOutcomeText'
import { clearEntryMemory, entryMemorySize } from './entryMemory'
import { saveApi } from './saveApi'
import {
  retryDelayMs,
  SAVE_CANCELLED_PROBLEM,
  SaveFlow,
  WAIT_CAP_MS,
  WAIT_POLL_MS,
  type SaveFlowApi,
  type SaveView,
} from './saveFlow'

/*
 * Plan M1.5d (Amendment 4, D158, D159): a form that finds an earlier save of
 * its user without the save's payload waits for it only while the window
 * holding it is still trying it (its lease is active on the server), at most
 * WAIT_CAP_MS, and offers "Cancel the earlier save". A save of this tab that
 * another window resolved is never dropped silently.
 *
 * Each window has its own copy of the app's modules (identity, session, entry
 * memory, heartbeats, SaveFlow), as two browser tabs do, and all of them talk
 * to one FakeOperations server, whose lease clock is the fake `Date.now`. No
 * lease is lapsed by default: a test that needs one says so with `lapse`, or
 * lets the time pass.
 */

type Body = { value: number }
type Saved = { id: string }
type Snapshot = { form: string }
type Call = 'issue' | 'create' | 'list' | 'get' | 'abandon' | 'ack' | 'heartbeat' | 'fetch'
/**
 * deliver; lose-request (nothing reaches the server); lose-response (applied,
 * answer lost); hold (held before the server sees it, until released; a create
 * held SAVE_TIMEOUT_MS gives up as postResult's signal does); hold-answer
 * (applied now, answered when released); late (a heartbeat applied LATE_MS
 * after it was sent, as one still on the wire when its window went away).
 */
type Mode = 'deliver' | 'lose-request' | 'lose-response' | 'hold' | 'hold-answer' | 'late'

const OWNER = 'haemchem.entry'
const DEPARTMENT = 'haem-chem'
const SUBJECT_A = 'Glucose for NPHRL-261118-0001'
const SUBJECT_B = 'Glucose for NPHRL-261118-0002'
/** The limits the plan sets (Amendment 4, "Timings"); written out so a wrong constant fails. */
const POLL_MS = 2_000
const CAP_MS = 45_000
const LATE_MS = 19_000

/** Let every pending promise chain settle (no time passes). */
async function settle() {
  for (let round = 0; round < 5; round += 1) await vi.advanceTimersByTimeAsync(0)
}

/** Advance the fake clock to `at` ms after `start` (the test's time zero). */
async function advanceTo(start: number, at: number) {
  const now = Date.now() - start
  if (at < now) throw new Error(`already at ${now} ms, past ${at} ms`)
  await vi.advanceTimersByTimeAsync(at - now)
  await settle()
}

/**
 * One browser window: its own copy of the app's modules, signed in as OWNER,
 * with a SaveFlow API wired to `server` and per-call network behaviour.
 * Errors are thrown with the window's own classes, as its own client would.
 */
async function openWindow(server: FakeOperations) {
  vi.resetModules()
  const session = await import('@/api/session')
  const identity = await import('@/api/identity')
  const problem = await import('@/api/problem')
  const memory = await import('./entryMemory')
  const flows = await import('./saveFlow')
  session.sessionStore.start({
    accessToken: `test-token-${OWNER}`,
    expiresAt: new Date(Date.now() + 8 * 3_600_000).toISOString(),
  })
  identity.announceSignedIn(OWNER)

  const plan: Record<Call, Mode[]> = {
    issue: [],
    create: [],
    list: [],
    get: [],
    abandon: [],
    ack: [],
    heartbeat: [],
    fetch: [],
  }
  /** Every operations call that left this window, in order (heartbeats apart). */
  const calls: Call[] = []
  /** Every abandon this window sent, and whether it was the conditional one. */
  const abandons: { key: string; ifInactive: boolean; at: number }[] = []
  const heartbeats: string[] = []
  const held: { release: () => void }[] = []
  /** Run once, right after the server has answered the next call of that name. */
  const after: Partial<Record<Call, (() => void)[]>> = {}

  function hold(timeoutMs?: number) {
    return new Promise<void>((resolve, reject) => {
      const entry = {
        release: () => {
          if (timer !== undefined) clearTimeout(timer)
          resolve()
        },
      }
      held.push(entry)
      const timer =
        timeoutMs === undefined
          ? undefined
          : setTimeout(() => {
              held.splice(held.indexOf(entry), 1)
              reject(new DOMException('The operation timed out.', 'TimeoutError'))
            }, timeoutMs)
    })
  }

  async function run<T>(name: Call, call: () => FakeAnswer): Promise<T> {
    if (name !== 'heartbeat') calls.push(name)
    const mode = plan[name].shift() ?? 'deliver'
    if (mode === 'lose-request') throw new problem.NetworkError()
    if (mode === 'hold') await hold(name === 'create' ? SAVE_TIMEOUT_MS : undefined)
    if (mode === 'late') {
      setTimeout(call, LATE_MS)
      return undefined as T
    }
    const answer = call()
    after[name]?.shift()?.()
    if (mode === 'hold-answer') await hold()
    if (mode === 'lose-response') throw new problem.NetworkError()
    if (answer.status >= 400) throw new problem.ApiError(answer.status, answer.body, null)
    return answer.body as T
  }

  const api: SaveFlowApi<Body, Saved> = {
    issue: () => run('issue', () => server.issue(OWNER, 'result', DEPARTMENT)),
    create: (_, key) =>
      run('create', () =>
        server.create(OWNER, key, 'result', DEPARTMENT, () => ({
          status: 201,
          body: { id: `r-${key.slice(-2)}` },
        })),
      ),
    list: () => run('list', () => server.list(OWNER, DEPARTMENT)),
    get: (key) => run('get', () => server.get(OWNER, key)),
    abandon: (key, options) => {
      abandons.push({ key, ifInactive: options?.ifInactive === true, at: Date.now() })
      return run('abandon', () => server.abandon(OWNER, key, options))
    },
    ack: (key) => run('ack', () => server.ack(OWNER, key)),
    heartbeat: async (key) => {
      heartbeats.push(key)
      await run('heartbeat', () => server.heartbeat(OWNER, key))
    },
    fetchResource: (operation) =>
      run('fetch', () => ({ status: 200, body: { id: operation.resource!.id } })),
  }

  /** A form of this window. */
  function form() {
    const views: SaveView<Saved>[] = []
    const restored: Snapshot[] = []
    const notSaved: { error: unknown; subject: string | null }[] = []
    const saved: { data: Saved | null; earlier: boolean; refused: boolean }[] = []
    const instance = new flows.SaveFlow<Body, Snapshot, Saved>({
      owner: OWNER,
      kind: 'result',
      department: DEPARTMENT,
      api,
      onChange: (view) => views.push(view),
      onRestore: (snapshot) => restored.push(snapshot),
      onSaved: (data, earlier, refused) => saved.push({ data, earlier, refused: refused === true }),
      onNotSaved: (error, subject) => notSaved.push({ error, subject }),
    })
    return { instance, views, restored, notSaved, saved }
  }

  /** A form that has passed its recovery gate with nothing to settle. */
  async function unlocked() {
    const opened = form()
    opened.instance.start()
    await settle()
    expect(opened.instance.view).toMatchObject({ phase: 'idle', locked: false })
    return opened
  }

  return {
    plan,
    calls,
    abandons,
    /** The unconditional abandons (the cap, or "Cancel the earlier save"). */
    unconditional: () => abandons.filter((abandon) => !abandon.ifInactive),
    heartbeats,
    after,
    form,
    unlocked,
    pending: () => memory.entryMemorySize().pending,
    release: () => held.shift()?.release(),
    isApiError: problem.isApiError,
    /** This window's own session and identity (M1-U2b review round 1, finding 2). */
    session: session.sessionStore,
    identity,
  }
}

type Window = Awaited<ReturnType<typeof openWindow>>
type Form = ReturnType<Window['form']>

/** A save of another window, issued now: on the server, not in this window's memory. */
function issuedElsewhere(server: FakeOperations): Operation {
  return server.issue(OWNER, 'result', DEPARTMENT).body as Operation
}

/** The other window's create completes (it wrote the record). */
function completedElsewhere(server: FakeOperations, key: string) {
  server.create(OWNER, key, 'result', DEPARTMENT, () => ({ status: 201, body: { id: 'r-other' } }))
}

function phases(form: Form, from = 0) {
  return form.views.slice(from).map((view) => view.phase)
}

describe('SaveFlow waits only while the earlier save is being tried (M1.5d)', () => {
  let server: FakeOperations
  let start: number
  const forms: Form[] = []

  beforeEach(() => {
    vi.useFakeTimers()
    server = new FakeOperations()
    start = Date.now()
  })
  afterEach(() => {
    for (const opened of forms.splice(0)) opened.instance.dispose()
    vi.useRealTimers()
    resetSession()
    vi.resetModules()
  })

  async function formIn(window: Window) {
    const opened = window.form()
    forms.push(opened)
    opened.instance.start()
    await settle()
    return opened
  }

  async function unlockedIn(window: Window) {
    const opened = await window.unlocked()
    forms.push(opened)
    return opened
  }

  it('the check interval is 2 s and the cap 45 s (the key request’s 10 s, the save’s 30 s and 5 s)', () => {
    expect(WAIT_POLL_MS).toBe(POLL_MS)
    expect(WAIT_CAP_MS).toBe(CAP_MS)
  })

  it('a lapsed lease is abandoned at once, with no waiting view', async () => {
    const b = await openWindow(server)
    const { key } = issuedElsewhere(server)
    // Premise: the window holding it stopped more than the lease ago.
    server.lapse(key)
    const form = await formIn(b)

    expect(phases(form)).not.toContain('waiting')
    expect(form.instance.view).toMatchObject({
      phase: 'idle',
      locked: false,
      earlier: [{ key, status: 'abandoned' }],
      waitingFor: null,
    })
    expect(b.calls).toEqual(['list', 'abandon', 'ack'])
    expect(b.abandons).toMatchObject([{ key, ifInactive: true }])
    expect(server.operations()).toMatchObject([{ status: 'ABANDONED' }])
  })

  it('an active lease: the waiting view, checks at 2, 4 and 6 s; the lease lapses at 20 s, then "did not go through"', async () => {
    const b = await openWindow(server)
    const issued = issuedElsewhere(server)
    const form = await formIn(b)

    expect(form.instance.view).toMatchObject({
      phase: 'waiting',
      locked: true,
      waitingFor: { key: issued.key, issuedAt: issued.issuedAt },
      earlier: [],
    })
    expect(b.calls).toEqual(['list', 'abandon'])
    const gets = () => b.calls.filter((call) => call === 'get').length
    await advanceTo(start, POLL_MS - 1)
    expect(gets()).toBe(0)
    await advanceTo(start, POLL_MS)
    expect(gets()).toBe(1)
    await advanceTo(start, 2 * POLL_MS - 1)
    expect(gets()).toBe(1)
    await advanceTo(start, 2 * POLL_MS)
    expect(gets()).toBe(2)
    await advanceTo(start, 3 * POLL_MS)
    expect(gets()).toBe(3)

    await advanceTo(start, FAKE_LEASE_MS - 1)
    expect(form.instance.view).toMatchObject({ phase: 'waiting', locked: true })
    expect(b.abandons).toHaveLength(1)
    await advanceTo(start, FAKE_LEASE_MS)
    expect(form.instance.view).toMatchObject({
      phase: 'idle',
      locked: false,
      earlier: [{ key: issued.key, status: 'abandoned' }],
      waitingFor: null,
    })
    expect(b.abandons.map((abandon) => abandon.ifInactive)).toEqual([true, true])
    expect(server.operations()[0]).toMatchObject({ status: 'ABANDONED' })
    expect(server.operations()[0]!.acknowledgedAt).not.toBeNull()
  })

  it('COMPLETED during the wait: "Saved earlier", and no unconditional abandon', async () => {
    const b = await openWindow(server)
    const { key } = issuedElsewhere(server)
    const form = await formIn(b)
    expect(form.instance.view.phase).toBe('waiting')
    await advanceTo(start, 5_000)
    completedElsewhere(server, key)
    await advanceTo(start, 6_000)

    expect(form.instance.view).toMatchObject({
      phase: 'idle',
      locked: false,
      earlier: [{ key, status: 'saved', data: { id: 'r-other' } }],
    })
    expect(form.saved).toEqual([{ data: { id: 'r-other' }, earlier: true, refused: false }])
    expect(b.abandons).toHaveLength(1)
    expect(b.unconditional()).toEqual([])
    await advanceTo(start, 2 * CAP_MS)
    expect(b.abandons).toHaveLength(1)
  })

  it('ABANDONED during the wait: "did not go through", and no second abandon', async () => {
    const b = await openWindow(server)
    const { key } = issuedElsewhere(server)
    const form = await formIn(b)
    await advanceTo(start, 3_000)
    expect(form.instance.view).toMatchObject({ phase: 'waiting', waitingFor: { key } })
    // Another window cancelled it.
    server.abandon(OWNER, key)
    await advanceTo(start, 4_000)

    expect(form.instance.view).toMatchObject({
      phase: 'idle',
      locked: false,
      earlier: [{ key, status: 'abandoned' }],
    })
    expect(b.abandons).toHaveLength(1)
    await advanceTo(start, 2 * CAP_MS)
    expect(b.abandons).toHaveLength(1)
    expect(server.operations()[0]!.acknowledgedAt).not.toBeNull()
  })

  it('the cap: the first window keeps its lease; no unconditional abandon at 44,999 ms, one at 45,000 ms; then both say so', async () => {
    const a = await openWindow(server)
    const b = await openWindow(server)
    const first = await unlockedIn(a)
    // The first window's creates get no answer: retried at 2, 6, 14, 29 and 59 s, heartbeats every 5 s.
    a.plan.create = ['lose-request', 'lose-request', 'lose-request', 'lose-request', 'lose-request']
    first.instance.submit({ value: 7.2 }, { form: 'A’s values' }, SUBJECT_A)
    await settle()
    const { key } = server.operations()[0]!
    expect(first.instance.view).toMatchObject({ phase: 'unknown', locked: true })

    const second = await formIn(b)
    expect(second.instance.view).toMatchObject({ phase: 'waiting', waitingFor: { key } })
    await advanceTo(start, CAP_MS - 1)
    expect(a.heartbeats.length).toBeGreaterThanOrEqual(9)
    expect(second.instance.view).toMatchObject({ phase: 'waiting', locked: true })
    expect(b.unconditional()).toEqual([])
    expect(server.operations()[0]).toMatchObject({ status: 'ISSUED', active: true })

    await advanceTo(start, CAP_MS)
    expect(b.unconditional()).toMatchObject([{ key, at: start + CAP_MS }])
    expect(second.instance.view).toMatchObject({
      phase: 'idle',
      locked: false,
      earlier: [{ key, status: 'abandoned' }],
    })

    // The first window's next retry (59 s) is refused (409, cancelled): "Not saved", values not replaced.
    await advanceTo(start, 60_000)
    expect(first.instance.view).toMatchObject({ phase: 'not-saved', locked: false })
    expect(first.notSaved).toHaveLength(1)
    expect(first.notSaved[0]!.error).toMatchObject({
      status: 409,
      problem: { title: 'Save cancelled' },
    })
    expect(first.restored).toEqual([])
    expect(first.saved).toEqual([])
    expect(server.creates.filter((create) => create.wrote)).toEqual([])
    expect(b.unconditional()).toHaveLength(1)
  })

  describe('an early second window and a delayed key (Codex round 1, finding 2)', () => {
    async function delayedKey() {
      const a = await openWindow(server)
      const b = await openWindow(server)
      const first = await unlockedIn(a)
      // The key is issued at 0 and reaches the first window at 9 s; its create is held.
      a.plan.issue = ['hold-answer']
      a.plan.create = ['hold', 'hold']
      first.instance.submit({ value: 7.2 }, { form: 'A’s values' }, SUBJECT_A)
      await settle()
      const { key } = server.operations()[0]!
      await advanceTo(start, 1_000)
      const second = await formIn(b)
      expect(second.instance.view).toMatchObject({ phase: 'waiting', waitingFor: { key } })
      await advanceTo(start, 9_000)
      a.release()
      await settle()
      expect(a.calls).toEqual(['list', 'issue', 'create'])
      return { a, b, first, second, key }
    }

    it('the create completes at 38 s: the second window, whose cap is at 46 s, says "Saved earlier"; one record', async () => {
      const { a, b, first, second, key } = await delayedKey()
      await advanceTo(start, 38_000)
      expect(second.instance.view.phase).toBe('waiting')
      a.release()
      await settle()
      expect(first.instance.view).toMatchObject({ phase: 'saved', locked: false })

      await advanceTo(start, 40_000)
      expect(second.instance.view).toMatchObject({
        phase: 'idle',
        locked: false,
        earlier: [{ key, status: 'saved' }],
      })
      expect(b.unconditional()).toEqual([])
      expect(server.creates.filter((create) => create.wrote)).toHaveLength(1)
      // The first window's values are not needed again.
      expect(a.pending()).toBe(0)
      expect(first.restored).toEqual([])
      await advanceTo(start, 2 * CAP_MS)
      expect(b.unconditional()).toEqual([])
    })

    it('the create never released: the first times out at 39 s, the second cancels at 46 s; both say so, no record', async () => {
      const { a, b, first, second, key } = await delayedKey()
      await advanceTo(start, 39_000 - 1)
      expect(first.instance.view.phase).toBe('saving')
      await advanceTo(start, 39_000)
      expect(first.instance.view).toMatchObject({ phase: 'unknown', locked: true })

      await advanceTo(start, 46_000 - 1)
      expect(b.unconditional()).toEqual([])
      await advanceTo(start, 46_000)
      expect(b.unconditional()).toMatchObject([{ key, at: start + 46_000 }])
      expect(second.instance.view).toMatchObject({
        phase: 'idle',
        earlier: [{ key, status: 'abandoned' }],
      })

      // The first window's retry (held from 41 s, timed out at 71 s; again at 75 s) gets 409.
      await advanceTo(start, 76_000)
      expect(first.instance.view).toMatchObject({ phase: 'not-saved', locked: false })
      expect(first.notSaved[0]!.error).toMatchObject({ status: 409 })
      expect(first.restored).toEqual([])
      expect(first.saved).toEqual([])
      expect(server.creates.filter((create) => create.wrote)).toEqual([])
      expect(a.calls.filter((call) => call === 'create')).toHaveLength(3)
    })
  })

  it('a heartbeat applied after its window went away: the second window waits past 22 s, until the lease’s new end', async () => {
    const a = await openWindow(server)
    const b = await openWindow(server)
    const first = await unlockedIn(a)
    // The heartbeat sent as the key arrived reaches the server 19 s later; the create is lost.
    a.plan.heartbeat = ['late']
    a.plan.create = ['lose-request']
    first.instance.submit({ value: 7.2 }, { form: 'A’s values' }, SUBJECT_A)
    await settle()
    const { key } = server.operations()[0]!
    await advanceTo(start, 1_000)
    // The window goes away with nothing in flight: it sends no more heartbeats.
    first.instance.dispose()
    const second = await formIn(b)
    expect(second.instance.view.phase).toBe('waiting')

    await advanceTo(start, 23_000)
    expect(a.heartbeats).toEqual([key])
    expect(second.instance.view).toMatchObject({ phase: 'waiting', locked: true })
    // The late heartbeat renewed the lease at 19 s, until 39 s.
    await advanceTo(start, 39_000 - 1)
    expect(second.instance.view.phase).toBe('waiting')
    await advanceTo(start, 39_000)
    expect(second.instance.view).toMatchObject({
      phase: 'idle',
      earlier: [{ key, status: 'abandoned' }],
    })
    expect(b.unconditional()).toEqual([])
  })

  describe('"Cancel the earlier save" (D159)', () => {
    it('sends one unconditional abandon at once and none at the cap; "did not go through"', async () => {
      const b = await openWindow(server)
      const { key } = issuedElsewhere(server)
      const form = await formIn(b)
      await advanceTo(start, 3_000)
      form.instance.cancelEarlier()
      await settle()

      expect(b.unconditional()).toMatchObject([{ key, at: start + 3_000 }])
      expect(form.instance.view).toMatchObject({
        phase: 'idle',
        locked: false,
        earlier: [{ key, status: 'abandoned' }],
      })
      const calls = b.calls.length
      await advanceTo(start, 2 * CAP_MS)
      expect(b.unconditional()).toHaveLength(1)
      expect(b.calls).toHaveLength(calls)
    })

    it('"Saved earlier" when the save had completed meanwhile', async () => {
      const b = await openWindow(server)
      const { key } = issuedElsewhere(server)
      const form = await formIn(b)
      await advanceTo(start, 2_500)
      completedElsewhere(server, key)
      form.instance.cancelEarlier()
      await settle()

      expect(b.unconditional()).toHaveLength(1)
      expect(form.instance.view).toMatchObject({
        phase: 'idle',
        earlier: [{ key, status: 'saved', data: { id: 'r-other' } }],
      })
      expect(server.operations()[0]).toMatchObject({ status: 'COMPLETED' })
    })

    it('a second press, or a press when nothing is waited for, does nothing', async () => {
      const b = await openWindow(server)
      const idle = await unlockedIn(b)
      idle.instance.cancelEarlier()
      await settle()
      expect(b.calls).toEqual(['list'])

      const { key } = issuedElsewhere(server)
      const form = await formIn(b)
      b.plan.abandon = ['hold']
      form.instance.cancelEarlier()
      form.instance.cancelEarlier()
      await settle()
      expect(b.unconditional()).toHaveLength(1)
      b.release()
      await settle()
      form.instance.cancelEarlier()
      await advanceTo(start, 2 * CAP_MS)
      expect(b.unconditional()).toMatchObject([{ key }])
      expect(form.instance.view).toMatchObject({
        phase: 'idle',
        earlier: [{ status: 'abandoned' }],
      })
    })

    it.each([
      ['request', 'lose-request'],
      ['answer', 'lose-response'],
    ] as const)(
      'with the abandon %s lost: "Save status unknown", never waiting again, settled once, nothing at the cap',
      async (_, lost) => {
        const b = await openWindow(server)
        const { key } = issuedElsewhere(server)
        const form = await formIn(b)
        await advanceTo(start, 3_000)
        b.plan.abandon = [lost]
        const before = form.views.length
        form.instance.cancelEarlier()
        await settle()
        expect(form.instance.view).toMatchObject({ phase: 'unknown', locked: true })

        await advanceTo(start, 3_000 + retryDelayMs(1, null))
        expect(form.instance.view).toMatchObject({
          phase: 'idle',
          locked: false,
          earlier: [{ key, status: 'abandoned' }],
        })
        expect(phases(form, before)).not.toContain('waiting')
        // After the press only the unconditional abandon: sent again when the first never arrived.
        const afterPress = b.abandons.slice(1)
        expect(afterPress.every((abandon) => !abandon.ifInactive)).toBe(true)
        expect(afterPress).toHaveLength(lost === 'lose-request' ? 2 : 1)
        expect(b.calls.filter((call) => call === 'ack')).toHaveLength(1)
        const abandons = b.abandons.length
        await advanceTo(start, 2 * CAP_MS)
        expect(b.abandons).toHaveLength(abandons)
        expect(form.instance.view.earlier).toHaveLength(1)
      },
    )

    it('a check answered after the cancellation has settled changes nothing', async () => {
      const b = await openWindow(server)
      const { key } = issuedElsewhere(server)
      const form = await formIn(b)
      // The check at 2 s is read by the server at once; its answer (ISSUED, active) is held.
      b.plan.get = ['hold-answer']
      await advanceTo(start, 2_000)
      expect(b.calls.at(-1)).toBe('get')
      form.instance.cancelEarlier()
      await settle()
      expect(form.instance.view).toMatchObject({
        phase: 'idle',
        earlier: [{ key, status: 'abandoned' }],
      })
      const shown = form.views.length
      const calls = b.calls.length
      b.release()
      await settle()
      expect(form.views).toHaveLength(shown)
      expect(b.calls).toHaveLength(calls)
      await advanceTo(start, 2 * CAP_MS)
      expect(b.calls).toHaveLength(calls)
    })
  })

  it('a race: the check reads the lease lapsed, a heartbeat lands, and the conditional abandon leaves it: still waiting', async () => {
    const b = await openWindow(server)
    const { key } = issuedElsewhere(server)
    const form = await formIn(b)
    // At 20 s the check finds the lease lapsed; the holding window's heartbeat lands right after.
    await advanceTo(start, FAKE_LEASE_MS - 1)
    b.after.get = [() => void server.heartbeat(OWNER, key)]
    await advanceTo(start, FAKE_LEASE_MS)

    expect(b.abandons.map((abandon) => abandon.ifInactive)).toEqual([true, true])
    expect(form.instance.view).toMatchObject({ phase: 'waiting', locked: true })
    expect(server.operations()[0]).toMatchObject({ status: 'ISSUED', active: true })
    // Renewed at 20 s until 40 s: settled then, without an unconditional abandon.
    await advanceTo(start, 2 * FAKE_LEASE_MS)
    expect(form.instance.view).toMatchObject({
      phase: 'idle',
      earlier: [{ key, status: 'abandoned' }],
    })
    expect(b.unconditional()).toEqual([])
  })

  it('a failed check counts as no news', async () => {
    const b = await openWindow(server)
    const { key } = issuedElsewhere(server)
    const form = await formIn(b)
    b.plan.get = ['lose-request', 'lose-response']
    await advanceTo(start, 4_000)
    expect(b.calls.filter((call) => call === 'get')).toHaveLength(2)
    expect(form.instance.view).toMatchObject({ phase: 'waiting', locked: true })
    await advanceTo(start, FAKE_LEASE_MS)
    expect(form.instance.view).toMatchObject({ phase: 'idle', earlier: [{ key }] })
    expect(b.unconditional()).toEqual([])
  })

  it('a failed abandon at the cap: "Save status unknown"; the retry abandons at once, without waiting again', async () => {
    const a = await openWindow(server)
    const b = await openWindow(server)
    const first = await unlockedIn(a)
    a.plan.create = ['lose-request', 'lose-request', 'lose-request', 'lose-request', 'lose-request']
    first.instance.submit({ value: 7.2 }, { form: 'A’s values' }, SUBJECT_A)
    await settle()
    const { key } = server.operations()[0]!
    const second = await formIn(b)
    expect(second.instance.view.phase).toBe('waiting')
    // The conditional abandon at the start has been answered; the cap's abandon is lost.
    b.plan.abandon = ['lose-request']
    await advanceTo(start, CAP_MS)
    expect(second.instance.view).toMatchObject({ phase: 'unknown', locked: true })
    const before = second.views.length

    await advanceTo(start, CAP_MS + retryDelayMs(1, null))
    expect(phases(second, before)).not.toContain('waiting')
    expect(b.abandons.map((abandon) => abandon.ifInactive)).toEqual([true, false, false])
    expect(second.instance.view).toMatchObject({
      phase: 'idle',
      earlier: [{ key, status: 'abandoned' }],
    })
  })

  it('closing the form stops the checks and the cap', async () => {
    const b = await openWindow(server)
    issuedElsewhere(server)
    const form = await formIn(b)
    await advanceTo(start, 3_000)
    form.instance.dispose()
    const calls = b.calls.length
    await advanceTo(start, 2 * CAP_MS)
    expect(b.calls).toHaveLength(calls)
    expect(b.abandons).toHaveLength(1)
    expect(server.operations()[0]).toMatchObject({ status: 'ISSUED', acknowledgedAt: null })
  })

  /*
   * M1-U2b review round 1 (Codex finding 2, privacy notes 1 and 2): the session
   * changes after a check was scheduled and before it fires, while the form
   * stays on screen. The stale wait must send nothing more for the old session.
   */
  describe('the session changes while a check is scheduled', () => {
    const changes: [string, (window: Window) => void][] = [
      ['the session expires', (window) => window.session.end('expired')],
      ['the user signs out', (window) => window.session.end('signed-out')],
      [
        'another user signs in',
        (window) => {
          window.session.start({
            accessToken: 'test-token-serology.entry',
            expiresAt: new Date(Date.now() + 8 * 3_600_000).toISOString(),
          })
          window.identity.announceSignedIn('serology.entry')
        },
      ],
    ]

    it.each(changes)(
      '%s: no check, abandon or acknowledgement is sent, the cap sends nothing, and nothing is shown or restored',
      async (_, change) => {
        const b = await openWindow(server)
        const { key } = issuedElsewhere(server)
        const form = await formIn(b)
        expect(form.instance.view).toMatchObject({ phase: 'waiting', waitingFor: { key } })
        // The first check is scheduled for 2 s; the session changes just before it fires.
        await advanceTo(start, POLL_MS - 1)
        const calls = [...b.calls]
        const abandons = b.abandons.length
        const shown = form.views.length
        change(b)

        await advanceTo(start, CAP_MS + 2 * POLL_MS)
        expect(b.calls).toEqual(calls)
        expect(b.calls).not.toContain('get')
        expect(b.abandons).toHaveLength(abandons)
        expect(b.unconditional()).toEqual([])
        expect(form.views).toHaveLength(shown)
        expect(form.restored).toEqual([])
        expect(form.notSaved).toEqual([])
        expect(form.saved).toEqual([])
        expect(server.operations()[0]).toMatchObject({
          key,
          status: 'ISSUED',
          acknowledgedAt: null,
        })
      },
    )
  })

  /*
   * M1-U2b review round 1 (privacy note 6): once the wait stops to send the
   * final abandon, the form no longer says it is waiting, and offers no cancel
   * button, while that abandon is on its way.
   */
  /*
   * UI review of 8 Dec (blocking 1, note 3): the form knows how its wait ended, so both windows'
   * texts can point at each other: "stopping" while the final abandon runs, then `endedBy` on the
   * outcome. Only a wait stopped by the button or the cap carries it.
   */
  /*
   * Amendment 7, plan review round 1 (findings 1 and 2): the texts of both windows for the
   * endings where this window does not hold the values. Each points at the other window.
   */
  describe('both windows point at each other, whatever ended the save (Amendment 7)', () => {
    const CAUTIOUS =
      /^Your result save started at \d{2}:\d{2} did not go through\. If another window still shows it, save it there\. Otherwise enter it again\.$/
    const CANCELLED_THERE =
      'This save was cancelled from another window, so nothing was saved. Check it was not entered again there, then save it.'
    const lineOf = (form: Form) => {
      const outcome = form.instance.view.earlier[0]
      if (outcome?.status !== 'abandoned') throw new Error('no abandoned outcome')
      return notSavedEarlierTitle(outcome, 'result', false)
    }

    it('a lapsed lease whose window comes back with its values: B says to save it there if it is shown; A, back, says to check it was not entered again there', async () => {
      const a = await openWindow(server)
      const b = await openWindow(server)
      const first = await unlockedIn(a)
      a.plan.create = ['lose-request']
      first.instance.submit({ value: 7.2 }, { form: 'A’s values' }, SUBJECT_A)
      await settle()
      const { key } = server.operations()[0]!
      // A's window goes away with the values in its memory, trying nothing: its lease lapses.
      first.instance.dispose()
      expect(a.pending()).toBe(1)
      await advanceTo(start, FAKE_LEASE_MS + 1)

      const second = await formIn(b)
      expect(second.instance.view.earlier).toEqual([
        { key, status: 'abandoned', issuedAt: expect.any(String) },
      ])
      expect(lineOf(second)).toMatch(CAUTIOUS)

      // A comes back: its values return, with the server's words pointing at the other window.
      const returned = a.form()
      forms.push(returned)
      returned.instance.start()
      await settle()
      expect(returned.restored).toEqual([{ form: 'A’s values' }])
      expect(returned.notSaved).toHaveLength(1)
      expect(returned.notSaved[0]!.error).toMatchObject({
        status: 409,
        problem: { detail: CANCELLED_THERE },
      })
      expect(server.creates.filter((create) => create.wrote)).toEqual([])
    })

    it('abandoned by a third window and only observed here: B says to save it there if it is shown; A, still trying, says to check it was not entered again there', async () => {
      const a = await openWindow(server)
      const b = await openWindow(server)
      const first = await unlockedIn(a)
      // A keeps trying (creates lost, heartbeats delivered): B waits for it.
      a.plan.create = ['lose-request', 'lose-request', 'lose-request']
      first.instance.submit({ value: 7.2 }, { form: 'A’s values' }, SUBJECT_A)
      await settle()
      const { key } = server.operations()[0]!
      const second = await formIn(b)
      expect(second.instance.view).toMatchObject({ phase: 'waiting', waitingFor: { key } })
      await advanceTo(start, 5_000)
      // A third window cancels it; B only sees it at its next check.
      server.abandon(OWNER, key)
      await advanceTo(start, 6_000)
      expect(second.instance.view.earlier).toEqual([
        { key, status: 'abandoned', issuedAt: expect.any(String) },
      ])
      expect(lineOf(second)).toMatch(CAUTIOUS)
      expect(b.unconditional()).toEqual([])

      // A's next retry (at 14 s) reaches the server, which refuses it as cancelled.
      await advanceTo(start, 15_000)
      expect(first.instance.view).toMatchObject({ phase: 'not-saved', locked: false })
      expect(first.notSaved[0]!.error).toMatchObject({
        status: 409,
        problem: { detail: CANCELLED_THERE },
      })
      expect(server.creates.filter((create) => create.wrote)).toEqual([])
    })
  })

  describe('how the wait ended: the button or the cap (UI review of 8 Dec)', () => {
    it('the cap fires while a recovery retry is pending and no wait is attached: it sends nothing, and the ending recorded first stands (Amendment 7, finding 2 of the plan review)', async () => {
      const a = await openWindow(server)
      const b = await openWindow(server)
      const first = await unlockedIn(a)
      a.plan.create = Array<Mode>(8).fill('lose-request')
      first.instance.submit({ value: 7.2 }, { form: 'A’s values' }, SUBJECT_A)
      await settle()
      const { key } = server.operations()[0]!
      const second = await formIn(b)
      await advanceTo(start, 3_000)
      // The button's abandon and its retries are lost until well past the cap: at 45 s the form is
      // "Save status unknown" with a retry pending, and no wait.
      b.plan.abandon = Array<Mode>(6).fill('lose-request')
      second.instance.cancelEarlier()
      await settle()
      const before = b.unconditional().length
      await advanceTo(start, CAP_MS - 1)
      expect(second.instance.view.phase).toBe('unknown')
      const atCap = b.unconditional().length
      await advanceTo(start, CAP_MS)
      expect(second.instance.view.phase).toBe('unknown')
      expect(b.unconditional()).toHaveLength(atCap)
      expect(b.unconditional().every((abandon) => abandon.at !== start + CAP_MS)).toBe(true)
      expect(atCap).toBeGreaterThan(before)

      await advanceTo(start, 130_000)
      expect(second.instance.view).toMatchObject({ phase: 'idle', locked: false })
      expect(second.instance.view.earlier).toEqual([
        { key, status: 'abandoned', issuedAt: expect.any(String), endedBy: 'cancel' },
      ])
    })

    it('the button: stopping by "cancel" while the abandon runs, then "abandoned" ended by "cancel"', async () => {
      const b = await openWindow(server)
      const { key } = issuedElsewhere(server)
      const form = await formIn(b)
      await advanceTo(start, 3_000)
      b.plan.abandon = ['hold']
      form.instance.cancelEarlier()
      await settle()
      expect(form.instance.view).toMatchObject({
        phase: 'checking',
        stopping: { key, endedBy: 'cancel' },
      })
      b.release()
      await settle()
      expect(form.instance.view).toMatchObject({ phase: 'idle', stopping: null })
      expect(form.instance.view.earlier).toEqual([
        { key, status: 'abandoned', issuedAt: expect.any(String), endedBy: 'cancel' },
      ])
      // The cap later changes nothing.
      await advanceTo(start, 2 * CAP_MS)
      expect(form.instance.view.earlier).toHaveLength(1)
      expect(form.instance.view.earlier[0]).toMatchObject({ endedBy: 'cancel' })
    })

    it('the cap: stopping by "cap" while the abandon runs, then "abandoned" ended by "cap"', async () => {
      const a = await openWindow(server)
      const b = await openWindow(server)
      const first = await unlockedIn(a)
      a.plan.create = [
        'lose-request',
        'lose-request',
        'lose-request',
        'lose-request',
        'lose-request',
      ]
      first.instance.submit({ value: 7.2 }, { form: 'A’s values' }, SUBJECT_A)
      await settle()
      const { key } = server.operations()[0]!
      const second = await formIn(b)
      b.plan.abandon = ['hold']
      await advanceTo(start, CAP_MS)
      expect(second.instance.view).toMatchObject({
        phase: 'checking',
        stopping: { key, endedBy: 'cap' },
      })
      b.release()
      await settle()
      expect(second.instance.view).toMatchObject({ phase: 'idle', stopping: null })
      expect(second.instance.view.earlier).toEqual([
        { key, status: 'abandoned', issuedAt: expect.any(String), endedBy: 'cap' },
      ])
    })

    it('a failed final abandon after the cap: retried as "Save status unknown", still ended by "cap"', async () => {
      const a = await openWindow(server)
      const b = await openWindow(server)
      const first = await unlockedIn(a)
      a.plan.create = [
        'lose-request',
        'lose-request',
        'lose-request',
        'lose-request',
        'lose-request',
      ]
      first.instance.submit({ value: 7.2 }, { form: 'A’s values' }, SUBJECT_A)
      await settle()
      const { key } = server.operations()[0]!
      const second = await formIn(b)
      b.plan.abandon = ['lose-request']
      await advanceTo(start, CAP_MS)
      expect(second.instance.view).toMatchObject({ phase: 'unknown', stopping: null })
      await advanceTo(start, CAP_MS + retryDelayMs(1, null))
      expect(second.instance.view.earlier).toEqual([
        { key, status: 'abandoned', issuedAt: expect.any(String), endedBy: 'cap' },
      ])
    })

    it('neither: a wait ended because the other window stopped trying carries no ending', async () => {
      const b = await openWindow(server)
      const { key } = issuedElsewhere(server)
      const form = await formIn(b)
      await advanceTo(start, FAKE_LEASE_MS)
      expect(form.views.map((view) => view.stopping)).toEqual(form.views.map(() => null))
      expect(form.instance.view.earlier).toEqual([
        { key, status: 'abandoned', issuedAt: expect.any(String) },
      ])
    })
  })

  describe('the final abandon on its way: the checking state, not the waiting one', () => {
    it('after "Cancel the earlier save"', async () => {
      const b = await openWindow(server)
      const { key } = issuedElsewhere(server)
      const form = await formIn(b)
      await advanceTo(start, 3_000)
      b.plan.abandon = ['hold']
      form.instance.cancelEarlier()
      await settle()
      expect(form.instance.view).toMatchObject({
        phase: 'checking',
        locked: true,
        waitingFor: null,
      })
      form.instance.cancelEarlier()
      await settle()
      expect(b.unconditional()).toHaveLength(1)

      b.release()
      await settle()
      expect(form.instance.view).toMatchObject({
        phase: 'idle',
        locked: false,
        earlier: [{ key, status: 'abandoned' }],
      })
    })

    it('after the cap', async () => {
      const a = await openWindow(server)
      const b = await openWindow(server)
      const first = await unlockedIn(a)
      a.plan.create = [
        'lose-request',
        'lose-request',
        'lose-request',
        'lose-request',
        'lose-request',
      ]
      first.instance.submit({ value: 7.2 }, { form: 'A’s values' }, SUBJECT_A)
      await settle()
      const { key } = server.operations()[0]!
      const second = await formIn(b)
      expect(second.instance.view.phase).toBe('waiting')
      b.plan.abandon = ['hold']
      await advanceTo(start, CAP_MS)
      expect(b.unconditional()).toMatchObject([{ key, at: start + CAP_MS }])
      expect(second.instance.view).toMatchObject({
        phase: 'checking',
        locked: true,
        waitingFor: null,
      })
      second.instance.cancelEarlier()
      await settle()
      expect(b.unconditional()).toHaveLength(1)

      b.release()
      await settle()
      expect(second.instance.view).toMatchObject({
        phase: 'idle',
        locked: false,
        earlier: [{ key, status: 'abandoned' }],
      })
    })
  })

  it('a delayed key (Codex round 1): issued at 0, received at 9 s; a second window at 16 s waits; the create completes at 20 s: "Saved earlier", one record', async () => {
    const a = await openWindow(server)
    const b = await openWindow(server)
    const first = await unlockedIn(a)
    a.plan.issue = ['hold-answer']
    a.plan.create = ['hold']
    first.instance.submit({ value: 7.2 }, { form: 'A’s values' }, SUBJECT_A)
    await settle()
    const { key } = server.operations()[0]!
    await advanceTo(start, 9_000)
    a.release()
    await settle()
    await advanceTo(start, 16_000)
    const second = await formIn(b)
    expect(second.instance.view).toMatchObject({ phase: 'waiting', waitingFor: { key } })
    await advanceTo(start, 20_000)
    a.release()
    await settle()
    expect(first.instance.view).toMatchObject({ phase: 'saved' })
    await advanceTo(start, 22_000)
    expect(second.instance.view).toMatchObject({
      phase: 'idle',
      earlier: [{ key, status: 'saved' }],
    })
    expect(server.creates.filter((create) => create.wrote)).toHaveLength(1)
    expect(b.unconditional()).toEqual([])
  })

  it('a retry under an old key: 100 s old with retries running; the second window waits; the retry succeeds within the wait', async () => {
    const a = await openWindow(server)
    const b = await openWindow(server)
    const first = await unlockedIn(a)
    // Attempts at 0, 2, 6, 14, 29 and 59 s get no answer; the one at 119 s saves.
    a.plan.create = Array<Mode>(6).fill('lose-request')
    first.instance.submit({ value: 7.2 }, { form: 'A’s values' }, SUBJECT_A)
    await settle()
    const { key } = server.operations()[0]!
    await advanceTo(start, 100_000)
    const second = await formIn(b)
    expect(second.instance.view).toMatchObject({ phase: 'waiting', waitingFor: { key } })
    await advanceTo(start, 119_000)
    expect(first.instance.view).toMatchObject({ phase: 'saved' })
    await advanceTo(start, 120_000)
    expect(second.instance.view).toMatchObject({
      phase: 'idle',
      earlier: [{ key, status: 'saved' }],
    })
    expect(b.unconditional()).toEqual([])
    expect(server.creates.filter((create) => create.wrote)).toHaveLength(1)
  })

  describe('a press refused because another window holds a save (S1.15, fresh variants)', () => {
    it('the other window is still trying, then completes: both outcomes reported', async () => {
      const a = await openWindow(server)
      const b = await openWindow(server)
      const first = await unlockedIn(a)
      const second = await unlockedIn(b)
      a.plan.create = ['hold']
      first.instance.submit({ value: 7.2 }, { form: 'A’s values' }, SUBJECT_A)
      await settle()
      await advanceTo(start, 1_000)
      second.instance.submit({ value: 5.0 }, { form: 'B’s values' }, SUBJECT_B)
      await settle()
      expect(second.instance.view).toMatchObject({ phase: 'waiting', locked: true, refused: true })
      expect(second.notSaved).toEqual([])

      await advanceTo(start, 5_000)
      a.release()
      await settle()
      await advanceTo(start, 7_000)
      expect(first.instance.view).toMatchObject({ phase: 'saved' })
      expect(second.instance.view).toMatchObject({
        phase: 'not-saved',
        locked: false,
        subject: SUBJECT_B,
        refused: true,
        earlier: [{ status: 'saved' }],
      })
      expect(second.saved).toMatchObject([{ earlier: true, refused: true }])
      expect(second.notSaved).toHaveLength(1)
      expect(second.notSaved[0]!.subject).toBe(SUBJECT_B)
      expect(second.notSaved[0]!.error).toMatchObject({ status: 409 })
      expect(b.unconditional()).toEqual([])
      expect(server.creates.filter((create) => create.wrote)).toHaveLength(1)
    })

    it('the other window stops trying: cancelled once its lease lapses, and this press is "Not saved"', async () => {
      const a = await openWindow(server)
      const b = await openWindow(server)
      const first = await unlockedIn(a)
      const second = await unlockedIn(b)
      a.plan.create = ['lose-request']
      first.instance.submit({ value: 7.2 }, { form: 'A’s values' }, SUBJECT_A)
      await settle()
      const { key } = server.operations()[0]!
      // The first window goes away with nothing in flight (its last heartbeat at 0).
      first.instance.dispose()
      await advanceTo(start, 1_000)
      second.instance.submit({ value: 5.0 }, { form: 'B’s values' }, SUBJECT_B)
      await settle()
      expect(second.instance.view).toMatchObject({ phase: 'waiting', refused: true })

      await advanceTo(start, 21_000 - 1)
      expect(second.instance.view.phase).toBe('waiting')
      await advanceTo(start, 21_000)
      expect(second.instance.view).toMatchObject({
        phase: 'not-saved',
        locked: false,
        subject: SUBJECT_B,
        earlier: [{ key, status: 'abandoned' }],
      })
      expect(second.notSaved.map((outcome) => outcome.subject)).toEqual([SUBJECT_B])
      expect(b.abandons.every((abandon) => abandon.ifInactive)).toBe(true)
      expect(server.creates).toEqual([])
    })
  })
})

describe('a returning window keeps its values (M1.5d; round 1, finding 3; round 2, finding 3)', () => {
  const SUBJECT = 'Glucose for NPHRL-261118-0001'
  const BODY: EnterResultRequest = {
    accessionNo: 'NPHRL-261118-0001',
    department: DEPARTMENT,
    test: 'glucose',
    formSchemaVersion: 1,
    attributes: { value: 7.2 },
  }
  const VALUES: Snapshot = { form: 'typed values' }

  beforeEach(() => {
    // Not setImmediate, which the platform's body streams use.
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date', 'performance'],
    })
    resetSession()
    clearEntryMemory()
  })
  afterEach(() => {
    resetSession()
    clearEntryMemory()
    vi.useRealTimers()
    vi.unstubAllGlobals()
  })

  /** The form of the window that returns, through the real HTTP adapter and the fake backend. */
  function start(options: Partial<Parameters<typeof stubEntryBackend>[0]> = {}) {
    const backend = stubEntryBackend({ me: ME_FIXTURES[OWNER], ...options })
    signIn(`test-token-${OWNER}`)
    announceSignedIn(OWNER)
    return backend
  }

  /** `afterShown`: the page's render of what was reported (absent: at once, as before). */
  function form(options: { afterShown?: () => Promise<void> } = {}) {
    const views: SaveView<Result>[] = []
    const restored: Snapshot[] = []
    /** Per restore: whether the save had already ended (M1-U2b review round 1, finding 1). */
    const settledRestores: boolean[] = []
    const notSaved: { error: unknown; subject: string | null }[] = []
    const saved: { data: Result | null; earlier: boolean }[] = []
    const instance = new SaveFlow<EnterResultRequest, Snapshot, Result>({
      owner: OWNER,
      kind: 'result',
      department: DEPARTMENT,
      api: saveApi.result(DEPARTMENT),
      onChange: (view) => views.push(view),
      onRestore: (snapshot, settled) => {
        restored.push(snapshot)
        settledRestores.push(settled)
      },
      onSaved: (data, earlier) => saved.push({ data, earlier }),
      onNotSaved: (error, subject) => notSaved.push({ error, subject }),
      afterShown: options.afterShown,
    })
    instance.start()
    return { instance, views, restored, settledRestores, notSaved, saved }
  }

  /** A's save gets no answer and stays in memory; A leaves the form. */
  async function leftWithASaveInMemory(
    backend: ReturnType<typeof start>,
    lost: 'lose-request' | 'lose-response',
  ) {
    const a = form()
    await settle()
    backend.network.create = [lost]
    a.instance.submit(BODY, VALUES, SUBJECT)
    await settle()
    expect(a.instance.view).toMatchObject({ phase: 'unknown', locked: true })
    a.instance.dispose()
    expect(entryMemorySize().pending).toBe(1)
    return backend.operations.operations()[0]!.key
  }

  const cancelled = expect.objectContaining({
    status: 409,
    problem: expect.objectContaining({
      title: 'Save cancelled',
      // UI review of 8 Dec, blocking 1: it points at the window that cancelled it.
      detail:
        'This save was cancelled from another window, so nothing was saved. Check it was not entered again there, then save it.',
    }),
  })

  it('cancelled and acknowledged by another window: the values come back, "Not saved", and saving again makes one record', async () => {
    const backend = start()
    const key = await leftWithASaveInMemory(backend, 'lose-request')
    // Window B cancels A's save and acknowledges what it showed.
    backend.operations.abandon(OWNER, key)
    backend.operations.ack(OWNER, key)

    const returned = form()
    await settle()
    expect(returned.restored).toEqual([VALUES])
    expect(returned.instance.view).toMatchObject({
      phase: 'not-saved',
      locked: false,
      subject: SUBJECT,
      earlier: [],
    })
    expect(returned.notSaved).toEqual([{ error: cancelled, subject: SUBJECT }])
    expect(returned.saved).toEqual([])
    expect(entryMemorySize().pending).toBe(0)

    returned.instance.submit(BODY, VALUES, SUBJECT)
    await settle()
    expect(returned.instance.view).toMatchObject({ phase: 'saved', locked: false })
    expect(backend.results).toHaveLength(1)
    // The cancelled key was only ever sent once, by the attempt that was lost before A left.
    expect(backend.creates.filter((create) => create.key === key)).toHaveLength(1)
    expect(backend.creates).toHaveLength(2)
    returned.instance.dispose()
  })

  it('completed and acknowledged by another window: "Saved earlier", the values are not put back, and no second record', async () => {
    const backend = start()
    const key = await leftWithASaveInMemory(backend, 'lose-response')
    expect(backend.results).toHaveLength(1)
    // Window B found it saved, showed it and acknowledged it.
    backend.operations.ack(OWNER, key)

    const returned = form()
    await settle()
    expect(returned.restored).toEqual([])
    expect(returned.instance.view).toMatchObject({
      phase: 'idle',
      locked: false,
      earlier: [{ key, status: 'saved' }],
    })
    expect(returned.saved).toMatchObject([{ earlier: true }])
    expect(returned.notSaved).toEqual([])
    expect(entryMemorySize().pending).toBe(0)
    await vi.advanceTimersByTimeAsync(10 * 60_000)
    expect(backend.creates).toHaveLength(1)
    expect(backend.results).toHaveLength(1)
    returned.instance.dispose()
  })

  it('cancelled by another window that went away before acknowledging it: values back, "Not saved", acknowledged here, one record', async () => {
    const backend = start()
    const key = await leftWithASaveInMemory(backend, 'lose-request')
    backend.operations.abandon(OWNER, key)
    expect(backend.operations.operations()[0]).toMatchObject({ acknowledgedAt: null })

    const returned = form()
    await settle()
    expect(returned.restored).toEqual([VALUES])
    expect(returned.instance.view).toMatchObject({
      phase: 'not-saved',
      locked: false,
      subject: SUBJECT,
      earlier: [],
    })
    expect(returned.notSaved).toEqual([{ error: cancelled, subject: SUBJECT }])
    expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull()

    returned.instance.submit(BODY, VALUES, SUBJECT)
    await settle()
    expect(returned.instance.view).toMatchObject({ phase: 'saved' })
    expect(backend.results).toHaveLength(1)
    returned.instance.dispose()
  })

  it('abandoned by this tab itself, answered after it left: "did not go through" as before, the values back, one record after saving again', async () => {
    // The server refuses a value above 50 (400); this tab settles that with its own abandon.
    const backend = start({
      resultWork: (body) =>
        (body.attributes as { value: number }).value > 50
          ? { status: 400, body: { status: 400, title: 'Bad Request', errors: [] } }
          : {
              status: 201,
              body: {
                id: '0193a1b2-0000-7000-8000-0000000009aa',
                accessionNo: BODY.accessionNo,
                department: DEPARTMENT,
                test: 'glucose',
                attributes: body.attributes,
              },
            },
    })
    const HIGH: Snapshot = { form: 'a value of 75' }
    const a = form()
    await settle()
    backend.network.abandon = ['hold']
    a.instance.submit({ ...BODY, attributes: { value: 75 } }, HIGH, SUBJECT)
    await settle()
    expect(a.instance.view).toMatchObject({ phase: 'checking', locked: true })
    // A leaves; its abandon is answered afterwards, to nobody.
    a.instance.dispose()
    backend.release()
    await settle()
    const [operation] = backend.operations.operations()
    expect(operation).toMatchObject({ status: 'ABANDONED', acknowledgedAt: null })
    expect(a.notSaved).toEqual([])
    expect(entryMemorySize().pending).toBe(1)

    const returned = form()
    await settle()
    expect(returned.restored).toEqual([HIGH])
    expect(returned.instance.view).toMatchObject({
      phase: 'idle',
      locked: false,
      earlier: [{ key: operation!.key, status: 'abandoned' }],
    })
    // Not "cancelled": no one else cancelled it.
    expect(returned.notSaved).toEqual([])
    expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull()
    expect(entryMemorySize().pending).toBe(0)

    returned.instance.submit(BODY, VALUES, SUBJECT)
    await settle()
    expect(returned.instance.view).toMatchObject({ phase: 'saved', locked: false })
    expect(backend.results).toHaveLength(1)
    expect(backend.creates).toHaveLength(2)
    returned.instance.dispose()
  })

  /*
   * M1.6: this tab's own abandon of a refused save is still on its way when the
   * form comes back, so the server still lists the save as ISSUED. The save is
   * never sent again: the returned form sends the abandon again and settles it
   * as "did not go through", never as "cancelled" (which would say another
   * window did it).
   */
  describe('abandoned by this tab itself, its abandon still on its way when the form returns (M1.6)', () => {
    const HIGH: Snapshot = { form: 'a value of 75' }

    /** The server refuses a value above 50 (400); this tab settles that with its own abandon. */
    function refusingBackend() {
      return start({
        resultWork: (body) =>
          (body.attributes as { value: number }).value > 50
            ? { status: 400, body: { status: 400, title: 'Bad Request', errors: [] } }
            : {
                status: 201,
                body: {
                  id: '0193a1b2-0000-7000-8000-0000000009ab',
                  accessionNo: BODY.accessionNo,
                  department: DEPARTMENT,
                  test: 'glucose',
                  attributes: body.attributes,
                },
              },
      })
    }

    /** Every abandon that left the browser, in order: conditional (M1.5d) or not. */
    function abandonsSent(backend: ReturnType<typeof start>) {
      return sentRequests(backend.fetch)
        .map((request) => new URL(request.url))
        .filter((url) => url.pathname.endsWith('/abandon'))
        .map((url) =>
          url.searchParams.get('ifInactive') === 'true' ? 'if-inactive' : 'unconditional',
        )
    }

    /** A's save is refused, A's own abandon is held on the network, and A leaves. */
    async function leftWhileOwnAbandonOnItsWay(backend: ReturnType<typeof start>) {
      const a = form()
      await settle()
      backend.network.abandon = ['hold']
      a.instance.submit({ ...BODY, attributes: { value: 75 } }, HIGH, SUBJECT)
      await settle()
      expect(a.instance.view).toMatchObject({ phase: 'checking', locked: true })
      a.instance.dispose()
      const [operation] = backend.operations.operations()
      expect(operation).toMatchObject({ status: 'ISSUED' })
      expect(backend.creates).toHaveLength(1)
      expect(a.notSaved).toEqual([])
      return operation!.key
    }

    /** The returned form shows "did not go through", the values back, and nothing "cancelled". */
    function expectDidNotGoThrough(returned: ReturnType<typeof form>, key: string) {
      expect(returned.restored).toEqual([HIGH])
      expect(returned.instance.view).toMatchObject({
        phase: 'idle',
        locked: false,
        earlier: [{ key, status: 'abandoned' }],
      })
      expect(returned.notSaved).toEqual([])
      expect(returned.saved).toEqual([])
    }

    /** Saving again makes exactly one record, with a new key. */
    async function savedAgain(
      backend: ReturnType<typeof start>,
      returned: ReturnType<typeof form>,
      key: string,
    ) {
      returned.instance.submit(BODY, VALUES, SUBJECT)
      await settle()
      expect(returned.instance.view).toMatchObject({ phase: 'saved', locked: false })
      expect(backend.results).toHaveLength(1)
      expect(backend.creates).toHaveLength(2)
      expect(backend.creates.filter((create) => create.key === key)).toHaveLength(1)
      returned.instance.dispose()
    }

    it('its first abandon lands first: no create on return, the abandon sent again, "did not go through", one acknowledgement', async () => {
      const backend = refusingBackend()
      const key = await leftWhileOwnAbandonOnItsWay(backend)
      // The returned form's own abandon is held too, so the first one lands first.
      backend.network.abandon = ['hold']

      const returned = form()
      await settle()
      expect(backend.operations.operations()[0]).toMatchObject({ status: 'ISSUED' })
      expect(backend.creates).toHaveLength(1)
      expect(abandonsSent(backend)).toEqual(['unconditional', 'unconditional'])
      expect(returned.instance.view).toMatchObject({ locked: true })

      backend.release() // A's abandon
      await settle()
      backend.release() // the returned form's
      await settle()
      expectDidNotGoThrough(returned, key)
      expect(backend.creates).toHaveLength(1)
      expect(abandonsSent(backend)).toEqual(['unconditional', 'unconditional'])
      expect(backend.calls.filter((call) => call === 'ack')).toHaveLength(1)
      expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull()
      expect(entryMemorySize().pending).toBe(0)
      await savedAgain(backend, returned, key)
    })

    it('its first abandon lands after the one sent again: the same outcome, and the late answer changes nothing', async () => {
      const backend = refusingBackend()
      const key = await leftWhileOwnAbandonOnItsWay(backend)

      const returned = form()
      await settle()
      expectDidNotGoThrough(returned, key)
      expect(backend.creates).toHaveLength(1)
      expect(abandonsSent(backend)).toEqual(['unconditional', 'unconditional'])
      expect(backend.calls.filter((call) => call === 'ack')).toHaveLength(1)

      backend.release() // A's abandon arrives last, answered to nobody
      await settle()
      expect(backend.operations.operations()[0]).toMatchObject({ status: 'ABANDONED' })
      expect(returned.instance.view).toMatchObject({ phase: 'idle', locked: false })
      expect(returned.notSaved).toEqual([])
      expect(backend.calls.filter((call) => call === 'ack')).toHaveLength(1)
      expect(entryMemorySize().pending).toBe(0)
      await savedAgain(backend, returned, key)
    })

    it.each(['lose-response', 'lose-request'] as const)(
      'the abandon sent again is lost (%s): "Save status unknown", retried, then "did not go through"; never sent as a create',
      async (lost) => {
        const backend = refusingBackend()
        const key = await leftWhileOwnAbandonOnItsWay(backend)
        backend.network.abandon = [lost]

        const returned = form()
        await settle()
        expect(returned.instance.view).toMatchObject({ phase: 'unknown', locked: true })
        expect(returned.notSaved).toEqual([])
        expect(backend.creates).toHaveLength(1)

        // The recovery gate's own retry: the list again, then the abandon again if still needed.
        await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))
        await settle()
        expectDidNotGoThrough(returned, key)
        expect(backend.creates).toHaveLength(1)
        // A lost answer: the abandon was applied, so the retry finds it ABANDONED and sends none.
        expect(abandonsSent(backend)).toEqual(
          lost === 'lose-response'
            ? ['unconditional', 'unconditional']
            : ['unconditional', 'unconditional', 'unconditional'],
        )
        expect(backend.calls.filter((call) => call === 'ack')).toHaveLength(1)

        backend.release() // A's abandon, last
        await settle()
        expect(returned.notSaved).toEqual([])
        await savedAgain(backend, returned, key)
      },
    )
  })

  /**
   * A's value above 50 is refused (400) and settled by A's own abandon, which is
   * held on the network; A leaves; the abandon is then applied, answered to nobody.
   */
  async function leftAfterOwnAbandon(): Promise<{
    backend: ReturnType<typeof start>
    key: string
    high: Snapshot
  }> {
    const backend = start({
      resultWork: (body) =>
        (body.attributes as { value: number }).value > 50
          ? { status: 400, body: { status: 400, title: 'Bad Request', errors: [] } }
          : {
              status: 201,
              body: {
                id: '0193a1b2-0000-7000-8000-0000000009ac',
                accessionNo: BODY.accessionNo,
                department: DEPARTMENT,
                test: 'glucose',
                attributes: body.attributes,
              },
            },
    })
    const high: Snapshot = { form: 'a value of 75' }
    const a = form()
    await settle()
    backend.network.abandon = ['hold']
    a.instance.submit({ ...BODY, attributes: { value: 75 } }, high, SUBJECT)
    await settle()
    expect(a.instance.view).toMatchObject({ phase: 'checking', locked: true })
    a.instance.dispose()
    backend.release()
    await settle()
    const [operation] = backend.operations.operations()
    expect(operation).toMatchObject({ status: 'ABANDONED', acknowledgedAt: null })
    expect(entryMemorySize().pending).toBe(1)
    return { backend, key: operation!.key, high }
  }

  /*
   * M1-U2b review round 1, finding 1: a restore says whether the save has
   * already ended, so a form that keeps its own "pending" state (corrective
   * actions) does not wait for an outcome that has already been given.
   */
  describe('a restore says whether the save has ended (M1-U2b review round 1, finding 1)', () => {
    it('abandoned by this tab itself: settled, and no outcome callback follows', async () => {
      const { key, high } = await leftAfterOwnAbandon()
      const returned = form()
      await settle()
      expect(returned.restored).toEqual([high])
      expect(returned.settledRestores).toEqual([true])
      expect(returned.notSaved).toEqual([])
      expect(returned.saved).toEqual([])
      expect(returned.instance.view).toMatchObject({
        phase: 'idle',
        locked: false,
        earlier: [{ key, status: 'abandoned' }],
      })
      returned.instance.dispose()
    })

    it('cancelled by another window: settled, followed by "Not saved"', async () => {
      const backend = start()
      const key = await leftWithASaveInMemory(backend, 'lose-request')
      backend.operations.abandon(OWNER, key)
      const returned = form()
      await settle()
      expect(returned.restored).toEqual([VALUES])
      expect(returned.settledRestores).toEqual([true])
      expect(returned.notSaved).toEqual([{ error: cancelled, subject: SUBJECT }])
      returned.instance.dispose()
    })

    it('still unresolved and retried: not settled; its outcome follows', async () => {
      const backend = start()
      await leftWithASaveInMemory(backend, 'lose-request')
      const returned = form()
      await settle()
      expect(returned.restored).toEqual([VALUES])
      expect(returned.settledRestores).toEqual([false])
      expect(returned.saved).toMatchObject([{ earlier: false }])
      returned.instance.dispose()
    })
  })

  /*
   * M1-U2b review round 1, privacy note 5: the held values are dropped only
   * once the outcome is on screen. A form that goes away in between leaves
   * them for the next visit, with the operation still unacknowledged.
   */
  describe('values kept until the outcome is on screen (M1-U2b review round 1, privacy note 5)', () => {
    /** A form that goes away while its outcome is being rendered (before `afterShown` resolves). */
    function goneBeforeShown() {
      const gone: { form: ReturnType<typeof form> | null } = { form: null }
      gone.form = form({
        afterShown: async () => {
          gone.form?.instance.dispose()
        },
      })
      return gone.form
    }

    it('cancelled by another window: the next visit restores the values and reports "Not saved" once', async () => {
      const backend = start()
      const key = await leftWithASaveInMemory(backend, 'lose-request')
      backend.operations.abandon(OWNER, key)

      goneBeforeShown()
      await settle()
      expect(entryMemorySize().pending).toBe(1)
      expect(backend.operations.operations()[0]).toMatchObject({
        status: 'ABANDONED',
        acknowledgedAt: null,
      })

      const returned = form()
      await settle()
      expect(returned.restored).toEqual([VALUES])
      expect(returned.notSaved).toEqual([{ error: cancelled, subject: SUBJECT }])
      expect(returned.instance.view).toMatchObject({ phase: 'not-saved', locked: false })
      expect(backend.calls.filter((call) => call === 'ack')).toHaveLength(1)
      expect(backend.operations.operations()[0]!.acknowledgedAt).not.toBeNull()
      expect(entryMemorySize().pending).toBe(0)
      returned.instance.dispose()
    })

    it('abandoned by this tab itself: the next visit restores the values and shows "did not go through" once', async () => {
      const { backend, key, high } = await leftAfterOwnAbandon()

      goneBeforeShown()
      await settle()
      expect(entryMemorySize().pending).toBe(1)
      expect(backend.operations.operations()[0]).toMatchObject({ acknowledgedAt: null })

      const returned = form()
      await settle()
      expect(returned.restored).toEqual([high])
      expect(returned.notSaved).toEqual([])
      expect(returned.instance.view).toMatchObject({
        phase: 'idle',
        locked: false,
        earlier: [{ key, status: 'abandoned' }],
      })
      expect(backend.calls.filter((call) => call === 'ack')).toHaveLength(1)
      expect(entryMemorySize().pending).toBe(0)
      returned.instance.dispose()
    })
  })

  it('the client copy of the cancelled-save answer is the one the fake backend gives', () => {
    expect(SAVE_CANCELLED_PROBLEM).toEqual(CANCELLED.body)
    expect(CANCELLED.status).toBe(SAVE_CANCELLED_PROBLEM.status)
  })
})

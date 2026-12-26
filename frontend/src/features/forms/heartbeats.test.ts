import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import type { Operation } from '@/api/entry'
import { announceSignedIn } from '@/api/identity'
import { ApiError, NetworkError } from '@/api/problem'
import { sessionStore } from '@/api/session'
import { resetSession, signIn } from '@/test/fakeApi'
import { FakeOperations, type FakeAnswer } from '@/test/fakeOperations'

import { clearEntryMemory, entryMemorySize } from './entryMemory'
import { HEARTBEAT_INTERVAL_MS, heartbeatsRunning } from './heartbeats'
import { retryDelayMs, SaveFlow, type SaveFlowApi, type SaveView } from './saveFlow'
import type { SaveKind } from './entryMemory'

/*
 * The first window keeps its save's lease (plan M1.5c): one heartbeat as soon
 * as the key arrives, then one every HEARTBEAT_INTERVAL_MS for each save of the
 * signed-in user that is being tried (an attempt in flight or a retry
 * scheduled), only while a session exists, from one timer. Errors are ignored.
 */

type Body = { value: number }
type Saved = { id: string }
type Mode = 'deliver' | 'lose-request' | 'hold' | 'server-error'

const OWNER = 'haemchem.entry'
const DEPARTMENT = 'haem-chem'
const SUBJECT = 'Glucose for NPHRL-261118-0001'

function toResult<T>(answer: FakeAnswer): T {
  if (answer.status >= 400) throw new ApiError(answer.status, answer.body, null)
  return answer.body as T
}

/** SaveFlows wired to one FakeOperations server; heartbeats recorded by key, apart from `calls`. */
function harness(server = new FakeOperations(), owner = OWNER) {
  const plan: Record<string, Mode[]> = { create: [], heartbeat: [] }
  const calls: string[] = []
  const heartbeats: string[] = []
  const held: (() => void)[] = []

  async function run<T>(name: string, call: () => FakeAnswer): Promise<T> {
    const mode = plan[name]?.shift() ?? 'deliver'
    if (mode === 'lose-request') throw new NetworkError()
    if (mode === 'server-error') throw new ApiError(500, { status: 500 }, null)
    if (mode === 'hold') await new Promise<void>((resolve) => held.push(resolve))
    return toResult<T>(call())
  }

  function api(kind: SaveKind): SaveFlowApi<Body, Saved> {
    const logged = <T>(name: string, call: () => FakeAnswer) => {
      calls.push(name)
      return run<T>(name, call)
    }
    return {
      issue: () => logged('issue', () => server.issue(owner, kind, DEPARTMENT)),
      create: (_, key) =>
        logged('create', () =>
          server.create(owner, key, kind, DEPARTMENT, () => ({
            status: 201,
            body: { id: `r-${key.slice(-2)}` },
          })),
        ),
      list: () => logged('list', () => server.list(owner, DEPARTMENT)),
      get: (key) => logged('get', () => server.get(owner, key)),
      abandon: (key) => logged('abandon', () => server.abandon(owner, key)),
      ack: (key) => logged('ack', () => server.ack(owner, key)),
      heartbeat: async (key) => {
        heartbeats.push(key)
        await run<unknown>('heartbeat', () => server.heartbeat(owner, key))
      },
      fetchResource: async (operation: Operation) => ({ id: operation.resource!.id }),
    }
  }

  function flow(kind: SaveKind = 'result') {
    const views: SaveView<Saved>[] = []
    const instance = new SaveFlow<Body, { form: string }, Saved>({
      owner,
      kind,
      department: DEPARTMENT,
      api: api(kind),
      onChange: (view) => views.push(view),
      hasSession: () => sessionStore.hasSession(),
    })
    return { instance, views }
  }

  /** A flow that has passed its recovery gate. */
  async function unlocked(kind: SaveKind = 'result') {
    const started = flow(kind)
    started.instance.start()
    await settle()
    expect(started.instance.view).toMatchObject({ phase: 'idle', locked: false })
    return started
  }

  return { server, plan, calls, heartbeats, flow, unlocked, release: () => held.shift()?.() }
}

async function settle() {
  await vi.advanceTimersByTimeAsync(0)
}

const keys = (server: FakeOperations) => server.operations().map((operation) => operation.key)

describe('heartbeats (M1.5c)', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    resetSession()
    clearEntryMemory()
    signIn(`test-token-${OWNER}`)
    announceSignedIn(OWNER)
  })
  afterEach(() => {
    resetSession()
    clearEntryMemory()
    vi.useRealTimers()
  })

  it('the interval is 5 s', () => {
    expect(HEARTBEAT_INTERVAL_MS).toBe(5_000)
  })

  it('one heartbeat when the key arrives, then one every 5 s while the attempt is in flight; none after the outcome', async () => {
    const h = harness()
    h.plan.create = ['hold']
    const { instance } = await h.unlocked()
    instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    const [key] = keys(h.server)
    expect(h.heartbeats).toEqual([key])
    expect(h.server.get(OWNER, key!).body).toMatchObject({ status: 'ISSUED', active: true })

    await vi.advanceTimersByTimeAsync(HEARTBEAT_INTERVAL_MS - 1)
    expect(h.heartbeats).toHaveLength(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(h.heartbeats).toHaveLength(2)
    await vi.advanceTimersByTimeAsync(HEARTBEAT_INTERVAL_MS * 4)
    expect(h.heartbeats).toEqual([key, key, key, key, key, key])
    // Twenty-five seconds in, past the 20 s lease, it is still active: every heartbeat renewed it.
    expect(h.server.get(OWNER, key!).body).toMatchObject({ active: true })

    h.release()
    await settle()
    expect(instance.view).toMatchObject({ phase: 'saved', locked: false })
    await vi.advanceTimersByTimeAsync(HEARTBEAT_INTERVAL_MS * 6)
    expect(h.heartbeats).toHaveLength(6)
    expect(heartbeatsRunning()).toBe(false)
    // Heartbeats are not operations calls: the call order keeps its meaning.
    expect(h.calls).toEqual(['list', 'issue', 'create', 'ack'])
  })

  it('every 5 s while a retry is scheduled, with nothing in flight', async () => {
    const h = harness()
    h.plan.create = ['lose-request', 'lose-request', 'lose-request', 'lose-request']
    const { instance } = await h.unlocked()
    instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    expect(instance.view).toMatchObject({ phase: 'unknown', locked: true })
    // Attempts at 0, 2, 6 and 14 s fail at once; between them only a retry is scheduled.
    await vi.advanceTimersByTimeAsync(HEARTBEAT_INTERVAL_MS * 5)
    expect(h.calls.filter((call) => call === 'create')).toHaveLength(4)
    expect(instance.view).toMatchObject({ phase: 'unknown', locked: true })
    expect(h.heartbeats).toHaveLength(6)
    expect(new Set(h.heartbeats).size).toBe(1)
  })

  it('none after the form went away with nothing in flight', async () => {
    const h = harness()
    h.plan.create = ['lose-request']
    const { instance } = await h.unlocked()
    instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    expect(instance.view.nextRetryAt).not.toBeNull()
    instance.dispose()
    await vi.advanceTimersByTimeAsync(HEARTBEAT_INTERVAL_MS * 6)
    expect(h.heartbeats).toHaveLength(1)
    expect(heartbeatsRunning()).toBe(false)
    // The save is still held in memory for the next visit; it is just not being tried.
    expect(entryMemorySize().pending).toBe(1)
  })

  it('continued while an attempt is still in flight after the form went away; stopped when it settles', async () => {
    const h = harness()
    h.plan.create = ['hold']
    const { instance } = await h.unlocked()
    instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    instance.dispose()
    await vi.advanceTimersByTimeAsync(HEARTBEAT_INTERVAL_MS * 2)
    expect(h.heartbeats).toHaveLength(3)
    h.release()
    await settle()
    await vi.advanceTimersByTimeAsync(HEARTBEAT_INTERVAL_MS * 4)
    expect(h.heartbeats).toHaveLength(3)
    expect(heartbeatsRunning()).toBe(false)
  })

  it('none without a session: not when the key arrives, and not while the attempt runs', async () => {
    resetSession()
    announceSignedIn(OWNER)
    expect(sessionStore.hasSession()).toBe(false)
    const h = harness()
    h.plan.create = ['hold']
    const { instance } = await h.unlocked()
    instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    expect(h.calls).toEqual(['list', 'issue', 'create'])
    await vi.advanceTimersByTimeAsync(HEARTBEAT_INTERVAL_MS * 4)
    expect(h.heartbeats).toEqual([])
  })

  it('none once the session has ended, though the attempt is still in flight', async () => {
    const h = harness()
    h.plan.create = ['hold']
    const { instance } = await h.unlocked()
    instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    expect(h.heartbeats).toHaveLength(1)
    // An expired session keeps the save in memory for the same user's return.
    sessionStore.end('expired')
    expect(entryMemorySize().pending).toBe(1)
    await vi.advanceTimersByTimeAsync(HEARTBEAT_INTERVAL_MS * 4)
    expect(h.heartbeats).toHaveLength(1)
  })

  it('none for another user’s saves', async () => {
    const h = harness()
    h.plan.create = ['hold']
    const { instance } = await h.unlocked()
    instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    expect(h.heartbeats).toHaveLength(1)
    // Another user signs in in this tab while the first user's attempt is still in flight.
    announceSignedIn('haemchem.head')
    await vi.advanceTimersByTimeAsync(HEARTBEAT_INTERVAL_MS * 4)
    expect(h.heartbeats).toHaveLength(1)
    expect(heartbeatsRunning()).toBe(false)
  })

  it('an error changes nothing: no view changes, the heartbeats go on, and the save completes', async () => {
    const h = harness()
    h.plan.create = ['hold']
    h.plan.heartbeat = ['lose-request', 'server-error', 'lose-request']
    const { instance, views } = await h.unlocked()
    instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    const shown = views.length
    const view = instance.view
    await vi.advanceTimersByTimeAsync(HEARTBEAT_INTERVAL_MS * 3)
    expect(h.heartbeats).toHaveLength(4)
    expect(views).toHaveLength(shown)
    expect(instance.view).toBe(view)
    h.release()
    await settle()
    expect(instance.view).toMatchObject({ phase: 'saved', locked: false })
  })

  it('one timer for every save being tried: one heartbeat per save per interval', async () => {
    const h = harness()
    h.plan.create = ['hold', 'hold']
    const results = await h.unlocked('result')
    const samples = await h.unlocked('sample')
    results.instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    await vi.advanceTimersByTimeAsync(2_000)
    samples.instance.submit({ value: 1 }, { form: 'b' }, 'Sample NPHRL-261118-0002')
    await settle()
    const [result, sample] = keys(h.server)
    expect(h.heartbeats).toEqual([result, sample])
    // The one timer started with the first save ticks at 5 s: both saves, once each.
    await vi.advanceTimersByTimeAsync(3_000)
    expect(h.heartbeats).toEqual([result, sample, result, sample])
    await vi.advanceTimersByTimeAsync(HEARTBEAT_INTERVAL_MS)
    expect(h.heartbeats).toEqual([result, sample, result, sample, result, sample])
  })

  it('no timer is left when nothing is trying; clearEntryMemory stops it', async () => {
    const h = harness()
    const { instance } = await h.unlocked()
    expect(heartbeatsRunning()).toBe(false)
    instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    expect(instance.view).toMatchObject({ phase: 'saved' })
    expect(heartbeatsRunning()).toBe(false)

    h.plan.create = ['hold']
    instance.submit({ value: 7.3 }, { form: 'b' }, SUBJECT)
    await settle()
    expect(heartbeatsRunning()).toBe(true)
    const sent = h.heartbeats.length
    clearEntryMemory()
    expect(heartbeatsRunning()).toBe(false)
    await vi.advanceTimersByTimeAsync(HEARTBEAT_INTERVAL_MS * 4)
    expect(h.heartbeats).toHaveLength(sent)
  })

  it('a retry waiting for its delay keeps the lease past 20 s; the retry then completes with the same key', async () => {
    const h = harness()
    h.plan.create = ['lose-request', 'lose-request', 'lose-request', 'lose-request', 'lose-request']
    const { instance } = await h.unlocked()
    instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    const [key] = keys(h.server)
    // Attempts at 0, 2, 6, 14 and 29 s fail; the next waits 30 s, until 59 s.
    await vi.advanceTimersByTimeAsync(55_000)
    expect(h.server.get(OWNER, key!).body).toMatchObject({ status: 'ISSUED', active: true })
    await vi.advanceTimersByTimeAsync(retryDelayMs(6, null))
    expect(instance.view).toMatchObject({ phase: 'saved', locked: false })
    expect(new Set(h.server.creates.map((create) => create.key))).toEqual(new Set([key]))
  })
})

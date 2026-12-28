import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import type { Operation } from '@/api/entry'
import { ApiError, NetworkError } from '@/api/problem'
import { FAKE_LEASE_MS, FakeOperations, type FakeAnswer } from '@/test/fakeOperations'

import { announceSignedIn } from '@/api/identity'

import {
  clearEntryMemory,
  entryMemorySize,
  pendingSaves,
  peekHandoff,
  setHandoff,
} from './entryMemory'
import {
  isRecordBusy,
  retryDelayMs,
  SaveFlow,
  WAIT_POLL_MS,
  type SaveFlowApi,
  type SaveView,
} from './saveFlow'

type Body = { value: number }
type Saved = { id: string }
type Mode =
  | 'deliver'
  | 'lose-request'
  | 'lose-response'
  | 'hold'
  | 'fake-409-after-write'
  | 'record-busy'
  | 'service-busy'

/** The server's 503 when a save's lock wait timed out and it was rolled back (plan S2.13). */
const RECORD_BUSY = {
  type: '/problems/record-busy',
  title: 'This record is busy',
  status: 503,
  detail:
    'Another task is using this record, so this request could not finish in time. Check whether the save went through before entering it again.',
  instance: '/',
}

const OWNER = 'haemchem.entry'
const DEPARTMENT = 'haem-chem'

function toResult<T>(answer: FakeAnswer): T {
  if (answer.status >= 400) throw new ApiError(answer.status, answer.body, null)
  return answer.body as T
}

/** A SaveFlow wired to a FakeOperations server, with per-call network behaviour. */
function harness(server = new FakeOperations(), owner = OWNER) {
  const plan: Record<string, Mode[]> = {
    create: [],
    abandon: [],
    list: [],
    ack: [],
    issue: [],
    fetch: [],
    get: [],
  }
  const calls: string[] = []
  /** Heartbeats by key (M1.5c), kept apart from `calls` so every call-order assertion keeps its meaning. */
  const heartbeats: string[] = []
  /** Every abandon sent, and whether it was the conditional one (M1.5d), apart from `calls`. */
  const abandons: { key: string; ifInactive: boolean }[] = []
  const held: ((value?: unknown) => void)[] = []
  let work: (body: Body) => FakeAnswer = () => ({ status: 201, body: { id: 'r-1' } })

  async function run<T>(name: string, call: () => FakeAnswer): Promise<T> {
    calls.push(name)
    const mode = plan[name]!.shift() ?? 'deliver'
    if (mode === 'lose-request') throw new NetworkError()
    if (mode === 'hold') await new Promise((resolve) => held.push(resolve))
    // Rolled back on the server: nothing of this attempt is written.
    if (mode === 'record-busy') throw new ApiError(503, RECORD_BUSY, 5)
    if (mode === 'service-busy') {
      throw new ApiError(503, { status: 503, title: 'Service Unavailable' }, 5)
    }
    const answer = call()
    if (mode === 'lose-response') throw new NetworkError()
    if (mode === 'fake-409-after-write') {
      throw new ApiError(409, { status: 409, title: 'Result already recorded' }, null)
    }
    return toResult<T>(answer)
  }

  const api: SaveFlowApi<Body, Saved> = {
    issue: () => run('issue', () => server.issue(owner, 'result', DEPARTMENT)),
    create: (body, key) =>
      run('create', () => server.create(owner, key, 'result', DEPARTMENT, () => work(body))),
    list: () => run('list', () => server.list(owner, DEPARTMENT)),
    get: (key) => run('get', () => server.get(owner, key)),
    abandon: (key, options) => {
      abandons.push({ key, ifInactive: options?.ifInactive === true })
      return run('abandon', () => server.abandon(owner, key, options))
    },
    ack: (key) => run('ack', () => server.ack(owner, key)),
    heartbeat: async (key) => {
      heartbeats.push(key)
      toResult(server.heartbeat(owner, key))
    },
    fetchResource: (operation: Operation) =>
      run('fetch', () => ({ status: 200, body: { id: operation.resource!.id } })),
  }

  function flow() {
    const views: SaveView<Saved>[] = []
    const restored: unknown[] = []
    const notSaved: { error: unknown; subject: string | null }[] = []
    const instance = new SaveFlow<Body, { form: string }, Saved>({
      owner,
      kind: 'result',
      department: DEPARTMENT,
      api,
      onChange: (view) => views.push(view),
      onRestore: (snapshot) => restored.push(snapshot),
      onNotSaved: (error, subject) => notSaved.push({ error, subject }),
      hasSession: () => true,
    })
    return { instance, views, restored, notSaved }
  }

  return {
    server,
    plan,
    calls,
    heartbeats,
    abandons,
    flow,
    api,
    setWork: (next: (body: Body) => FakeAnswer) => (work = next),
    release: () => held.shift()?.(),
  }
}

/** Let every pending promise chain settle (no timers are advanced). */
async function settle() {
  await vi.advanceTimersByTimeAsync(0)
}

const keysOfCreates = (server: FakeOperations) => server.creates.map((create) => create.key)

describe('SaveFlow (plan S1.13b)', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    clearEntryMemory()
    announceSignedIn(OWNER)
  })
  afterEach(() => {
    vi.useRealTimers()
    clearEntryMemory()
  })

  it('stays locked while it checks, then unlocks when nothing is unresolved', async () => {
    const h = harness()
    const { instance } = h.flow()
    instance.start()
    expect(instance.view).toMatchObject({ phase: 'checking', locked: true })
    await settle()
    expect(instance.view).toMatchObject({ phase: 'idle', locked: false, earlier: [] })
    expect(h.calls).toEqual(['list'])
  })

  it('issues a key, creates, acknowledges, then unlocks', async () => {
    const h = harness()
    const { instance } = h.flow()
    instance.start()
    await settle()
    instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
    expect(instance.view).toMatchObject({ phase: 'saving', locked: true })
    await settle()
    expect(h.calls).toEqual(['list', 'issue', 'create', 'ack'])
    expect(instance.view).toMatchObject({ phase: 'saved', locked: false, data: { id: 'r-1' } })
    expect(h.server.operations()).toMatchObject([{ status: 'COMPLETED' }])
    expect(h.server.operations()[0]!.acknowledgedAt).not.toBeNull()
    expect(entryMemorySize().pending).toBe(0)
  })

  it('lost responses, then the timers retry with the same key until saved', async () => {
    const h = harness()
    h.plan.create = ['lose-request', 'lose-response']
    const { instance } = h.flow()
    instance.start()
    await settle()
    instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
    await settle()
    expect(instance.view).toMatchObject({ phase: 'unknown', locked: true, attempts: 0 })
    await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))
    expect(instance.view).toMatchObject({ phase: 'unknown', attempts: 1 })
    // The second attempt wrote; its answer was lost. The third replays it.
    await vi.advanceTimersByTimeAsync(retryDelayMs(2, null))
    expect(instance.view).toMatchObject({ phase: 'saved', locked: false })
    expect(new Set(keysOfCreates(h.server)).size).toBe(1)
    expect(h.server.creates.filter((create) => create.wrote)).toHaveLength(1)
    expect(h.calls.filter((call) => call === 'issue')).toHaveLength(1)
  })

  it('a first-attempt rejection abandons the key, says "Not saved", and the correction gets a new key', async () => {
    const h = harness()
    h.setWork((body) =>
      body.value > 60
        ? { status: 400, body: { status: 400, errors: [] } }
        : { status: 201, body: { id: 'r-2' } },
    )
    const { instance } = h.flow()
    instance.start()
    await settle()
    instance.submit({ value: 75 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
    await settle()
    expect(instance.view).toMatchObject({ phase: 'not-saved', locked: false })
    expect(h.calls).toEqual(['list', 'issue', 'create', 'abandon', 'ack'])
    instance.submit({ value: 7.2 }, { form: 'b' }, 'Glucose for NPHRL-261118-0001')
    await settle()
    expect(instance.view).toMatchObject({ phase: 'saved', data: { id: 'r-2' } })
    const [first, second] = h.server.operations()
    expect(first).toMatchObject({ status: 'ABANDONED' })
    expect(second).toMatchObject({ status: 'COMPLETED' })
    expect(first!.key).not.toBe(second!.key)
  })

  it('a retry answered with a domain 409 ends as "Not saved", never a loop', async () => {
    const h = harness()
    h.plan.create = ['lose-request']
    h.setWork(() => ({ status: 409, body: { status: 409, title: 'Result already recorded' } }))
    const { instance } = h.flow()
    instance.start()
    await settle()
    instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
    await settle()
    expect(instance.view.phase).toBe('unknown')
    await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))
    expect(instance.view).toMatchObject({ phase: 'not-saved', locked: false })
    await vi.advanceTimersByTimeAsync(10 * 60_000)
    expect(h.server.creates).toHaveLength(1)
  })

  it('abandon that finds COMPLETED (an earlier attempt wrote) says "Saved"', async () => {
    const h = harness()
    h.plan.create = ['fake-409-after-write']
    const { instance } = h.flow()
    instance.start()
    await settle()
    instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
    await settle()
    expect(instance.view).toMatchObject({ phase: 'saved', locked: false, data: { id: 'r-1' } })
  })

  it('a lost abandon answer stays "Save status unknown" and abandon is retried', async () => {
    const h = harness()
    h.setWork(() => ({ status: 422, body: { status: 422, errors: [] } }))
    h.plan.abandon = ['lose-response']
    const { instance } = h.flow()
    instance.start()
    await settle()
    instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
    await settle()
    expect(instance.view).toMatchObject({ phase: 'unknown', locked: true })
    await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))
    expect(instance.view).toMatchObject({ phase: 'not-saved', locked: false })
    expect(h.calls.filter((call) => call === 'abandon')).toHaveLength(2)
  })

  it('a failed acknowledgement keeps the form locked and is retried', async () => {
    const h = harness()
    h.plan.ack = ['lose-request']
    const { instance } = h.flow()
    instance.start()
    await settle()
    instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
    await settle()
    expect(instance.view).toMatchObject({ phase: 'saved', locked: true })
    await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))
    expect(instance.view).toMatchObject({ phase: 'saved', locked: false })
  })

  describe('recovery gate', () => {
    it('COMPLETED: "Saved earlier", acknowledged, no new key and no create', async () => {
      const h = harness()
      h.plan.create = ['lose-response']
      const first = h.flow()
      first.instance.start()
      await settle()
      first.instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
      await settle()
      first.instance.dispose()
      // A reload: memory is gone.
      clearEntryMemory()
      announceSignedIn(OWNER)
      const calls = h.calls.length
      const second = h.flow()
      second.instance.start()
      await settle()
      expect(second.instance.view).toMatchObject({
        phase: 'idle',
        locked: false,
        earlier: [{ status: 'saved', data: { id: 'r-1' } }],
      })
      expect(h.calls.slice(calls)).toEqual(['list', 'fetch', 'ack'])
    })

    it('ISSUED without a payload: abandoned, "did not go through", and a late create gets 409', async () => {
      const h = harness()
      h.plan.create = ['lose-request']
      const first = h.flow()
      first.instance.start()
      await settle()
      first.instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
      await settle()
      const key = h.server.operations()[0]!.key
      first.instance.dispose()
      clearEntryMemory()
      announceSignedIn(OWNER)
      const second = h.flow()
      second.instance.start()
      await settle()
      // M1.5d: the save's lease is still fresh, so the reloaded form waits; nothing is cancelled yet.
      expect(second.instance.view).toMatchObject({
        phase: 'waiting',
        locked: true,
        waitingFor: { key },
      })
      expect(h.abandons.filter((abandon) => !abandon.ifInactive)).toEqual([])
      await vi.advanceTimersByTimeAsync(FAKE_LEASE_MS + WAIT_POLL_MS)
      expect(h.abandons.filter((abandon) => !abandon.ifInactive)).toEqual([])
      expect(second.instance.view).toMatchObject({
        phase: 'idle',
        earlier: [{ status: 'abandoned' }],
      })
      // The original request, arriving late, is refused and writes nothing.
      expect(
        h.server.create(OWNER, key, 'result', DEPARTMENT, () => ({
          status: 201,
          body: { id: 'x' },
        })),
      ).toMatchObject({
        status: 409,
        body: { title: 'Save cancelled' },
      })
      expect(h.server.creates).toHaveLength(0)
    })

    it('ISSUED with its payload in memory: retried with the same key, values restored', async () => {
      const h = harness()
      h.plan.create = ['lose-request']
      const first = h.flow()
      first.instance.start()
      await settle()
      first.instance.submit({ value: 7.2 }, { form: 'kept' }, 'Glucose for NPHRL-261118-0001')
      await settle()
      first.instance.dispose()
      const second = h.flow()
      second.instance.start()
      await settle()
      expect(second.restored).toEqual([{ form: 'kept' }])
      expect(second.instance.view).toMatchObject({ phase: 'saved', locked: false })
      expect(h.calls.filter((call) => call === 'issue')).toHaveLength(1)
      expect(new Set(keysOfCreates(h.server)).size).toBe(1)
    })

    it('a remount during a delayed first-attempt rejection attaches and unlocks', async () => {
      const h = harness()
      h.setWork(() => ({ status: 400, body: { status: 400, errors: [] } }))
      h.plan.create = ['hold']
      const first = h.flow()
      first.instance.start()
      await settle()
      first.instance.submit({ value: 75 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
      await settle()
      first.instance.dispose()
      const second = h.flow()
      second.instance.start()
      await settle()
      expect(second.instance.view).toMatchObject({ phase: 'unknown', locked: true })
      h.release()
      await settle()
      expect(second.instance.view).toMatchObject({ phase: 'not-saved', locked: false })
      // One create only: the remounted form attached to the running attempt.
      expect(h.calls.filter((call) => call === 'create')).toHaveLength(1)
      expect(entryMemorySize().pending).toBe(0)
    })

    it('a network failure while checking is "Save status unknown"; the timer checks again', async () => {
      const h = harness()
      h.plan.list = ['lose-request']
      const { instance } = h.flow()
      instance.start()
      await settle()
      expect(instance.view).toMatchObject({ phase: 'unknown', locked: true })
      await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))
      expect(instance.view).toMatchObject({ phase: 'idle', locked: false })
    })

    it('a save whose access was revoked stays unknown and locked, and never gets a new key', async () => {
      const h = harness()
      h.plan.create = ['lose-response']
      const first = h.flow()
      first.instance.start()
      await settle()
      first.instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
      await settle()
      first.instance.dispose()
      h.server.revoked.add(`${OWNER}|${DEPARTMENT}`)
      const second = h.flow()
      second.instance.start()
      await settle()
      expect(second.instance.view).toMatchObject({ phase: 'unknown', locked: true })
      await vi.advanceTimersByTimeAsync(10 * 60_000)
      expect(second.instance.view).toMatchObject({ phase: 'unknown', locked: true })
      expect(second.instance.view.earlier).toEqual([])
      expect(h.calls.filter((call) => call === 'issue')).toHaveLength(1)
      // Access restored: recovery completes.
      h.server.revoked.clear()
      second.instance.retryNow()
      await settle()
      expect(second.instance.view).toMatchObject({
        phase: 'idle',
        locked: false,
        earlier: [{ status: 'saved', data: { id: 'r-1' } }],
      })
    })

    it('an issue refused with 409 (another tab) goes back to recovery', async () => {
      const server = new FakeOperations()
      const tabA = harness(server)
      const tabB = harness(server)
      const a = tabA.flow()
      const b = tabB.flow()
      a.instance.start()
      b.instance.start()
      await settle()
      tabA.plan.create = ['lose-response']
      a.instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
      await settle()
      expect(a.instance.view.phase).toBe('unknown')
      b.instance.submit({ value: 5.1 }, { form: 'b' }, 'Glucose for NPHRL-261118-0002')
      await settle()
      // B could not start a new save; it settled A's save instead (same user, payload in memory).
      expect(tabB.calls).toContain('issue')
      expect(server.operations()).toHaveLength(1)
      // B's own press is never dropped: it ends as "Not saved" for B's own sample.
      expect(b.instance.view).toMatchObject({
        phase: 'not-saved',
        locked: false,
        subject: 'Glucose for NPHRL-261118-0002',
      })
      expect(b.notSaved.map((outcome) => outcome.subject)).toEqual([
        'Glucose for NPHRL-261118-0002',
      ])
    })
  })

  describe('a save refused because another session holds one (S1.15)', () => {
    const OWN = 'Glucose for NPHRL-261118-0002'

    /**
     * A save of another session: the server knows it, this page's memory does not.
     * Not committed, it needs its window stated (M1.5d): `silent`, that window
     * stopped more than the lease ago (its lease has lapsed); `trying`, it is
     * still being tried (its lease is fresh).
     */
    function otherSessionSave(
      server: FakeOperations,
      ...[committed, window]: [true] | [boolean, 'silent' | 'trying']
    ) {
      const { key } = server.issue(OWNER, 'result', DEPARTMENT).body as Operation
      if (committed) {
        server.create(OWNER, key, 'result', DEPARTMENT, () => ({
          status: 201,
          body: { id: 'r-other' },
        }))
      } else if (window === 'silent') {
        server.lapse(key)
      }
      return key
    }

    async function unlockedFlow(h: ReturnType<typeof harness>) {
      const flow = h.flow()
      flow.instance.start()
      await settle()
      expect(flow.instance.view).toMatchObject({ phase: 'idle', locked: false })
      return flow
    }

    it('recovery finds the other save saved: both outcomes are reported, separately', async () => {
      const h = harness()
      const { instance, views, notSaved } = await unlockedFlow(h)
      otherSessionSave(h.server, true)
      instance.submit({ value: 5 }, { form: 'b' }, OWN)
      await settle()

      expect(instance.view).toMatchObject({
        phase: 'not-saved',
        locked: false,
        subject: OWN,
        data: null,
        earlier: [{ status: 'saved', data: { id: 'r-other' } }],
      })
      expect(notSaved).toHaveLength(1)
      expect(notSaved[0]!.subject).toBe(OWN)
      expect(notSaved[0]!.error).toMatchObject({ status: 409 })
      // The refused press sent nothing, and the other save is acknowledged once it was shown.
      expect(h.calls).toEqual(['list', 'issue', 'list', 'fetch', 'ack'])
      expect(h.server.creates).toHaveLength(1)
      expect(h.server.operations()[0]!.acknowledgedAt).not.toBeNull()
      // The form stays locked until the moment it reports this sample.
      const firstUnlocked = views.findIndex(
        (view, index) => index > 0 && view.earlier.length > 0 && !view.locked,
      )
      expect(views[firstUnlocked]).toMatchObject({ phase: 'not-saved', subject: OWN })
    })

    it('recovery finds the other save not saved: it is cancelled and this one is "Not saved"', async () => {
      const h = harness()
      const { instance, notSaved } = await unlockedFlow(h)
      otherSessionSave(h.server, false, 'silent')
      instance.submit({ value: 5 }, { form: 'b' }, OWN)
      await settle()

      expect(instance.view).toMatchObject({
        phase: 'not-saved',
        locked: false,
        subject: OWN,
        earlier: [{ status: 'abandoned' }],
      })
      expect(notSaved.map((outcome) => outcome.subject)).toEqual([OWN])
      expect(h.server.operations()[0]).toMatchObject({ status: 'ABANDONED' })
      expect(h.server.operations()[0]!.acknowledgedAt).not.toBeNull()
      expect(h.server.creates).toHaveLength(0)
    })

    it('recovery stays unknown: locked, no claim about this sample, reported once it resolves', async () => {
      const h = harness()
      const { instance, views, notSaved } = await unlockedFlow(h)
      otherSessionSave(h.server, true)
      h.plan.list = ['lose-request']
      const before = views.length
      instance.submit({ value: 5 }, { form: 'b' }, OWN)
      await settle()

      expect(instance.view).toMatchObject({ phase: 'unknown', locked: true, subject: null })
      expect(notSaved).toEqual([])
      // Nothing was sent for this press, so no check is ever worded as being about it.
      const checks = views.slice(before).filter((view) => view.phase !== 'saving')
      expect(checks.every((view) => view.subject === null)).toBe(true)

      await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))
      expect(instance.view).toMatchObject({ phase: 'not-saved', locked: false, subject: OWN })
      expect(notSaved.map((outcome) => outcome.subject)).toEqual([OWN])
    })

    it('the form going away during recovery reports nothing and acknowledges nothing', async () => {
      const h = harness()
      const { instance, views, notSaved } = await unlockedFlow(h)
      otherSessionSave(h.server, true)
      h.plan.list = ['hold']
      instance.submit({ value: 5 }, { form: 'b' }, OWN)
      await settle()
      instance.dispose()
      const shown = views.length
      h.release()
      await settle()

      expect(notSaved).toEqual([])
      expect(views.length).toBe(shown)
      expect(h.calls.at(-1)).toBe('list')
      expect(h.server.operations()[0]!.acknowledgedAt).toBeNull()
    })

    it('the form going away while the other outcome is acknowledged reports nothing', async () => {
      const h = harness()
      const { instance, views, notSaved } = await unlockedFlow(h)
      otherSessionSave(h.server, true)
      h.plan.ack = ['hold']
      instance.submit({ value: 5 }, { form: 'b' }, OWN)
      await settle()
      expect(h.calls.at(-1)).toBe('ack')
      instance.dispose()
      const shown = views.length
      h.release()
      await settle()

      expect(notSaved).toEqual([])
      expect(views.length).toBe(shown)
      expect(instance.view.locked).toBe(true)
    })

    it('another user signing in during recovery gets nothing of the refused save', async () => {
      const h = harness()
      const { instance, views, notSaved } = await unlockedFlow(h)
      otherSessionSave(h.server, true)
      h.plan.list = ['hold']
      instance.submit({ value: 5 }, { form: 'b' }, OWN)
      await settle()
      announceSignedIn('haemchem.head')
      const shown = views.length
      h.release()
      await settle()

      expect(notSaved).toEqual([])
      expect(views.length).toBe(shown)
      expect(instance.view.locked).toBe(true)
      expect(h.server.operations()[0]!.acknowledgedAt).toBeNull()
      expect(entryMemorySize()).toMatchObject({ owner: 'haemchem.head', pending: 0 })
    })

    it('pressing Save again after recovery saves exactly once, with a new key', async () => {
      const h = harness()
      const { instance, notSaved } = await unlockedFlow(h)
      const other = otherSessionSave(h.server, true)
      instance.submit({ value: 5 }, { form: 'b' }, OWN)
      await settle()
      expect(instance.view.phase).toBe('not-saved')

      h.setWork(() => ({ status: 201, body: { id: 'r-own' } }))
      instance.submit({ value: 5 }, { form: 'b' }, OWN)
      await settle()

      expect(instance.view).toMatchObject({
        phase: 'saved',
        locked: false,
        data: { id: 'r-own' },
        earlier: [],
      })
      expect(notSaved).toHaveLength(1)
      const own = h.server.creates.filter((create) => create.key !== other)
      expect(own).toHaveLength(1)
      expect(own[0]!.wrote).toBe(true)
      expect(h.server.operations().every((operation) => operation.acknowledgedAt !== null)).toBe(
        true,
      )
    })

    it('marks the view as refused from the refusal until the next press', async () => {
      const h = harness()
      const { instance, views } = await unlockedFlow(h)
      otherSessionSave(h.server, true)
      expect(instance.view.refused).toBe(false)
      instance.submit({ value: 5 }, { form: 'b' }, OWN)
      await settle()

      // Every view that shows the other save's outcome already knows this press was refused.
      const withOutcome = views.filter((view) => view.earlier.length > 0)
      expect(withOutcome.length).toBeGreaterThan(0)
      expect(withOutcome.every((view) => view.refused)).toBe(true)
      // Correcting a value clears the status line, not the fact that the press was refused.
      instance.dismiss()
      expect(instance.view).toMatchObject({ phase: 'idle', refused: true })

      instance.submit({ value: 5 }, { form: 'b' }, OWN)
      await settle()
      expect(instance.view).toMatchObject({ phase: 'saved', refused: false })
    })

    it.each([
      ['abandon', 'lose-request', false],
      ['abandon', 'lose-response', false],
      ['fetch', 'lose-request', true],
      ['fetch', 'lose-response', true],
      ['ack', 'lose-request', true],
      ['ack', 'lose-response', true],
      ['ack', 'lose-request', false],
      ['ack', 'lose-response', false],
    ] as const)(
      'a %s answer lost (%s, other save committed: %s) keeps the form locked, reports once, and a retry saves',
      async (call, mode, committed) => {
        const h = harness()
        const { instance, views, notSaved } = await unlockedFlow(h)
        otherSessionSave(h.server, committed, 'silent')
        h.plan[call] = [mode]
        const before = views.length
        instance.submit({ value: 5 }, { form: 'b' }, OWN)
        await settle()

        expect(instance.view).toMatchObject({ phase: 'unknown', locked: true, subject: null })
        expect(notSaved).toEqual([])

        await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))

        expect(instance.view).toMatchObject({ phase: 'not-saved', locked: false, subject: OWN })
        expect(notSaved.map((outcome) => outcome.subject)).toEqual([OWN])
        expect(instance.view.earlier).toHaveLength(1)
        expect(instance.view.earlier[0]!.status).toBe(committed ? 'saved' : 'abandoned')
        // Locked from the press until the moment this sample's outcome is reported.
        const after = views.slice(before)
        const firstOpen = after.findIndex((view) => !view.locked)
        expect(after[firstOpen]).toMatchObject({ phase: 'not-saved', subject: OWN })
        expect(after.slice(0, firstOpen).every((view) => view.locked)).toBe(true)

        await vi.advanceTimersByTimeAsync(10 * 60_000)
        expect(notSaved).toHaveLength(1)

        h.setWork(() => ({ status: 201, body: { id: 'r-own' } }))
        instance.submit({ value: 5 }, { form: 'b' }, OWN)
        await settle()
        expect(instance.view).toMatchObject({
          phase: 'saved',
          locked: false,
          data: { id: 'r-own' },
          refused: false,
        })
        expect(notSaved).toHaveLength(1)
        expect(h.server.operations().every((op) => op.acknowledgedAt !== null)).toBe(true)
      },
    )

    it('a refused save reports once: moving on to the next entry does not bring it back', async () => {
      const h = harness()
      const { instance, notSaved } = await unlockedFlow(h)
      otherSessionSave(h.server, false, 'silent')
      instance.submit({ value: 5 }, { form: 'b' }, OWN)
      await settle()
      instance.dismiss()
      await vi.advanceTimersByTimeAsync(10 * 60_000)

      expect(instance.view).toMatchObject({ phase: 'idle', locked: false, subject: null })
      expect(notSaved).toHaveLength(1)
    })
  })

  describe('stale continuations (Codex S1.13 round 2)', () => {
    it('a key issued after another user signed in is dropped; B’s work survives', async () => {
      const h = harness()
      h.plan.issue = ['hold']
      const { instance } = h.flow()
      instance.start()
      await settle()
      instance.submit({ value: 7.2 }, { form: 'A’s values' }, 'Glucose for NPHRL-261118-0001')
      await settle()
      // A leaves; B signs in and has work of their own in memory.
      announceSignedIn('haemchem.head')
      setHandoff('haemchem.head', DEPARTMENT, 'NPHRL-261118-0042')
      h.release()
      await settle()
      expect(entryMemorySize()).toEqual({
        owner: 'haemchem.head',
        pending: 0,
        handoff: true,
        remembered: 0,
      })
      expect(peekHandoff('haemchem.head', DEPARTMENT)).toBe('NPHRL-261118-0042')
      expect(h.calls).toEqual(['list', 'issue'])
    })

    it('a key issued after the form went away is not resumed from memory', async () => {
      const h = harness()
      h.plan.issue = ['hold']
      const { instance } = h.flow()
      instance.start()
      await settle()
      instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
      await settle()
      instance.dispose()
      h.release()
      await settle()
      expect(entryMemorySize().pending).toBe(0)
      expect(h.calls).toEqual(['list', 'issue'])
      // The next visit settles the issued key as "did not go through".
      const next = h.flow()
      next.instance.start()
      await settle()
      // M1.5d: once its lease has lapsed (nothing renews it), not before.
      expect(next.instance.view).toMatchObject({ phase: 'waiting', locked: true })
      expect(h.abandons.filter((abandon) => !abandon.ifInactive)).toEqual([])
      await vi.advanceTimersByTimeAsync(FAKE_LEASE_MS + WAIT_POLL_MS)
      expect(h.abandons.filter((abandon) => !abandon.ifInactive)).toEqual([])
      expect(next.instance.view).toMatchObject({
        phase: 'idle',
        earlier: [{ status: 'abandoned' }],
      })
    })

    it('leaving during the recovered-record fetch acknowledges nothing; the next visit still recovers it', async () => {
      const h = harness()
      h.plan.create = ['lose-response']
      const first = h.flow()
      first.instance.start()
      await settle()
      first.instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
      await settle()
      first.instance.dispose()
      clearEntryMemory()
      announceSignedIn(OWNER)
      h.plan.fetch = ['hold']
      const second = h.flow()
      second.instance.start()
      await settle()
      expect(h.calls.slice(-2)).toEqual(['list', 'fetch'])
      second.instance.dispose()
      h.release()
      await settle()
      expect(h.calls.at(-1)).toBe('fetch')
      expect(h.server.operations()[0]!.acknowledgedAt).toBeNull()
      expect(second.views.some((view) => view.earlier.length > 0)).toBe(false)
      const third = h.flow()
      third.instance.start()
      await settle()
      expect(third.instance.view).toMatchObject({
        phase: 'idle',
        earlier: [{ status: 'saved', data: { id: 'r-1' } }],
      })
      expect(h.server.operations()[0]!.acknowledgedAt).not.toBeNull()
    })

    it('an identity change during recovery gives B nothing of A’s outcome', async () => {
      const h = harness()
      h.plan.create = ['lose-response']
      const first = h.flow()
      first.instance.start()
      await settle()
      first.instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
      await settle()
      first.instance.dispose()
      h.plan.fetch = ['hold']
      const seen: unknown[] = []
      const recovering = new SaveFlow<Body, { form: string }, Saved>({
        owner: OWNER,
        kind: 'result',
        department: DEPARTMENT,
        api: h.api,
        onChange: () => {},
        onSaved: (data) => {
          seen.push(data)
          setHandoff(OWNER, DEPARTMENT, 'NPHRL-261118-0001')
        },
        hasSession: () => true,
      })
      recovering.start()
      await settle()
      // B signs in while A's recovery waits for the record.
      announceSignedIn('haemchem.head')
      h.release()
      await settle()
      expect(seen).toEqual([])
      expect(entryMemorySize()).toMatchObject({
        owner: 'haemchem.head',
        handoff: false,
        pending: 0,
      })
      expect(h.server.operations()[0]!.acknowledgedAt).toBeNull()
    })

    it('an abandon answered after the form went away shows and acknowledges nothing', async () => {
      const h = harness()
      h.setWork(() => ({ status: 400, body: { status: 400, errors: [] } }))
      h.plan.abandon = ['hold']
      const { instance, views } = h.flow()
      instance.start()
      await settle()
      instance.submit({ value: 75 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
      await settle()
      instance.dispose()
      const shown = views.length
      h.release()
      await settle()
      expect(views.length).toBe(shown)
      expect(h.calls.at(-1)).toBe('abandon')
      // ABANDONED but not acknowledged: the next visit shows "did not go through".
      expect(h.server.operations()[0]).toMatchObject({ status: 'ABANDONED', acknowledgedAt: null })
    })
  })

  it('clears its retry timer when the form goes away', async () => {
    const h = harness()
    h.plan.create = ['lose-request']
    const { instance } = h.flow()
    instance.start()
    await settle()
    instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
    await settle()
    instance.dispose()
    const before = h.calls.length
    await vi.advanceTimersByTimeAsync(10 * 60_000)
    expect(h.calls.length).toBe(before)
    expect(pendingSaves(OWNER, 'result', DEPARTMENT)).toHaveLength(1)
  })

  it('refuses a new save while locked', async () => {
    const h = harness()
    h.plan.create = ['lose-request']
    const { instance } = h.flow()
    instance.start()
    await settle()
    instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
    await settle()
    instance.submit({ value: 1 }, { form: 'b' }, 'Glucose for NPHRL-261118-0002')
    await settle()
    expect(h.calls.filter((call) => call === 'issue')).toHaveLength(1)
  })

  it('another user signing in drops everything of the first user', async () => {
    const h = harness()
    h.plan.create = ['lose-request']
    const { instance } = h.flow()
    instance.start()
    await settle()
    instance.submit({ value: 7.2 }, { form: 'a' }, 'Glucose for NPHRL-261118-0001')
    await settle()
    instance.dispose()
    announceSignedIn('haemchem.head')
    expect(entryMemorySize()).toMatchObject({ owner: 'haemchem.head', pending: 0 })
  })
})

describe('SaveFlow: a record-busy 503 (plan S2.13)', () => {
  const SUBJECT = 'Glucose for NPHRL-261118-0001'

  beforeEach(() => {
    vi.useFakeTimers()
    clearEntryMemory()
    announceSignedIn(OWNER)
  })
  afterEach(() => {
    vi.useRealTimers()
    clearEntryMemory()
  })

  it('recognises only the record-busy 503', () => {
    expect(isRecordBusy(new ApiError(503, RECORD_BUSY, 5))).toBe(true)
    expect(isRecordBusy(new ApiError(503, { status: 503, title: 'Service Unavailable' }, 5))).toBe(
      false,
    )
    expect(isRecordBusy(new ApiError(503, null, null))).toBe(false)
    expect(isRecordBusy(new ApiError(409, RECORD_BUSY, null))).toBe(false)
    expect(isRecordBusy(new NetworkError())).toBe(false)
  })

  it('stays locked while recovery checks the save; a first attempt that timed out ends "Not saved"', async () => {
    const h = harness()
    h.plan.create = ['record-busy']
    h.plan.abandon = ['hold']
    const { instance, notSaved, views } = h.flow()
    instance.start()
    await settle()
    instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    // The answer does not prove nothing was saved: locked, the key abandoned under the server's lock.
    expect(instance.view).toMatchObject({ phase: 'checking', locked: true })
    expect(notSaved).toEqual([])
    h.release()
    await settle()
    expect(h.calls).toEqual(['list', 'issue', 'create', 'abandon', 'ack'])
    expect(instance.view).toMatchObject({ phase: 'not-saved', locked: false, subject: SUBJECT })
    expect(notSaved.map((outcome) => outcome.subject)).toEqual([SUBJECT])
    expect(h.server.operations()).toMatchObject([{ status: 'ABANDONED' }])
    expect(h.server.operations()[0]!.acknowledgedAt).not.toBeNull()
    expect(h.server.creates).toHaveLength(0)
    expect(views.some((view) => view.phase === 'saved')).toBe(false)
    expect(entryMemorySize().pending).toBe(0)
  })

  it('a lost response, then a retry that times out while the first attempt commits, ends "Saved" with one record', async () => {
    const h = harness()
    h.plan.create = ['lose-response', 'record-busy']
    const { instance, notSaved } = h.flow()
    instance.start()
    await settle()
    instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    expect(instance.view).toMatchObject({ phase: 'unknown', locked: true })
    await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))
    expect(h.calls).toEqual(['list', 'issue', 'create', 'create', 'abandon', 'fetch', 'ack'])
    expect(instance.view).toMatchObject({ phase: 'saved', locked: false, data: { id: 'r-1' } })
    expect(notSaved).toEqual([])
    expect(h.server.operations()).toMatchObject([{ status: 'COMPLETED' }])
    expect(h.server.creates.filter((create) => create.wrote)).toHaveLength(1)
    expect(new Set(keysOfCreates(h.server)).size).toBe(1)
    expect(h.calls.filter((call) => call === 'issue')).toHaveLength(1)
  })

  it('a recovery that fails stays "Save status unknown" and locked until it succeeds', async () => {
    const h = harness()
    h.plan.create = ['record-busy']
    h.plan.abandon = ['lose-request', 'lose-request']
    const { instance, notSaved } = h.flow()
    instance.start()
    await settle()
    instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    expect(instance.view).toMatchObject({ phase: 'unknown', locked: true })
    await vi.advanceTimersByTimeAsync(retryDelayMs(1, null))
    expect(instance.view).toMatchObject({ phase: 'unknown', locked: true })
    expect(notSaved).toEqual([])
    expect(h.server.operations()).toMatchObject([{ status: 'ISSUED' }])
    // Recovery is retried, never the create and never with a new key.
    expect(h.calls.filter((call) => call === 'create')).toHaveLength(1)
    expect(h.calls.filter((call) => call === 'issue')).toHaveLength(1)
    await vi.advanceTimersByTimeAsync(retryDelayMs(2, null))
    expect(instance.view).toMatchObject({ phase: 'not-saved', locked: false })
    expect(h.calls.filter((call) => call === 'abandon')).toHaveLength(3)
    expect(h.server.creates).toHaveLength(0)
  })

  it('other 503s keep their handling: retried with the same key after Retry-After, never abandoned', async () => {
    const h = harness()
    h.plan.create = ['service-busy']
    const { instance } = h.flow()
    instance.start()
    await settle()
    instance.submit({ value: 7.2 }, { form: 'a' }, SUBJECT)
    await settle()
    expect(instance.view).toMatchObject({ phase: 'unknown', locked: true })
    await vi.advanceTimersByTimeAsync(4_999)
    expect(h.calls.filter((call) => call === 'create')).toHaveLength(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(instance.view).toMatchObject({ phase: 'saved', locked: false })
    expect(h.calls).not.toContain('abandon')
    expect(new Set(keysOfCreates(h.server)).size).toBe(1)
  })
})

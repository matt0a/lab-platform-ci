import { setFlagsFromString } from 'node:v8'
import { runInNewContext } from 'node:vm'

import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import type { Operation, OperationResource } from '@/api/entry'
import { announceSignedIn } from '@/api/identity'
import { ApiError, NetworkError } from '@/api/problem'
import { sessionStore } from '@/api/session'
import { resetSession } from '@/test/fakeApi'
import {
  CANCELLED,
  FAKE_RECENT_ABANDON_MS,
  FakeOperations,
  type FakeAnswer,
  type FakeKind,
} from '@/test/fakeOperations'

import { clearEntryMemory, entryMemorySize, heldSaves } from './entryMemory'
import {
  CHECKPOINT_CALLS_MISSING,
  SaveFlow,
  type AfterCheckpoint,
  type CheckedSaveFlowApi,
  type CheckpointApi,
  type SaveFlowApi,
  type SaveFlowOptions,
  type SaveView,
} from './saveFlow'
import { useSaveFlow } from './useSaveFlow'

/*
 * Plans M1.6b and M1.6c (Amendment 8, D166): the check before a save that follows an
 * earlier save that was not made, in the save flow, switched on here only
 * (`checkpoint: true`); no surface switches it on in this step.
 *
 * One FakeOperations server; "another window" is the test acting on it
 * directly (issue, create, abandon, acknowledge), as a second tab would. The
 * values are synthetic: accession numbers like NPHRL-261208-0012 and nothing
 * that names a person. The held entry is never printed: assertions compare it
 * by identity or by its synthetic fields only.
 */

const OWNER = 'haemchem.entry'
const DEPARTMENT = 'haem-chem'
const SUBJECT = 'Glucose for NPHRL-261208-0012'

/** The entry a form saves; the record the server keeps for it. */
type Body = { accessionNo: string; test: string; value: number }
type Rec = Body & { id: string }
type Snapshot = { form: string }

const GLUCOSE: Body = { accessionNo: 'NPHRL-261208-0012', test: 'glucose', value: 7.2 }
const OTHER: Body = { accessionNo: 'NPHRL-261208-0013', test: 'glucose', value: 5.1 }
const VALUES: Snapshot = { form: 'typed values' }

type Call =
  'list' | 'recent' | 'later' | 'issue' | 'create' | 'get' | 'abandon' | 'ack' | 'fetch' | 'record'

/**
 * deliver; lose-request (nothing reaches the server, a NetworkError);
 * lose-response (applied, answer lost); hold (held before the server sees it,
 * until released); stall (never answered: the api layer's 10 s abort, a
 * TimeoutError at 10 s); fail-404, fail-503 (refused without reaching the
 * server); empty (the recently cancelled list answers none: the server's
 * window passed, to isolate this form's own knowledge); cancelled-after-write
 * (the create writes, but its answer is the "Save cancelled" refusal).
 */
type Mode =
  | 'deliver'
  | 'lose-request'
  | 'lose-response'
  | 'hold'
  | 'stall'
  | 'fail-404'
  | 'fail-503'
  | 'empty'
  | 'cancelled-after-write'

/** Let every pending promise chain settle (no time passes). */
async function settle() {
  for (let round = 0; round < 5; round += 1) await vi.advanceTimersByTimeAsync(0)
}

function toResult<T>(answer: FakeAnswer): T {
  if (answer.status >= 400) throw new ApiError(answer.status, answer.body, null)
  return answer.body as T
}

/**
 * The server and a SaveFlow API wired to it, for one kind in DEPARTMENT. A
 * result is unique per accession number and test (the server's 409 "Result
 * already recorded"); a sample with a generated number is not (two copies).
 */
function harness(kind: FakeKind = 'result') {
  const server = new FakeOperations()
  const records = new Map<string, Rec>()
  const plan: Record<Call, Mode[]> = {
    list: [],
    recent: [],
    later: [],
    issue: [],
    create: [],
    get: [],
    abandon: [],
    ack: [],
    fetch: [],
    record: [],
  }
  const calls: Call[] = []
  /** The key of every later-saves request, in order. */
  const laterKeys: string[] = []
  /** Every create that left this window: key and body. */
  const sent: { key: string; body: Body }[] = []
  const held: (() => void)[] = []
  /** Run once, right after the server has answered the next call of that name. */
  const after: Partial<Record<Call, (() => void)[]>> = {}
  let sequence = 0
  let refuse: (body: Body) => FakeAnswer | null = () => null

  /** The server's own work for a create: a record, or its refusal. */
  function work(body: Body): FakeAnswer {
    const refused = refuse(body)
    if (refused) return refused
    if (
      kind === 'result' &&
      [...records.values()].some(
        (record) => record.accessionNo === body.accessionNo && record.test === body.test,
      )
    ) {
      return {
        status: 409,
        body: {
          status: 409,
          title: 'Result already recorded',
          detail: 'This sample already has a glucose result. Check the accession number and test.',
        },
      }
    }
    sequence += 1
    const record: Rec = {
      ...body,
      id: `0193a1b2-0000-7000-8000-${String(sequence).padStart(12, '0')}`,
    }
    records.set(record.id, record)
    return { status: 201, body: record }
  }

  async function run<T>(name: Call, call: () => FakeAnswer): Promise<T> {
    calls.push(name)
    const mode = plan[name].shift() ?? 'deliver'
    if (mode === 'lose-request') throw new NetworkError()
    if (mode === 'fail-404') throw new ApiError(404, { status: 404, title: 'Not Found' }, null)
    if (mode === 'fail-503') {
      throw new ApiError(503, { status: 503, title: 'Service Unavailable' }, null)
    }
    if (mode === 'empty') return [] as T
    if (mode === 'stall') {
      await new Promise<void>((_, reject) =>
        setTimeout(
          () => reject(new DOMException('The operation timed out.', 'TimeoutError')),
          10_000,
        ),
      )
    }
    if (mode === 'hold') await new Promise<void>((resolve) => held.push(resolve))
    const answer = call()
    after[name]?.shift()?.()
    if (mode === 'lose-response') throw new NetworkError()
    if (mode === 'cancelled-after-write') throw new ApiError(409, CANCELLED.body, null)
    return toResult<T>(answer)
  }

  const api: CheckedSaveFlowApi<Body, Rec> = {
    issue: () => run('issue', () => server.issue(OWNER, kind, DEPARTMENT)),
    create: (body, key) => {
      sent.push({ key, body })
      return run('create', () => server.create(OWNER, key, kind, DEPARTMENT, () => work(body)))
    },
    list: () => run('list', () => server.list(OWNER, DEPARTMENT)),
    get: (key) => run('get', () => server.get(OWNER, key)),
    abandon: (key, options) => run('abandon', () => server.abandon(OWNER, key, options)),
    ack: (key) => run('ack', () => server.ack(OWNER, key)),
    heartbeat: async (key) => {
      toResult(server.heartbeat(OWNER, key))
    },
    fetchResource: (operation: Operation) =>
      run('fetch', () => {
        const record = records.get(operation.resource!.id)
        return record ? { status: 200, body: record } : { status: 404, body: { status: 404 } }
      }),
    recentlyAbandoned: () => run('recent', () => server.recentlyAbandoned(OWNER, DEPARTMENT, kind)),
    laterSaves: (key) => {
      laterKeys.push(key)
      return run('later', () => server.laterSaves(OWNER, key))
    },
    fetchRecord: (resource: OperationResource) =>
      run('record', () => {
        const record = records.get(resource.id)
        return record ? { status: 200, body: record } : { status: 404, body: { status: 404 } }
      }),
  }

  /** Another window saves `body` completely (issued, created, acknowledged); its key. */
  function savedElsewhere(body: Body): string {
    const issued = server.issue(OWNER, kind, DEPARTMENT)
    expect(issued.status).toBe(201)
    const { key } = issued.body as Operation
    const created = server.create(OWNER, key, kind, DEPARTMENT, () => work(body))
    expect(created.status).toBe(201)
    server.ack(OWNER, key)
    return key
  }

  /** A save of this user cancelled before this form opened (acknowledged or not); its operation. */
  function cancelledEarlier(options: { acknowledged?: boolean; of?: FakeKind } = {}): Operation {
    const issued = server.issue(OWNER, options.of ?? kind, DEPARTMENT).body as Operation
    server.abandon(OWNER, issued.key)
    if (options.acknowledged ?? true) server.ack(OWNER, issued.key)
    return issued
  }

  function flow(options: { checkpoint?: boolean } = {}) {
    const views: SaveView<Rec>[] = []
    const restored: Snapshot[] = []
    const notSaved: { error: unknown; subject: string | null; after?: AfterCheckpoint<Rec> }[] = []
    const saved: (Rec | null)[] = []
    const discarded: number[] = []
    const instance = new SaveFlow<Body, Snapshot, Rec>({
      owner: OWNER,
      kind,
      department: DEPARTMENT,
      ...(options.checkpoint === false ? { api } : { checkpoint: true as const, api }),
      sameEntry: (body, record) =>
        body.accessionNo === record.accessionNo && body.test === record.test,
      onChange: (view) => views.push(view),
      onRestore: (snapshot) => restored.push(snapshot),
      onSaved: (data) => saved.push(data),
      onNotSaved: (error, subject, afterCheckpoint) =>
        notSaved.push({ error, subject, ...(afterCheckpoint ? { after: afterCheckpoint } : {}) }),
      onDiscarded: () => discarded.push(discarded.length + 1),
      hasSession: () => true,
    })
    return { instance, views, restored, notSaved, saved, discarded }
  }

  return {
    api,
    server,
    records,
    plan,
    calls,
    laterKeys,
    sent,
    after,
    flow,
    savedElsewhere,
    cancelledEarlier,
    setRefuse: (next: (body: Body) => FakeAnswer | null) => (refuse = next),
    release: () => held.shift()?.(),
    /** How many requests are held, still unanswered. */
    heldRequests: () => held.length,
    /** The calls since `from` (an index into `calls`). */
    since: (from: number) => calls.slice(from),
  }
}

type Harness = ReturnType<typeof harness>
type Form = ReturnType<Harness['flow']>

/** A form that has passed its recovery gate. */
async function opened(h: Harness, options: { checkpoint?: boolean } = {}): Promise<Form> {
  const form = h.flow(options)
  form.instance.start()
  await settle()
  expect(form.instance.view).toMatchObject({ locked: false })
  return form
}

/** Press Save with GLUCOSE (or `body`) and let everything settle. */
async function press(form: Form, body: Body = GLUCOSE) {
  form.instance.submit(body, VALUES, SUBJECT)
  await settle()
}

/** The form's own save is cancelled from another window while it is on its way. */
async function cancelledWhileSending(h: Harness, form: Form): Promise<string> {
  h.plan.create = ['hold']
  form.instance.submit(GLUCOSE, VALUES, SUBJECT)
  await settle()
  const { key } = h.server.operations().at(-1)!
  // The other window's "Cancel the earlier save" lands before this create does.
  h.server.abandon(OWNER, key)
  h.release()
  await settle()
  return key
}

/**
 * Browser storage and the address, to show the held entry never reaches them
 * (Amendment 8; privacy review note N3): every key and value of both storages,
 * and the URL.
 */
function browserState() {
  const entries = (storage: Storage) =>
    Array.from({ length: storage.length }, (_, index) => {
      const key = storage.key(index)!
      return [key, storage.getItem(key)] as const
    })
  return {
    session: entries(window.sessionStorage),
    local: entries(window.localStorage),
    href: window.location.href,
  }
}

describe('the check in the save flow (M1.6b, Amendment 8)', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    clearEntryMemory()
    sessionStore.start({
      accessToken: `test-token-${OWNER}`,
      expiresAt: new Date(Date.now() + 8 * 3_600_000).toISOString(),
    })
    announceSignedIn(OWNER)
  })
  afterEach(() => {
    vi.useRealTimers()
    resetSession()
    clearEntryMemory()
  })

  describe('switched off', () => {
    it('a form without `checkpoint` never asks: no recently cancelled list, no later saves, straight to the save', async () => {
      const h = harness()
      h.cancelledEarlier()
      const form = await opened(h, { checkpoint: false })
      await press(form)
      expect(h.calls).toEqual(['list', 'issue', 'create', 'ack'])
      expect(form.views.map((view) => view.phase)).not.toContain('checking-since')
    })
  })

  describe('how a form is armed', () => {
    it('(a) its own save refused with "Save cancelled" while the form stays open: the next press asks about that save', async () => {
      const h = harness()
      const form = await opened(h)
      const key = await cancelledWhileSending(h, form)
      expect(form.instance.view).toMatchObject({ phase: 'not-saved', locked: false })
      expect(form.notSaved).toMatchObject([{ error: { status: 409 }, subject: SUBJECT }])
      expect(form.notSaved[0]).not.toHaveProperty('after')
      h.savedElsewhere(GLUCOSE)

      const from = h.calls.length
      await press(form)
      expect(h.laterKeys).toEqual([key])
      expect(h.since(from)).toEqual(['later', 'record'])
      expect(form.instance.view).toMatchObject({
        phase: 'confirming',
        locked: true,
        checkpoint: { saves: [{ record: { accessionNo: GLUCOSE.accessionNo } }], failure: null },
      })
    })

    it('(b) a returning form finds its held save cancelled from another window: armed with it', async () => {
      const h = harness()
      const first = await opened(h)
      h.plan.create = ['lose-request']
      await press(first)
      const { key } = h.server.operations()[0]!
      first.instance.dispose()
      // Another window cancels it; the server's recent list is kept out of this test.
      h.server.abandon(OWNER, key)
      h.plan.recent = ['empty']
      const returned = await opened(h)
      expect(returned.restored).toEqual([VALUES])
      expect(returned.instance.view).toMatchObject({ phase: 'not-saved', locked: false })

      await press(returned)
      expect(h.laterKeys).toEqual([key])
      expect(returned.instance.view).toMatchObject({ phase: 'saved' })
    })

    it('(c) a returning form finds the save this tab abandoned after a "Save cancelled" refusal: armed with it', async () => {
      const h = harness()
      const first = await opened(h)
      h.plan.create = ['hold']
      h.plan.abandon = ['hold']
      first.instance.submit(GLUCOSE, VALUES, SUBJECT)
      await settle()
      const { key } = h.server.operations()[0]!
      h.server.abandon(OWNER, key)
      h.release() // the create: "Save cancelled"; this tab sends its own abandon, held
      await settle()
      first.instance.dispose()
      h.release() // the abandon is answered to nobody
      await settle()
      h.plan.recent = ['empty']
      const returned = await opened(h)
      expect(returned.restored).toEqual([VALUES])

      const from = h.calls.length
      await press(returned)
      expect(h.laterKeys).toEqual([key])
      expect(h.since(from)).toEqual(['later', 'issue', 'create', 'ack'])
    })

    it.each([
      ['without the recently cancelled list', ['empty'] as Mode[]],
      ['even though the recently cancelled list holds it', [] as Mode[]],
    ])('(c) not after a genuine 422 settled by this tab’s own abandon, %s', async (_, recent) => {
      const h = harness()
      h.setRefuse((body) =>
        body.value > 50 ? { status: 422, body: { status: 422, title: 'Unprocessable' } } : null,
      )
      const first = await opened(h)
      h.plan.abandon = ['hold']
      first.instance.submit({ ...GLUCOSE, value: 75 }, VALUES, SUBJECT)
      await settle()
      first.instance.dispose()
      h.release()
      await settle()
      h.plan.recent = recent
      const returned = await opened(h)
      expect(returned.restored).toEqual([VALUES])

      const from = h.calls.length
      await press(returned)
      expect(h.laterKeys).toEqual([])
      expect(h.since(from)).toEqual(['issue', 'create', 'ack'])
    })

    it('(e) a reload before the cancellation was acknowledged: armed through the recently cancelled list', async () => {
      const h = harness()
      const earlier = h.cancelledEarlier({ acknowledged: false })
      // Nothing saved since: the check answers empty.
      const form = await opened(h)
      expect(h.calls).toEqual(['list', 'recent', 'ack'])
      const from = h.calls.length
      await press(form)
      expect(h.laterKeys).toEqual([earlier.key])
      expect(h.since(from)).toEqual(['later', 'issue', 'create', 'ack'])
    })

    it('(e) a reload after it was acknowledged: armed through the recently cancelled list', async () => {
      const h = harness()
      const earlier = h.cancelledEarlier({ acknowledged: true })
      const form = await opened(h)
      expect(h.calls).toEqual(['list', 'recent'])
      await press(form)
      expect(h.laterKeys).toEqual([earlier.key])
    })

    it('(e) still armed when twenty cancellations of another kind came before it', async () => {
      const h = harness('result')
      for (let index = 0; index < 20; index += 1) h.cancelledEarlier({ of: 'sample' })
      const earlier = h.cancelledEarlier()
      const form = await opened(h)
      await press(form)
      expect(h.laterKeys).toEqual([earlier.key])
    })

    it('(e) at exactly 30 minutes after the cancellation still armed; a millisecond later not', async () => {
      const h = harness()
      const earlier = h.cancelledEarlier()
      await vi.advanceTimersByTimeAsync(FAKE_RECENT_ABANDON_MS)
      const atEdge = await opened(h)
      await press(atEdge)
      expect(h.laterKeys).toEqual([earlier.key])
      atEdge.instance.dispose()

      const h2 = harness()
      h2.cancelledEarlier()
      await vi.advanceTimersByTimeAsync(FAKE_RECENT_ABANDON_MS + 1)
      const late = await opened(h2)
      const from = h2.calls.length
      await press(late)
      expect(h2.laterKeys).toEqual([])
      expect(h2.since(from)).toEqual(['issue', 'create', 'ack'])
    })

    it('not armed after a genuine 422 while the form stays open, also when a later recovery lists it', async () => {
      const h = harness()
      h.setRefuse((body) =>
        body.value > 50 ? { status: 422, body: { status: 422, title: 'Unprocessable' } } : null,
      )
      const form = await opened(h)
      await press(form, { ...GLUCOSE, value: 75 })
      expect(form.instance.view).toMatchObject({ phase: 'not-saved', locked: false })
      // Another window saves and has not acknowledged it: this press is refused, and the recovery
      // gate runs again, with the recently cancelled list, which holds the refused save.
      const otherKey = (h.server.issue(OWNER, 'result', DEPARTMENT).body as Operation).key
      h.server.create(OWNER, otherKey, 'result', DEPARTMENT, () => ({
        status: 201,
        body: { ...OTHER, id: '0193a1b2-0000-7000-8000-0000000000f1' },
      }))
      const from = h.calls.length
      await press(form)
      expect(h.since(from)).toEqual(['issue', 'list', 'recent', 'fetch', 'ack'])
      expect(form.instance.view).toMatchObject({ phase: 'not-saved', locked: false })

      const next = h.calls.length
      await press(form)
      expect(h.laterKeys).toEqual([])
      expect(h.since(next)).toEqual(['issue', 'create', 'ack'])
    })

    it('not armed when the refusal said "Save cancelled" but the abandon found an earlier attempt had written', async () => {
      const h = harness()
      const form = await opened(h)
      h.plan.create = ['cancelled-after-write']
      await press(form)
      expect(form.instance.view).toMatchObject({ phase: 'saved' })
      expect(h.server.operations()[0]).toMatchObject({ status: 'COMPLETED' })

      const from = h.calls.length
      await press(form, OTHER)
      expect(h.laterKeys).toEqual([])
      expect(h.since(from)).toEqual(['issue', 'create', 'ack'])
    })

    it('an anchor this form used up is not armed again from the recently cancelled list', async () => {
      const h = harness()
      const earlier = h.cancelledEarlier()
      h.savedElsewhere(GLUCOSE)
      const form = await opened(h)
      await press(form)
      expect(form.instance.view.phase).toBe('confirming')
      form.instance.discardSave()
      await settle()
      // A press refused because another window holds a save: the recovery gate, with the recently
      // cancelled list (which still holds the used-up anchor), runs again.
      const otherKey = (h.server.issue(OWNER, 'result', DEPARTMENT).body as Operation).key
      h.server.create(OWNER, otherKey, 'result', DEPARTMENT, () => ({
        status: 201,
        body: { ...OTHER, id: '0193a1b2-0000-7000-8000-0000000000f2' },
      }))
      const from = h.calls.length
      await press(form, OTHER)
      expect(h.since(from)).toEqual(['issue', 'list', 'recent', 'fetch', 'ack'])
      const recent = h.server.recentlyAbandoned(OWNER, DEPARTMENT, 'result').body as Operation[]
      expect(recent.map((operation) => operation.key)).toEqual([earlier.key])

      const next = h.calls.length
      await press(form, { ...OTHER, accessionNo: 'NPHRL-261208-0014' })
      expect(h.laterKeys).toEqual([earlier.key])
      expect(h.since(next)).toEqual(['issue', 'create', 'ack'])
    })
  })

  describe('the check', () => {
    it('an empty list issues at once: exactly one list call, then issue and create; no question', async () => {
      const h = harness()
      h.cancelledEarlier()
      const form = await opened(h)
      const shown = form.views.length
      const from = h.calls.length
      await press(form)
      expect(h.since(from)).toEqual(['later', 'issue', 'create', 'ack'])
      const phases = form.views.slice(shown).map((view) => view.phase)
      expect(phases[0]).toBe('checking-since')
      expect(phases).not.toContain('confirming')
      expect(form.instance.view).toMatchObject({ phase: 'saved', locked: false, checkpoint: null })
      expect(h.sent).toEqual([{ key: h.server.operations().at(-1)!.key, body: GLUCOSE }])

      // The save completed, so the anchor is used up: the next press goes straight through.
      const next = h.calls.length
      await press(form, OTHER)
      expect(h.since(next)).toEqual(['issue', 'create', 'ack'])
    })

    it('an empty answer alone does not use the anchor up: a save that did not complete leaves it, and the next press asks again', async () => {
      const h = harness()
      const earlier = h.cancelledEarlier()
      const form = await opened(h)
      h.plan.issue = ['lose-request']
      await press(form)
      expect(form.instance.view).toMatchObject({ phase: 'not-saved', locked: false })
      await press(form)
      expect(h.laterKeys).toEqual([earlier.key, earlier.key])
    })

    it('"checking-since" names the anchor’s start time and holds the entry in memory only, outside entryMemory', async () => {
      const h = harness()
      const earlier = h.cancelledEarlier()
      const form = await opened(h)
      const before = browserState()
      h.plan.later = ['hold']
      form.instance.submit(GLUCOSE, VALUES, SUBJECT)
      await settle()
      expect(form.instance.view).toMatchObject({
        phase: 'checking-since',
        locked: true,
        subject: SUBJECT,
        checkpoint: { since: earlier.issuedAt, saves: [], more: false, failure: null },
      })
      expect(form.instance.holdsEntry).toBe(true)
      expect(entryMemorySize().pending).toBe(0)
      // Never in browser storage or the address (privacy review note N3).
      expect(browserState()).toEqual(before)
      // A press while locked does nothing.
      form.instance.submit(OTHER, VALUES, SUBJECT)
      await settle()
      expect(h.laterKeys).toEqual([earlier.key])
      h.release()
      await settle()
      expect(h.since(0).slice(-4)).toEqual(['later', 'issue', 'create', 'ack'])
      expect(form.instance.view.phase).toBe('saved')
      expect(form.instance.holdsEntry).toBe(false)
      expect(browserState()).toEqual(before)

      // And after each choice: back to the form, discard, save it.
      await cancelledWhileSending(h, form)
      h.savedElsewhere(OTHER)
      await press(form, OTHER)
      expect(form.instance.view.phase).toBe('confirming')
      expect(browserState()).toEqual(before)
      form.instance.backToForm()
      expect(browserState()).toEqual(before)
      await press(form, OTHER)
      expect(form.instance.view.phase).toBe('confirming')
      form.instance.discardSave()
      await settle()
      expect(form.discarded).toEqual([1])
      expect(browserState()).toEqual(before)
      await cancelledWhileSending(h, form)
      h.savedElsewhere({ ...OTHER, accessionNo: 'NPHRL-261208-0017' })
      await press(form, OTHER)
      expect(form.instance.view.phase).toBe('confirming')
      form.instance.confirmSave()
      await settle()
      expect(form.instance.holdsEntry).toBe(false)
      expect(browserState()).toEqual(before)
    })

    it('"Back to the form" sends nothing, unlocks with the values as they were, keeps the anchor; the next press asks again', async () => {
      const h = harness()
      const earlier = h.cancelledEarlier()
      h.savedElsewhere(GLUCOSE)
      const form = await opened(h)
      await press(form)
      expect(form.instance.view.phase).toBe('confirming')
      const from = h.calls.length

      form.instance.backToForm()
      await settle()
      expect(h.since(from)).toEqual([])
      expect(form.instance.view).toMatchObject({ phase: 'idle', locked: false, checkpoint: null })
      expect(form.restored).toEqual([])
      expect(form.discarded).toEqual([])
      expect(form.instance.holdsEntry).toBe(false)
      await vi.advanceTimersByTimeAsync(10 * 60_000)
      expect(h.since(from)).toEqual([])

      await press(form)
      expect(h.laterKeys).toEqual([earlier.key, earlier.key])
      expect(form.instance.view.phase).toBe('confirming')
    })

    it('"…, save it" sends the held body under a new key and uses the anchor up', async () => {
      const h = harness()
      const earlier = h.cancelledEarlier()
      h.savedElsewhere(OTHER)
      const form = await opened(h)
      await press(form)
      expect(form.instance.view).toMatchObject({
        phase: 'confirming',
        checkpoint: { saves: [{ record: { accessionNo: OTHER.accessionNo } }] },
      })
      const from = h.calls.length

      form.instance.confirmSave()
      await settle()
      expect(h.since(from)).toEqual(['issue', 'create', 'ack'])
      const key = h.server.operations().at(-1)!.key
      expect(key).not.toBe(earlier.key)
      expect(h.sent).toEqual([{ key, body: GLUCOSE }])
      expect(form.instance.view).toMatchObject({ phase: 'saved', locked: false })
      expect(form.instance.holdsEntry).toBe(false)

      const next = h.calls.length
      await press(form, { ...OTHER, accessionNo: 'NPHRL-261208-0015' })
      expect(h.since(next)).toEqual(['issue', 'create', 'ack'])
    })

    it('"Already entered, discard this one" sends no issue and no create, unlocks, calls onDiscarded and uses the anchor up', async () => {
      const h = harness()
      h.cancelledEarlier()
      h.savedElsewhere(GLUCOSE)
      const form = await opened(h)
      await press(form)
      const from = h.calls.length

      form.instance.discardSave()
      await settle()
      expect(h.since(from)).toEqual([])
      expect(h.sent).toEqual([])
      expect(form.discarded).toEqual([1])
      expect(form.instance.view).toMatchObject({ phase: 'idle', locked: false, checkpoint: null })
      expect(form.instance.holdsEntry).toBe(false)
      // A second press of the choice does nothing.
      form.instance.discardSave()
      form.instance.confirmSave()
      await settle()
      expect(form.discarded).toEqual([1])
      expect(h.since(from)).toEqual([])

      await press(form, OTHER)
      expect(h.since(from)).toEqual(['issue', 'create', 'ack'])
    })

    it('the oldest anchor is kept: K1 armed, an empty answer, the save’s key K2 cancelled from another window after it saved S; the next check asks for K1 and lists S', async () => {
      const h = harness()
      const k1 = h.cancelledEarlier()
      const form = await opened(h)
      h.plan.issue = ['hold']
      h.plan.create = ['hold']
      form.instance.submit(GLUCOSE, VALUES, SUBJECT)
      await settle()
      expect(h.laterKeys).toEqual([k1.key])
      // Between the empty answer and this form's key, the other window saves S.
      h.savedElsewhere(OTHER)
      h.release() // the key, K2
      await settle()
      const k2 = h.server.operations().at(-1)!.key
      // The other window then cancels K2 before its create arrives.
      h.server.abandon(OWNER, k2)
      h.release() // the create: "Save cancelled"
      await settle()
      expect(form.instance.view).toMatchObject({ phase: 'not-saved', locked: false })

      await press(form)
      expect(h.laterKeys).toEqual([k1.key, k1.key])
      expect(form.instance.view).toMatchObject({
        phase: 'confirming',
        checkpoint: {
          since: k1.issuedAt,
          saves: [{ record: { accessionNo: OTHER.accessionNo } }],
        },
      })
    })

    it('more than five later saves: five shown, oldest first, and `more`', async () => {
      const h = harness()
      h.cancelledEarlier()
      const bodies = Array.from({ length: 7 }, (_, index) => ({
        ...OTHER,
        accessionNo: `NPHRL-261208-${String(20 + index).padStart(4, '0')}`,
      }))
      for (const body of bodies) h.savedElsewhere(body)
      const form = await opened(h)
      await press(form)
      const checkpoint = form.instance.view.checkpoint!
      expect(checkpoint.more).toBe(true)
      expect(checkpoint.saves.map((save) => save.record?.accessionNo)).toEqual(
        bodies.slice(0, 5).map((body) => body.accessionNo),
      )
    })

    it('a record that cannot be read shows its item without details and does not fail the check: a failure, a 404, a time-out and no read permission', async () => {
      const h = harness()
      h.cancelledEarlier()
      const bodies = Array.from({ length: 4 }, (_, index) => ({
        ...OTHER,
        accessionNo: `NPHRL-261208-${String(30 + index).padStart(4, '0')}`,
      }))
      for (const body of bodies) h.savedElsewhere(body)
      const form = await opened(h)
      h.plan.record = ['lose-request', 'fail-404', 'hold', 'deliver']
      form.instance.submit(GLUCOSE, VALUES, SUBJECT)
      await settle()
      expect(form.instance.view.phase).toBe('checking-since')
      await vi.advanceTimersByTimeAsync(10_000 - 1)
      expect(form.instance.view.phase).toBe('checking-since')
      await vi.advanceTimersByTimeAsync(1)
      await settle()
      expect(form.instance.view).toMatchObject({
        phase: 'confirming',
        checkpoint: {
          failure: null,
          saves: [
            { record: null },
            { record: null },
            { record: null },
            { record: { accessionNo: bodies[3]!.accessionNo } },
          ],
        },
      })
      expect(form.instance.view.checkpoint!.saves.every((save) => save.savedAt)).toBe(true)

      // Without read permission the server gives no resource, and nothing is fetched.
      form.instance.backToForm()
      h.server.unreadable.add(`${OWNER}|${DEPARTMENT}`)
      const from = h.calls.length
      await press(form)
      expect(h.since(from)).toEqual(['later'])
      expect(form.instance.view.checkpoint!.saves).toHaveLength(4)
      expect(form.instance.view.checkpoint!.saves.every((save) => save.record === null)).toBe(true)
    })
  })

  describe('when the list cannot be read', () => {
    it.each([
      ['no answer', 'lose-request' as Mode],
      ['a 5xx', 'fail-503' as Mode],
      ['a time-out', 'stall' as Mode],
    ])(
      '%s: the choices with "Try again"; nothing is sent without a press; "Try again" asks again',
      async (_, mode) => {
        const h = harness()
        const earlier = h.cancelledEarlier()
        h.savedElsewhere(OTHER)
        const form = await opened(h)
        h.plan.later = [mode]
        form.instance.submit(GLUCOSE, VALUES, SUBJECT)
        await vi.advanceTimersByTimeAsync(10_000)
        await settle()
        expect(form.instance.view).toMatchObject({
          phase: 'confirming',
          locked: true,
          checkpoint: { since: earlier.issuedAt, saves: [], more: false, failure: 'retry' },
        })
        const from = h.calls.length
        await vi.advanceTimersByTimeAsync(10 * 60_000)
        expect(h.since(from)).toEqual([])

        form.instance.retryCheckpoint()
        expect(form.instance.view).toMatchObject({
          phase: 'checking-since',
          checkpoint: { failure: null },
        })
        await settle()
        expect(h.laterKeys).toEqual([earlier.key, earlier.key])
        expect(form.instance.view).toMatchObject({
          phase: 'confirming',
          checkpoint: { failure: null, saves: [{ record: { accessionNo: OTHER.accessionNo } }] },
        })
      },
    )

    it('the anchor not available (404): the choices without "Try again", never retried', async () => {
      const h = harness()
      h.cancelledEarlier()
      const form = await opened(h)
      h.plan.later = ['fail-404']
      await press(form)
      expect(form.instance.view).toMatchObject({
        phase: 'confirming',
        checkpoint: { saves: [], failure: 'unavailable' },
      })
      const from = h.calls.length
      form.instance.retryCheckpoint()
      await vi.advanceTimersByTimeAsync(10 * 60_000)
      expect(h.since(from)).toEqual([])
      expect(form.instance.view).toMatchObject({
        phase: 'confirming',
        checkpoint: { failure: 'unavailable' },
      })
    })

    it.each([
      ['retry', 'lose-request' as Mode],
      ['unavailable', 'fail-404' as Mode],
    ])(
      'the %s variant: "Back to the form", discard and "… it anyway" each work',
      async (failure, mode) => {
        const h = harness()
        h.cancelledEarlier()
        const form = await opened(h)

        h.plan.later = [mode]
        await press(form)
        expect(form.instance.view.checkpoint).toMatchObject({ failure })
        form.instance.backToForm()
        expect(form.instance.view).toMatchObject({ phase: 'idle', locked: false })

        h.plan.later = [mode]
        await press(form)
        const from = h.calls.length
        form.instance.discardSave()
        await settle()
        expect(form.discarded).toEqual([1])
        expect(h.since(from)).toEqual([])

        // Discarding used the anchor up: arm the form again with another cancellation.
        await cancelledWhileSending(h, form)
        h.plan.later = [mode]
        await press(form)
        expect(form.instance.view.checkpoint).toMatchObject({ failure })
        const next = h.calls.length
        form.instance.confirmSave()
        await settle()
        expect(h.since(next)).toEqual(['issue', 'create', 'ack'])
        expect(form.instance.view).toMatchObject({ phase: 'saved' })
      },
    )
  })

  describe('interleavings', () => {
    it('a sample saved in the other window between the empty answer and this form’s key: it goes through, two copies (the admitted risk)', async () => {
      const h = harness('sample')
      h.cancelledEarlier()
      const form = await opened(h)
      const sample: Body = { accessionNo: 'generated', test: 'registration', value: 0 }
      h.after.later = [() => h.savedElsewhere(sample)]
      await press(form, sample)
      expect(form.instance.view).toMatchObject({ phase: 'saved' })
      expect([...h.records.values()]).toHaveLength(2)
    })

    it('a QC run entered in the other window between the empty answer and this form’s key: it goes through, two runs (the admitted risk)', async () => {
      const h = harness('qc_run')
      const earlier = h.cancelledEarlier()
      const form = await opened(h)
      // The harness's fields stand for the run: the control lot, the test and the reading.
      const run: Body = { accessionNo: 'GLU-L1-2611', test: 'glucose', value: 5.02 }
      h.after.later = [() => h.savedElsewhere(run)]
      const from = h.calls.length
      await press(form, run)
      expect(h.laterKeys).toEqual([earlier.key])
      expect(h.since(from)).toEqual(['later', 'issue', 'create', 'ack'])
      expect(form.instance.view).toMatchObject({ phase: 'saved', locked: false })
      expect(form.notSaved).toEqual([])
      // Nothing on the server stops the second copy of a QC run: two runs exist.
      expect([...h.records.values()]).toEqual([
        expect.objectContaining(run),
        expect.objectContaining(run),
      ])
      expect(
        h.server
          .operations()
          .filter((operation) => operation.kind === 'qc_run' && operation.status === 'COMPLETED'),
      ).toHaveLength(2)
    })

    it('a result saved in the other window between the empty answer and this form’s key: the 409 reaches the surface with the check’s context, which did not list it', async () => {
      const h = harness('result')
      const earlier = h.cancelledEarlier()
      const form = await opened(h)
      h.after.later = [() => h.savedElsewhere(GLUCOSE)]
      await press(form)
      expect(form.instance.view).toMatchObject({ phase: 'not-saved', locked: false })
      expect(form.notSaved).toEqual([
        {
          error: expect.objectContaining({ status: 409 }),
          subject: SUBJECT,
          after: { saves: [], same: null, failure: null },
        },
      ])
      expect([...h.records.values()]).toHaveLength(1)

      // Not completed, so the anchor stays, and the refused save is no anchor: the next check
      // asks about the earlier one and now lists the other window's result.
      await press(form)
      expect(h.laterKeys).toEqual([earlier.key, earlier.key])
      expect(form.instance.view).toMatchObject({
        phase: 'confirming',
        checkpoint: { saves: [{ record: { accessionNo: GLUCOSE.accessionNo, test: 'glucose' } }] },
      })
    })

    it('"…, save it" although the same sample and test was listed: the 409 carries the listed match', async () => {
      const h = harness('result')
      h.cancelledEarlier()
      h.savedElsewhere(OTHER)
      h.savedElsewhere(GLUCOSE)
      const form = await opened(h)
      await press(form)
      form.instance.confirmSave()
      await settle()
      expect(form.notSaved).toHaveLength(1)
      const after = form.notSaved[0]!.after!
      expect(after.failure).toBeNull()
      expect(after.saves).toHaveLength(2)
      expect(after.same).toBe(after.saves[1])
      expect(after.same!.record).toMatchObject({
        accessionNo: GLUCOSE.accessionNo,
        test: 'glucose',
      })

      // The choice used the anchor up, although the save it sent was refused: no second question.
      const from = h.calls.length
      await press(form, { ...OTHER, accessionNo: 'NPHRL-261208-0016' })
      expect(h.since(from)).toEqual(['issue', 'create', 'ack'])
    })

    it('"Save it anyway" after a failed check: the 409 carries the failure', async () => {
      const h = harness('result')
      h.cancelledEarlier()
      h.savedElsewhere(GLUCOSE)
      const form = await opened(h)
      h.plan.later = ['fail-503']
      await press(form)
      form.instance.confirmSave()
      await settle()
      expect(form.notSaved[0]!.after).toEqual({ saves: [], same: null, failure: 'retry' })
    })

    const changes: [string, (form: Form) => void][] = [
      ['the form goes away', (form) => form.instance.dispose()],
      ['the session ends', () => sessionStore.end('expired')],
      ['another user signs in', () => announceSignedIn('serology.entry')],
    ]
    const moments = [
      'during the list call',
      'during the record fetches',
      'while the choices are shown',
    ]

    describe.each(changes)('%s', (name, change) => {
      it.each(moments)(
        '%s: nothing is sent afterwards, no retry and no confirm, and the held entry is dropped',
        async (moment) => {
          const h = harness()
          h.cancelledEarlier()
          h.savedElsewhere(OTHER)
          const form = await opened(h)
          if (moment === 'during the list call') h.plan.later = ['hold']
          if (moment === 'during the record fetches') h.plan.record = ['hold']
          form.instance.submit(GLUCOSE, VALUES, SUBJECT)
          await settle()
          expect(form.instance.holdsEntry).toBe(true)
          const from = h.calls.length
          const shown = form.views.length

          change(form)
          expect(form.instance.holdsEntry).toBe(false)
          // The listed records leave the flow's view too (privacy review note N1).
          expect(form.instance.view.checkpoint).toBeNull()
          h.release()
          await settle()
          form.instance.confirmSave()
          form.instance.retryCheckpoint()
          form.instance.discardSave()
          form.instance.backToForm()
          await vi.advanceTimersByTimeAsync(10 * 60_000)

          expect(h.since(from)).toEqual([])
          expect(h.sent).toEqual([])
          expect(form.discarded).toEqual([])
          // M1.6d: a surface still on screen while the choices are shown is told once that they
          // are gone (a view without the check and without the entry); nothing else is shown.
          const told = moment === 'while the choices are shown' && name !== 'the form goes away'
          expect(form.views).toHaveLength(shown + (told ? 1 : 0))
          if (told) {
            expect(form.views.at(-1)).toMatchObject({
              checkpoint: null,
              subject: null,
              locked: true,
            })
            expect(JSON.stringify(form.views.at(-1))).not.toContain('NPHRL-')
          }
          expect(form.instance.holdsEntry).toBe(false)
          expect(form.instance.view.checkpoint).toBeNull()
          expect(entryMemorySize().pending).toBe(0)
        },
      )
    })

    it.each(['during the list call', 'during the record fetches'])(
      '%s there is no choice yet: "Back to the form" and the others do nothing, and the check goes on',
      async (moment) => {
        const h = harness()
        h.cancelledEarlier()
        h.savedElsewhere(OTHER)
        const form = await opened(h)
        if (moment === 'during the list call') h.plan.later = ['hold']
        else h.plan.record = ['hold']
        form.instance.submit(GLUCOSE, VALUES, SUBJECT)
        await settle()
        const from = h.calls.length
        form.instance.backToForm()
        form.instance.discardSave()
        form.instance.confirmSave()
        form.instance.retryCheckpoint()
        expect(form.instance.view).toMatchObject({ phase: 'checking-since', locked: true })
        expect(form.instance.holdsEntry).toBe(true)
        expect(h.since(from)).toEqual([])
        h.release()
        await settle()
        expect(form.instance.view).toMatchObject({
          phase: 'confirming',
          checkpoint: { saves: [{ record: { accessionNo: OTHER.accessionNo } }] },
        })
        expect(form.discarded).toEqual([])
        expect(h.sent).toEqual([])
      },
    )

    /*
     * M1.6d: the flow tells a surface that is still on screen. Clearing the
     * check from its own view is not enough: a page that stayed mounted would
     * keep showing the listed records. One view change, with no check and
     * nothing of the entry; the form stays locked as a dead session leaves it.
     */
    describe.each([
      ['the session ends', () => sessionStore.end('expired')],
      ['another user signs in', () => announceSignedIn('serology.entry')],
    ] as const)('%s while the choices are shown', (_, change) => {
      it.each([
        ['a list with a record', false],
        ['the "could not check" variant', true],
      ])(
        '%s: onChange is called once, its view holds no check and no record',
        async (_case, fails) => {
          const h = harness()
          h.cancelledEarlier()
          h.savedElsewhere(OTHER)
          const form = await opened(h)
          if (fails) h.plan.later = ['fail-503']
          await press(form)
          expect(form.instance.view.phase).toBe('confirming')
          if (!fails) {
            expect(JSON.stringify(form.views.at(-1))).toContain(OTHER.accessionNo)
          }
          const shown = form.views.length

          change()
          expect(form.views).toHaveLength(shown + 1)
          const last = form.views.at(-1)!
          expect(last.checkpoint ?? null).toBeNull()
          expect(last).toMatchObject({ locked: true, subject: null, data: null, earlier: [] })
          const text = JSON.stringify(last)
          expect(text).not.toContain(OTHER.accessionNo)
          expect(text).not.toContain(GLUCOSE.accessionNo)
          expect(text).not.toContain('NPHRL-')
          expect(last).toBe(form.instance.view)

          // Told once: nothing more afterwards, whatever is pressed or however long it waits.
          form.instance.backToForm()
          form.instance.confirmSave()
          form.instance.discardSave()
          form.instance.retryCheckpoint()
          change()
          await vi.advanceTimersByTimeAsync(10 * 60_000)
          expect(form.views).toHaveLength(shown + 1)
          expect(h.sent).toEqual([])
        },
      )
    })

    it('after dispose, the session ending or another user signing in calls onChange no more', async () => {
      for (const change of [
        () => sessionStore.end('expired'),
        () => announceSignedIn('serology.entry'),
      ]) {
        sessionStore.start({
          accessToken: `test-token-${OWNER}`,
          expiresAt: new Date(Date.now() + 8 * 3_600_000).toISOString(),
        })
        announceSignedIn(OWNER)
        const h = harness()
        h.cancelledEarlier()
        h.savedElsewhere(OTHER)
        const form = await opened(h)
        await press(form)
        expect(form.instance.view.phase).toBe('confirming')
        const shown = form.views.length
        form.instance.dispose()
        change()
        await vi.advanceTimersByTimeAsync(10 * 60_000)
        expect(form.views).toHaveLength(shown)
        expect(form.instance.view.checkpoint ?? null).toBeNull()
      }
    })
  })

  /*
   * M1-U2c review rounds 1 and 2, finding 2 and its follow-up: on every exit
   * the held entry is released at once, even while a read of the check or the
   * key request of the save after it is still pending; no pending continuation
   * keeps it. Shown with a forced garbage collection: the body and
   * the form values are reachable only through WeakRefs made in a helper, so
   * nothing in the test keeps them. `gc` is exposed for this file only, from
   * inside it (node:v8 and node:vm), without changing the shared Vitest config.
   */
  describe('the held entry is released at exit while a read or the key request is pending', () => {
    /** The real setImmediate, captured before the fake timers: a turn of the event loop ends a job. */
    const realSetImmediate = globalThis.setImmediate
    const nextTurn = () => new Promise<void>((resolve) => realSetImmediate(() => resolve()))

    /** `gc`, exposed from inside this file; null if this Node cannot. */
    function exposedGc(): (() => void) | null {
      try {
        setFlagsFromString('--expose-gc')
        const gc: unknown = runInNewContext('gc')
        return typeof gc === 'function' ? (gc as () => void) : null
      } catch {
        return null
      }
    }

    /** Collect garbage after the current job, so no WeakRef target is kept alive by it. */
    async function collect(gc: () => void) {
      await nextTurn()
      gc()
      await nextTurn()
      gc()
    }

    /** Press Save with a body and form values made here, reachable afterwards only through WeakRefs. */
    function pressUnreferenced(form: Form) {
      const body: Body = { accessionNo: 'NPHRL-261208-0018', test: 'glucose', value: 6.4 }
      const snapshot: Snapshot = { form: 'values typed for NPHRL-261208-0018' }
      form.instance.submit(body, snapshot, SUBJECT)
      return { body: new WeakRef(body), snapshot: new WeakRef(snapshot) }
    }

    const exits: [string, (form: Form) => void][] = [
      ['the form goes away', (form) => form.instance.dispose()],
      ['the session ends', () => sessionStore.end('expired')],
      ['another user signs in', () => announceSignedIn('serology.entry')],
    ]

    describe.each(exits)('%s', (_, exit) => {
      it.each(['during the list call', 'during the record fetches'])(
        '%s: the body and the form values are collectable before the read settles; afterwards nothing is sent or shown',
        async (moment) => {
          const gc = exposedGc()
          expect(gc, 'gc could not be exposed from inside the test').not.toBeNull()
          const h = harness()
          h.cancelledEarlier()
          h.savedElsewhere(OTHER)
          const form = await opened(h)
          if (moment === 'during the list call') h.plan.later = ['hold']
          else h.plan.record = ['hold']
          const refs = pressUnreferenced(form)
          await settle()
          expect(form.instance.view.phase).toBe('checking-since')
          expect(h.heldRequests()).toBe(1)

          // Control: while the check runs, the slot holds them.
          await collect(gc!)
          expect(refs.body.deref() !== undefined).toBe(true)
          expect(refs.snapshot.deref() !== undefined).toBe(true)

          const from = h.calls.length
          const shown = form.views.length
          exit(form)
          await collect(gc!)
          // The read is still pending, and nothing keeps the entry.
          expect(h.heldRequests()).toBe(1)
          expect(refs.body.deref() === undefined).toBe(true)
          expect(refs.snapshot.deref() === undefined).toBe(true)

          h.release()
          await settle()
          await vi.advanceTimersByTimeAsync(10 * 60_000)
          expect(h.since(from)).toEqual([])
          expect(h.sent).toEqual([])
          expect(form.views).toHaveLength(shown)
          expect(form.instance.view.checkpoint).toBeNull()
        },
      )

      /*
       * M1-U2c review round 2: after the check, the save's key is asked for. Until it is issued
       * the body and the form values are in the issuing slot only, so an exit releases them while
       * the key request is still pending; a key issued afterwards is never used.
       */
      it.each([
        ['after an empty answer, which saves at once', 'empty'],
        ['after "…, save it" on a listed answer', 'confirm'],
      ])(
        'while the key is being asked for %s: the body and the form values are collectable before the key arrives; afterwards no create is sent and nothing is shown',
        async (_, path) => {
          const gc = exposedGc()
          expect(gc, 'gc could not be exposed from inside the test').not.toBeNull()
          const h = harness()
          h.cancelledEarlier()
          if (path === 'confirm') h.savedElsewhere(OTHER)
          const form = await opened(h)
          if (path === 'empty') h.plan.issue = ['hold']
          const refs = pressUnreferenced(form)
          await settle()
          if (path === 'confirm') {
            expect(form.instance.view.phase).toBe('confirming')
            h.plan.issue = ['hold']
            form.instance.confirmSave()
            await settle()
          }
          expect(form.instance.view).toMatchObject({ phase: 'saving', locked: true })
          expect(form.instance.holdsEntry).toBe(false)
          expect(h.calls.at(-1)).toBe('issue')
          expect(h.heldRequests()).toBe(1)

          // Control: while the key is asked for, the issuing slot holds them.
          await collect(gc!)
          expect(refs.body.deref() !== undefined).toBe(true)
          expect(refs.snapshot.deref() !== undefined).toBe(true)

          const from = h.calls.length
          const shown = form.views.length
          exit(form)
          await collect(gc!)
          // The key request is still pending, and nothing keeps the entry.
          expect(h.heldRequests()).toBe(1)
          expect(refs.body.deref() === undefined).toBe(true)
          expect(refs.snapshot.deref() === undefined).toBe(true)

          h.release()
          await settle()
          await vi.advanceTimersByTimeAsync(10 * 60_000)
          // The key was issued on the server, but never used: no create, nothing shown or kept.
          expect(h.server.operations().at(-1)).toMatchObject({ status: 'ISSUED' })
          expect(h.since(from)).toEqual([])
          expect(h.sent).toEqual([])
          expect(form.views).toHaveLength(shown)
          expect(entryMemorySize().pending).toBe(0)
        },
      )
    })
  })

  /*
   * M1-U2c review round 1, finding 1: a surface that switches the check on
   * cannot run without it. The options' type requires the three calls, and a
   * caller that gets past the types is refused when the flow is made, before
   * any request.
   */
  describe('an enabled check cannot run without its calls', () => {
    /** The harness's API without one of the check's calls. */
    function without(api: CheckedSaveFlowApi<Body, Rec>, call: keyof CheckpointApi<Rec>) {
      const copy: SaveFlowApi<Body, Rec> = { ...api }
      delete copy[call]
      return copy
    }

    it('the type refuses `checkpoint: true` with an API whose check calls are optional', () => {
      const h = harness()
      const optional: SaveFlowApi<Body, Rec> = h.api
      // @ts-expect-error: with the check on, the API must have laterSaves, recentlyAbandoned and fetchRecord.
      const options: SaveFlowOptions<Body, Snapshot, Rec> = {
        owner: OWNER,
        kind: 'result',
        department: DEPARTMENT,
        onChange: () => undefined,
        checkpoint: true,
        api: optional,
      }
      expect(options.checkpoint).toBe(true)
    })

    it.each(['laterSaves', 'recentlyAbandoned', 'fetchRecord'] as const)(
      'without %s: refused when the flow is made, with the fixed message, and nothing is sent',
      async (call) => {
        const h = harness()
        h.cancelledEarlier()
        const incomplete = without(h.api, call)
        const make = () =>
          new SaveFlow<Body, Snapshot, Rec>({
            owner: OWNER,
            kind: 'result',
            department: DEPARTMENT,
            onChange: () => undefined,
            checkpoint: true,
            // A caller past the types (JavaScript, or a cast): the run-time refusal.
            api: incomplete as CheckedSaveFlowApi<Body, Rec>,
          })
        expect(make).toThrow(new Error(CHECKPOINT_CALLS_MISSING))
        await vi.advanceTimersByTimeAsync(10 * 60_000)
        expect(h.calls).toEqual([])
        expect(h.sent).toEqual([])
      },
    )

    it('the message names no record, key or value', () => {
      expect(CHECKPOINT_CALLS_MISSING).not.toMatch(/NPHRL-|P-[0-9A-Z]{6}|[0-9a-f]{8}-/)
    })

    it('a disabled flow is unchanged: an API without any of the three calls still makes a flow that saves', async () => {
      const h = harness()
      h.cancelledEarlier()
      const plain: SaveFlowApi<Body, Rec> = without(
        without(
          without(h.api, 'laterSaves') as CheckedSaveFlowApi<Body, Rec>,
          'recentlyAbandoned',
        ) as CheckedSaveFlowApi<Body, Rec>,
        'fetchRecord',
      )
      const instance = new SaveFlow<Body, Snapshot, Rec>({
        owner: OWNER,
        kind: 'result',
        department: DEPARTMENT,
        onChange: () => undefined,
        api: plain,
        hasSession: () => true,
      })
      instance.start()
      await settle()
      instance.submit(GLUCOSE, VALUES, SUBJECT)
      await settle()
      expect(h.calls).toEqual(['list', 'issue', 'create', 'ack'])
      expect(instance.view).toMatchObject({ phase: 'saved' })
      instance.dispose()
    })
  })

  describe('the React binding (useSaveFlow)', () => {
    it('passes the check through: off by default; switched on, the choices and onDiscarded reach the flow', async () => {
      const h = harness()
      h.cancelledEarlier()
      h.savedElsewhere(GLUCOSE)
      const off = renderHook(() =>
        useSaveFlow<Body, Snapshot, Rec>({
          owner: OWNER,
          kind: 'result',
          department: DEPARTMENT,
          api: h.api,
        }),
      )
      await act(settle)
      expect(h.calls).toEqual(['list'])
      expect(off.result.current.view).toMatchObject({ phase: 'idle', checkpoint: null })
      off.unmount()

      const discarded: number[] = []
      const on = renderHook(() =>
        useSaveFlow<Body, Snapshot, Rec>({
          owner: OWNER,
          kind: 'result',
          department: DEPARTMENT,
          api: h.api,
          checkpoint: true,
          onDiscarded: () => discarded.push(1),
        }),
      )
      await act(settle)
      expect(h.since(1)).toEqual(['list', 'recent'])
      act(() => on.result.current.submit(GLUCOSE, VALUES, SUBJECT))
      await act(settle)
      expect(on.result.current.view).toMatchObject({ phase: 'confirming', locked: true })
      act(() => on.result.current.backToForm())
      expect(on.result.current.view).toMatchObject({ phase: 'idle', locked: false })
      act(() => on.result.current.submit(GLUCOSE, VALUES, SUBJECT))
      await act(settle)
      act(() => on.result.current.discardSave())
      expect(discarded).toEqual([1])
      expect(h.sent).toEqual([])
      on.unmount()
    })
  })
})

describe('the waiting window checks too (M1.6c, Amendment 8, anchor (d))', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    clearEntryMemory()
    sessionStore.start({
      accessToken: `test-token-${OWNER}`,
      expiresAt: new Date(Date.now() + 8 * 3_600_000).toISOString(),
    })
    announceSignedIn(OWNER)
  })
  afterEach(() => {
    vi.useRealTimers()
    resetSession()
    clearEntryMemory()
  })

  /** A form whose recovery gate has started and may be waiting (not asserted unlocked). */
  async function started(h: Harness): Promise<Form> {
    const form = h.flow()
    form.instance.start()
    await settle()
    return form
  }

  /** Another window's save, issued now and still unresolved: on the server, not in this window's memory. */
  function issuedElsewhere(h: Harness): Operation {
    return h.server.issue(OWNER, 'result', DEPARTMENT).body as Operation
  }

  it('an unheld earlier save settled as "did not go through" (its window stopped trying): armed with that key, and the next save checks', async () => {
    const h = harness()
    const other = issuedElsewhere(h)
    h.server.lapse(other.key)
    const form = await opened(h)
    // Still ISSUED when the recently cancelled list was read: only this form's own settling arms it.
    expect(h.calls).toEqual(['list', 'recent', 'abandon', 'ack'])
    expect(form.instance.view).toMatchObject({
      phase: 'idle',
      earlier: [{ key: other.key, status: 'abandoned' }],
    })

    const from = h.calls.length
    await press(form)
    expect(h.laterKeys).toEqual([other.key])
    expect(h.since(from)).toEqual(['later', 'issue', 'create', 'ack'])
  })

  it('an unheld earlier save settled as "was cancelled" by "Cancel the earlier save": armed with that key', async () => {
    const h = harness()
    const other = issuedElsewhere(h)
    const form = await started(h)
    expect(form.instance.view).toMatchObject({ phase: 'waiting', waitingFor: { key: other.key } })
    form.instance.cancelEarlier()
    await settle()
    expect(form.instance.view).toMatchObject({
      phase: 'idle',
      locked: false,
      earlier: [{ key: other.key, status: 'abandoned', endedBy: 'cancel' }],
    })

    await press(form)
    expect(h.laterKeys).toEqual([other.key])
  })

  it('the order of rule (d): the cancelled window saves its restored values first, then the waiting window lists that save when the entry is typed again', async () => {
    const h = harness()
    const other = issuedElsewhere(h)
    const form = await started(h)
    form.instance.cancelEarlier()
    await settle()
    // The cancelled window gets its values back and saves them.
    h.savedElsewhere(GLUCOSE)

    await press(form)
    expect(h.laterKeys).toEqual([other.key])
    expect(form.instance.view).toMatchObject({
      phase: 'confirming',
      checkpoint: {
        since: other.issuedAt,
        saves: [{ record: { accessionNo: GLUCOSE.accessionNo, test: 'glucose' } }],
      },
    })
    expect(h.sent).toEqual([])
  })

  it('also after a refused press: the other window’s save settled as "did not go through" arms the form, and the next press checks', async () => {
    const h = harness()
    const form = await opened(h)
    const other = issuedElsewhere(h)
    h.server.lapse(other.key)
    const from = h.calls.length
    await press(form)
    expect(h.since(from)).toEqual(['issue', 'list', 'recent', 'abandon', 'ack'])
    expect(form.instance.view).toMatchObject({
      phase: 'not-saved',
      locked: false,
      earlier: [{ key: other.key, status: 'abandoned' }],
    })
    h.savedElsewhere(GLUCOSE)

    await press(form)
    expect(h.laterKeys).toEqual([other.key])
    expect(form.instance.view).toMatchObject({
      phase: 'confirming',
      checkpoint: { saves: [{ record: { accessionNo: GLUCOSE.accessionNo } }] },
    })
  })

  it.each([
    ['found completed by the recovery gate', false],
    ['completed while this form waited', true],
  ])('an unheld earlier save settled as "Saved earlier" (%s) is not armed', async (_, waited) => {
    const h = harness()
    const other = issuedElsewhere(h)
    const complete = () =>
      h.server.create(OWNER, other.key, 'result', DEPARTMENT, () => ({
        status: 201,
        body: { ...OTHER, id: '0193a1b2-0000-7000-8000-0000000000e1' },
      }))
    if (!waited) complete()
    const form = await started(h)
    if (waited) {
      expect(form.instance.view.phase).toBe('waiting')
      complete()
      await vi.advanceTimersByTimeAsync(2_000)
      await settle()
    }
    expect(form.instance.view).toMatchObject({
      phase: 'idle',
      earlier: [{ key: other.key, status: 'saved' }],
    })

    const from = h.calls.length
    await press(form)
    expect(h.laterKeys).toEqual([])
    expect(h.since(from)).toEqual(['issue', 'create', 'ack'])
  })

  it('a refused press whose other save was "Saved earlier" is not armed either', async () => {
    const h = harness()
    const form = await opened(h)
    const other = issuedElsewhere(h)
    h.server.create(OWNER, other.key, 'result', DEPARTMENT, () => ({
      status: 201,
      body: { ...OTHER, id: '0193a1b2-0000-7000-8000-0000000000e2' },
    }))
    await press(form)
    expect(form.instance.view).toMatchObject({
      phase: 'not-saved',
      earlier: [{ key: other.key, status: 'saved' }],
    })
    const from = h.calls.length
    await press(form)
    expect(h.laterKeys).toEqual([])
    expect(h.since(from)).toEqual(['issue', 'create', 'ack'])
  })
})

/*
 * M1-U2d review round 1, finding 1: a save issued after a check whose create is
 * still on its way when its form goes away. The pending save in entryMemory
 * carries the two facts of the check (a boolean and a time, never a listed
 * record), so the form that resumes it words a "Result already recorded" as
 * the first would have; once the save settles, either way, they are gone with
 * it.
 */
describe('a checked save resumed by a returning form (M1-U2d review round 1, finding 1)', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    clearEntryMemory()
    sessionStore.start({
      accessToken: `test-token-${OWNER}`,
      expiresAt: new Date(Date.now() + 8 * 3_600_000).toISOString(),
    })
    announceSignedIn(OWNER)
  })
  afterEach(() => {
    vi.useRealTimers()
    resetSession()
    clearEntryMemory()
  })

  /** The pending save as stored, without its running attempt, timer and heartbeat. */
  function storedText(entry: object): string {
    return JSON.stringify({ ...entry, inFlight: null, timer: null, heartbeat: null })
  }

  it('after "save it" on a listed match: the pending save carries the two facts and no record; the resumed refusal gets them; then they are gone', async () => {
    const h = harness()
    h.cancelledEarlier()
    h.savedElsewhere(GLUCOSE)
    const form = await opened(h)
    await press(form)
    expect(form.instance.view.phase).toBe('confirming')
    const listed = form.instance.view.checkpoint!.saves[0]!
    const record = listed.record!
    expect(record.accessionNo).toBe(GLUCOSE.accessionNo)

    h.plan.create = ['hold']
    form.instance.confirmSave()
    await settle()
    expect(h.heldRequests()).toBe(1)
    const [held] = heldSaves(OWNER)
    expect(held!.checkpoint).toEqual({ checked: true, sameSavedAt: listed.savedAt })
    expect(Object.keys(held!.checkpoint!).sort()).toEqual(['checked', 'sameSavedAt'])
    // Nothing of the listed record: not its id; its accession number only as the form's own entry.
    expect(storedText(held!)).not.toContain(record.id)
    expect(JSON.stringify(held!.checkpoint)).not.toContain(GLUCOSE.accessionNo)

    // The form goes away; another opens and resumes the save before its refusal arrives.
    form.instance.dispose()
    const returning = h.flow()
    returning.instance.start()
    await settle()
    expect(returning.restored).toHaveLength(1)
    h.release()
    await settle()

    expect(returning.notSaved).toHaveLength(1)
    const [refusal] = returning.notSaved
    expect(refusal!.error).toMatchObject({
      status: 409,
      problem: { title: 'Result already recorded' },
    })
    expect(refusal!.after).toEqual({
      saves: [],
      same: { savedAt: listed.savedAt, record: null },
      failure: null,
    })
    expect(entryMemorySize().pending).toBe(0)
    expect(heldSaves(OWNER)).toEqual([])
    returning.instance.dispose()
  })

  it('after an empty answer and a save in the other window before the key: the pending save carries "checked" with no time; the resumed refusal gets it; then it is gone', async () => {
    const h = harness()
    h.cancelledEarlier()
    const form = await opened(h)
    h.plan.issue = ['hold']
    h.plan.create = ['hold']
    form.instance.submit(GLUCOSE, VALUES, SUBJECT)
    await settle()
    // Nothing saved since: the key is asked for at once, and held on its way.
    expect(h.calls.at(-1)).toBe('issue')
    h.savedElsewhere(GLUCOSE)
    h.release()
    await settle()
    expect(h.calls.at(-1)).toBe('create')
    const [held] = heldSaves(OWNER)
    expect(held!.checkpoint).toEqual({ checked: true, sameSavedAt: null })

    form.instance.dispose()
    const returning = h.flow()
    returning.instance.start()
    await settle()
    h.release()
    await settle()

    expect(returning.notSaved).toHaveLength(1)
    expect(returning.notSaved[0]!.after).toEqual({ saves: [], same: null, failure: null })
    expect(entryMemorySize().pending).toBe(0)
    returning.instance.dispose()
  })

  it('a resumed checked save that completes: saved, and the facts are gone with the pending save', async () => {
    const h = harness()
    h.cancelledEarlier()
    h.savedElsewhere(OTHER)
    const form = await opened(h)
    await press(form)
    expect(form.instance.view.phase).toBe('confirming')
    h.plan.create = ['hold']
    form.instance.confirmSave()
    await settle()
    expect(heldSaves(OWNER)[0]!.checkpoint).toEqual({ checked: true, sameSavedAt: null })

    form.instance.dispose()
    const returning = h.flow()
    returning.instance.start()
    await settle()
    h.release()
    await settle()

    expect(returning.saved).toHaveLength(1)
    expect(returning.notSaved).toEqual([])
    expect(entryMemorySize().pending).toBe(0)
    returning.instance.dispose()
  })

  it('a save without a check carries no facts', async () => {
    const h = harness()
    const form = await opened(h)
    h.plan.create = ['hold']
    form.instance.submit(GLUCOSE, VALUES, SUBJECT)
    await settle()
    expect(heldSaves(OWNER)[0]!.checkpoint).toBeUndefined()
    h.release()
    await settle()
    form.instance.dispose()
  })
})

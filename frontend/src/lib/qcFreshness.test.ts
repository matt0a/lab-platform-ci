import { describe, expect, it } from 'vitest'

import { ApiError } from '@/api/problem'

import { qcFreshness } from './qcFreshness'
import { createQueryClient } from './queryClient'

/*
 * The QC freshness tracker (Codex S2.9a review, rounds 1-2): after a QC 503
 * in a department, no answer of that department given before it is fresh,
 * on any page and across remounts; other departments and other data are
 * unaffected.
 */

const preparing = () => new ApiError(503, { title: 'QC results are being prepared' }, 7)
const key = (department: string, ...rest: unknown[]) => ['departments', department, 'qc', ...rest]

/** Run a query to its answer (or failure) through the client, as a page would. */
async function answer(
  client: ReturnType<typeof createQueryClient>,
  queryKey: unknown[],
  result: unknown,
) {
  await client
    .fetchQuery({
      queryKey,
      retry: false,
      staleTime: 0,
      queryFn: async () => {
        if (result instanceof Error) throw result
        return result
      },
    })
    .catch(() => undefined)
  return client.getQueryData(queryKey)
}

describe('qcFreshness', () => {
  it('is installed with every app QueryClient, one tracker per client', () => {
    const client = createQueryClient()
    expect(qcFreshness(client)).toBe(qcFreshness(client))
    expect(qcFreshness(createQueryClient())).not.toBe(qcFreshness(client))
  })

  it('makes every earlier answer of the department stale at a 503, whichever query saw it', async () => {
    const client = createQueryClient()
    const tracker = qcFreshness(client)
    const chart = await answer(client, key('haem-chem', 'levey-jennings', 'lot-a'), { points: [] })
    const runs = await answer(client, key('haem-chem', 'runs', { size: 50 }), { items: [] })
    expect(tracker.isFresh('haem-chem', chart)).toBe(true)
    expect(tracker.isFresh('haem-chem', runs)).toBe(true)

    const before = tracker.version()
    await answer(client, key('haem-chem', 'lots', 'glucose'), preparing())
    expect(tracker.version()).toBe(before + 1)
    // Cached answers from before the 503 stay in the cache but are no longer fresh.
    expect(client.getQueryData(key('haem-chem', 'levey-jennings', 'lot-a'))).toBe(chart)
    expect(tracker.isFresh('haem-chem', chart)).toBe(false)
    expect(tracker.isFresh('haem-chem', runs)).toBe(false)

    // Read again after the 503: fresh, even when the answer is equal (structural sharing).
    const again = await answer(client, key('haem-chem', 'levey-jennings', 'lot-a'), { points: [] })
    expect(again).toBe(chart)
    expect(tracker.isFresh('haem-chem', again)).toBe(true)
    expect(tracker.isFresh('haem-chem', runs)).toBe(false)
  })

  it('leaves other departments, other errors and non-QC queries alone', async () => {
    const client = createQueryClient()
    const tracker = qcFreshness(client)
    const serology = await answer(client, key('serology', 'runs', {}), { items: [] })
    const haemChem = await answer(client, key('haem-chem', 'runs', {}), { items: [] })
    await answer(
      client,
      key('haem-chem', 'runs', { status: 'REJECTED' }),
      new ApiError(500, {}, null),
    )
    await answer(client, ['departments', 'haem-chem', 'dashboard', 'figures'], preparing())
    expect(tracker.isFresh('haem-chem', haemChem)).toBe(true)

    await answer(client, key('haem-chem', 'lots', 'glucose'), preparing())
    expect(tracker.isFresh('haem-chem', haemChem)).toBe(false)
    expect(tracker.isFresh('serology', serology)).toBe(true)
    // Nothing that is not an answer's data is ever fresh.
    expect(tracker.isFresh('haem-chem', undefined)).toBe(false)
    expect(tracker.isFresh('haem-chem', { items: [] })).toBe(false)
  })

  it('counts an answer to a request sent before the 503 as from before it, even if it arrives after', async () => {
    const client = createQueryClient()
    const tracker = qcFreshness(client)
    let release: (value: unknown) => void = () => {}
    const slow = client.fetchQuery({
      queryKey: key('haem-chem', 'levey-jennings', 'lot-b'),
      retry: false,
      queryFn: () => new Promise((resolve) => (release = resolve)),
    })
    await answer(client, key('haem-chem', 'lots', 'glucose'), preparing())
    release({ points: ['sent before the 503'] })
    const data = await slow
    expect(tracker.isFresh('haem-chem', data)).toBe(false)
  })

  it('notifies subscribers when a generation moves on, and stops when they unsubscribe', async () => {
    const client = createQueryClient()
    const tracker = qcFreshness(client)
    let calls = 0
    const unsubscribe = tracker.subscribe(() => calls++)
    await answer(client, key('haem-chem', 'runs', {}), preparing())
    expect(calls).toBe(1)
    unsubscribe()
    await answer(client, key('haem-chem', 'runs', {}), preparing())
    expect(calls).toBe(1)
  })

  it('treats data the app puts in itself (setQueryData) as current', async () => {
    const client = createQueryClient()
    const tracker = qcFreshness(client)
    await answer(client, key('haem-chem', 'runs', {}), preparing())
    const saved = { id: 'run-1' }
    client.setQueryData(key('haem-chem', 'runs', 'saved'), saved)
    expect(tracker.isFresh('haem-chem', saved)).toBe(true)
  })
})

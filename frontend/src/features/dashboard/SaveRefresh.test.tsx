import { act, render, screen } from '@testing-library/react'
import { QueryClientProvider } from '@tanstack/react-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { dashboardKeys } from '@/api/dashboard'
import { createQueryClient } from '@/lib/queryClient'
import { jsonResponse, problem, signIn, resetSession, stubFetch } from '@/test/fakeApi'

import { FIGURES_UPDATING, FiguresUpdatingNote } from './FiguresUpdatingNote'
import { useSaveRefresh, type SaveRefresh } from './saveRefresh'
import { SaveRefreshProvider } from './SaveRefreshProvider'

/*
 * The per-save refresh (plan S2.4b, S2.8b), with every timer under test
 * control: a save is asked about every 2 s; DONE fetches the dashboard
 * again and says nothing; still PENDING after 30 s fetches the dashboard
 * again and shows "Figures updating" until the save is in.
 */

const NOW = new Date('2026-11-18T16:00:00Z') // 12:00 in Guyana
const EVENT = '0193a1b2-0000-7000-8000-00000000e001'
const OTHER = '0193a1b2-0000-7000-8000-00000000e002'

type Status = 'PENDING' | 'DONE' | 404

/** A backend answering `/projections/{eventId}` from a per-event script; the last answer repeats. */
function projectionBackend(scripts: Record<string, Status[]>) {
  const asked: string[] = []
  stubFetch((request) => {
    const match = /^\/api\/v1\/projections\/([^/]+)$/.exec(new URL(request.url).pathname)
    if (!match) return jsonResponse(404, problem(404, 'Not Found'))
    const eventId = match[1]!
    const script = scripts[eventId] ?? [404]
    const count = asked.filter((id) => id === eventId).length
    asked.push(eventId)
    const answer = script[Math.min(count, script.length - 1)]!
    return answer === 404
      ? jsonResponse(404, problem(404, 'Not Found'))
      : jsonResponse(200, { eventId, status: answer })
  })
  return { asked: (eventId: string) => asked.filter((id) => id === eventId).length }
}

function setUp() {
  const client = createQueryClient()
  // A dashboard the page has open: its figures are what a finished save refreshes.
  client.setQueryData(dashboardKeys.dashboard('haem-chem', { range: '30d' }), { figures: 1 })
  let refresh: SaveRefresh | null = null
  function Grab() {
    refresh = useSaveRefresh()
    return null
  }
  render(
    <QueryClientProvider client={client}>
      <SaveRefreshProvider department="haem-chem">
        <Grab />
        <FiguresUpdatingNote />
      </SaveRefreshProvider>
    </QueryClientProvider>,
  )
  const dashboardState = () =>
    client.getQueryState(dashboardKeys.dashboard('haem-chem', { range: '30d' }))!
  return {
    client,
    track: (eventId: string) => act(() => refresh!.track(eventId)),
    dashboardInvalidated: () => dashboardState().isInvalidated,
    revalidate: () =>
      client.setQueryData(dashboardKeys.dashboard('haem-chem', { range: '30d' }), { figures: 2 }),
  }
}

/** Let fetches settle without moving the clock, then move it. */
const settle = () => act(() => vi.advanceTimersByTimeAsync(0))
const advance = (ms: number) => act(() => vi.advanceTimersByTimeAsync(ms))
const note = () => screen.getByRole('status')

describe('per-save refresh', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    })
    vi.setSystemTime(NOW)
    // The session store keeps the real Date.now from when it was imported.
    signIn(
      'test-token-haemchem.entry',
      new Date(vi.getRealSystemTime() + 8 * 3_600_000).toISOString(),
    )
  })
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it('asks nothing until a save is followed', async () => {
    const backend = projectionBackend({})
    setUp()
    await advance(60_000)
    expect(backend.asked(EVENT)).toBe(0)
    expect(note()).toBeEmptyDOMElement()
  })

  it('pending → done: asks every 2 s, then fetches the dashboard again and says nothing', async () => {
    const backend = projectionBackend({ [EVENT]: ['PENDING', 'PENDING', 'DONE'] })
    const page = setUp()
    page.track(EVENT)
    await settle()
    expect(backend.asked(EVENT)).toBe(1)
    expect(page.dashboardInvalidated()).toBe(false)

    await advance(1_999)
    expect(backend.asked(EVENT)).toBe(1)
    await advance(1)
    expect(backend.asked(EVENT)).toBe(2)
    expect(page.dashboardInvalidated()).toBe(false)

    await advance(2_000)
    expect(backend.asked(EVENT)).toBe(3)
    // DONE: the figures are fetched again, and the save is no longer followed.
    // Response bodies are read on real ticks: wait for the answer to land.
    await vi.waitFor(() => expect(page.dashboardInvalidated()).toBe(true))
    await advance(60_000)
    expect(backend.asked(EVENT)).toBe(3)
    expect(note()).toBeEmptyDOMElement()
    expect(note()).not.toHaveTextContent(FIGURES_UPDATING)
  })

  it('still pending after 30 s: fetches the dashboard again and says "Figures updating" until done', async () => {
    const pendingFor = Array.from({ length: 17 }, () => 'PENDING' as const)
    const backend = projectionBackend({ [EVENT]: [...pendingFor, 'DONE'] })
    const page = setUp()
    page.track(EVENT)
    await settle()

    await advance(29_999)
    expect(backend.asked(EVENT)).toBe(15)
    expect(page.dashboardInvalidated()).toBe(false)
    expect(note()).toBeEmptyDOMElement()

    await advance(1)
    // The 30 s mark: the figures are fetched again anyway, and the page says why they may lag.
    expect(page.dashboardInvalidated()).toBe(true)
    expect(note()).toHaveTextContent(
      'Figures updating. A result you saved at 12:00 is not in these figures yet. This page checks again every 30 seconds.',
    )

    // From now on it asks every 30 s, not every 2 s.
    page.revalidate()
    const asked = backend.asked(EVENT)
    await advance(29_000)
    expect(backend.asked(EVENT)).toBeLessThanOrEqual(asked + 1)
    expect(note()).toHaveTextContent(FIGURES_UPDATING)

    // The answer that turns DONE: refreshed once more, and the note goes.
    await advance(31_000)
    expect(backend.asked(EVENT)).toBe(18)
    await vi.waitFor(() => expect(page.dashboardInvalidated()).toBe(true))
    await vi.waitFor(() => expect(note()).toBeEmptyDOMElement())
  })

  it('follows each save on its own, and names the oldest one still missing', async () => {
    const backend = projectionBackend({ [EVENT]: ['PENDING'], [OTHER]: ['PENDING', 'DONE'] })
    const page = setUp()
    page.track(EVENT)
    await advance(10_000)
    page.track(OTHER)
    await settle()
    await advance(2_000)
    // The second save is in; the first is still pending.
    expect(backend.asked(OTHER)).toBe(2)
    expect(note()).toBeEmptyDOMElement()
    await advance(18_000)
    expect(note()).toHaveTextContent('A result you saved at 12:00 is not in these figures yet.')
  })

  it('keeps a delayed save after more than 20 later saves complete (Codex S2.8b round 1)', async () => {
    const quick = Array.from(
      { length: 25 },
      (_, n) => `0193a1b2-0000-7000-8000-0000000f${String(n).padStart(4, '0')}`,
    )
    // Asked at 0, 2, …, 30 s (16 times), then every 30 s: pending until the answer at 120 s.
    const pendingFor = Array.from({ length: 18 }, () => 'PENDING' as const)
    const backend = projectionBackend({
      [EVENT]: [...pendingFor, 'DONE'],
      ...Object.fromEntries(quick.map((id) => [id, ['DONE'] as Status[]])),
    })
    const page = setUp()
    page.track(EVENT)
    await settle()
    // 25 saves that are in the figures at once, one a second.
    for (const id of quick) {
      page.track(id)
      await advance(1_000)
    }
    for (const id of quick) expect(backend.asked(id)).toBe(1)
    // The delayed save is still followed: past its 30 s it says so, and it is still asked about.
    await advance(6_000)
    await vi.waitFor(() => expect(note()).toHaveTextContent('Figures updating.'))
    expect(note()).toHaveTextContent('A result you saved at 12:00 is not in these figures yet.')
    const asked = backend.asked(EVENT)
    page.revalidate()
    await advance(30_000)
    expect(backend.asked(EVENT)).toBeGreaterThan(asked)
    // When it is finally in, the figures are fetched again and the note goes.
    await advance(60_000)
    await vi.waitFor(() => expect(page.dashboardInvalidated()).toBe(true))
    await vi.waitFor(() => expect(note()).toBeEmptyDOMElement())
    expect(backend.asked(EVENT)).toBe(19)
  })

  it('stops asking about a save the API does not know (404), without saying anything', async () => {
    const backend = projectionBackend({ [EVENT]: [404] })
    const page = setUp()
    page.track(EVENT)
    await settle()
    expect(backend.asked(EVENT)).toBe(1)
    await advance(60_000)
    expect(backend.asked(EVENT)).toBe(1)
    expect(note()).toBeEmptyDOMElement()
    // Refreshed anyway: nothing more will be learned about it.
    expect(page.dashboardInvalidated()).toBe(true)
  })

  it('does nothing outside the department pages', async () => {
    let refresh: SaveRefresh | null = null
    function Grab() {
      refresh = useSaveRefresh()
      return null
    }
    render(<Grab />)
    expect(() => refresh!.track(EVENT)).not.toThrow()
    expect(refresh!.updatingSince).toBeNull()
  })
})

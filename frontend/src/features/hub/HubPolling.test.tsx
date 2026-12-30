import { act, fireEvent, screen } from '@testing-library/react'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import { PREPARING_RETRY_MAX_MS, QC_PREPARING_POLL_MS } from '@/api/dashboard'
import {
  defaultFigures,
  hubFixture,
  periods,
  stubDashboardBackend,
  type QcState,
} from '@/test/dashboardBackend'
import { DIRECTOR_WITH_MICRO } from '@/test/amrBackend'
import { jsonResponse, problem, resetSession, sentRequests, signIn } from '@/test/fakeApi'
import { ME_FIXTURES } from '@/test/meFixtures'
import { renderRoute } from '@/test/renderRoute'
import { QC_NOT_PERMITTED_TEXT, QC_PREPARING_TEXT } from '@/features/dashboard/QcKpi'

/*
 * The hub's polling on the real route tree, with every timer under test
 * control (S2.10b code review, suggestion 1): requests to `GET /hub` are
 * counted before and after each interval; recovery from QC "being prepared"
 * and from a 503 happens without any manual refetch; NOT_PERMITTED is never
 * polled; and polling stops for good when the page unmounts or the user
 * signs out.
 */

const NOW = new Date('2026-11-18T16:00:00Z')
const DEPARTMENTS = ['haem-chem', 'serology']
const LONG_WAIT = Math.max(QC_PREPARING_POLL_MS, PREPARING_RETRY_MAX_MS) * 10

type Answer = '503' | QcState | ((department: string) => QcState)

/**
 * A hub backend answering from a script (the last answer repeats), for the
 * Director; with `departments` including `micro`, the Director who covers
 * Microbiology (its QC section always NOT_CONFIGURED, S3b.10).
 */
function scriptedHub(script: Answer[], departments: readonly string[] = DEPARTMENTS) {
  let calls = 0
  const backend = stubDashboardBackend({
    me: departments.includes('micro') ? DIRECTOR_WITH_MICRO : ME_FIXTURES.director,
    now: NOW,
    hub: () => {
      const answer = script[Math.min(calls, script.length - 1)]!
      calls += 1
      if (answer === '503') {
        return jsonResponse(503, problem(503, 'Statistics are being prepared'), {
          'Retry-After': '10',
        })
      }
      const { range, previousRange } = periods({ range: '30d' }, NOW)
      const stateOf = typeof answer === 'function' ? answer : () => answer
      return jsonResponse(
        200,
        hubFixture(departments, range, previousRange, defaultFigures(30), stateOf),
      )
    },
  })
  const hubCalls = () =>
    sentRequests(backend).filter((request) => new URL(request.url).pathname === '/api/v1/hub')
      .length
  return { hubCalls }
}

/** Move the fake clock, letting fetches, renders and lazy route code settle on the way. */
async function advance(ms: number) {
  await act(() => vi.advanceTimersByTimeAsync(ms))
}

/** Settle without moving the clock past `limitMs`, until `check` passes (real yields between steps). */
async function until(check: () => boolean, limitMs = 2_000) {
  for (let waited = 0; waited <= limitMs; waited += 10) {
    if (check()) return
    await act(async () => {
      await new Promise<void>((resolve) => setImmediate(resolve))
      await vi.advanceTimersByTimeAsync(10)
    })
  }
  throw new Error('Condition not met within the fake time limit')
}

const qcTiles = () => screen.queryAllByRole('group', { name: 'QC status' })
const hasText = (text: string) => document.body.textContent?.includes(text) ?? false

async function openHub() {
  const view = renderRoute('/hub')
  await until(() => qcTiles().length === 2 || hasText('Statistics are being prepared'))
  return view
}

// Headroom (S3.6): these timer-driven tests pass on CI and time out at the 5 s default on a
// loaded laptop; the time-out is wall-clock only and changes nothing they assert.
describe('hub polling on the route (S2.10b)', { timeout: 30_000 }, () => {
  beforeAll(async () => {
    await import('./HubPage')
  }, 60_000)

  beforeEach(() => {
    resetSession()
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    })
    vi.setSystemTime(NOW)
    // The session store keeps the real Date.now from when it was imported.
    signIn('test-token-director', new Date(vi.getRealSystemTime() + 8 * 3_600_000).toISOString())
  })
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it('QC being prepared: asks again every 30 s and recovers to READY by itself, then stops', async () => {
    const { hubCalls } = scriptedHub(['PREPARING', 'PREPARING', 'READY'])
    await openHub()
    expect(hubCalls()).toBe(1)
    expect(qcTiles()[0]).toHaveTextContent(QC_PREPARING_TEXT)

    await advance(QC_PREPARING_POLL_MS - 100)
    expect(hubCalls()).toBe(1)
    await advance(100)
    await until(() => hubCalls() === 2)
    expect(qcTiles()[0]).toHaveTextContent(QC_PREPARING_TEXT)

    await advance(QC_PREPARING_POLL_MS)
    await until(() => !hasText(QC_PREPARING_TEXT))
    expect(hubCalls()).toBe(3)
    for (const tile of qcTiles()) expect(tile).toHaveTextContent('1 rejected')

    // Ready: no more requests, however long the page stays open.
    await advance(LONG_WAIT)
    expect(hubCalls()).toBe(3)
  })

  it('503: waits for Retry-After, shows the figures by itself, then stops', async () => {
    const { hubCalls } = scriptedHub(['503', 'READY'])
    await openHub()
    expect(hubCalls()).toBe(1)
    expect(hasText('Statistics are being prepared')).toBe(true)

    await advance(9_900)
    expect(hubCalls()).toBe(1)
    await advance(100)
    await until(() => qcTiles().length === 2)
    expect(hubCalls()).toBe(2)
    expect(hasText('Statistics are being prepared')).toBe(false)

    await advance(LONG_WAIT)
    expect(hubCalls()).toBe(2)
  })

  it('NOT_PERMITTED is never polled', async () => {
    const { hubCalls } = scriptedHub([
      (department) => (department === 'haem-chem' ? 'NOT_PERMITTED' : 'READY'),
    ])
    await openHub()
    expect(qcTiles()[0]).toHaveTextContent(QC_NOT_PERMITTED_TEXT)
    await advance(LONG_WAIT)
    expect(hubCalls()).toBe(1)
  })

  it('a department without QC (NOT_CONFIGURED, S3b.10) is never polled', async () => {
    const { hubCalls } = scriptedHub(['READY'], [...DEPARTMENTS, 'micro'])
    await openHub()
    await until(() => screen.queryByRole('group', { name: 'Cultures received' }) !== null)
    // Two QC tiles: Haem/Chem's and Serology's; Microbiology has none.
    expect(qcTiles()).toHaveLength(2)
    await advance(LONG_WAIT)
    expect(hubCalls()).toBe(1)
  })

  it.each([
    ['QC being prepared', 'FAILED' as const, QC_PREPARING_POLL_MS],
    ['503', '503' as const, 10_000],
  ])('%s: stops asking when the page unmounts', async (_case, answer, interval) => {
    const { hubCalls } = scriptedHub([answer])
    const view = await openHub()
    await advance(interval)
    await until(() => hubCalls() === 2)

    view.unmount()
    await advance(LONG_WAIT)
    expect(hubCalls()).toBe(2)
  })

  it('stops asking when the user signs out', async () => {
    const { hubCalls } = scriptedHub(['PREPARING'])
    await openHub()
    await advance(QC_PREPARING_POLL_MS)
    await until(() => hubCalls() === 2)

    fireEvent.click(screen.getByRole('button', { name: 'Sign out' }))
    await until(() => screen.queryByRole('heading', { level: 1, name: 'Sign in' }) !== null)
    await advance(LONG_WAIT)
    expect(hubCalls()).toBe(2)
  })
})

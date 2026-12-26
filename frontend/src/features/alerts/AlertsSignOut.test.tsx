import { act, screen } from '@testing-library/react'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import { NOTIFICATIONS_POLL_MS } from '@/api/notifications'
import { sessionStore } from '@/api/session'
import { qcAlert, stubAlertsBackend } from '@/test/alertsBackend'
import { jsonResponse, problem, resetSession, signIn } from '@/test/fakeApi'
import { ME_FIXTURES } from '@/test/meFixtures'
import { renderRoute } from '@/test/renderRoute'

/*
 * Signing out while a navigation is still running (S3.4 code review, round
 * 1): SessionWatcher waits for that navigation before it leaves the page
 * and clears the caches, so the notification queries must stop on their own
 * the moment the session ends. The navigation is held by delaying the
 * departments page's code (its route loads it lazily) until the test lets go.
 */

const hold = vi.hoisted(() => {
  let release: () => void = () => {}
  const held = new Promise<void>((resolve) => {
    release = resolve
  })
  return { held, release: () => release() }
})

vi.mock('@/features/departments/DepartmentsPage', async (importOriginal) => {
  await hold.held
  return importOriginal()
})

const NOW = new Date('2026-11-18T16:00:00Z')

async function advance(ms: number) {
  await act(() => vi.advanceTimersByTimeAsync(ms))
}

/** Settle without moving the clock past `limitMs`, until `check` passes. */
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

const headerText = () =>
  screen.queryByRole('link', { name: /^Alerts/ })?.textContent?.trim() ?? null

// Headroom (S3.6): these timer-driven tests pass on CI and time out at the 5 s default on a
// loaded laptop; the time-out is wall-clock only and changes nothing they assert.
describe('alerts polling and sign-out (S3.4)', { timeout: 30_000 }, () => {
  beforeAll(async () => {
    await import('./AlertsPage')
  }, 60_000)

  beforeEach(() => {
    resetSession()
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    })
    vi.setSystemTime(NOW)
    signIn('test-token-director', new Date(vi.getRealSystemTime() + 8 * 3_600_000).toISOString())
  })
  afterEach(() => {
    hold.release()
    resetSession()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it('stops asking the moment the session ends, while a navigation is still running, retries included', async () => {
    // The page's QC lots request (for each alert's level) is held, then fails just before the
    // sign-out, so its one retry is waiting (1 s) when the session ends (S3.4 code review, round 2).
    let openLots: () => void = () => {}
    const lotsGate = new Promise<void>((resolve) => {
      openLots = resolve
    })
    let lotsAnswered = 0
    const backend = stubAlertsBackend({
      me: ME_FIXTURES.director,
      alerts: [qcAlert(1)],
      intercept: async (request) => {
        if (new URL(request.url).pathname !== '/api/v1/qc/lots') return undefined
        await lotsGate
        lotsAnswered += 1
        return jsonResponse(500, problem(500, 'Internal Server Error'))
      },
    })
    const sent = (prefix: string) =>
      backend.fetch.mock.calls
        .map(([input]) => input as Request)
        .filter((request) => new URL(request.url).pathname.startsWith(prefix))
    const notificationRequests = () => sent('/api/v1/notifications')
    const lotsRequests = () => sent('/api/v1/qc/lots')
    const { router } = renderRoute('/alerts')
    await until(() => headerText() === 'Alerts (1)', 5_000)
    await until(() => screen.queryAllByRole('row').length === 2)
    // Both the header count and the list are polling; the lots request is waiting for its answer.
    await advance(NOTIFICATIONS_POLL_MS)
    await until(() => notificationRequests().length >= 4)
    expect(lotsRequests()).toHaveLength(1)

    // A navigation that cannot finish yet: the departments page's code is held.
    void router.navigate({ to: '/departments' })
    await until(() => router.state.isLoading)
    // The lots request fails now; its retry is due in a second.
    openLots()
    await until(() => lotsAnswered === 1)
    const before = notificationRequests().length

    act(() => sessionStore.end('signed-out'))
    await advance(NOTIFICATIONS_POLL_MS * 5)
    // Still navigating, and not one more request of the page: no poll, no retry.
    expect(router.state.isLoading).toBe(true)
    expect(notificationRequests()).toHaveLength(before)
    expect(lotsRequests()).toHaveLength(1)
    expect(
      [...notificationRequests(), ...lotsRequests()].filter(
        (request) => !request.headers.get('Authorization'),
      ),
    ).toEqual([])

    // Once the navigation finishes, the user is taken to sign in and nothing is asked.
    hold.release()
    await until(() => screen.queryByRole('heading', { level: 1, name: 'Sign in' }) !== null, 5_000)
    await advance(NOTIFICATIONS_POLL_MS * 5)
    expect(notificationRequests()).toHaveLength(before)
    expect(lotsRequests()).toHaveLength(1)
  })
})

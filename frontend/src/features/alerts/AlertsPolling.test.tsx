import { act, screen, within } from '@testing-library/react'
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'

import { NOTIFICATIONS_POLL_MS } from '@/api/notifications'
import { sessionStore } from '@/api/session'
import { qcAlert, stubAlertsBackend } from '@/test/alertsBackend'
import { jsonResponse, problem, resetSession, signIn } from '@/test/fakeApi'
import { ME_FIXTURES } from '@/test/meFixtures'
import { renderRoute } from '@/test/renderRoute'

/*
 * The header count and the alerts list ask again every 60 s by themselves
 * (plan S3.4), with every timer under test control: requests are counted
 * before and after each interval, a new alert shows up within one refresh
 * without a reload, and the asking stops when the user signs out.
 */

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
describe('alerts polling (S3.4)', { timeout: 30_000 }, () => {
  beforeAll(async () => {
    await import('./AlertsPage')
  }, 60_000)

  beforeEach(() => {
    resetSession()
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    })
    vi.setSystemTime(NOW)
    // The session store keeps the real Date.now from when it was imported.
    signIn('test-token-head', new Date(vi.getRealSystemTime() + 8 * 3_600_000).toISOString())
  })
  afterEach(() => {
    resetSession()
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it('the header count asks again every 60 s and shows a new alert within one refresh', async () => {
    const backend = stubAlertsBackend({ me: ME_FIXTURES.director, alerts: [qcAlert(1)] })
    const summaries = () => backend.requests('/api/v1/notifications/summary').length
    renderRoute('/departments')
    // Generous in fake time: the first load includes the lazily loaded route.
    await until(() => headerText() === 'Alerts (1)', 5_000)
    expect(summaries()).toBe(1)

    // A rejected run elsewhere raises an alert for this user.
    backend.store.push(qcAlert(2))
    await advance(NOTIFICATIONS_POLL_MS - 100)
    expect(summaries()).toBe(1)
    expect(headerText()).toBe('Alerts (1)')
    await advance(100)
    await until(() => headerText() === 'Alerts (2)')
    expect(summaries()).toBe(2)

    await advance(NOTIFICATIONS_POLL_MS)
    await until(() => summaries() === 3)
  })

  it('the open list asks again every 60 s too, and the new alert appears without a reload', async () => {
    const backend = stubAlertsBackend({ me: ME_FIXTURES['haemchem.head'], alerts: [qcAlert(1)] })
    const lists = () => backend.requests('/api/v1/notifications').length
    renderRoute('/alerts')
    await until(() => screen.queryAllByRole('row').length === 2)
    expect(lists()).toBe(1)

    backend.store.push(qcAlert(2))
    await advance(NOTIFICATIONS_POLL_MS)
    await until(() => screen.queryAllByRole('row').length === 3)
    expect(lists()).toBe(2)
    expect(screen.getByText('Showing 1 to 2 of 2 open alerts, newest first.')).toBeInTheDocument()
    // Static "Updated" time, no live indicator.
    expect(screen.getByText(/^Updated \d{2}:\d{2}$/)).toBeInTheDocument()
  })

  it('stops asking once the user signs out', async () => {
    const backend = stubAlertsBackend({ me: ME_FIXTURES.director, alerts: [qcAlert(1)] })
    const notificationCalls = () =>
      backend.fetch.mock.calls.filter(([input]) =>
        new URL((input as Request).url).pathname.startsWith('/api/v1/notifications'),
      ).length
    renderRoute('/alerts')
    await until(() => headerText() === 'Alerts (1)')
    await until(() => screen.queryAllByRole('row').length === 2)
    const before = notificationCalls()

    act(() => sessionStore.end('signed-out'))
    await until(() => screen.queryByRole('heading', { level: 1, name: 'Sign in' }) !== null)
    await advance(NOTIFICATIONS_POLL_MS * 10)
    expect(notificationCalls()).toBe(before)
  })

  it('a failed poll is shown as such (header and list), and the next good one recovers', async () => {
    let failing = false
    stubAlertsBackend({
      me: ME_FIXTURES['haemchem.head'],
      alerts: [qcAlert(1)],
      intercept: (request) =>
        failing &&
        request.method === 'GET' &&
        new URL(request.url).pathname.startsWith('/api/v1/notifications')
          ? jsonResponse(503, problem(503, 'Service Unavailable'))
          : undefined,
    })
    renderRoute('/alerts')
    await until(() => headerText() === 'Alerts (1)')
    await until(() => screen.queryAllByRole('row').length === 2)
    const stale = () => document.querySelector('[data-slot="alerts-stale"]')
    expect(stale()).toBeNull()

    // The next poll fails (and its one retry, a second later).
    failing = true
    await advance(NOTIFICATIONS_POLL_MS)
    await advance(1_000)
    await until(() => headerText() === 'Alerts (count not loaded)')
    await until(() => stale() !== null)
    expect(stale()).toHaveTextContent(
      /^The alerts could not be updated\.The list below is from \d{2}:\d{2} and may be out of date\. The service is busy\./,
    )
    expect(within(stale() as HTMLElement).getByRole('button', { name: 'Try again' })).toBeEnabled()
    // The rows from before stay on screen, under that notice.
    expect(screen.queryAllByRole('row')).toHaveLength(2)

    // The server answers again: the next poll brings it all back.
    failing = false
    await advance(NOTIFICATIONS_POLL_MS)
    await until(() => headerText() === 'Alerts (1)')
    await until(() => stale() === null)
  })
})

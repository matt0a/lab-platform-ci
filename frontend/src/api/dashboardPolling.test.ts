import { QueryObserver } from '@tanstack/react-query'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { createQueryClient } from '@/lib/queryClient'
import { dashboardFixture, defaultFigures, periods, type QcState } from '@/test/dashboardBackend'
import { jsonResponse, problem, stubFetch } from '@/test/fakeApi'

import {
  departmentDashboardQueryOptions,
  PREPARING_RETRY_MAX_MS,
  QC_PREPARING_POLL_MS,
} from './dashboard'

/*
 * Polling through a real QueryObserver (what useQuery uses), with the timers
 * under test control (S2.8a review, suggestion 6): requests are counted
 * before and after each interval, recovery happens without any manual
 * refetch, polling stops once the figures are complete, and stops for good
 * when the last observer goes (the page unmounts).
 */

const NOW = new Date('2026-11-18T16:00:00Z')
const { range, previousRange } = periods({ range: '30d' }, NOW)

type Answer = '503' | QcState

/** A backend answering the dashboard from a script; the last answer repeats. */
function scriptedBackend(script: Answer[]) {
  let calls = 0
  const fetch = stubFetch(() => {
    const answer = script[Math.min(calls, script.length - 1)]!
    calls += 1
    if (answer === '503') {
      return jsonResponse(503, problem(503, 'Statistics are being prepared'), {
        'Retry-After': '10',
      })
    }
    return jsonResponse(
      200,
      dashboardFixture('haem-chem', range, previousRange, defaultFigures(30), answer),
    )
  })
  return { fetch, calls: () => calls }
}

function observe() {
  const client = createQueryClient()
  const observer = new QueryObserver(
    client,
    departmentDashboardQueryOptions('haem-chem', { range: '30d' }),
  )
  const states: string[] = []
  const unsubscribe = observer.subscribe((result) => states.push(result.status))
  return { client, observer, unsubscribe, states }
}

/** Let the fetch promise chain settle without moving the clock. */
const settle = () => vi.advanceTimersByTimeAsync(0)

describe('dashboard polling through the observer lifecycle', () => {
  beforeEach(() => {
    vi.useFakeTimers({
      toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'],
    })
    vi.setSystemTime(NOW)
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    vi.useRealTimers()
  })

  it('503: asks again after Retry-After, recovers by itself, then stops', async () => {
    const backend = scriptedBackend(['503', '503', 'READY'])
    const { observer, unsubscribe, client } = observe()
    await settle()
    expect(backend.calls()).toBe(1)
    expect(observer.getCurrentResult().status).toBe('error')

    // No immediate retry: nothing before the 10 s Retry-After.
    await vi.advanceTimersByTimeAsync(9_999)
    expect(backend.calls()).toBe(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(backend.calls()).toBe(2)
    expect(observer.getCurrentResult().status).toBe('error')

    await vi.advanceTimersByTimeAsync(10_000)
    expect(backend.calls()).toBe(3)
    expect(observer.getCurrentResult().status).toBe('success')

    // Recovered with QC ready: no more polling, however long the page stays open.
    await vi.advanceTimersByTimeAsync(PREPARING_RETRY_MAX_MS * 5)
    expect(backend.calls()).toBe(3)
    unsubscribe()
    client.clear()
  })

  it('QC being prepared: asks again every 30 s and stops once QC is available', async () => {
    const backend = scriptedBackend(['PREPARING', 'PREPARING', 'READY'])
    const { observer, unsubscribe, client } = observe()
    await settle()
    expect(backend.calls()).toBe(1)
    expect(observer.getCurrentResult().status).toBe('success')

    await vi.advanceTimersByTimeAsync(QC_PREPARING_POLL_MS - 1)
    expect(backend.calls()).toBe(1)
    await vi.advanceTimersByTimeAsync(1)
    expect(backend.calls()).toBe(2)
    await vi.advanceTimersByTimeAsync(QC_PREPARING_POLL_MS)
    expect(backend.calls()).toBe(3)
    const qc = observer.getCurrentResult().data?.kpis.find((kpi) => kpi.metric === 'qc.status')
    expect(qc?.qc?.available).toBe(true)

    await vi.advanceTimersByTimeAsync(QC_PREPARING_POLL_MS * 10)
    expect(backend.calls()).toBe(3)
    unsubscribe()
    client.clear()
  })

  it.each([
    ['503', '503' as const, 10_000],
    ['QC being prepared', 'FAILED' as const, QC_PREPARING_POLL_MS],
  ])('%s: stops asking when the page unmounts', async (_case, answer, interval) => {
    const backend = scriptedBackend([answer])
    const { unsubscribe, client } = observe()
    await settle()
    await vi.advanceTimersByTimeAsync(interval)
    expect(backend.calls()).toBe(2)

    unsubscribe()
    await vi.advanceTimersByTimeAsync(interval * 10)
    expect(backend.calls()).toBe(2)
    client.clear()
  })
})

import { describe, expect, it } from 'vitest'

import { dashboardFixture, defaultFigures, periods } from '@/test/dashboardBackend'

import {
  dashboardKeys,
  departmentDashboardQueryOptions,
  hasUnavailableQc,
  isPreparing,
  periodQuery,
  preparingRetryMs,
  PREPARING_RETRY_MAX_MS,
  PREPARING_RETRY_MIN_MS,
  QC_PREPARING_POLL_MS,
} from './dashboard'
import { ApiError } from './problem'

const NOW = new Date('2026-11-18T16:00:00Z')

type Interval = (query: unknown) => number | false
type Retry = (count: number, error: unknown) => boolean

describe('periodQuery', () => {
  it('sends a preset as range and a custom range as from and to', () => {
    expect(periodQuery({ range: '7d' })).toEqual({ range: '7d' })
    expect(periodQuery({ range: 'custom', from: '2026-10-01', to: '2026-10-31' })).toEqual({
      from: '2026-10-01',
      to: '2026-10-31',
    })
    // A custom range without both dates is the default.
    expect(periodQuery({ range: 'custom', from: '2026-10-01' })).toEqual({ range: '30d' })
  })
})

describe('dashboard query keys', () => {
  it('start with the department and hold the period', () => {
    expect(dashboardKeys.dashboard('serology', { range: '90d' })).toEqual([
      'departments',
      'serology',
      'dashboard',
      'figures',
      { range: '90d' },
    ])
    expect(departmentDashboardQueryOptions('serology', { range: '7d' }).queryKey).toEqual(
      dashboardKeys.dashboard('serology', { range: '7d' }),
    )
  })
})

describe('statistics being prepared (503)', () => {
  it('waits for Retry-After, between the bounds', () => {
    expect(isPreparing(new ApiError(503, null, 10))).toBe(true)
    expect(isPreparing(new ApiError(500, null, null))).toBe(false)
    expect(preparingRetryMs(new ApiError(503, null, 10))).toBe(10_000)
    expect(preparingRetryMs(new ApiError(503, null, 1))).toBe(PREPARING_RETRY_MIN_MS)
    expect(preparingRetryMs(new ApiError(503, null, 3600))).toBe(PREPARING_RETRY_MAX_MS)
    expect(preparingRetryMs(new ApiError(503, null, null))).toBe(10_000)
  })

  it('is not retried at once but polled; other errors keep the usual single retry', () => {
    const options = departmentDashboardQueryOptions('haem-chem', { range: '30d' })
    const retry = options.retry as Retry
    expect(retry(0, new ApiError(503, null, 10))).toBe(false)
    expect(retry(0, new ApiError(500, null, null))).toBe(true)
    expect(retry(1, new ApiError(500, null, null))).toBe(false)
    expect(retry(0, new ApiError(404, null, null))).toBe(false)

    const interval = options.refetchInterval as Interval
    expect(interval({ state: { status: 'error', error: new ApiError(503, null, 20) } })).toBe(
      20_000,
    )
    expect(interval({ state: { status: 'error', error: new ApiError(500, null, null) } })).toBe(
      false,
    )
  })
})

describe('QC sections being prepared', () => {
  const { range, previousRange } = periods({ range: '30d' }, NOW)
  const interval = departmentDashboardQueryOptions('haem-chem', { range: '30d' })
    .refetchInterval as Interval

  it.each(['PREPARING', 'FAILED', 'DISABLED'] as const)(
    'asks again slowly while a QC section is %s',
    (state) => {
      const data = dashboardFixture('haem-chem', range, previousRange, defaultFigures(30), state)
      expect(hasUnavailableQc(data)).toBe(true)
      expect(interval({ state: { status: 'success', error: null, data } })).toBe(
        QC_PREPARING_POLL_MS,
      )
    },
  )

  it('never asks again for a QC section the user may not read (NOT_PERMITTED, S2.10a)', () => {
    // Waiting cannot change a missing permission: no polling, unlike "being prepared".
    const data = dashboardFixture(
      'haem-chem',
      range,
      previousRange,
      defaultFigures(30),
      'NOT_PERMITTED',
    )
    expect(hasUnavailableQc(data)).toBe(false)
    expect(interval({ state: { status: 'success', error: null, data } })).toBe(false)
  })

  it('stops asking once QC is ready', () => {
    const data = dashboardFixture('haem-chem', range, previousRange, defaultFigures(30))
    expect(hasUnavailableQc(data)).toBe(false)
    expect(interval({ state: { status: 'success', error: null, data } })).toBe(false)
  })
})

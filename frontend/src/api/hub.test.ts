import type { Query } from '@tanstack/react-query'
import { describe, expect, it } from 'vitest'

import { defaultFigures, hubFixture, periods, type QcState } from '@/test/dashboardBackend'

import { QC_PREPARING_POLL_MS } from './dashboard'
import { hasUnavailableHubQc, hubKeys, hubQueryOptions, type Hub } from './hub'
import { ApiError } from './problem'

const NOW = new Date('2026-11-18T16:00:00Z')

function hubWith(states: Record<string, QcState>): Hub {
  const { range, previousRange } = periods({ range: '30d' }, NOW)
  return hubFixture(
    Object.keys(states),
    range,
    previousRange,
    defaultFigures(30),
    (department) => states[department]!,
  )
}

/** The query's refetchInterval for a given state (the options' function form). */
function intervalFor(state: { status: string; data?: Hub; error?: unknown }) {
  const options = hubQueryOptions({ range: '30d' })
  const interval = options.refetchInterval as unknown as (query: Query<Hub>) => number | false
  return interval({ state: { data: undefined, error: null, ...state } } as unknown as Query<Hub>)
}

describe('hub query (S2.10b)', () => {
  it('keys each period apart, under one hub root', () => {
    expect(hubKeys.figures({ range: '30d' })).toEqual(['hub', 'figures', { range: '30d' }])
    expect(hubKeys.figures({ from: '2026-10-01', to: '2026-10-31' })).not.toEqual(
      hubKeys.figures({ range: '30d' }),
    )
  })

  it.each(['PREPARING', 'FAILED', 'DISABLED'] as const)(
    'asks again every 30 seconds while a QC section is %s',
    (state) => {
      const hub = hubWith({ 'haem-chem': 'READY', serology: state })
      expect(hasUnavailableHubQc(hub)).toBe(true)
      expect(intervalFor({ status: 'success', data: hub })).toBe(QC_PREPARING_POLL_MS)
    },
  )

  it('does not ask again for READY or NOT_PERMITTED sections', () => {
    const hub = hubWith({ 'haem-chem': 'NOT_PERMITTED', serology: 'READY' })
    expect(hasUnavailableHubQc(hub)).toBe(false)
    expect(intervalFor({ status: 'success', data: hub })).toBe(false)
  })

  it('does not ask again for a NOT_CONFIGURED section (S3b.10: a department without QC)', () => {
    const ready = hubWith({ 'haem-chem': 'READY', serology: 'READY' })
    const hub: Hub = {
      ...ready,
      departments: ready.departments.map((department) =>
        department.department === 'serology'
          ? {
              ...department,
              qc: {
                available: false,
                state: 'NOT_CONFIGURED',
                openRejectedRuns: null,
                runs: null,
                lastViolation: null,
              },
            }
          : department,
      ),
    }
    expect(hasUnavailableHubQc(hub)).toBe(false)
    expect(intervalFor({ status: 'success', data: hub })).toBe(false)
  })

  it('waits for Retry-After on a 503 and never polls other errors', () => {
    const preparing = new ApiError(503, { title: 'Statistics are being prepared' }, 20)
    expect(intervalFor({ status: 'error', error: preparing })).toBe(20_000)
    const failed = new ApiError(500, { title: 'Internal Server Error' }, null)
    expect(intervalFor({ status: 'error', error: failed })).toBe(false)
  })
})

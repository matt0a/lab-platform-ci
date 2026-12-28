import { describe, expect, it } from 'vitest'

import { dashboardSearchSchema, timeRangeOf, toDashboardSearch } from './dashboardSearch'

describe('dashboard search params', () => {
  it('leaves the default 30 days out of the URL and keeps other ranges', () => {
    expect(dashboardSearchSchema.parse({})).toEqual({
      range: undefined,
      from: undefined,
      to: undefined,
    })
    expect(dashboardSearchSchema.parse({ range: '30d' }).range).toBeUndefined()
    expect(dashboardSearchSchema.parse({ range: '90d' })).toMatchObject({ range: '90d' })
    expect(
      dashboardSearchSchema.parse({ range: 'custom', from: '2026-10-01', to: '2026-10-31' }),
    ).toEqual({ range: 'custom', from: '2026-10-01', to: '2026-10-31' })
  })

  it('falls back to the default for anything unusable', () => {
    expect(dashboardSearchSchema.parse({ range: '12d' }).range).toBeUndefined()
    expect(
      dashboardSearchSchema.parse({ range: 'custom', from: '2026-10-31', to: '2026-10-01' }).range,
    ).toBeUndefined()
  })

  it('round-trips between the URL and the picker', () => {
    expect(timeRangeOf({})).toEqual({ range: '30d' })
    expect(timeRangeOf({ range: '7d' })).toEqual({ range: '7d' })
    expect(timeRangeOf({ range: 'custom', from: '2026-10-01', to: '2026-10-31' })).toEqual({
      range: 'custom',
      from: '2026-10-01',
      to: '2026-10-31',
    })
    expect(toDashboardSearch({ range: '30d' }).range).toBeUndefined()
    expect(toDashboardSearch({ range: '60d' })).toEqual({ range: '60d' })
  })
})

import { describe, expect, it } from 'vitest'

import { timeRangeOf } from '@/features/dashboard/dashboardSearch'

import {
  chartOriginOf,
  chartSearchForRun,
  chartState,
  chartWindow,
  createLeveyJenningsSearchSchema,
  leveyJenningsSearchSchema,
  lotPeriodSearch,
  qcRunsSearchSchema,
  toRunsQuery,
  withRunsFilter,
  withRunsPlace,
} from './qcSearch'
import { qcRunsQueryOptions } from '@/api/qc'
import { encodeFakeCursor } from '@/test/fakeCursor'
import { asRead } from '@/test/text'

/** 18 Nov 2026, 12:00 in Guyana. */
const NOW = new Date('2026-11-18T16:00:00Z')
const TESTS = ['haemoglobin', 'wbc', 'glucose', 'creatinine']
/** A cursor as the API writes it (synthetic position). */
const CURSOR = encodeFakeCursor({
  dir: 'after',
  at: '2026-11-10T12:00:00Z',
  id: '0193a1b2-0000-7000-8000-000000000051',
})

describe('QC runs list URL (S2.9a, M1.15)', () => {
  /** The parsed search without keys whose value is undefined (what ends up in the URL). */
  const inUrl = (search: object) =>
    Object.fromEntries(Object.entries(search).filter(([, value]) => value !== undefined))

  it('keeps the filters, cursor and row and drops the defaults', () => {
    const raw = {
      test: 'glucose',
      status: 'rejected',
      review: 'open',
      cursor: CURSOR,
      row: '51',
      size: '100',
    }
    expect(inUrl(qcRunsSearchSchema.parse(raw))).toEqual({
      test: 'glucose',
      status: 'rejected',
      review: 'open',
      cursor: CURSOR,
      row: 51,
      size: 100,
    })
    expect(inUrl(qcRunsSearchSchema.parse({ size: 50 }))).toEqual({})
  })

  it('the list filters survive a round trip beside a cursor and row (Amendment 5)', () => {
    const raw = { test: 'glucose', status: 'warning', review: 'none', cursor: CURSOR, row: 101 }
    const parsed = qcRunsSearchSchema.parse(raw)
    expect(inUrl(parsed)).toEqual(raw)
    expect(inUrl(qcRunsSearchSchema.parse(inUrl(parsed)))).toEqual(raw)
  })

  it.each([
    ['missing', {}],
    ['not a number', { row: 'abc' }],
    ['zero', { row: 0 }],
    ['negative', { row: -2 }],
    ['a fraction', { row: 1.5 }],
  ])('drops a row that is %s, keeping the cursor', (_, extra) => {
    const parsed = qcRunsSearchSchema.parse({ cursor: CURSOR, ...extra })
    expect(parsed.cursor).toBe(CURSOR)
    expect(parsed.row).toBeUndefined()
  })

  it('drops a row without a cursor, and the old page key', () => {
    expect(inUrl(qcRunsSearchSchema.parse({ row: 51, status: 'warning' }))).toEqual({
      status: 'warning',
    })
    expect(inUrl(qcRunsSearchSchema.parse({ page: 3 }))).toEqual({})
  })

  it('drops each unusable value on its own, never failing the page', () => {
    expect(
      inUrl(
        qcRunsSearchSchema.parse({
          test: 'Glucose; drop',
          status: 'bogus',
          review: 'OPEN',
          cursor: 'not a cursor',
          row: 51,
          size: 7,
        }),
      ),
    ).toEqual({})
    expect(inUrl(qcRunsSearchSchema.parse({ status: 'warning', cursor: '%%' }))).toEqual({
      status: 'warning',
    })
    expect(inUrl(qcRunsSearchSchema.parse('not an object'))).toEqual({})
  })

  it('turns the URL into the runs API query: the cursor, never a page or the row; statuses in capitals', () => {
    expect(
      toRunsQuery(
        'haem-chem',
        { test: 'glucose', status: 'rejected', review: 'closed', cursor: CURSOR, row: 51 },
        TESTS,
      ),
    ).toEqual({
      department: 'haem-chem',
      test: 'glucose',
      status: 'REJECTED',
      review: 'CLOSED',
      cursor: CURSOR,
      size: 50,
    })
    expect(toRunsQuery('serology', {}, ['dengue_ns1'])).toEqual({
      department: 'serology',
      size: 50,
    })
    expect(toRunsQuery('haem-chem', { review: 'none' }, TESTS)).toMatchObject({ review: 'NONE' })
  })

  it('the row cannot affect data: identical API parameters and query keys for any row or none', () => {
    const at = (row: unknown) => {
      const query = toRunsQuery(
        'haem-chem',
        qcRunsSearchSchema.parse({ test: 'glucose', cursor: CURSOR, row }),
        TESTS,
      )
      return { query, key: qcRunsQueryOptions(query).queryKey }
    }
    const without = at(undefined)
    for (const row of [51, 101, 999_999, 'abc']) expect(at(row)).toEqual(without)
    expect(without.query).not.toHaveProperty('row')
    for (const part of without.key) {
      if (typeof part === 'object' && part !== null) expect(part).not.toHaveProperty('row')
    }
  })

  it("never asks for a test that is not one of the department's", () => {
    expect(toRunsQuery('haem-chem', { test: 'dengue_ns1' }, TESTS)).not.toHaveProperty('test')
  })

  it.each([
    ['the test', { test: 'wbc' }],
    ['the status', { status: 'accepted' as const }],
    ['the review state', { review: 'open' as const }],
    ['the page size', { size: 100 as const }],
  ])('drops the cursor and row when %s changes, and keeps the others', (_, change) => {
    const next = withRunsFilter(
      { test: 'glucose', status: 'rejected', cursor: CURSOR, row: 151 },
      change,
    )
    expect(next.cursor).toBeUndefined()
    expect(next.row).toBeUndefined()
    expect(next).toMatchObject(change)
  })

  it('goes back to the first page on a change of filter, and moves between pages by cursor', () => {
    expect(
      inUrl(
        withRunsFilter({ test: 'glucose', status: 'rejected', cursor: CURSOR }, { review: 'open' }),
      ),
    ).toEqual({ test: 'glucose', status: 'rejected', review: 'open' })
    expect(inUrl(withRunsFilter({ size: 100 }, { size: 50 }))).toEqual({})
    expect(inUrl(withRunsPlace({ test: 'glucose' }, { cursor: CURSOR, row: 51 }))).toEqual({
      test: 'glucose',
      cursor: CURSOR,
      row: 51,
    })
    expect(inUrl(withRunsPlace({ test: 'glucose', cursor: CURSOR, row: 51 }, { row: 51 }))).toEqual(
      {
        test: 'glucose',
      },
    )
  })
})

describe('Levey-Jennings chart URL and period', () => {
  it('keeps the time range like the dashboard: 30 days by default, out of the URL', () => {
    expect(leveyJenningsSearchSchema.parse({})).toEqual({
      range: undefined,
      from: undefined,
      to: undefined,
    })
    expect(leveyJenningsSearchSchema.parse({ range: '90d' })).toMatchObject({ range: '90d' })
    expect(
      leveyJenningsSearchSchema.parse({ range: 'custom', from: '2026-07-20', to: '2026-08-18' }),
    ).toEqual({ range: 'custom', from: '2026-07-20', to: '2026-08-18' })
    expect(leveyJenningsSearchSchema.parse({ range: 'custom', from: '2026-08-18' })).toMatchObject({
      range: undefined,
    })
  })

  it('carries where a chart was opened from in the history state, accepting only the alerts tabs (S3.6)', () => {
    expect(chartState('alerts')).toEqual({ chartBack: 'alerts' })
    expect(chartState('all-alerts')).toEqual({ chartBack: 'all-alerts' })
    expect(chartState(undefined)).toEqual({})
    expect(chartOriginOf({ chartBack: 'alerts', __TSR_index: 3 })).toBe('alerts')
    expect(chartOriginOf({ chartBack: 'all-alerts' })).toBe('all-alerts')
    for (const state of [
      undefined,
      null,
      'alerts',
      {},
      { chartBack: 'results' },
      { chartBack: 'ALERTS' },
      { chartBack: ['alerts'] },
    ]) {
      expect(chartOriginOf(state)).toBeUndefined()
    }
  })

  it('asks the API for whole Guyana days: midnight to midnight, end exclusive', () => {
    const { resolved, window } = chartWindow({ range: '30d' }, NOW)
    expect(asRead(resolved.label)).toBe('20 Oct – 18 Nov 2026')
    expect(window).toEqual({ from: '2026-10-20T04:00:00.000Z', to: '2026-11-19T04:00:00.000Z' })
  })

  it('opens a recent run on the default 30 days, an older one on the 30 days around it', () => {
    expect(chartSearchForRun('2026-11-01T11:30:00Z', NOW)).toEqual({
      range: undefined,
      from: undefined,
      to: undefined,
    })
    // 20 Oct is the first day of the default range.
    expect(chartSearchForRun('2026-10-20T11:30:00Z', NOW).range).toBeUndefined()
    expect(chartSearchForRun('2026-10-19T11:30:00Z', NOW)).toEqual({
      range: 'custom',
      from: '2026-10-04',
      to: '2026-11-02',
    })
    // A run late in the evening, Guyana time, belongs to that Guyana day.
    expect(chartSearchForRun('2026-08-03T03:30:00Z', NOW)).toEqual({
      range: 'custom',
      from: '2026-07-18',
      to: '2026-08-16',
    })
  })

  /** The period a run's link opens, as the chart page reads it from the URL and asks the API for. */
  function openedWindow(runAt: string, now: Date) {
    const search = createLeveyJenningsSearchSchema(() => now).parse(chartSearchForRun(runAt, now))
    return chartWindow(timeRangeOf(search), now).window
  }
  const contains = (window: { from: string; to: string }, runAt: string) =>
    Date.parse(window.from) <= Date.parse(runAt) && Date.parse(runAt) < Date.parse(window.to)

  it('always opens on a period that contains the run, across Guyana midnight (Codex S2.9a, 2)', () => {
    // 23:59 on 18 Nov in Guyana; the API accepts runs up to 5 minutes ahead of its clock.
    const lateEvening = new Date('2026-11-19T03:59:00Z')
    for (const runAt of [
      '2026-11-19T03:58:00Z', // 23:58 on 18 Nov
      '2026-11-19T04:00:00Z', // 00:00 on 19 Nov, accepted (1 minute ahead)
      '2026-11-19T04:02:00Z', // 00:02 on 19 Nov, accepted (3 minutes ahead)
      '2026-11-19T04:04:00Z', // the edge of the 5-minute tolerance
      '2026-10-20T04:00:00Z', // the first instant of the default 30 days
      '2026-10-20T03:59:00Z', // one minute before it: a period of its own
      '2026-08-02T11:30:00Z',
      '2026-05-23T04:00:00Z',
    ]) {
      expect(contains(openedWindow(runAt, lateEvening), runAt), runAt).toBe(true)
    }
    // The run at 00:02 tomorrow: a period ending on its own Guyana day, kept by the URL schema.
    expect(chartSearchForRun('2026-11-19T04:02:00Z', lateEvening)).toEqual({
      range: 'custom',
      from: '2026-11-04',
      to: '2026-11-19',
    })
  })

  it('contains every run of the last 200 days, whatever the time of day', () => {
    for (const nowText of [
      '2026-11-18T16:00:00Z',
      '2026-11-19T03:59:59Z',
      '2026-11-18T04:00:00Z',
    ]) {
      const now = new Date(nowText)
      for (let minutes = -200 * 24 * 60; minutes <= 5; minutes += 997) {
        const runAt = new Date(now.getTime() + minutes * 60_000).toISOString()
        expect(contains(openedWindow(runAt, now), runAt), `${runAt} at ${nowText}`).toBe(true)
      }
    }
  })

  it('accepts a custom end day up to the API clock tolerance, and no later', () => {
    const lateEvening = new Date('2026-11-19T03:59:00Z')
    const schema = createLeveyJenningsSearchSchema(() => lateEvening)
    expect(schema.parse({ range: 'custom', from: '2026-11-04', to: '2026-11-19' })).toEqual({
      range: 'custom',
      from: '2026-11-04',
      to: '2026-11-19',
    })
    // Earlier in the evening tomorrow is still out of reach: the default applies.
    const evening = createLeveyJenningsSearchSchema(() => new Date('2026-11-19T02:00:00Z'))
    expect(evening.parse({ range: 'custom', from: '2026-11-04', to: '2026-11-19' })).toMatchObject({
      range: undefined,
    })
  })

  it("gives a lot's whole period of use, up to today and at most 366 days", () => {
    expect(
      lotPeriodSearch({ validFrom: '2026-05-23T04:00:00Z', validTo: '2026-08-20T04:00:00Z' }, NOW),
    ).toEqual({ range: 'custom', from: '2026-05-23', to: '2026-08-19' })
    expect(lotPeriodSearch({ validFrom: '2026-08-20T04:00:00Z', validTo: null }, NOW)).toEqual({
      range: 'custom',
      from: '2026-08-20',
      to: '2026-11-18',
    })
    expect(lotPeriodSearch({ validFrom: '2024-01-01T04:00:00Z', validTo: null }, NOW)).toEqual({
      range: 'custom',
      from: '2025-11-18',
      to: '2026-11-18',
    })
    expect(lotPeriodSearch({ validFrom: '2026-12-01T04:00:00Z', validTo: null }, NOW)).toBeNull()
  })
})

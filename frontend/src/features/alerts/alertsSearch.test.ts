import { describe, expect, it } from 'vitest'

import { notificationsQueryOptions } from '@/api/notifications'
import { encodeFakeCursor } from '@/test/fakeCursor'

import { alertsSearchSchema, stateOf, withPlace, withState } from './alertsSearch'

/** A cursor as the API writes it (synthetic position). */
const CURSOR = encodeFakeCursor({
  dir: 'after',
  at: '2026-11-18T14:30:00Z',
  id: '00000000-0000-7000-8000-0000000b0030',
})

/** The parsed search without keys whose value is undefined (what ends up in the URL). */
const inUrl = (search: object) =>
  Object.fromEntries(Object.entries(search).filter(([, value]) => value !== undefined))

describe('alerts URL (S3.4, M1.16)', () => {
  it('keeps the All tab, the cursor and the row, and leaves the defaults out', () => {
    expect(inUrl(alertsSearchSchema.parse({ state: 'all', cursor: CURSOR, row: '51' }))).toEqual({
      state: 'all',
      cursor: CURSOR,
      row: 51,
    })
    expect(inUrl(alertsSearchSchema.parse({}))).toEqual({})
  })

  it.each([
    ['the Open tab (no state)', { cursor: CURSOR, row: 51 }],
    ['the All tab', { state: 'all', cursor: CURSOR, row: 51 }],
  ])('%s survives a round trip beside a cursor and row (Amendment 5)', (_, raw) => {
    const parsed = alertsSearchSchema.parse(raw)
    expect(inUrl(parsed)).toEqual(raw)
    expect(inUrl(alertsSearchSchema.parse(inUrl(parsed)))).toEqual(raw)
  })

  it.each([
    [{ state: 'open' }],
    [{ state: 'closed' }],
    [{ state: ['all'] }],
    [{ cursor: 'not a cursor' }],
    [{ cursor: '' }],
    [{ cursor: 42 }],
    [{ page: '3' }],
  ])('drops an unusable value: %j', (raw) => {
    expect(inUrl(alertsSearchSchema.parse(raw))).toEqual({})
  })

  it.each([
    ['missing', {}],
    ['not a number', { row: 'two' }],
    ['zero', { row: '0' }],
    ['negative', { row: '-2' }],
    ['a fraction', { row: '1.5' }],
  ])('drops a row that is %s, keeping the cursor', (_, extra) => {
    const parsed = alertsSearchSchema.parse({ cursor: CURSOR, ...extra })
    expect(parsed.cursor).toBe(CURSOR)
    expect(parsed.row).toBeUndefined()
  })

  it('drops a row without a cursor', () => {
    expect(inUrl(alertsSearchSchema.parse({ state: 'all', row: 51 }))).toEqual({ state: 'all' })
  })

  it('reads the tab, and a new tab starts on its first page, without cursor and row', () => {
    expect(stateOf({})).toBe('open')
    expect(stateOf({ state: 'all' })).toBe('all')
    expect(inUrl(withState('all'))).toEqual({ state: 'all' })
    expect(inUrl(withState('open'))).toEqual({})
  })

  it('moves between pages of the same tab by cursor', () => {
    expect(inUrl(withPlace({ state: 'all' }, { cursor: CURSOR, row: 51 }))).toEqual({
      state: 'all',
      cursor: CURSOR,
      row: 51,
    })
    expect(inUrl(withPlace({ state: 'all', cursor: CURSOR, row: 51 }, { row: 1 }))).toEqual({
      state: 'all',
    })
  })

  it('the row cannot affect data: the same API query key for any row or none', () => {
    const keyFor = (row: unknown) => {
      const search = alertsSearchSchema.parse({ state: 'all', cursor: CURSOR, row })
      return notificationsQueryOptions(stateOf(search), search.cursor).queryKey
    }
    const without = keyFor(undefined)
    for (const row of [51, 101, 999_999, 'abc']) expect(keyFor(row)).toEqual(without)
    expect(without).toEqual(['notifications', 'list', 'all', CURSOR])
    // The first page keeps the key it had under page numbers.
    expect(notificationsQueryOptions('open', undefined).queryKey).toEqual([
      'notifications',
      'list',
      'open',
      0,
    ])
  })
})

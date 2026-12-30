import { describe, expect, it } from 'vitest'

import { resultsListQueryOptions } from '@/api/results'
import { encodeFakeCursor } from '@/test/fakeCursor'

import {
  createResultsSearchSchema,
  DEFAULT_PAGE_SIZE,
  effectiveSearch,
  timeRangeOf,
  toListQuery,
  withFilter,
  withPlace,
  type ResultsSearch,
} from './resultsSearch'

// 18 Nov 2026, 08:00 in Guyana (UTC-4).
const NOW = new Date('2026-11-18T12:00:00Z')
const schema = createResultsSearchSchema(() => NOW)
const HAEM_CHEM_TESTS = ['haemoglobin', 'wbc', 'glucose', 'creatinine']

const parse = (raw: Record<string, unknown>) => schema.parse(raw)
/** A cursor as the API writes it (synthetic position). */
const CURSOR = encodeFakeCursor({
  dir: 'after',
  at: '2026-11-17T10:00:00Z',
  id: '0193a1b2-0000-7000-8000-000000000051',
})
/** The parsed search without keys whose value is undefined (what ends up in the URL). */
const inUrl = (search: ResultsSearch) =>
  Object.fromEntries(Object.entries(search).filter(([, value]) => value !== undefined))

describe('results search params', () => {
  it('leaves every default out of the URL', () => {
    expect(inUrl(parse({}))).toEqual({})
    expect(inUrl(parse({ range: '30d', sort: 'received-desc', size: 50 }))).toEqual({})
  })

  it('fills in the defaults: last 30 days, newest first, the first page, 50 per page', () => {
    const effective = effectiveSearch(parse({}), NOW)
    expect(effective.range.key).toBe('30d')
    expect(effective.range.label).toBe('20\u00a0Oct\u00a0– 18\u00a0Nov\u00a02026')
    expect(effective).toMatchObject({
      test: undefined,
      status: undefined,
      sort: 'received-desc',
      size: DEFAULT_PAGE_SIZE,
    })
    expect(parse({}).cursor).toBeUndefined()
  })

  it('keeps valid values (URL round trip)', () => {
    const raw = {
      range: '7d',
      test: 'glucose',
      status: 'entered',
      sort: 'received-asc',
      cursor: CURSOR,
      row: 101,
      size: 25,
    }
    const parsed = parse(raw)
    expect(inUrl(parsed)).toEqual(raw)
    // Parsing what the page writes gives the same again.
    expect(inUrl(parse(inUrl(parsed)))).toEqual(raw)
  })

  it('keeps a valid custom range with its dates', () => {
    expect(inUrl(parse({ range: 'custom', from: '2026-10-01', to: '2026-10-31' }))).toEqual({
      range: 'custom',
      from: '2026-10-01',
      to: '2026-10-31',
    })
  })

  it("keeps a historical range before 2000: the metrics bounds are the dashboard's only (S2.8a review)", () => {
    expect(parse({ range: 'custom', from: '1999-01-01', to: '1999-01-31' })).toMatchObject({
      range: 'custom',
      from: '1999-01-01',
      to: '1999-01-31',
    })
  })

  it('reads numbers given as text (a hand-typed address)', () => {
    expect(inUrl(parse({ cursor: CURSOR, row: '51', size: '100' }))).toEqual({
      cursor: CURSOR,
      row: 51,
      size: 100,
    })
  })

  it('keeps a custom range beside a cursor and row: `from` and `row` are separate keys (Amendment 5)', () => {
    const raw = { range: 'custom', from: '2026-10-01', to: '2026-10-31', cursor: CURSOR, row: 51 }
    const parsed = parse(raw)
    expect(inUrl(parsed)).toEqual(raw)
    expect(inUrl(parse(inUrl(parsed)))).toEqual(raw)
    // The date stays a date, the row a number.
    expect(timeRangeOf(parsed)).toEqual({ range: 'custom', from: '2026-10-01', to: '2026-10-31' })
    expect(effectiveSearch(parsed, NOW).range.from).toBe('2026-10-01')
  })

  it.each([
    ['missing', {}],
    ['not a number', { row: 'abc' }],
    ['zero', { row: 0 }],
    ['negative', { row: -2 }],
    ['a fraction', { row: 1.5 }],
    ['a fraction as text', { row: '1.5' }],
    ['a boolean', { row: true }],
    ['beyond the safe integers', { row: 2 ** 60 }],
  ])('drops a row that is %s, keeping the cursor', (_, extra) => {
    const parsed = parse({ cursor: CURSOR, ...extra })
    expect(parsed.cursor).toBe(CURSOR)
    expect(parsed.row).toBeUndefined()
  })

  it('drops a row without a cursor: it means nothing on the first page', () => {
    expect(inUrl(parse({ row: 51 }))).toEqual({})
    expect(inUrl(parse({ row: 51, test: 'wbc' }))).toEqual({ test: 'wbc' })
  })

  it('drops the old page key, so an old address does not carry it into links', () => {
    expect(inUrl(parse({ page: 2 }))).toEqual({})
    expect(parse({ page: 2 }).page).toBeUndefined()
  })

  it.each([
    ['a cursor', { cursor: CURSOR, row: 51 }],
    ['a malformed cursor', { cursor: 'not a cursor!' }],
  ])('a row with %s: parsed without the list’s answer, so no total bounds it', (_, raw) => {
    // The parser keeps any whole row beside a well-formed cursor; the pager checks it against the answer.
    expect(parse({ ...raw, row: 999_999 }).row).toBe(raw.cursor === CURSOR ? 999_999 : undefined)
  })

  it.each([
    ['a cursor with a space', { cursor: 'abc def' }],
    ['a cursor with padding', { cursor: `${CURSOR}==` }],
    ['a cursor with a slash', { cursor: 'ab/cd' }],
    ['an empty cursor', { cursor: '' }],
    ['a cursor that is too long', { cursor: 'a'.repeat(257) }],
    ['a cursor that is not text', { cursor: 42 }],
    ['a page size that is not offered', { size: 7 }],
    ['a page size above the API limit', { size: 500 }],
    ['an unknown status', { status: 'deleted' }],
    // Not offered in the MVP (D8, S2.16): an old address falls back to all statuses.
    ['verified', { status: 'verified' }],
    ['a status in capitals', { status: 'ENTERED' }],
    ['a malformed test code', { test: 'Glucose; drop' }],
    ['a test code that is not text', { test: 42 }],
    ['an unknown sort', { sort: 'value-desc' }],
    ['an unknown range', { range: '45d' }],
    ['custom dates out of order', { range: 'custom', from: '2026-10-31', to: '2026-10-01' }],
    ['a custom end in the future', { range: 'custom', from: '2026-11-01', to: '2026-12-01' }],
    ['a custom range without dates', { range: 'custom' }],
    ['stray dates with a preset', { range: '7d', from: '2026-01-01', to: '2026-01-02' }],
  ])('falls back safely for %s', (_, raw) => {
    const parsed = parse(raw)
    // Nothing unusable survives: only valid keys, or none.
    for (const [key, value] of Object.entries(raw)) {
      if (key === 'range' && value === '7d') continue
      expect(parsed[key as keyof ResultsSearch], key).toBeUndefined()
    }
    // And the page still has a complete, valid state, on the first page.
    const effective = effectiveSearch(parsed, NOW)
    expect(parsed.cursor).toBeUndefined()
    expect([25, 50, 100, 200]).toContain(effective.size)
  })

  it('falls back field by field: a bad cursor keeps the test and range', () => {
    expect(inUrl(parse({ test: 'wbc', range: '90d', cursor: '%%', row: 51, size: 3 }))).toEqual({
      test: 'wbc',
      range: '90d',
    })
  })

  it('survives input that is not an object', () => {
    expect(inUrl(schema.parse('nonsense'))).toEqual({})
    expect(inUrl(schema.parse(null))).toEqual({})
  })
})

describe('filters to API query parameters', () => {
  it('maps the defaults: 30 Guyana days as UTC instants, the first page (no cursor, no page), size 50, newest first', () => {
    expect(toListQuery('haem-chem', parse({}), NOW, HAEM_CHEM_TESTS)).toEqual({
      department: 'haem-chem',
      // Guyana midnight is 04:00 UTC; the end is the midnight after today (exclusive).
      from: '2026-10-20T04:00:00.000Z',
      to: '2026-11-19T04:00:00.000Z',
      size: 50,
      sort: 'receivedAt,desc',
    })
  })

  it('maps test, status, sort, cursor and size; never the row', () => {
    const search = parse({
      range: '7d',
      test: 'glucose',
      status: 'entered',
      sort: 'received-asc',
      cursor: CURSOR,
      row: 101,
      size: 200,
    })
    expect(toListQuery('haem-chem', search, NOW, HAEM_CHEM_TESTS)).toEqual({
      department: 'haem-chem',
      test: 'glucose',
      status: 'ENTERED',
      from: '2026-11-12T04:00:00.000Z',
      to: '2026-11-19T04:00:00.000Z',
      cursor: CURSOR,
      size: 200,
      sort: 'receivedAt,asc',
    })
  })

  it('the row cannot affect data: identical API parameters and query keys for any row or none', () => {
    const at = (extra: Record<string, unknown>) => {
      const query = toListQuery(
        'haem-chem',
        parse({ test: 'glucose', cursor: CURSOR, ...extra }),
        NOW,
        HAEM_CHEM_TESTS,
      )
      return { query, key: resultsListQueryOptions(query).queryKey }
    }
    const without = at({})
    for (const row of [51, 101, 999_999, 'abc']) {
      expect(at({ row })).toEqual(without)
    }
    expect(without.query).toEqual(expect.objectContaining({ cursor: CURSOR }))
    expect(without.query).not.toHaveProperty('row')
    for (const part of without.key) {
      if (typeof part === 'object' && part !== null) expect(part).not.toHaveProperty('row')
    }
  })

  it.each([
    ['60d', '2026-09-20T04:00:00.000Z'],
    ['90d', '2026-08-21T04:00:00.000Z'],
  ])('maps the %s preset', (range, from) => {
    const query = toListQuery('serology', parse({ range }), NOW, [])
    expect(query.from).toBe(from)
    expect(query.to).toBe('2026-11-19T04:00:00.000Z')
  })

  it('maps a custom range to Guyana midnights, the last day included', () => {
    const query = toListQuery(
      'serology',
      parse({ range: 'custom', from: '2026-10-01', to: '2026-10-31' }),
      NOW,
      [],
    )
    expect(query.from).toBe('2026-10-01T04:00:00.000Z')
    expect(query.to).toBe('2026-11-01T04:00:00.000Z')
  })

  it('drops a test that is not one of the department’s', () => {
    const query = toListQuery('serology', parse({ test: 'glucose' }), NOW, ['dengue_ns1'])
    expect(query).not.toHaveProperty('test')
  })
})

describe('changing the view', () => {
  const current = parse({ test: 'glucose', cursor: CURSOR, row: 151, size: 25, range: '90d' })

  it('goes back to the first page (no cursor, no row) when a filter changes, keeping the rest', () => {
    expect(inUrl(withFilter(current, { status: 'entered' }))).toEqual({
      test: 'glucose',
      status: 'entered',
      size: 25,
      range: '90d',
    })
  })

  it('clears a filter', () => {
    expect(inUrl(withFilter(current, { test: undefined }))).toEqual({ size: 25, range: '90d' })
  })

  it('drops custom dates when a preset is chosen, and the default range altogether', () => {
    const custom = parse({
      range: 'custom',
      from: '2026-10-01',
      to: '2026-10-31',
      cursor: CURSOR,
      row: 51,
    })
    expect(inUrl(withFilter(custom, { range: '7d' }))).toEqual({ range: '7d' })
    expect(inUrl(withFilter(custom, { range: '30d' }))).toEqual({})
  })

  it('keeps custom dates when a custom range is applied', () => {
    expect(
      inUrl(withFilter(current, { range: 'custom', from: '2026-09-01', to: '2026-09-30' })),
    ).toEqual({ test: 'glucose', size: 25, range: 'custom', from: '2026-09-01', to: '2026-09-30' })
  })

  it.each([
    ['the sort', { sort: 'received-asc' as const }],
    ['the page size', { size: 100 as const }],
    ['the test', { test: 'wbc' }],
    ['the status', { status: 'entered' as const }],
    ['the range', { range: '7d' as const }],
  ])('drops the cursor and row when %s changes', (_, change) => {
    const next = withFilter(current, change)
    expect(next.cursor).toBeUndefined()
    expect(next.row).toBeUndefined()
  })

  it('keeps a custom range’s dates on a page change, and drops cursor and row when they change', () => {
    const custom = parse({ range: 'custom', from: '2026-10-01', to: '2026-10-31' })
    const paged = withPlace(custom, { cursor: CURSOR, row: 51 })
    expect(inUrl(paged)).toEqual({
      range: 'custom',
      from: '2026-10-01',
      to: '2026-10-31',
      cursor: CURSOR,
      row: 51,
    })
    expect(
      inUrl(withFilter(paged, { range: 'custom', from: '2026-09-01', to: '2026-09-30' })),
    ).toEqual({ range: 'custom', from: '2026-09-01', to: '2026-09-30' })
  })

  it('leaves default sort and size out of the URL', () => {
    expect(inUrl(withFilter(current, { sort: 'received-desc', size: 50 }))).toEqual({
      test: 'glucose',
      range: '90d',
    })
  })

  it('moves between pages by cursor; the first page has neither cursor nor row', () => {
    expect(withPlace(current, { cursor: CURSOR, row: 51 })).toMatchObject({
      cursor: CURSOR,
      row: 51,
      test: 'glucose',
    })
    expect(withPlace(current, { cursor: CURSOR })).toMatchObject({ cursor: CURSOR, row: undefined })
    const first = withPlace(current, { row: 51 })
    expect(first.cursor).toBeUndefined()
    expect(first.row).toBeUndefined()
    expect(inUrl(first)).toEqual({ test: 'glucose', size: 25, range: '90d' })
  })

  it('gives the picker a complete range', () => {
    expect(timeRangeOf(parse({}))).toEqual({ range: '30d', from: undefined, to: undefined })
  })
})

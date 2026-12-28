import { describe, expect, it } from 'vitest'

import {
  addCalendarDays,
  createTimeRangeSearchSchema,
  METRICS_DATE_BOUNDS,
  guyanaToday,
  inclusiveDays,
  presetFiguresText,
  presetFirstDay,
  RANGE_LABELS,
  RANGE_PRESETS,
  resolveTimeRange,
  validateCustomRange,
} from './timeRange'

/** The two instants either side of Guyana midnight (UTC-4) between 16 and 17 Nov 2026. */
const BEFORE_MIDNIGHT = new Date('2026-11-17T03:59:00Z')
const AT_MIDNIGHT = new Date('2026-11-17T04:00:00Z')

describe('Guyana calendar days', () => {
  it('puts 03:59Z on 16\u00a0Nov and 04:00Z on 17\u00a0Nov', () => {
    expect(guyanaToday(BEFORE_MIDNIGHT)).toBe('2026-11-16')
    expect(guyanaToday(AT_MIDNIGHT)).toBe('2026-11-17')
  })

  it('adds and counts calendar days across month and year ends', () => {
    expect(addCalendarDays('2026-11-16', -29)).toBe('2026-10-18')
    expect(addCalendarDays('2026-12-31', 1)).toBe('2027-01-01')
    expect(addCalendarDays('2028-02-28', 1)).toBe('2028-02-29')
    expect(inclusiveDays('2026-10-18', '2026-11-16')).toBe(30)
    expect(inclusiveDays('2026-11-16', '2026-11-16')).toBe(1)
  })
})

describe('resolveTimeRange presets', () => {
  it('ends the last 30 days on the Guyana day just before midnight', () => {
    const range = resolveTimeRange({ range: '30d' }, BEFORE_MIDNIGHT)
    expect(range).toMatchObject({
      key: '30d',
      days: 30,
      from: '2026-10-18',
      to: '2026-11-16',
      label: '18\u00a0Oct\u00a0– 16\u00a0Nov\u00a02026',
      shortLabel: '18\u00a0Oct\u00a0– 16\u00a0Nov',
    })
    // [start, end) in UTC: Guyana midnight is 04:00Z.
    expect(range.start).toBe('2026-10-18T04:00:00.000Z')
    expect(range.end).toBe('2026-11-17T04:00:00.000Z')
  })

  it('moves to the next day exactly at Guyana midnight', () => {
    const range = resolveTimeRange({ range: '30d' }, AT_MIDNIGHT)
    expect(range.from).toBe('2026-10-19')
    expect(range.to).toBe('2026-11-17')
    expect(range.label).toBe('19\u00a0Oct\u00a0– 17\u00a0Nov\u00a02026')
    expect(range.end).toBe('2026-11-18T04:00:00.000Z')
  })

  it.each([
    ['7d', 7, '2026-11-10'],
    ['30d', 30, '2026-10-18'],
    ['60d', 60, '2026-09-18'],
    ['90d', 90, '2026-08-19'],
  ] as const)('%s covers %d days from %s', (key, days, from) => {
    const range = resolveTimeRange({ range: key }, BEFORE_MIDNIGHT)
    expect(range.days).toBe(days)
    expect(range.from).toBe(from)
    expect(range.to).toBe('2026-11-16')
    expect(inclusiveDays(range.from, range.to)).toBe(days)
  })

  it('compares with the window of the same length immediately before', () => {
    const range = resolveTimeRange({ range: '30d' }, BEFORE_MIDNIGHT)
    expect(range.previous).toMatchObject({
      from: '2026-09-18',
      to: '2026-10-17',
      shortLabel: '18\u00a0Sep\u00a0– 17\u00a0Oct',
      end: range.start,
    })
    expect(inclusiveDays(range.previous.from, range.previous.to)).toBe(30)
  })

  it('uses the dates of a custom range as given', () => {
    const range = resolveTimeRange(
      { range: 'custom', from: '2026-10-01', to: '2026-10-31' },
      BEFORE_MIDNIGHT,
    )
    expect(range).toMatchObject({
      key: 'custom',
      days: 31,
      label: '1\u00a0Oct\u00a0– 31\u00a0Oct\u00a02026',
    })
    expect(range.previous).toMatchObject({ from: '2026-08-31', to: '2026-09-30' })
  })
})

describe('this quarter and this year (S2.15, D61)', () => {
  it('lists them after the day presets, with sentence-case labels', () => {
    expect(RANGE_PRESETS).toEqual(['7d', '30d', '60d', '90d', 'quarter', 'year'])
    expect(RANGE_LABELS.quarter).toBe('This quarter')
    expect(RANGE_LABELS.year).toBe('This year')
  })

  it.each([
    ['2026-01-01', '2026-01-01', '2026-01-01'],
    ['2026-03-31', '2026-01-01', '2026-01-01'],
    ['2026-04-01', '2026-04-01', '2026-01-01'],
    ['2026-06-30', '2026-04-01', '2026-01-01'],
    ['2026-07-01', '2026-07-01', '2026-01-01'],
    ['2026-09-30', '2026-07-01', '2026-01-01'],
    ['2026-10-01', '2026-10-01', '2026-01-01'],
    ['2026-11-16', '2026-10-01', '2026-01-01'],
    ['2026-12-31', '2026-10-01', '2026-01-01'],
  ] as const)('on %s the quarter starts %s and the year %s', (today, quarter, year) => {
    expect(presetFirstDay('quarter', today)).toBe(quarter)
    expect(presetFirstDay('year', today)).toBe(year)
  })

  it('this quarter runs from 1 Oct to today, and compares with as many days just before', () => {
    const range = resolveTimeRange({ range: 'quarter' }, BEFORE_MIDNIGHT)
    expect(range).toMatchObject({
      key: 'quarter',
      days: 47,
      from: '2026-10-01',
      to: '2026-11-16',
      label: '1\u00a0Oct\u00a0– 16\u00a0Nov\u00a02026',
      start: '2026-10-01T04:00:00.000Z',
      end: '2026-11-17T04:00:00.000Z',
    })
    expect(range.previous).toMatchObject({ from: '2026-08-15', to: '2026-09-30', end: range.start })
    expect(inclusiveDays(range.previous.from, range.previous.to)).toBe(47)
  })

  it('this year runs from 1 Jan to today, and compares with as many days just before', () => {
    const range = resolveTimeRange({ range: 'year' }, BEFORE_MIDNIGHT)
    expect(range).toMatchObject({ key: 'year', days: 320, from: '2026-01-01', to: '2026-11-16' })
    expect(range.previous).toMatchObject({ from: '2025-02-15', to: '2025-12-31' })
    expect(inclusiveDays(range.previous.from, range.previous.to)).toBe(320)
  })

  it('a new quarter and a new year start at Guyana midnight, not UTC midnight', () => {
    // 1 Jan 2027, 03:59Z is still 31 Dec 2026 in Guyana.
    const lastEvening = new Date('2027-01-01T03:59:00Z')
    expect(resolveTimeRange({ range: 'quarter' }, lastEvening)).toMatchObject({
      from: '2026-10-01',
      to: '2026-12-31',
      days: 92,
    })
    expect(resolveTimeRange({ range: 'year' }, lastEvening)).toMatchObject({
      from: '2026-01-01',
      to: '2026-12-31',
      days: 365,
    })
    const newYear = new Date('2027-01-01T04:00:00Z')
    for (const key of ['quarter', 'year'] as const) {
      const range = resolveTimeRange({ range: key }, newYear)
      expect(range).toMatchObject({ from: '2027-01-01', to: '2027-01-01', days: 1 })
      expect(range.previous).toMatchObject({ from: '2026-12-31', to: '2026-12-31' })
    }
  })

  it('says which figures are coming in mid-sentence', () => {
    expect(presetFiguresText('90d')).toBe('the 90-day figures')
    expect(presetFiguresText('quarter')).toBe('this quarter’s figures')
    expect(presetFiguresText('year')).toBe('this year’s figures')
  })
})

describe('validateCustomRange', () => {
  it('accepts a range ending today in Guyana', () => {
    expect(validateCustomRange('2026-10-01', '2026-11-16', BEFORE_MIDNIGHT)).toEqual({})
  })

  it('rejects an end date after today, judged in Guyana time', () => {
    expect(validateCustomRange('2026-10-01', '2026-11-17', BEFORE_MIDNIGHT).to).toBe(
      'Enter an end date on or before today, 16\u00a0Nov\u00a02026.',
    )
    expect(validateCustomRange('2026-10-01', '2026-11-17', AT_MIDNIGHT)).toEqual({})
  })

  it('asks for missing and real dates', () => {
    expect(validateCustomRange(undefined, '', BEFORE_MIDNIGHT)).toEqual({
      from: 'Enter a start date.',
      to: 'Enter an end date.',
    })
    expect(validateCustomRange('2026-02-30', '2026-03-01', BEFORE_MIDNIGHT).from).toMatch(
      /^Enter a real start date/,
    )
  })

  it('rejects a start after the end and a range over 366 days', () => {
    expect(validateCustomRange('2026-11-10', '2026-11-01', BEFORE_MIDNIGHT).from).toBe(
      'Enter a start date on or before the end date.',
    )
    expect(validateCustomRange('2025-11-15', '2026-11-16', BEFORE_MIDNIGHT).from).toBe(
      'Choose a range of 366 days or fewer.',
    )
    expect(validateCustomRange('2025-11-16', '2026-11-16', BEFORE_MIDNIGHT)).toEqual({})
  })
})

describe('validateCustomRange: the metrics API bounds (2000-01-01 to 2099-12-31, S2.8a review)', () => {
  it('has no bounds of its own: the results page keeps historical ranges', () => {
    expect(validateCustomRange('1999-01-01', '1999-01-31', BEFORE_MIDNIGHT)).toEqual({})
    expect(
      createTimeRangeSearchSchema(() => BEFORE_MIDNIGHT).parse({
        range: 'custom',
        from: '1999-01-01',
        to: '1999-01-31',
      }),
    ).toEqual({ range: 'custom', from: '1999-01-01', to: '1999-01-31' })
  })

  it('refuses a start or an end in 1999, with a message for that field', () => {
    expect(
      validateCustomRange('1999-01-01', '1999-01-31', BEFORE_MIDNIGHT, METRICS_DATE_BOUNDS),
    ).toEqual({
      from: 'Enter a start date on or after 1\u00a0Jan\u00a02000.',
      to: 'Enter an end date on or after 1\u00a0Jan\u00a02000.',
    })
    expect(
      validateCustomRange('1999-12-31', '2000-01-31', BEFORE_MIDNIGHT, METRICS_DATE_BOUNDS),
    ).toEqual({
      from: 'Enter a start date on or after 1\u00a0Jan\u00a02000.',
    })
  })

  it('accepts 1\u00a0Jan\u00a02000 as the first day', () => {
    expect(
      validateCustomRange('2000-01-01', '2000-01-31', BEFORE_MIDNIGHT, METRICS_DATE_BOUNDS),
    ).toEqual({})
    expect(
      validateCustomRange('2000-01-01', '2000-12-31', BEFORE_MIDNIGHT, METRICS_DATE_BOUNDS),
    ).toEqual({})
  })

  it('keeps the 366-day limit at the lower bound', () => {
    // 2000 is a leap year: 1 Jan – 31 Dec 2000 is 366 days, one more is 367.
    expect(
      validateCustomRange('2000-01-01', '2001-01-01', BEFORE_MIDNIGHT, METRICS_DATE_BOUNDS).from,
    ).toBe('Choose a range of 366 days or fewer.')
  })

  it('falls back to 30 days for a URL range in 1999 and keeps one starting in 2000', () => {
    const schema = createTimeRangeSearchSchema(() => BEFORE_MIDNIGHT, METRICS_DATE_BOUNDS)
    expect(schema.parse({ range: 'custom', from: '1999-01-01', to: '1999-01-31' })).toEqual({
      range: '30d',
      from: undefined,
      to: undefined,
    })
    expect(schema.parse({ range: 'custom', from: '2000-01-01', to: '2000-01-31' })).toEqual({
      range: 'custom',
      from: '2000-01-01',
      to: '2000-01-31',
    })
  })
})

describe('timeRangeSearchSchema (validateSearch)', () => {
  const schema = createTimeRangeSearchSchema(() => BEFORE_MIDNIGHT)

  it('defaults to 30 days', () => {
    expect(schema.parse({})).toEqual({ range: '30d' })
  })

  it('keeps a preset and drops stray dates', () => {
    expect(schema.parse({ range: '90d', from: '2026-01-01' })).toEqual({ range: '90d' })
  })

  it.each(['quarter', 'year'] as const)('keeps %s by its name (S2.15)', (range) => {
    expect(schema.parse({ range, to: '2026-11-01' })).toEqual({ range })
  })

  it('keeps a valid custom range', () => {
    expect(schema.parse({ range: 'custom', from: '2026-10-01', to: '2026-10-31' })).toEqual({
      range: 'custom',
      from: '2026-10-01',
      to: '2026-10-31',
    })
  })

  it.each([
    [{ range: '45d' }],
    [{ range: 'custom' }],
    [{ range: 'custom', from: '2026-11-10', to: '2026-11-01' }],
    [{ range: 'custom', from: '2026-10-01', to: '2026-11-17' }],
    [{ range: 'custom', from: 'yesterday', to: '2026-11-01' }],
    [{ range: 7 }],
  ])('falls back to 30 days for %j', (input) => {
    expect(schema.parse(input)).toEqual({ range: '30d' })
  })
})

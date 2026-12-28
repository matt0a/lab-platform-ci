import { describe, expect, it } from 'vitest'

import {
  formatDate,
  formatDateRange,
  formatDayMonth,
  formatDateTime,
  formatNumber,
  formatPercent,
  formatTime,
  GUYANA_TIME_ZONE,
  inPeriod,
  isCalendarDate,
  periodPreposition,
} from './format'

describe('a period in mid-sentence (S2.16 browser review)', () => {
  const read = (text: string) => text.replace(/\s/g, ' ')

  it('says "on" a single day and "in" a longer period', () => {
    expect(read(inPeriod(formatDateRange('2026-11-21', '2026-11-21')))).toBe('on 21 Nov 2026')
    expect(read(inPeriod(formatDateRange('2026-11-21', '2026-11-21', { withYear: false })))).toBe(
      'on 21 Nov',
    )
    expect(read(inPeriod(formatDateRange('2026-10-21', '2026-11-19')))).toBe(
      'in 21 Oct – 19 Nov 2026',
    )
    expect(periodPreposition(formatDateRange('2025-12-31', '2026-01-01'))).toBe('in')
    expect(periodPreposition(formatDateRange('2026-11-21', '2026-11-21'))).toBe('on')
  })
})

describe('dates and times in Guyana time (UTC-4)', () => {
  it('uses America/Guyana', () => {
    expect(GUYANA_TIME_ZONE).toBe('America/Guyana')
  })

  it('puts 03:59Z on the previous Guyana day and 04:00Z on the next', () => {
    expect(formatDate('2026-11-17T03:59:00Z')).toBe('16\u00a0Nov\u00a02026')
    expect(formatDate('2026-11-17T04:00:00Z')).toBe('17\u00a0Nov\u00a02026')
    expect(formatDateTime('2026-11-17T03:59:00Z')).toBe('16\u00a0Nov\u00a02026, 23:59')
    expect(formatDateTime('2026-11-17T04:00:00Z')).toBe('17\u00a0Nov\u00a02026, 00:00')
    expect(formatTime('2026-11-17T03:59:00Z')).toBe('23:59')
    expect(formatTime('2026-11-17T04:00:00Z')).toBe('00:00')
  })

  it('crosses a month and year boundary at Guyana midnight', () => {
    expect(formatDateTime('2027-01-01T03:59:59Z')).toBe('31\u00a0Dec\u00a02026, 23:59')
    expect(formatDateTime('2027-01-01T04:00:00Z')).toBe('1\u00a0Jan\u00a02027, 00:00')
  })

  it('uses the 24-hour clock', () => {
    expect(formatDateTime('2026-11-16T18:32:00Z')).toBe('16\u00a0Nov\u00a02026, 14:32')
    expect(formatTime('2026-11-16T22:05:00Z')).toBe('18:05')
  })

  it('accepts Date objects, epoch milliseconds and offset strings', () => {
    const instant = Date.UTC(2026, 10, 16, 18, 32)
    expect(formatDateTime(new Date(instant))).toBe('16\u00a0Nov\u00a02026, 14:32')
    expect(formatDateTime(instant)).toBe('16\u00a0Nov\u00a02026, 14:32')
    expect(formatDateTime('2026-11-16T14:32:00-04:00')).toBe('16\u00a0Nov\u00a02026, 14:32')
  })

  it('appends GYT only when asked', () => {
    expect(formatDateTime('2026-11-16T18:32:00Z', { withZone: true })).toBe(
      '16\u00a0Nov\u00a02026, 14:32 GYT',
    )
  })

  it('shows a date-only value as the calendar date, without shifting it', () => {
    // new Date('2026-11-16') is UTC midnight, 15 Nov in Guyana; a LocalDate must not move.
    expect(formatDate('2026-11-16')).toBe('16\u00a0Nov\u00a02026')
    expect(formatDate('2026-01-01')).toBe('1\u00a0Jan\u00a02026')
  })

  it.each(['not a date', '2026-02-30', ''])('rejects %j', (value) => {
    expect(() => formatDate(value)).toThrow(RangeError)
  })

  it('rejects an invalid instant for date-times', () => {
    expect(() => formatDate(Number.NaN)).toThrow(RangeError)
    expect(() => formatDateTime('nonsense')).toThrow(RangeError)
    expect(() => formatTime(Number.NaN)).toThrow(RangeError)
  })
})

describe('formatNumber', () => {
  it.each([
    [5.4, 1, '5.4'],
    [5.4, 2, '5.40'],
    [1284, 0, '1,284'],
    [1284.5, 2, '1,284.50'],
    [0.125, 2, '0.13'],
    [1.005, 2, '1.01'],
    [2.675, 2, '2.68'],
    [-0.125, 2, '-0.13'],
    [88.5, 0, '89'],
    [-0.001, 2, '0.00'],
    [-0, 1, '0.0'],
    [12.06, 1, '12.1'],
    [1234567.891, 1, '1,234,567.9'],
  ])('formats %d with %d decimals as %s', (value, decimals, expected) => {
    expect(formatNumber(value, decimals)).toBe(expected)
  })

  it('defaults to 0 decimals', () => {
    expect(formatNumber(143.4)).toBe('143')
  })

  it.each([Number.NaN, Number.POSITIVE_INFINITY])('rejects %d', (value) => {
    expect(() => formatNumber(value, 1)).toThrow(RangeError)
  })

  it.each([-1, 1.5, 7])('rejects %d decimals', (decimals) => {
    expect(() => formatNumber(1, decimals)).toThrow(RangeError)
  })
})

describe('formatPercent', () => {
  it.each([
    [0.314, '31.4%'],
    [0.3145, '31.5%'],
    [0.31449, '31.4%'],
    [0, '0.0%'],
    [1, '100.0%'],
    [0.0005, '0.1%'],
    [0.00049, '0.0%'],
    [0.07, '7.0%'],
  ])('formats %d as %s', (value, expected) => {
    expect(formatPercent(value)).toBe(expected)
  })

  it('rejects NaN', () => {
    expect(() => formatPercent(Number.NaN)).toThrow(RangeError)
  })
})

describe('strict calendar validation (no silent rollover)', () => {
  it.each([
    ['2026-00-01', 'month 00'],
    ['2026-13-01', 'month 13'],
    ['2026-11-00', 'day 00'],
    ['2026-01-32', 'day 32'],
    ['2026-04-31', '31\u00a0Apr'],
    ['2026-06-31', '31\u00a0Jun'],
    ['2026-02-29', '29\u00a0Feb in a non-leap year'],
    ['2100-02-29', '29\u00a0Feb in 2100 (not a leap year)'],
    ['0099-01-01', 'year 0099'],
    ['1899-12-31', 'before 1900'],
    ['2101-01-01', 'after 2100'],
    ['2026-1-01', 'one-digit month'],
    ['2026-11-16 ', 'trailing space'],
  ])('rejects the date %s (%s)', (value) => {
    expect(() => formatDate(value)).toThrow(RangeError)
  })

  it.each([
    ['2028-02-29', '29\u00a0Feb\u00a02028'],
    ['2000-02-29', '29\u00a0Feb\u00a02000'],
    ['2026-04-30', '30\u00a0Apr\u00a02026'],
    ['2026-12-31', '31\u00a0Dec\u00a02026'],
    ['2027-01-01', '1\u00a0Jan\u00a02027'],
    ['1900-01-01', '1\u00a0Jan\u00a01900'],
    ['2100-12-31', '31\u00a0Dec\u00a02100'],
  ])('accepts the date %s as %s', (value, expected) => {
    expect(formatDate(value)).toBe(expected)
  })

  it.each([
    ['2026-00-01T10:00:00Z', 'month 00'],
    ['2026-13-01T10:00:00Z', 'month 13'],
    ['2026-11-00T10:00:00Z', 'day 00'],
    ['2026-01-32T10:00:00Z', 'day 32'],
    ['2026-04-31T10:00:00Z', '31\u00a0Apr'],
    ['2026-02-29T10:00:00Z', '29\u00a0Feb in a non-leap year'],
    ['2026-02-30T10:00:00Z', '30\u00a0Feb'],
    ['0099-01-01T12:00:00Z', 'year 0099'],
    ['2101-01-01T12:00:00Z', 'after 2100'],
    ['2026-11-16T24:00:00Z', 'hour 24'],
    ['2026-11-16T10:60:00Z', 'minute 60'],
    ['2026-11-16T10:00:60Z', 'second 60'],
    ['2026-11-16T10:00:00+15:00', 'offset beyond 14 hours'],
    ['2026-11-16T10:00:00', 'no offset (would be read in browser time)'],
    ['2026-11-16 10:00:00Z', 'space instead of T'],
    ['Nov 16 2026', 'not ISO-8601'],
  ])('rejects the date-time %s (%s)', (value) => {
    expect(() => formatDateTime(value)).toThrow(RangeError)
    expect(() => formatTime(value)).toThrow(RangeError)
    expect(() => formatDate(value)).toThrow(RangeError)
  })

  it.each([
    ['2028-02-29T03:59:00Z', '28\u00a0Feb\u00a02028, 23:59'],
    ['2028-02-29T04:00:00Z', '29\u00a0Feb\u00a02028, 00:00'],
    ['2028-03-01T03:59:00Z', '29\u00a0Feb\u00a02028, 23:59'],
    ['2026-11-16T18:32:00.123456Z', '16\u00a0Nov\u00a02026, 14:32'],
    ['2026-11-16T18:32Z', '16\u00a0Nov\u00a02026, 14:32'],
    ['2026-11-16T18:32:00+00:00', '16\u00a0Nov\u00a02026, 14:32'],
    ['2026-11-16T14:32:00-0400', '16\u00a0Nov\u00a02026, 14:32'],
    ['2026-11-17T00:02:00+05:30', '16\u00a0Nov\u00a02026, 14:32'],
    ['2100-12-31T12:00:00Z', '31\u00a0Dec\u00a02100, 08:00'],
  ])('accepts the date-time %s as %s', (value, expected) => {
    expect(formatDateTime(value)).toBe(expected)
  })

  it('rejects Date objects and epoch values outside 1900 to 2100', () => {
    expect(() => formatDateTime(new Date(Date.UTC(2101, 0, 1)))).toThrow(RangeError)
    expect(() => formatDateTime(Date.UTC(1899, 11, 31))).toThrow(RangeError)
    expect(() => formatDate(new Date(Number.NaN))).toThrow(RangeError)
  })
})

describe('calendar dates and ranges', () => {
  it('recognises real yyyy-MM-dd dates only', () => {
    expect(isCalendarDate('2026-11-16')).toBe(true)
    expect(isCalendarDate('2028-02-29')).toBe(true)
    expect(isCalendarDate('2026-02-29')).toBe(false)
    expect(isCalendarDate('2026-11-16T00:00:00Z')).toBe(false)
    expect(isCalendarDate('')).toBe(false)
  })

  it('formats day and month for axis labels, in Guyana time for instants', () => {
    expect(formatDayMonth('2026-11-16')).toBe('16\u00a0Nov')
    expect(formatDayMonth('2026-11-17T03:59:00Z')).toBe('16\u00a0Nov')
    expect(formatDayMonth('2026-11-17T04:00:00Z')).toBe('17\u00a0Nov')
  })

  it('formats an inclusive range with the year once, or twice across a year end', () => {
    expect(formatDateRange('2026-10-18', '2026-11-16')).toBe(
      '18\u00a0Oct\u00a0– 16\u00a0Nov\u00a02026',
    )
    expect(formatDateRange('2026-09-18', '2026-10-17', { withYear: false })).toBe(
      '18\u00a0Sep\u00a0– 17\u00a0Oct',
    )
    expect(formatDateRange('2026-12-18', '2027-01-16')).toBe(
      '18\u00a0Dec\u00a02026\u00a0– 16\u00a0Jan\u00a02027',
    )
    expect(formatDateRange('2026-12-18', '2027-01-16', { withYear: false })).toBe(
      '18\u00a0Dec\u00a02026\u00a0– 16\u00a0Jan\u00a02027',
    )
    expect(formatDateRange('2026-11-16', '2026-11-16')).toBe('16\u00a0Nov\u00a02026')
  })

  it('rejects a range that ends before it starts, or an invalid date', () => {
    expect(() => formatDateRange('2026-11-17', '2026-11-16')).toThrow(RangeError)
    expect(() => formatDateRange('2026-02-30', '2026-03-01')).toThrow(RangeError)
  })
})

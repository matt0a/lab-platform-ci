import { describe, expect, it } from 'vitest'

import type { DashboardChart } from '@/api/dashboard'
import {
  countValue,
  daySeries,
  FIXTURE_DATA_FROM,
  metricResult,
  periods,
} from '@/test/dashboardBackend'
import { asRead } from '@/test/text'

import { volumeComparisonWindow, volumeSpec, volumeTitle } from './volumeSpec'

const NOW = new Date('2026-11-18T16:00:00Z')
const TODAY = '2026-11-18'

const chart = (overrides: Partial<DashboardChart> = {}): DashboardChart => ({
  type: 'line',
  metric: 'results.volume',
  title: 'Tests completed per day',
  test: null,
  groupBy: 'day',
  ci: false,
  qc: null,
  result: null,
  ...overrides,
})

function dayResult(range: '7d' | '30d' | '90d') {
  const { range: window } = periods({ range }, NOW)
  return metricResult('results.volume', 'haem-chem', window, countValue(window.days * 10), {
    groupBy: 'day',
    series: daySeries(window, () => 10),
    // Stored results long before any range, as on a database with data.
    dataFrom: FIXTURE_DATA_FROM,
  })
}

const week = (key: string, firstDay: string, lastDay: string, count: number) => ({
  key,
  label: null,
  firstDay,
  lastDay,
  value: countValue(count),
})

describe('volume chart of the dashboard', () => {
  it('compares a day series with the same weekdays whole weeks earlier', () => {
    expect(volumeComparisonWindow(dayResult('30d'))).toMatchObject({
      bucket: 'day',
      from: '2026-09-15',
      to: '2026-10-14',
      shiftDays: 35,
    })
    expect(volumeComparisonWindow(dayResult('7d'))).toMatchObject({
      from: '2026-11-05',
      to: '2026-11-11',
    })
  })

  it('states the comparison window once, in one note, and keeps the legend short (S2.8a UI review)', () => {
    const spec = volumeSpec({
      chart: chart(),
      result: dayResult('30d'),
      seriesName: 'Tests completed',
      withComparison: true,
      comparison: dayResult('30d'),
      today: TODAY,
    })
    expect(asRead(spec.notes.at(-1)!)).toBe(
      'Dashed line: 5 weeks earlier (15 Sep – 14 Oct), shifted by whole weeks so weekdays line up.',
    )
    expect(spec.notes.filter((note) => note.includes('weekdays'))).toHaveLength(1)
    const legend = (spec.option.legend as { data: { name: string }[] }).data
    expect(legend.map((item) => item.name)).toEqual(['Tests completed', '5 weeks earlier'])
  })

  /** The comparison window's daily counts, all `count`. */
  function comparisonOf(result: ReturnType<typeof dayResult>, count: number) {
    const window = volumeComparisonWindow(result, TODAY)
    const { range: comparisonRange } = periods({ from: window.from, to: window.to }, NOW)
    return metricResult('results.volume', 'haem-chem', comparisonRange, countValue(0), {
      groupBy: 'day',
      series: daySeries(comparisonRange, () => count),
    })
  }

  it('says there is no data to compare when the comparison window lies before the data: no dashed line, no "Dashed line" note (S2.15b UI review, S2.16)', () => {
    // The data starts on 15 Oct, after the comparison window (15 Sep – 14 Oct) ends.
    const result = { ...dayResult('30d'), dataFrom: '2026-10-15' }
    const spec = volumeSpec({
      chart: chart(),
      result,
      seriesName: 'Tests completed',
      withComparison: true,
      comparison: comparisonOf(result, 0),
      today: TODAY,
    })
    expect(spec.notes.map(asRead)).toContain('No data for 15 Sep – 14 Oct to compare.')
    expect(spec.notes.join(' ')).not.toMatch(/Dashed line|Data starts/)
    const series = spec.option.series as { name: string }[]
    expect(series.map((entry) => entry.name)).toEqual(['Tests completed'])
  })

  it('decides from the API’s dataFrom, never from the comparison’s own counts (S2.16)', () => {
    // A comparison window inside the data with no test at all: genuine zeros, drawn and compared.
    const result = { ...dayResult('30d'), dataFrom: '2026-01-05' }
    const spec = volumeSpec({
      chart: chart(),
      result,
      seriesName: 'Tests completed',
      withComparison: true,
      comparison: comparisonOf(result, 0),
      today: TODAY,
    })
    const series = spec.option.series as { name: string; data: unknown[] }[]
    expect(series.map((entry) => entry.name)).toEqual(['Tests completed', '5 weeks earlier'])
    expect(
      series[1]!.data.map((point) =>
        point != null && typeof point === 'object' ? (point as { value: number }).value : point,
      ),
    ).toEqual(Array(30).fill(0))
    expect(spec.notes.map(asRead).join(' ')).toMatch(/^.*Dashed line: 5 weeks earlier/)
    expect(spec.notes.join(' ')).not.toMatch(/No data for|Data starts/)
  })

  it('ends a weekly chart’s comparison note with why its dates differ from the tiles (S2.16)', () => {
    const ninety = dayResult('90d')
    const weekly = volumeSpec({
      chart: chart(),
      result: ninety,
      seriesName: 'Tests completed',
      withComparison: true,
      today: TODAY,
    })
    // 90 days against 13 whole weeks (91 days) earlier: other dates than the tiles' 90 days before.
    expect(asRead(weekly.notes.at(-1)!)).toBe(
      // One line at 1366 px: the whole-weeks sentence replaces "shifted by whole weeks ...".
      'Dashed line: 13 weeks earlier (22 May – 19 Aug). ' +
        'The chart compares whole weeks, so its dates differ from the figures above.',
    )
    // Daily charts are left as they are.
    const daily = volumeSpec({
      chart: chart(),
      result: dayResult('30d'),
      seriesName: 'Tests completed',
      withComparison: true,
      today: TODAY,
    })
    expect(daily.notes.join(' ')).not.toMatch(/compares whole weeks/)
    // 35 days are 5 whole weeks: the chart and the tiles name the same dates.
    const { range: fiveWeeks } = periods({ from: '2026-10-08', to: '2026-11-11' }, NOW)
    const same = volumeSpec({
      chart: chart(),
      result: metricResult('results.volume', 'haem-chem', fiveWeeks, countValue(350), {
        groupBy: 'day',
        series: daySeries(fiveWeeks, () => 10),
        dataFrom: FIXTURE_DATA_FROM,
      }),
      seriesName: 'Tests completed',
      withComparison: true,
      today: TODAY,
    })
    expect(fiveWeeks.days).toBe(35)
    expect(
      volumeComparisonWindow(metricResult('results.volume', 'haem-chem', fiveWeeks, countValue(0)))
        .bucket,
    ).toBe('week')
    expect(same.notes.map(asRead).join(' ')).toMatch(
      /Dashed line: 5 weeks earlier \(.+\), shifted by whole weeks so weekdays line up\./,
    )
    expect(same.notes.join(' ')).not.toMatch(/compares whole weeks/)
  })

  it('dataFrom null (no stored result): no dashed line and no "Dashed line" note, daily or weekly (S2.16)', () => {
    for (const range of ['30d', '90d'] as const) {
      const result = { ...dayResult(range), dataFrom: null }
      const window = volumeComparisonWindow(result, TODAY)
      const spec = volumeSpec({
        chart: chart(),
        result,
        seriesName: 'Tests completed',
        withComparison: true,
        comparison: comparisonOf(result, 0),
        today: TODAY,
      })
      expect((spec.option.series as { name: string }[]).map((entry) => entry.name)).toEqual([
        'Tests completed',
      ])
      expect(spec.notes.map(asRead)).toContain(
        `No data for ${asRead(window.windowLabel)} to compare.`,
      )
      expect(spec.notes.join(' ')).not.toMatch(/Dashed line/)
    }
  })

  it('says "no data to compare" before the comparison arrives (S2.16)', () => {
    const result = { ...dayResult('30d'), dataFrom: '2026-10-15' }
    // withComparison true but nothing loaded yet: the note is already there, the dashed line never.
    const spec = volumeSpec({
      chart: chart(),
      result,
      seriesName: 'Tests completed',
      withComparison: true,
      today: TODAY,
    })
    expect(spec.notes.map(asRead)).toContain('No data for 15 Sep – 14 Oct to compare.')
    expect(spec.notes.join(' ')).not.toMatch(/Dashed line/)
  })

  it('keeps room for three note lines on weekly ranges only (S2.16)', () => {
    const spec = (range: '30d' | '90d') =>
      volumeSpec({
        chart: chart(),
        result: dayResult(range),
        seriesName: 'Tests completed',
        today: TODAY,
      })
    expect(spec('90d').reservedNoteLines).toBe(3)
    expect(spec('30d').reservedNoteLines).toBeUndefined()
  })

  it('counts whole tests on its value axis (S2.8a UI review)', () => {
    for (const groupBy of ['day', 'week', 'region']) {
      const spec = volumeSpec({
        chart: chart({ groupBy }),
        result: dayResult('7d'),
        seriesName: 'Tests completed',
        today: TODAY,
      })
      expect(spec.option.yAxis).toMatchObject({ minInterval: 1 })
    }
  })

  it('titles a range over 31 days per week', () => {
    expect(volumeTitle(chart(), dayResult('30d'))).toBe('Tests completed per day')
    expect(volumeTitle(chart(), dayResult('90d'))).toBe('Tests completed per week')
    const byRegion = chart({ groupBy: 'region', title: 'Tests by region' })
    expect(volumeTitle(byRegion, dayResult('90d'))).toBe('Tests by region')
  })

  it('marks today as so far and lists every day in the table', () => {
    const spec = volumeSpec({
      chart: chart(),
      result: dayResult('7d'),
      seriesName: 'Tests completed',
      today: TODAY,
    })
    expect(spec.table.rows).toHaveLength(7)
    expect(spec.notes.join(' ')).toContain('18\u00a0Nov is today, so its count is not final')
  })

  it('draws region counts as bars with the region names', () => {
    const { range } = periods({ range: '30d' }, NOW)
    const result = metricResult('results.volume', 'serology', range, countValue(30), {
      groupBy: 'region',
      series: [1, 2, 3].map((region) => ({
        key: String(region),
        label: `Region ${region}`,
        firstDay: null,
        lastDay: null,
        value: countValue(region * 5),
      })),
    })
    const spec = volumeSpec({
      chart: chart({ type: 'bar', groupBy: 'region', title: 'Tests by region' }),
      result,
      seriesName: 'Dengue NS1 antigen tests',
      today: TODAY,
    })
    expect(spec.table.columns.map((column) => column.label)).toEqual([
      'Region',
      'Dengue NS1 antigen tests (count)',
    ])
    expect(spec.table.rows).toEqual([
      ['Region 1', '5'],
      ['Region 2', '10'],
      ['Region 3', '15'],
    ])
  })

  it('states part weeks of a week series instead of drawing them', () => {
    const { range } = periods({ range: '30d' }, NOW)
    const result = metricResult('results.volume', 'haem-chem', range, countValue(160), {
      groupBy: 'week',
      series: [
        // 20 Oct 2026 is a Tuesday: the first week is a part week.
        week('2026-10-19', '2026-10-20', '2026-10-25', 60),
        week('2026-10-26', '2026-10-26', '2026-11-01', 70),
        week('2026-11-16', '2026-11-16', '2026-11-18', 30),
      ],
    })
    const spec = volumeSpec({
      chart: chart({ type: 'bar', groupBy: 'week', title: 'Tests per week' }),
      result,
      seriesName: 'Tests completed',
      today: TODAY,
    })
    expect(spec.footnotes).toHaveLength(2)
    expect(spec.footnotes?.[1]).toContain('3 of 7 days, so far')
  })
})

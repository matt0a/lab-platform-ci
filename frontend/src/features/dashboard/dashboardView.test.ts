import { describe, expect, it } from 'vitest'

import type { DashboardKpi } from '@/api/dashboard'
import {
  countValue,
  dashboardFixture,
  defaultFigures,
  metricResult,
  minutesValue,
  periods,
  qcStatusValue,
  rateValue,
} from '@/test/dashboardBackend'
import { asRead } from '@/test/text'

import {
  comparisonLabel,
  kpiTile,
  kpiTiles,
  loadingText,
  periodLabel,
  rangeLabel,
  chartKind,
  dashboardCharts,
  positivitySeriesName,
} from './dashboardView'

const NOW = new Date('2026-11-18T16:00:00Z')
const { range, previousRange } = periods({ range: '30d' }, NOW)

const kpi = (overrides: Partial<DashboardKpi>): DashboardKpi => ({
  metric: 'results.volume',
  label: 'Tests completed',
  test: null,
  compare: true,
  ci: false,
  specimen: null,
  result: null,
  qc: null,
  amr: null,
  ...overrides,
})

describe('kpiTile', () => {
  it('maps a compared count', () => {
    const result = metricResult('results.volume', 'haem-chem', range, countValue(12), {
      previous: countValue(9),
    })
    expect(kpiTile(kpi({ result }))).toEqual({
      type: 'figure',
      label: 'Tests completed',
      kind: 'count',
      value: 12,
      previous: 9,
    })
  })

  it('without dataFrom, treats no test in the whole comparison window as no data to compare (S2.15b UI review)', () => {
    // Before S2.15b this tile said "up from 0" for a window before the seeded data began. With
    // the API's dataFrom (S2.16, below) the tile decides from where the data starts instead.
    const empty = metricResult('results.volume', 'serology', range, countValue(12), {
      previous: countValue(0),
    })
    expect(kpiTile(kpi({ result: empty }))).toMatchObject({ value: 12, previous: null })
    // A fall to 0, or a rise from a count above 0, is still a change.
    const fall = metricResult('results.volume', 'serology', range, countValue(0), {
      previous: countValue(4),
    })
    expect(kpiTile(kpi({ result: fall }))).toMatchObject({ value: 0, previous: 4 })
    const rise = metricResult('results.volume', 'serology', range, countValue(569), {
      previous: countValue(3),
    })
    expect(kpiTile(kpi({ result: rise }))).toMatchObject({ value: 569, previous: 3 })
    // Not compared at all: still undefined.
    expect(kpiTile(kpi({ result: empty, compare: false }))).toMatchObject({ previous: undefined })
  })

  /*
   * Where the data starts (S2.16): a test-count tile compares only when the
   * whole comparison window lies on or after the API's `dataFrom`, and its
   * current window follows the same day. Here the range is 20 Oct – 18 Nov
   * 2026 and the comparison window 20 Sep – 19 Oct 2026.
   */
  describe('test counts and where the data starts (S2.16)', () => {
    const volume = (
      current: number,
      previous: number,
      dataFrom: string | null,
      period: { range: typeof range; previousRange: typeof previousRange } = {
        range,
        previousRange,
      },
    ) =>
      metricResult('results.volume', 'haem-chem', period.range, countValue(current), {
        previous: countValue(previous),
        previousRange: period.previousRange,
        dataFrom,
      })
    const tile = (result: ReturnType<typeof volume>, compare = true) => {
      const mapped = kpiTile(kpi({ result, compare }))
      if (mapped?.type !== 'figure') throw new Error('Not a figure tile')
      return { ...mapped, changeText: mapped.changeText && asRead(mapped.changeText) }
    }

    it('comparison window wholly before the data: no data to compare', () => {
      // The data starts on the range's first day; the comparison window ends the day before.
      expect(tile(volume(1200, 0, '2026-10-20'))).toMatchObject({
        value: 1200,
        previous: null,
        changeText: undefined,
      })
    })

    it('comparison window straddling the start of the data: no comparison, and why', () => {
      expect(tile(volume(1200, 400, '2026-10-01'))).toMatchObject({
        value: 1200,
        previous: undefined,
        changeText: 'Data starts 1 Oct 2026, so there is no full earlier period to compare.',
      })
    })

    it('comparison window wholly inside the data: compared, a real rise from 0 included', () => {
      // The comparison window starts on the first day with data.
      expect(tile(volume(1200, 1080, '2026-09-20'))).toMatchObject({
        previous: 1080,
        changeText: undefined,
      })
      // A genuine 0 inside the data is a rise from 0, not "no data" (removes the S2.15b limitation).
      expect(tile(volume(12, 0, '2026-01-05'))).toMatchObject({
        value: 12,
        previous: 0,
        changeText: undefined,
      })
    })

    it('current window wholly before the data: the existing no-data state, no comparison', () => {
      const past = periods({ from: '2025-01-01', to: '2025-01-31' }, NOW)
      const mapped = tile(volume(0, 0, '2026-05-26', past))
      expect(mapped).toMatchObject({ value: 0, previous: null, changeText: undefined })
    })

    it('current window straddling the start of the data: the count with "Data starts …" only', () => {
      // Its comparison window then lies wholly before the data; that line is left out.
      expect(tile(volume(380, 0, '2026-11-01'))).toMatchObject({
        value: 380,
        previous: undefined,
        changeText: 'Data starts 1 Nov 2026.',
      })
      // The same when the KPI is not compared.
      expect(tile(volume(380, 0, '2026-11-01'), false)).toMatchObject({
        previous: undefined,
        changeText: 'Data starts 1 Nov 2026.',
      })
    })

    it('no stored result at all (dataFrom null): the no-data state, as before', () => {
      expect(tile(volume(0, 0, null))).toMatchObject({
        value: 0,
        previous: null,
        changeText: undefined,
      })
    })

    it('leaves rates and turnaround as they are', () => {
      const rate = metricResult('results.abnormal_rate', 'haem-chem', range, rateValue(5, 40), {
        previous: rateValue(3, 40),
        previousRange,
        dataFrom: '2026-11-01',
      })
      const mapped = kpiTile(kpi({ metric: 'results.abnormal_rate', result: rate }))
      expect(mapped).toMatchObject({ value: 0.125, previous: 0.075, previousN: 40 })
      expect(mapped).not.toHaveProperty('changeText')
    })
  })

  it('maps a rate with n and, only when asked, its interval', () => {
    const result = metricResult('results.positivity_rate', 'serology', range, rateValue(10, 40), {
      previous: rateValue(0, 0),
    })
    const base = { metric: 'results.positivity_rate', label: 'Positivity', result }
    expect(kpiTile(kpi(base))).toMatchObject({
      kind: 'rate',
      value: 0.25,
      previous: null,
      n: 40,
      interval: null,
    })
    expect(kpiTile(kpi({ ...base, ci: true }))).toMatchObject({
      interval: { lower: 0.2, upper: 0.3 },
    })
  })

  it('counts positivity in eligible results, so an all-equivocal period is "No eligible results"', () => {
    const result = metricResult('results.positivity_rate', 'serology', range, rateValue(0, 0), {
      previous: rateValue(0, 0),
    })
    expect(
      kpiTile(kpi({ metric: 'results.positivity_rate', label: 'Positivity', result })),
    ).toMatchObject({ n: 0, nNoun: 'eligible results', emptyText: 'No eligible results' })
    // The abnormal rate counts every result: there n = 0 really is no tests.
    const abnormal = metricResult('results.abnormal_rate', 'haem-chem', range, rateValue(0, 0))
    const tile = kpiTile(
      kpi({ metric: 'results.abnormal_rate', label: 'Abnormal', result: abnormal }),
    )
    expect(tile).not.toHaveProperty('emptyText', 'No eligible results')
  })

  it('maps turnaround minutes to hours, with "No results released" for n = 0', () => {
    const result = metricResult('results.tat_p90', 'haem-chem', range, minutesValue(90, 12), {
      previous: minutesValue(null, 0),
    })
    expect(kpiTile(kpi({ metric: 'results.tat_p90', label: 'P90', result }))).toMatchObject({
      kind: 'hours',
      unit: 'hours',
      value: 1.5,
      previous: null,
      n: 12,
      nNoun: 'results',
      emptyText: 'No results released',
    })
  })

  it('leaves the change out of a KPI that is not compared', () => {
    const result = metricResult('results.volume', 'haem-chem', range, countValue(3))
    expect(kpiTile(kpi({ compare: false, result }))).toMatchObject({ previous: undefined })
  })

  it.each(['PREPARING', 'FAILED', 'DISABLED'] as const)(
    'gives an unavailable QC section (%s) no figures at all',
    (state) => {
      const section = { available: false, state, result: null }
      expect(kpiTile(kpi({ metric: 'qc.status', label: 'QC status', qc: section }))).toEqual({
        type: 'qc-unavailable',
        label: 'QC status',
      })
    },
  )

  it('keeps a QC section the user may not read apart from one being prepared (S2.10a)', () => {
    const section = { available: false, state: 'NOT_PERMITTED' as const, result: null }
    expect(kpiTile(kpi({ metric: 'qc.status', label: 'QC status', qc: section }))).toEqual({
      type: 'qc-not-permitted',
      label: 'QC status',
    })
  })

  it('treats a QC section without figures as unavailable, never as zero', () => {
    const empty = { available: true, state: 'READY' as const, result: null }
    expect(kpiTile(kpi({ metric: 'qc.status', label: 'QC status', qc: empty }))).toEqual({
      type: 'qc-unavailable',
      label: 'QC status',
    })
    expect(kpiTile(kpi({ metric: 'qc.status', label: 'QC status', qc: null }))).toEqual({
      type: 'qc-unavailable',
      label: 'QC status',
    })
  })

  it('maps a ready QC status', () => {
    const counts = { runs: 4, accepted: 3, warning: 1, rejected: 0, reviewOpen: 0, reviewClosed: 0 }
    const result = metricResult('qc.status', 'haem-chem', range, qcStatusValue(counts))
    const section = { available: true, state: 'READY' as const, result }
    expect(kpiTile(kpi({ metric: 'qc.status', label: 'QC status', qc: section }))).toEqual({
      type: 'qc-status',
      label: 'QC status',
      status: counts,
    })
  })
})

describe('dashboard sections', () => {
  it('keeps the configured KPI order and only the volume charts', () => {
    const haemChem = dashboardFixture('haem-chem', range, previousRange, defaultFigures(30))
    expect(kpiTiles(haemChem).map((tile) => tile.label)).toEqual([
      'Tests completed',
      'Abnormal results',
      'Median turnaround time',
      '90th percentile turnaround time',
      'QC status',
    ])
    // Every configured chart is drawn, in the config's order.
    expect(dashboardCharts(haemChem).map((entry) => [entry.kind, entry.chart.title])).toEqual([
      ['volume', 'Tests completed per day'],
      ['rate-bars', 'Abnormal results by test'],
      ['turnaround', 'Turnaround time by week (median and 90th percentile)'],
      ['qc-violations', 'QC rule violations by test'],
    ])
    const serology = dashboardFixture('serology', range, previousRange, defaultFigures(30))
    expect(dashboardCharts(serology).map((entry) => [entry.kind, entry.chart.title])).toEqual([
      ['positivity', 'Dengue IgM positivity by week'],
      ['volume', 'Dengue IgM tests by region'],
      ['rate-bars', 'Positivity by test'],
      ['turnaround', 'Turnaround time by week (median and 90th percentile)'],
    ])
  })

  it.each([
    ['results.volume', 'day', 'volume'],
    ['results.volume', 'region', 'volume'],
    ['results.positivity_rate', 'week', 'positivity'],
    ['results.positivity_rate', 'day', 'positivity'],
    ['results.positivity_rate', 'test', 'rate-bars'],
    ['results.abnormal_rate', 'region', 'rate-bars'],
    ['results.tat_median', 'week', 'turnaround'],
    ['qc.violations', 'test', 'qc-violations'],
    // Not drawn on the dashboard: groupings without a chart of their own (none is configured).
    ['qc.violations', 'week', null],
    ['results.abnormal_rate', 'week', null],
    ['results.tat_median', 'test', null],
    ['results.tat_p90', 'week', null],
  ] as const)('draws %s by %s as %s', (metric, groupBy, kind) => {
    const chart = {
      ...dashboardFixture('haem-chem', range, previousRange, defaultFigures(30)).charts[0]!,
    }
    expect(chartKind({ ...chart, metric, groupBy })).toBe(kind)
  })

  it('names a positivity line after its KPI, else after its test', () => {
    const serology = dashboardFixture('serology', range, previousRange, defaultFigures(30))
    const line = serology.charts[0]!
    const names = new Map([['hiv_rapid', 'HIV rapid test']])
    expect(positivitySeriesName(serology, line, names)).toBe('Dengue IgM positivity')
    expect(positivitySeriesName(serology, { ...line, test: 'hiv_rapid' }, names)).toBe(
      'HIV rapid test positivity',
    )
  })

  it('names the period shown while the requested figures load (S2.8a UI review)', () => {
    const week = periods({ range: '7d' }, NOW).range
    expect(loadingText(week, { range: '90d' })).toBe(
      'Showing 12\u00a0Nov\u00a0– 18\u00a0Nov\u00a02026 while the 90-day figures load.',
    )
    expect(loadingText(week, { range: 'custom', from: '2025-01-01', to: '2025-01-31' })).toBe(
      'Showing 12\u00a0Nov\u00a0– 18\u00a0Nov\u00a02026 while the figures for 1\u00a0Jan\u00a0– 31\u00a0Jan\u00a02025 load.',
    )
  })

  it("labels the server's periods", () => {
    expect(rangeLabel(range)).toBe('20\u00a0Oct\u00a0– 18\u00a0Nov\u00a02026')
    expect(comparisonLabel(previousRange, range, '2026-11-18')).toBe(
      '20\u00a0Sep\u00a0– 19\u00a0Oct',
    )
    expect(periodLabel(range, '2026-11-18')).toBe(
      '20\u00a0Oct\u00a0– 18\u00a0Nov\u00a02026, today so far',
    )
  })

  it('names the year of a comparison period when it is not the range’s or this year (S2.8a UI review)', () => {
    const january = periods({ from: '2025-01-01', to: '2025-01-31' }, NOW)
    // December 2024 against January 2025, seen in 2026.
    expect(comparisonLabel(january.previousRange, january.range, '2026-11-18')).toBe(
      '1\u00a0Dec\u00a0– 31\u00a0Dec\u00a02024',
    )
    const june = periods({ from: '2025-06-01', to: '2025-06-30' }, NOW)
    // The same year as the range, but not this year.
    expect(comparisonLabel(june.previousRange, june.range, '2026-11-18')).toBe(
      '2\u00a0May\u00a0– 31\u00a0May\u00a02025',
    )
    // A past period does not say "today so far".
    expect(periodLabel(june.range, '2026-11-18')).toBe('1\u00a0Jun\u00a0– 30\u00a0Jun\u00a02025')
  })
})

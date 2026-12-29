import { describe, expect, it } from 'vitest'

import type { AmrMetricResult, AmrPhenotypeShare, AmrPoint, AmrValue } from '@/api/amr'
import type { ChartSpec } from '@/components/charts/chartSpec'
import { metricRange } from '@/test/dashboardBackend'
import { D51_BANNED, TREATMENT_WORDS } from '@/test/d51'

import {
  hasPositivityData,
  hasResistanceData,
  monthLabel,
  organismParts,
  POSITIVITY_NOTE_LINES,
  positivitySummary,
  RESISTANCE_NOTE_LINES,
  resistanceCells,
  resistanceSpec,
  resistanceSummary,
  HINT_SLOT,
  shareHint,
  specimenPositivitySpec,
  type HintCell,
  topOrganismRows,
} from './amrChartSpecs'

/*
 * The AMR chart builders (plan S3b.9c, D65): counts always drawn, a share
 * only where the API gives one, "Too few isolates" otherwise (never 0% and
 * never a gap), part months named from the API's days, the hint above the
 * charts, and nothing worked out here. Synthetic figures only.
 */

const empty: AmrValue = { categories: null, count: null, phenotypes: null, rate: null }

/** A phenotype as the API gives it; `share` given only when stated. */
function phenotype(
  name: AmrPhenotypeShare['phenotype'],
  resistant: number,
  screened: number,
  notScreened: number,
  given: { share: number; lower: number; upper: number } | null = null,
): AmrPhenotypeShare {
  return {
    phenotype: name,
    resistant,
    screened,
    notScreened,
    tooFewIsolates: given == null,
    share: given?.share ?? null,
    lower: given?.lower ?? null,
    upper: given?.upper ?? null,
  }
}

function monthPoint(
  key: string,
  firstDay: string,
  lastDay: string,
  phenotypes: AmrPhenotypeShare[],
): AmrPoint {
  return { key, label: null, firstDay, lastDay, value: { ...empty, phenotypes } }
}

function facilityPoint(key: string, label: string, phenotypes: AmrPhenotypeShare[]): AmrPoint {
  return { key, label, firstDay: null, lastDay: null, value: { ...empty, phenotypes } }
}

function result(
  metric: AmrMetricResult['metric'],
  groupBy: string,
  series: AmrPoint[],
  value: AmrValue = empty,
  options: { firstDay?: string; lastDay?: string; facility?: string | null } = {},
): AmrMetricResult {
  return {
    department: 'micro',
    facility: options.facility ?? null,
    groupBy,
    metric,
    range: metricRange(options.firstDay ?? '2026-09-09', options.lastDay ?? '2026-12-08', null),
    series,
    specimen: null,
    value,
  }
}

/** The tooltip text for a category, as ECharts would ask for it. */
function tooltip(spec: ChartSpec, index: number): string {
  const formatter = (spec.option.tooltip as { formatter: (params: unknown) => string }).formatter
  return formatter([{ dataIndex: index }]).replace(/<[^>]+>/g, ' ')
}

type BarData = (number | { value: number; label: { formatter: string } })[]
const seriesData = (spec: ChartSpec, index: number) =>
  (spec.option.series as { data: BarData }[])[index]!.data
/** The shares printed on the "detected" bars (browser review, S3b.9c), null where none. */
const shareLabels = (spec: ChartSpec) =>
  seriesData(spec, 1).map((item) => (typeof item === 'number' ? null : item.label.formatter))
const counts = (spec: ChartSpec, index: number) =>
  seriesData(spec, index).map((item) => (typeof item === 'number' ? item : item.value))
const axisData = (spec: ChartSpec, axis: 'xAxis' | 'yAxis') =>
  (spec.option[axis] as { data?: string[] }).data

/** Every text a chart puts on screen: notes, table, tooltips, axis and bar labels. */
function allText(spec: ChartSpec): string {
  const count = spec.table.rows.length
  return [
    ...spec.notes,
    ...spec.table.columns.map((column) => column.label),
    ...spec.table.rows.flat(),
    ...Array.from({ length: count }, (_, index) => tooltip(spec, index)),
    ...(axisData(spec, 'xAxis') ?? axisData(spec, 'yAxis') ?? []),
    ...shareLabels(spec).filter(Boolean),
  ].join('\n')
}

const SHARE = { share: 0.314, lower: 0.2, upper: 0.45 }

/** 9 Sep – 8 Dec 2026: part September, whole October and November, part December. */
const BY_MONTH = result(
  'amr.priority_resistance',
  'month',
  [
    monthPoint('2026-09', '2026-09-09', '2026-09-30', [
      phenotype('ESBL', 4, 20, 1),
      phenotype('CRE', 0, 20, 1),
      phenotype('MRSA', 0, 0, 0),
    ]),
    monthPoint('2026-10', '2026-10-01', '2026-10-31', [
      phenotype('ESBL', 11, 35, 4, SHARE),
      phenotype('CRE', 1, 35, 4, { share: 0.029, lower: 0.005, upper: 0.145 }),
      phenotype('MRSA', 2, 6, 1),
    ]),
    monthPoint('2026-11', '2026-11-01', '2026-11-30', [
      phenotype('ESBL', 0, 0, 0),
      phenotype('CRE', 0, 0, 0),
      phenotype('MRSA', 0, 0, 0),
    ]),
    monthPoint('2026-12', '2026-12-01', '2026-12-08', [
      phenotype('ESBL', 2, 5, 0),
      phenotype('CRE', 1, 5, 0),
      phenotype('MRSA', 0, 1, 0),
    ]),
  ],
  {
    ...empty,
    phenotypes: [
      phenotype('ESBL', 17, 60, 5, { share: 0.283, lower: 0.185, upper: 0.408 }),
      phenotype('CRE', 2, 60, 5, { share: 0.033, lower: 0.009, upper: 0.114 }),
      phenotype('MRSA', 2, 7, 1),
    ],
  },
)

describe('monthLabel', () => {
  it('names a whole month by month and year', () => {
    expect(monthLabel({ key: '2026-10', firstDay: '2026-10-01', lastDay: '2026-10-31' })).toEqual({
      tick: 'Oct\n2026',
      long: 'Oct 2026',
      partial: false,
    })
    // February in a leap year ends on the 29th.
    expect(
      monthLabel({ key: '2028-02', firstDay: '2028-02-01', lastDay: '2028-02-29' }).partial,
    ).toBe(false)
    expect(monthLabel({ key: '2026-02', firstDay: '2026-02-01', lastDay: '2026-02-28' }).long).toBe(
      'Feb 2026',
    )
  })

  it('names a part month by its days, at either end of the range', () => {
    expect(monthLabel({ key: '2026-12', firstDay: '2026-12-01', lastDay: '2026-12-08' })).toEqual({
      tick: '1–8 Dec\n2026',
      long: '1–8 Dec 2026 (part month)',
      partial: true,
    })
    expect(monthLabel({ key: '2026-09', firstDay: '2026-09-09', lastDay: '2026-09-30' })).toEqual({
      tick: '9–30 Sep\n2026',
      long: '9–30 Sep 2026 (part month)',
      partial: true,
    })
    // A range starting on the last day of a month: one day of it.
    expect(monthLabel({ key: '2026-10', firstDay: '2026-10-31', lastDay: '2026-10-31' }).long).toBe(
      '31 Oct 2026 (part month)',
    )
    // A short range inside one month.
    expect(monthLabel({ key: '2026-11', firstDay: '2026-11-12', lastDay: '2026-11-18' }).tick).toBe(
      '12–18 Nov\n2026',
    )
  })
})

describe('resistance by month', () => {
  it('draws the counts for every month and the API’s share only where it gives one', () => {
    const spec = resistanceSpec(BY_MONTH, 'ESBL')
    // Screened and ESBL counts always drawn, zeros as zeros (never a gap).
    expect(counts(spec, 0)).toEqual([20, 35, 0, 5])
    expect(counts(spec, 1)).toEqual([4, 11, 0, 2])
    expect(seriesData(spec, 0)).not.toContain(null)
    expect(seriesData(spec, 1)).not.toContain(null)
    // The share printed on October's ESBL bar only, never on the screened bar.
    expect(shareLabels(spec)).toEqual([null, '31.4%', null, null])
    expect(seriesData(spec, 0).every((item) => typeof item === 'number')).toBe(true)

    expect(spec.table.columns.map((column) => column.label)).toEqual([
      'Month',
      'Screened isolates (count)',
      'ESBL detected (count)',
      'Not screened (count)',
      'Share with ESBL (%)',
      '95% confidence interval (%)',
    ])
    // The figures' headers may wrap, so the table fits 1366×768 (S3.6 browser review).
    expect(spec.table.columns.map((column) => column.wrapHeader ?? false)).toEqual([
      false,
      true,
      true,
      true,
      true,
      true,
    ])
    expect(spec.table.rows).toEqual([
      ['9–30 Sep 2026 (part month)', '20', '4', '1', 'Too few isolates', '–'],
      ['Oct 2026', '35', '11', '4', '31.4%', '20.0% to 45.0%'],
      ['Nov 2026', '0', '0', '0', 'Too few isolates', '–'],
      ['1–8 Dec 2026 (part month)', '5', '2', '0', 'Too few isolates', '–'],
    ])
  })

  it('says "Too few isolates" in the tooltip, never 0%', () => {
    const spec = resistanceSpec(BY_MONTH, 'ESBL')
    expect(tooltip(spec, 1)).toContain(
      'Share with ESBL: 31.4% (95% confidence interval 20.0% to 45.0%)',
    )
    for (const index of [0, 2, 3]) {
      const text = tooltip(spec, index)
      expect(text).toContain('Share with ESBL: too few isolates (fewer than 30 screened)')
      expect(text).not.toMatch(/\d%/)
    }
    // A month with no isolates at all: counts of zero, no share.
    expect(tooltip(spec, 2)).toContain('Screened isolates: 0')
    expect(tooltip(spec, 2)).toContain('ESBL detected: 0')
  })

  it('names part months on the axis, in the tooltip and in the table', () => {
    const spec = resistanceSpec(BY_MONTH, 'ESBL')
    expect(axisData(spec, 'xAxis')).toEqual([
      '9–30 Sep\n2026',
      'Oct\n2026',
      'Nov\n2026',
      '1–8 Dec\n2026',
    ])
    // Two short lines, the year under the month: the widest line is "21–30 Sep" (9 characters),
    // narrower than a month's room on a 13-month range at 1366 px (round 3).
    for (const tick of axisData(spec, 'xAxis')!) {
      for (const line of tick.split('\n')) expect(line.length).toBeLessThanOrEqual(9)
    }
    expect((spec.option.xAxis as { nameGap: number }).nameGap).toBe(48)
    expect(tooltip(spec, 0)).toContain('9–30 Sep 2026 (part month)')
    expect(tooltip(spec, 3)).toContain('1–8 Dec 2026 (part month)')
    expect(spec.notes[1]).toMatch(/ Part months cover fewer days\.$/)
    // Every month named, none hidden for room.
    expect((spec.option.xAxis as { axisLabel: { interval: number } }).axisLabel.interval).toBe(0)
  })

  it('explains the printed shares and the months without one, after the whole period', () => {
    const spec = resistanceSpec(BY_MONTH, 'ESBL')
    // Two lines at most, so the drawing stays in view at 1366×768 (review round 1).
    expect(spec.notes).toEqual([
      'Whole period: ESBL detected in 17 of 60 screened isolates (28.3%; 95% confidence interval 18.5% to 40.8%); 5 not screened.',
      'Percentages on the ESBL detected bars: share of screened isolates (given from 30); other months: counts only. Part months cover fewer days.',
    ])
  })

  it('says "counts only" when no month has a share, and plain shares when every month has one', () => {
    expect(resistanceSpec(BY_MONTH, 'MRSA').notes[1]).toBe(
      'Counts only: no month has 30 screened isolates for a share (“Too few isolates” in the table). Part months cover fewer days.',
    )
    const whole = result(
      'amr.priority_resistance',
      'month',
      [monthPoint('2026-10', '2026-10-01', '2026-10-31', [phenotype('ESBL', 11, 35, 4, SHARE)])],
      empty,
      { firstDay: '2026-10-01', lastDay: '2026-10-31' },
    )
    expect(resistanceSpec(whole, 'ESBL').notes[1]).toBe(
      'Percentages on the ESBL detected bars: share of screened isolates.',
    )
  })

  it('names the year of every month on the axis, so the same month at both ends of a year never reads alike', () => {
    // 366 days, starting and ending in November: the same month at both ends.
    const year = result(
      'amr.priority_resistance',
      'month',
      [
        monthPoint('2025-11', '2025-11-21', '2025-11-30', [phenotype('ESBL', 1, 3, 0)]),
        monthPoint('2025-12', '2025-12-01', '2025-12-31', [phenotype('ESBL', 1, 3, 0)]),
        monthPoint('2026-11', '2026-11-01', '2026-11-21', [phenotype('ESBL', 1, 3, 0)]),
      ],
      empty,
      { firstDay: '2025-11-21', lastDay: '2026-11-21' },
    )
    const spec = resistanceSpec(year, 'ESBL')
    expect(axisData(spec, 'xAxis')).toEqual(['21–30 Nov\n2025', 'Dec\n2025', '1–21 Nov\n2026'])
    expect(spec.table.rows.map((row) => row[0])).toEqual([
      '21–30 Nov 2025 (part month)',
      'Dec 2025',
      '1–21 Nov 2026 (part month)',
    ])
  })

  it('has no part-month note when every month is whole', () => {
    const whole = result(
      'amr.priority_resistance',
      'month',
      [monthPoint('2026-10', '2026-10-01', '2026-10-31', [phenotype('ESBL', 11, 35, 4, SHARE)])],
      empty,
      { firstDay: '2026-10-01', lastDay: '2026-10-31' },
    )
    const spec = resistanceSpec(whole, 'ESBL')
    expect(spec.notes.join(' ')).not.toMatch(/part month/i)
    expect(spec.notes.join(' ')).not.toMatch(/fewer than 30/)
    expect(axisData(spec, 'xAxis')).toEqual(['Oct\n2026'])
  })

  it('keeps each phenotype apart', () => {
    const cre = resistanceSpec(BY_MONTH, 'CRE')
    expect(counts(cre, 1)).toEqual([0, 1, 0, 1])
    expect(shareLabels(cre)).toEqual([null, '2.9%', null, null])
    const mrsa = resistanceSpec(BY_MONTH, 'MRSA')
    expect(counts(mrsa, 0)).toEqual([0, 6, 0, 1])
    expect(shareLabels(mrsa)).toEqual([null, null, null, null])
    expect(mrsa.notes[0]).toBe(
      'Whole period: MRSA detected in 2 of 7 screened isolates (too few isolates for a share); 1 not screened.',
    )
    expect(mrsa.notes.join(' ')).not.toMatch(/Percentages/)
  })

  it('never works out a share: the API’s share is shown as given, and none where it gives none', () => {
    const odd = result('amr.priority_resistance', 'month', [
      // 3 of 40 is 7.5%, but the API says 50%: the page shows the API's.
      monthPoint('2026-10', '2026-10-01', '2026-10-31', [
        phenotype('ESBL', 3, 40, 0, { share: 0.5, lower: 0.4, upper: 0.6 }),
      ]),
      // 40 screened, yet the API gives no share: none shown.
      monthPoint('2026-11', '2026-11-01', '2026-11-30', [phenotype('ESBL', 10, 40, 0)]),
      // A share flagged as too few isolates is never shown.
      monthPoint('2026-12', '2026-12-01', '2026-12-08', [
        { ...phenotype('ESBL', 10, 20, 0), share: 0.5, lower: 0.3, upper: 0.7 },
      ]),
    ])
    const spec = resistanceSpec(odd, 'ESBL')
    expect(shareLabels(spec)).toEqual(['50.0%', null, null])
    expect(spec.table.rows.map((row) => row[4])).toEqual([
      '50.0%',
      'Too few isolates',
      'Too few isolates',
    ])
    const text = allText(spec)
    expect(text).not.toContain('7.5%')
    expect(text).not.toContain('25.0%')
    expect(resistanceCells(odd, 'ESBL').map((cell) => cell.share)).toEqual([0.5, null, null])
  })

  it('treats a phenotype the API leaves out as no isolates', () => {
    const missing = result('amr.priority_resistance', 'month', [
      monthPoint('2026-10', '2026-10-01', '2026-10-31', [phenotype('ESBL', 1, 2, 0)]),
    ])
    expect(resistanceCells(missing, 'MRSA')).toMatchObject([
      { resistant: 0, screened: 0, notScreened: 0, share: null },
    ])
    expect(hasResistanceData(missing, 'MRSA')).toBe(false)
    expect(hasResistanceData(missing, 'ESBL')).toBe(true)
  })

  it('reserves its two note rows, and prints the share readably on the detected bar', () => {
    const spec = resistanceSpec(BY_MONTH, 'ESBL')
    expect(spec.reservedNoteLines).toBe(RESISTANCE_NOTE_LINES)
    expect(RESISTANCE_NOTE_LINES).toBe(2)
    expect(spec.notes).toHaveLength(RESISTANCE_NOTE_LINES)
    const label = (seriesData(spec, 1)[1] as { label: Record<string, unknown> }).label
    expect(label).toMatchObject({ show: true, position: 'top', formatter: '31.4%' })
    // On the surface colour, no taller than it must be, and the bar gap keeps it clear of the
    // screened bar beside it (round 2).
    expect(label).toMatchObject({ backgroundColor: '#ffffff', padding: [0, 2], lineHeight: 14 })
    const series = spec.option.series as { barGap?: string }[]
    expect(series.map((entry) => entry.barGap)).toEqual(['60%', '60%'])
  })

  it('names no antibiotic and recommends nothing (D51)', () => {
    for (const name of ['ESBL', 'CRE', 'MRSA'] as const) {
      // The shared D51 lists (src/test/d51.ts, read from the backend’s test resources; S3b.12).
      expect(allText(resistanceSpec(BY_MONTH, name))).not.toMatch(D51_BANNED)
      expect(allText(resistanceSpec(BY_MONTH, name))).not.toMatch(TREATMENT_WORDS)
    }
  })
})

describe('resistance by facility', () => {
  const ALL = result('amr.priority_resistance', 'facility', [
    facilityPoint('GPH', 'Georgetown Public Hospital', [phenotype('ESBL', 12, 40, 2, SHARE)]),
    facilityPoint('LRH', 'Lethem Regional Hospital', [phenotype('ESBL', 0, 0, 0)]),
    facilityPoint('NARH', 'New Amsterdam Regional Hospital', [phenotype('ESBL', 3, 9, 1)]),
  ])

  it('draws counts for every facility, the share only where given, as horizontal bars', () => {
    const spec = resistanceSpec(ALL, 'ESBL')
    expect(axisData(spec, 'yAxis')).toEqual([
      'Georgetown Public Hospital',
      'Lethem Regional Hospital',
      'New Amsterdam Regional Hospital',
    ])
    expect((spec.option.yAxis as { inverse: boolean }).inverse).toBe(true)
    expect((spec.option.xAxis as { name: string }).name).toBe('Isolates (count)')
    expect(counts(spec, 1)).toEqual([12, 0, 3])
    expect(shareLabels(spec)).toEqual(['31.4%', null, null])
    expect(spec.table.columns[0]!.label).toBe('Facility')
    expect(spec.table.rows).toEqual([
      ['Georgetown Public Hospital', '40', '12', '2', '31.4%', '20.0% to 45.0%'],
      ['Lethem Regional Hospital', '0', '0', '0', 'Too few isolates', '–'],
      ['New Amsterdam Regional Hospital', '9', '3', '1', 'Too few isolates', '–'],
    ])
    expect(spec.notes[1]).toBe(
      'Percentages on the ESBL detected bars: share of screened isolates (given from 30); other facilities: counts only.',
    )
    expect(spec.notes).toHaveLength(2)
    expect(spec.notes.join(' ')).not.toMatch(/part month/i)
  })

  it('shows the one facility filtered to', () => {
    const one = result(
      'amr.priority_resistance',
      'facility',
      [facilityPoint('NARH', 'New Amsterdam Regional Hospital', [phenotype('ESBL', 3, 9, 1)])],
      empty,
      { facility: 'NARH' },
    )
    const spec = resistanceSpec(one, 'ESBL')
    expect(axisData(spec, 'yAxis')).toEqual(['New Amsterdam Regional Hospital'])
    expect(spec.table.rows).toEqual([
      ['New Amsterdam Regional Hospital', '9', '3', '1', 'Too few isolates', '–'],
    ])
    expect(tooltip(spec, 0)).toContain('Not screened: 1')
  })
})

describe('resistanceSummary', () => {
  it('says what the whole period holds, without working out a share', () => {
    expect(resistanceSummary('ESBL', undefined)).toBe(
      'Whole period: no isolates to screen for ESBL.',
    )
    expect(resistanceSummary('ESBL', phenotype('ESBL', 0, 0, 3))).toBe(
      'Whole period: no screened isolates; 3 not screened.',
    )
    expect(resistanceSummary('CRE', phenotype('CRE', 1, 1, 0))).toBe(
      'Whole period: CRE detected in 1 of 1 screened isolate (too few isolates for a share); 0 not screened.',
    )
  })
})

describe('shareHint', () => {
  const cell = (share: number | null, screened = 10) => ({ share, screened, notScreened: 0 })
  const zero = { share: null, screened: 0, notScreened: 0 }
  /** National, the whole-period share not given, unless stated. */
  const hint = (
    months: HintCell[],
    facilities: HintCell[],
    rangeDays = 30,
    options: { wholeShareGiven?: boolean; facilityChosen?: boolean } = {},
  ) =>
    shareHint({
      months,
      facilities,
      rangeDays,
      wholeShareGiven: options.wholeShareGiven ?? false,
      facilityChosen: options.facilityChosen ?? false,
    })

  const BOTH =
    'Shares need 30 screened isolates, so most months and facilities here show counts only.'
  const MONTHS = 'Shares need 30 screened isolates, so most months here show counts only.'
  const FACILITIES = 'Shares need 30 screened isolates, so most facilities here show counts only.'
  const IF = 'If there are earlier figures, a longer range can give'
  const NINETY = 'choose 90 days or a longer custom range.'
  const CUSTOM = 'choose a longer custom range (up to 366 days).'

  it('appears only when more than half of the points with isolates have no share', () => {
    expect(hint([cell(0.3, 40)], [cell(null)])).toBeNull()
    expect(hint([cell(0.3, 40), cell(null)], [cell(null)])).not.toBeNull()
    expect(hint([cell(0.3, 40), cell(0.2, 40)], [cell(null), cell(null)])).toBeNull()
    expect(
      hint([cell(0.3, 40), cell(0.2, 40)], [cell(null), cell(null), cell(null)]),
    ).not.toBeNull()
  })

  it('names only what mostly lacks a share on the tab shown (browser review)', () => {
    // Every month has its share; most facilities have none.
    expect(hint([cell(0.3, 40), cell(0.2, 40)], [cell(null), cell(null), cell(null)])).toBe(
      `${FACILITIES} ${IF} shares for more facilities and for the whole period: ${NINETY}`,
    )
    // Most months lack a share; most facilities have one.
    expect(
      hint(
        [cell(null), cell(null), cell(null), cell(null)],
        [cell(0.3, 40), cell(0.2, 40), cell(null)],
      ),
    ).toMatch(new RegExp(`^${MONTHS} `))
    // Both.
    expect(hint([cell(null), cell(null)], [cell(null)])).toMatch(new RegExp(`^${BOTH} `))
  })

  it('counts only the points with isolates (review round 1)', () => {
    const nine = Array.from({ length: 9 }, () => zero)
    // Every facility at zero but one, which has a share: no hint.
    expect(hint([], [cell(0.3, 40), ...nine], 30, { wholeShareGiven: true })).toBeNull()
    // Every facility at zero but one, which has none: the hint.
    expect(hint([], [cell(null, 4), ...nine])).toBe(
      `${FACILITIES} ${IF} shares for more facilities and for the whole period: ${NINETY}`,
    )
    // Two of three with isolates have a share: no hint, whatever the empty ones.
    expect(hint([cell(0.3, 40)], [cell(0.2, 35), cell(null), zero, zero, zero, zero])).toBeNull()
  })

  it('suggests 90 days below 90, a longer custom range from 90, nothing shorter or hardly longer', () => {
    const months = [cell(null), cell(null)]
    const facilities = [cell(null)]
    for (const days of [7, 30, 60, 52, 89]) {
      expect(hint(months, facilities, days)).toBe(
        `${BOTH} ${IF} shares for more facilities and for the whole period: ${NINETY}`,
      )
    }
    for (const days of [90, 120, 325, 358]) {
      expect(hint(months, facilities, days)).toBe(
        `${BOTH} ${IF} shares for more facilities and for the whole period: ${CUSTOM}`,
      )
    }
    // Within a week of the longest range: no range suggested.
    for (const days of [359, 360, 365, 366]) {
      expect(hint(months, facilities, days)).toBe(BOTH)
    }
  })

  it('says only what a longer range can give for the state on screen (browser review)', () => {
    // The whole period already has its share: only more facilities. (One of two facilities lacks
    // a share: not "most facilities", so the first sentence names the months only.)
    expect(
      hint([cell(null), cell(null)], [cell(null), cell(0.3, 40)], 30, { wholeShareGiven: true }),
    ).toBe(`${MONTHS} ${IF} shares for more facilities: ${NINETY}`)
    // Every facility with isolates has its share; the whole period has none.
    expect(hint([cell(null), cell(null), cell(null)], [cell(0.3, 40)])).toBe(
      `${MONTHS} ${IF} a share for the whole period: ${NINETY}`,
    )
    // Only months lack a share: a longer range cannot help them, so nothing is suggested.
    expect(
      hint([cell(null), cell(null), cell(null)], [cell(0.3, 40)], 30, { wholeShareGiven: true }),
    ).toBe(MONTHS)
  })

  it('is conditional when the range starts on the data’s first day, inside its first month (code review)', () => {
    // The first (part) month has isolates: the page cannot tell whether earlier figures exist,
    // so the advice is stated as a condition, never as a promise.
    const text = hint([cell(null, 3), cell(null), cell(null)], [cell(null)], 180)!
    expect(text).toBe(
      `${BOTH} ${IF} shares for more facilities and for the whole period: ${CUSTOM}`,
    )
    expect(text).not.toMatch(/A longer range gives/)
  })

  it('leaves the advice out when the data visibly starts inside the range', () => {
    // The first month shown has no isolates and a later one has: an earlier start adds nothing.
    expect(hint([zero, zero, cell(null), cell(null)], [cell(null)], 200)).toBe(BOTH)
  })

  it('with one facility chosen, counts its months, and suggests all facilities conditionally', () => {
    const months = [cell(null), cell(null)]
    expect(hint(months, [cell(null, 20)], 30, { facilityChosen: true })).toBe(
      `${MONTHS} ${IF} a share for the whole period: ${NINETY} All facilities together may give a share: show all facilities.`,
    )
    // Near the longest range: all facilities only.
    expect(hint(months, [cell(null, 20)], 366, { facilityChosen: true })).toBe(
      `${MONTHS} All facilities together may give a share: show all facilities.`,
    )
    // The facility's whole period has its share: nothing to suggest.
    expect(hint(months, [cell(0.3, 40)], 30, { facilityChosen: true, wholeShareGiven: true })).toBe(
      MONTHS,
    )
    // Its months mostly have shares: no hint, whatever its whole period.
    expect(
      hint([cell(0.3, 40), cell(0.3, 40)], [cell(null, 20)], 30, { facilityChosen: true }),
    ).toBeNull()
  })

  it('never promises, and never says a longer range helps the months', () => {
    for (const days of [7, 90, 366]) {
      for (const wholeShareGiven of [true, false]) {
        for (const facilityChosen of [true, false]) {
          const text = hint([cell(null)], [cell(null)], days, { wholeShareGiven, facilityChosen })
          expect(text ?? '').not.toMatch(/more months|per month|monthly|for the months|gives/)
        }
      }
    }
  })

  it('stays away when there are no isolates at all, or no points', () => {
    expect(hint([zero], [zero])).toBeNull()
    expect(hint([], [])).toBeNull()
    // Unscreened isolates alone are isolates: a longer range may help.
    expect(hint([{ share: null, screened: 0, notScreened: 2 }], [])).not.toBeNull()
  })

  it('counts the month and facility points together', () => {
    // ESBL by month: one month of four has a share, so three of four have none.
    expect(hint(resistanceCells(BY_MONTH, 'ESBL'), [], 91)).not.toBeNull()
  })

  it('fits the slot reserved for it: two lines at 1366×768', () => {
    // The longest hints, at about 145 characters a line of the full-width tab panel.
    const longest = [
      hint([cell(null), cell(null)], [cell(null)], 120)!,
      hint([cell(null), cell(null)], [cell(null, 20)], 120, { facilityChosen: true })!,
    ]
    for (const text of longest) expect(text.length).toBeLessThanOrEqual(270)
    expect(HINT_SLOT).toBe('min-h-[2lh] text-sm')
  })
})

describe('positivity by specimen', () => {
  const rate = (
    numerator: number,
    denominator: number,
    given: [number, number, number] | null,
  ) => ({
    numerator,
    denominator,
    rate: given?.[0] ?? null,
    lower: given?.[1] ?? null,
    upper: given?.[2] ?? null,
    lowConfidence: denominator < 30,
  })
  const BY_SPECIMEN = result(
    'amr.positivity',
    'specimen',
    [
      {
        key: 'BLOOD',
        label: 'Blood',
        firstDay: null,
        lastDay: null,
        value: { ...empty, rate: rate(36, 120, [0.3, 0.226, 0.386]) },
      },
      {
        key: 'URINE',
        label: 'Urine',
        firstDay: null,
        lastDay: null,
        value: { ...empty, rate: rate(4, 12, [0.333, 0.138, 0.609]) },
      },
      {
        key: 'OTHER',
        label: 'Other',
        firstDay: null,
        lastDay: null,
        value: { ...empty, rate: rate(0, 0, null) },
      },
    ],
    { ...empty, rate: rate(40, 132, [0.303, 0.231, 0.386]) },
  )

  it('draws the API’s rates with their Wilson intervals, no bar where none was performed', () => {
    const spec = specimenPositivitySpec(BY_SPECIMEN)
    const data = (spec.option.series as { data: unknown[] }[])[0]!.data
    expect(data[0]).toBeCloseTo(30)
    expect((data[1] as { value: number }).value).toBeCloseTo(33.3)
    expect(data[2]).toBeNull()
    expect(spec.table.rows).toEqual([
      ['Blood', '120', '36', '30.0%', '22.6% to 38.6%', ''],
      ['Urine', '12', '4', '33.3%', '13.8% to 60.9%', 'Low confidence'],
      ['Other', '0', '–', '–', '–', 'No performed cultures'],
    ])
    expect(spec.notes[0]).toBe(
      'Whole period: 40 of 132 performed cultures grew an organism (30.3%; 95% confidence interval 23.1% to 38.6%).',
    )
    expect(spec.notes).toContain('Vertical lines show the 95% confidence interval.')
    expect(hasPositivityData(BY_SPECIMEN)).toBe(true)
    // Its worst case: the whole-period line (two lines at half width) and the three rate-bar
    // notes (interval, hollow, no bar), all present here: four notes in five reserved lines.
    expect(spec.notes).toHaveLength(4)
    expect(spec.reservedNoteLines).toBe(POSITIVITY_NOTE_LINES)
    expect(POSITIVITY_NOTE_LINES).toBe(5)
  })

  it('says when no culture was performed', () => {
    const none = result('amr.positivity', 'specimen', [], { ...empty, rate: rate(0, 0, null) })
    expect(positivitySummary(none)).toBe('Whole period: no performed cultures.')
    expect(hasPositivityData(none)).toBe(false)
  })
})

describe('top organisms', () => {
  const TOP = result(
    'amr.top_organisms',
    'organism',
    [
      {
        key: 'ESCHERICHIA_COLI',
        label: 'Escherichia coli',
        firstDay: null,
        lastDay: null,
        value: { ...empty, count: 40 },
      },
      {
        key: 'KLEBSIELLA_PNEUMONIAE',
        label: 'Klebsiella pneumoniae',
        firstDay: null,
        lastDay: null,
        value: { ...empty, count: 22 },
      },
    ],
    { ...empty, count: 62 },
  )

  it('keeps the API’s organisms, names and order', () => {
    expect(topOrganismRows(TOP)).toEqual([
      { code: 'ESCHERICHIA_COLI', name: 'Escherichia coli', count: 40 },
      { code: 'KLEBSIELLA_PNEUMONIAE', name: 'Klebsiella pneumoniae', count: 22 },
    ])
  })

  it('sets the scientific part of a name in italics', () => {
    expect(organismParts('Klebsiella pneumoniae')).toEqual([
      { text: 'Klebsiella pneumoniae', italic: true },
    ])
    expect(organismParts('Enterobacter cloacae complex')).toEqual([
      { text: 'Enterobacter cloacae', italic: true },
      { text: ' complex', italic: false },
    ])
    expect(organismParts('Salmonella species')).toEqual([
      { text: 'Salmonella', italic: true },
      { text: ' species', italic: false },
    ])
    expect(organismParts('Streptococcus pyogenes (group A)')).toEqual([
      { text: 'Streptococcus pyogenes', italic: true },
      { text: ' (group A)', italic: false },
    ])
    expect(organismParts('Coagulase-negative staphylococci')).toEqual([
      { text: 'Coagulase-negative staphylococci', italic: false },
    ])
    expect(organismParts('Other organism (not on this list)')).toEqual([
      { text: 'Other organism (not on this list)', italic: false },
    ])
  })
})

import type { DatedValue } from '@/components/charts/lineChart'
import type { LeveyJenningsInput, QcReading } from '@/components/charts/leveyJenningsChart'
import type { PositivityPoint } from '@/components/charts/positivityChart'
import type { TurnaroundPoint } from '@/components/charts/turnaroundChart'
import { volumeComparison } from '@/components/charts/volumeChart'
import { addCalendarDays, resolveTimeRange } from '@/lib/timeRange'

/*
 * Synthetic, deterministic data for the chart examples on /dev/components.
 * No patients and no people: only counts, rates, turnaround times and QC
 * readings. "Today" is fixed at 16 Nov 2026 (12:00 Guyana time) so the
 * examples and screenshots do not change from day to day.
 */

export const EXAMPLE_NOW = new Date('2026-11-16T16:00:00Z')

/** Small seeded generator (mulberry32), so every render shows the same numbers. */
function random(seed: number): () => number {
  let state = seed >>> 0
  return () => {
    state = (state + 0x6d2b79f5) >>> 0
    let t = state
    t = Math.imul(t ^ (t >>> 15), t | 1)
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61)
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

const weekday = (date: string) => new Date(`${date}T12:00:00Z`).getUTCDay()

function dailyVolume(from: string, days: number, seed: number, level: number): DatedValue[] {
  const next = random(seed)
  return Array.from({ length: days }, (_, index) => {
    const date = addCalendarDays(from, index)
    const day = weekday(date)
    const base = day === 0 ? 12 : day === 6 ? 46 : level + index * 0.15
    const spread = day === 0 ? 4 : day === 6 ? 8 : 16
    return { date, value: Math.round(base + (next() - 0.5) * 2 * spread) }
  })
}

/**
 * Daily volume for a range and for the comparison window the volume chart
 * asks for (`volumeComparison`): the preceding 90 days for the 90-day range
 * (drawn weekly), the same weekdays 5 weeks earlier for the 30-day range.
 */
export const volumeRange = resolveTimeRange({ range: '90d' }, EXAMPLE_NOW)
const volumeComparison90 = volumeComparison(volumeRange.from, volumeRange.to)
export const dailyVolumeCurrent = dailyVolume(volumeRange.from, volumeRange.days, 11, 128)
export const dailyVolumePrevious = dailyVolume(volumeComparison90.from, volumeRange.days, 7, 118)

export const volumeRange30 = resolveTimeRange({ range: '30d' }, EXAMPLE_NOW)
const volumeComparison30 = volumeComparison(volumeRange30.from, volumeRange30.to)
export const dailyVolume30 = dailyVolume(volumeRange30.from, volumeRange30.days, 13, 136)
export const dailyVolume30Comparison = dailyVolume(
  volumeComparison30.from,
  volumeRange30.days,
  17,
  128,
)

/** Thirteen full weeks, Monday to Sunday, ending Sunday 15 Nov 2026. */
const FIRST_WEEK = '2026-08-17'
export const weeks = Array.from({ length: 13 }, (_, index) =>
  addCalendarDays(FIRST_WEEK, index * 7),
)
export const weeksLabel = { from: FIRST_WEEK, to: addCalendarDays(FIRST_WEEK, 13 * 7 - 1) }

export const weeklyVolume = (() => {
  const next = random(23)
  return weeks.map((week, index) => {
    const value = Math.round(690 + index * 6 + (next() - 0.5) * 80)
    // Week of 21 Sep: one day has no data, so its total is incomplete (hollow).
    return index === 5
      ? { category: week, value: Math.round((value * 6) / 7), incomplete: '6 of 7 days' }
      : { category: week, value }
  })
})()

/** 95% Wilson score interval (lab-qc-statistics); the API returns this in the app. */
function wilson(positives: number, n: number): { lower: number; upper: number } {
  const z = 1.96
  const p = positives / n
  const denominator = 1 + (z * z) / n
  const centre = (p + (z * z) / (2 * n)) / denominator
  const half = (z * Math.sqrt((p * (1 - p)) / n + (z * z) / (4 * n * n))) / denominator
  return { lower: Math.max(0, centre - half), upper: Math.min(1, centre + half) }
}

/**
 * Dengue NS1, 26 weeks from 18 May 2026: a low baseline, a seasonal rise from
 * September, two weeks with no tests (weeks starting 27 Jul and 10 Aug, so
 * the week of 3 Aug stands alone and shows its interval as a bar) and a few
 * weeks with fewer than 30 tests.
 */
const POSITIVITY_FIRST_WEEK = '2026-05-18'
const positivityTests = [
  42, 38, 24, 45, 40, 18, 44, 47, 41, 52, 0, 49, 0, 27, 58, 64, 71, 22, 83, 92, 104, 98, 117, 126,
  133, 141,
]
const positivityShare = [
  0.07, 0.08, 0.06, 0.09, 0.08, 0.1, 0.07, 0.09, 0.1, 0.08, 0, 0.11, 0.12, 0.15, 0.14, 0.17, 0.19,
  0.22, 0.24, 0.27, 0.29, 0.31, 0.33, 0.32, 0.35, 0.34,
]

export const positivityPoints: PositivityPoint[] = positivityTests.map((tests, index) => {
  const period = addCalendarDays(POSITIVITY_FIRST_WEEK, index * 7)
  if (tests === 0) {
    return { period, tests: 0, positives: 0, rate: null, lower: null, upper: null }
  }
  const positives = Math.round(tests * positivityShare[index])
  return { period, tests, positives, rate: positives / tests, ...wilson(positives, tests) }
})

export const positivityLabel = {
  from: POSITIVITY_FIRST_WEEK,
  to: addCalendarDays(POSITIVITY_FIRST_WEEK, positivityTests.length * 7 - 1),
}

/** Dengue NS1 results by outcome for the last 13 weeks of the positivity data. */
export const outcomeWeeks = positivityPoints.slice(-13)
export const outcomeSeries = (() => {
  const indeterminate = outcomeWeeks.map((point) => Math.round(point.tests * 0.02))
  return [
    {
      name: 'Negative',
      values: outcomeWeeks.map(
        (point, index) => point.tests - point.positives - indeterminate[index],
      ),
    },
    { name: 'Positive', values: outcomeWeeks.map((point) => point.positives) },
    // Week of 7 Sep: no Indeterminate count received, so that stack is incomplete (hollow).
    {
      name: 'Indeterminate',
      values: indeterminate.map((value, index) => (index === 3 ? null : value)),
    },
  ]
})()

/** Haematology/Chemistry turnaround (received to released), 13 weeks, in minutes. */
export const turnaroundPoints: TurnaroundPoint[] = (() => {
  const next = random(41)
  return weeks.map((period, index) => {
    const median = 300 - index * 4 + (next() - 0.5) * 50
    return {
      period,
      results: Math.round(650 + (next() - 0.5) * 90),
      medianMinutes: median,
      p90Minutes: median * 2.3 + (next() - 0.5) * 80,
    }
  })
})()

/*
 * Glucose level 2 QC, one reading a day at 07:30 Guyana time from 28 Sep 2026.
 * z-scores are planted; values = target mean + z × SD. Planted problems:
 * 1-3s on run 12; a 2-2s pair on runs 18 and 19 (the first is a 1-2s warning);
 * a shift above the mean on runs 24–33 (4-1s on run 29, 10x on run 33);
 * a lot change on run 41 (GLU-L2-2611 to GLU-L2-2612, new targets).
 */
const LOT_1 = { lot: 'GLU-L2-2611', mean: 15.0, sd: 0.4 }
const LOT_2 = { lot: 'GLU-L2-2612', mean: 15.3, sd: 0.42 }
const Z_LOT_1 = [
  0.3, -0.6, 0.9, -1.1, 0.2, 0.7, -0.4, 1.2, -0.8, 0.1, -0.3, 3.3, -0.5, 0.4, -1.3, 0.6, -0.2, 2.3,
  2.4, -0.7, 0.5, -0.9, -0.1, 0.6, 0.9, 1.3, 1.5, 1.2, 1.6, 0.8, 1.1, 0.7, 0.9, -0.4, 0.3, -1.0,
  0.5, -0.6, 0.2, -0.3,
]
const Z_LOT_2 = [0.4, -0.5, 0.8, -0.2, 1.4, -0.9, 0.3, -1.6, 0.6, -0.1]
const PLANTED_RULES: Readonly<Record<number, readonly string[]>> = {
  11: ['1-2s', '1-3s'],
  17: ['1-2s'],
  18: ['1-2s', '2-2s'],
  28: ['4-1s'],
  32: ['10x'],
}
const QC_FIRST_DAY = '2026-09-28'

const qcReadings: QcReading[] = [
  ...Z_LOT_1.map((z) => ({ z, lot: LOT_1 })),
  ...Z_LOT_2.map((z) => ({ z, lot: LOT_2 })),
].map(({ z, lot }, index) => ({
  id: `qc-${index + 1}`,
  measuredAt: `${addCalendarDays(QC_FIRST_DAY, index)}T11:30:00Z`,
  value: Math.round((lot.mean + z * lot.sd) * 100) / 100,
  lot: lot.lot,
  rules: PLANTED_RULES[index] ?? [],
}))

export const glucoseLevel2: LeveyJenningsInput = {
  analyte: 'Glucose',
  levelName: 'Level 2',
  unit: 'mmol/L',
  decimals: 1,
  lots: [LOT_1, LOT_2],
  readings: qcReadings,
}

export const qcLabel = {
  from: QC_FIRST_DAY,
  to: addCalendarDays(QC_FIRST_DAY, qcReadings.length - 1),
}

/** The 30-day window behind the KPI examples: 18 Oct – 16 Nov 2026, vs 18 Sep – 17 Oct. */
export const kpiRange = resolveTimeRange({ range: '30d' }, EXAMPLE_NOW)

import type { LineSeriesOption } from 'echarts/charts'

import type { AmrOrganismCounts, AmrOrganismsResult } from '@/api/amr'
import {
  axisTitle,
  categoryAxis,
  formatValue,
  GRID,
  hoveredIndex,
  LEGEND,
  tooltipHtml,
  valueAxis,
  type ChartSpec,
} from '@/components/charts/chartSpec'
import { CHART_PALETTE } from '@/components/charts/chartTokens'
import { formatNumber, inPeriod } from '@/lib/format'

import { monthLabel } from './amrChartSpecs'
import type { SpecimenValue } from './amrSearch'
import { emptyHint } from './amrView'

/*
 * The organisms of the Microbiology dashboard (plan S3b.15), as pure
 * functions of `GET /metrics/amr.organisms`, so every case is tested without
 * drawing:
 * - the top-organisms table: one row per organism with a first isolate under
 *   "All specimens", "Blood" or "Urine", the counts line from the answer's
 *   `total`, and the empty texts;
 * - the organisms-over-time chart: the API's top five for the chosen
 *   specimen, by month, part months hollow and dashed.
 * Every figure is the API's count; nothing is added up or derived here, and
 * only organisms are ranked: no antibiotic is named, ranked or recommended
 * (D51).
 */

/** The specimen tabs of the chart, in order. */
export const SPECIMEN_TABS: readonly { value: SpecimenValue; label: string }[] = [
  { value: 'all', label: 'All specimens' },
  { value: 'blood', label: 'Blood' },
  { value: 'urine', label: 'Urine' },
]

/** The specimen as a title says it: "Organisms by month, blood, …". */
const SPECIMEN_WORDS: Readonly<Record<SpecimenValue, string>> = {
  all: 'all specimens',
  blood: 'blood',
  urine: 'urine',
}

/** Where the organisms were isolated, for the "Only N organisms" line. */
const ISOLATED_FROM: Readonly<Record<SpecimenValue, string>> = {
  all: 'across all specimens',
  blood: 'from blood',
  urine: 'from urine',
}

export const ORGANISM_TREND_HEADING = 'Organisms over time'

export const ORGANISM_TREND_DESCRIPTION =
  'The five organisms with the most first isolates in the period, by month. Each month counts a patient once per organism (on the Blood and Urine tabs, once per organism in that specimen), so a month’s count does not depend on the range chosen. Counts, not rates: they also rise and fall with the number of cultures sent.'

/** Under the chart whenever it is drawn, whatever the range, so the panel keeps its height. */
export const PART_MONTH_NOTE =
  'Part months cover fewer days, and the latest days can still rise as cultures are finished.'

/** A trend needs this many calendar months (any 90 days touch at least three). */
export const MIN_TREND_MONTHS = 3

export const NEEDS_THREE_MONTHS =
  'A trend needs at least three calendar months. Choose 90 days or longer.'

/**
 * The note under the table, whenever it lists rows: what is counted, and why the specimen
 * columns can add up to more than "All specimens" (S3b.15 UI review: moved out of the counts
 * line, which took five lines at 1366×768 above the table).
 */
export const ORGANISM_COUNTS_NOTE =
  'Each patient’s first isolate of an organism in the period. Blood, urine and other specimens are each counted on their own, so together they can be more than all specimens.'

/** After the note under the table, when a listed row has 0 under "All specimens" (one facility only). */
export const ZERO_UNDER_ALL =
  'A 0 under All specimens means those patients’ first isolate of the organism was at another facility.'

/**
 * Marker shapes in rank order, a second cue beside the colour (palette 1 to 5); each has an
 * `empty…` form for part months. Every shape is centred on its value; the fifth is the
 * triangle turned upside down (`ORGANISM_SYMBOL_ROTATIONS`), not ECharts' `arrow`, which is
 * anchored at its tip and so hangs below its value and below its legend line.
 */
export const ORGANISM_SYMBOLS = ['circle', 'rect', 'triangle', 'diamond', 'triangle'] as const

/**
 * The marker rotation in degrees per rank (ECharts `symbolRotate`), set on every series of the
 * organism (solid, leading and trailing dashed) so the hollow part-month form and the legend
 * icon (which inherits the series' rotation) turn with it; undefined for no rotation.
 */
export const ORGANISM_SYMBOL_ROTATIONS = [undefined, undefined, undefined, undefined, 180] as const

/** The chart's one note line ("Only 3 organisms …"), reserved whether shown or not. */
export const ORGANISM_NOTE_LINES = 1

/** "1 first isolate", "1,234 first isolates". */
export function firstIsolates(count: number): string {
  return `${formatNumber(count)} first ${count === 1 ? 'isolate' : 'isolates'}`
}

export const organismTrendTitle = (specimen: SpecimenValue, facility: string) =>
  `Organisms by month, ${SPECIMEN_WORDS[specimen]}, ${facility}`

/** One row of the top-organisms table: the API's period counts. */
export interface OrganismTableRow {
  code: string
  name: string
  all: number
  blood: number
  urine: number
}

export type OrganismSortKey = 'name' | 'all' | 'blood' | 'urine'

/**
 * The table's rows, in the API's order (all specimens, then name, then code): only organisms
 * with a first isolate under "All specimens", "Blood" or "Urine". An organism counted only under
 * other specimens, or only in some month, stays in the answer and has no row.
 */
export function organismTableRows(result: AmrOrganismsResult): OrganismTableRow[] {
  return result.organisms
    .filter(
      (organism) => organism.total.all > 0 || organism.total.blood > 0 || organism.total.urine > 0,
    )
    .map((organism) => ({
      code: organism.code,
      name: organism.name,
      all: organism.total.all,
      blood: organism.total.blood,
      urine: organism.total.urine,
    }))
}

/**
 * The rows in the order chosen: the API's for all specimens, most first; otherwise by the
 * column, ties by name (en-GB).
 */
export function sortOrganismRows(
  rows: readonly OrganismTableRow[],
  key: OrganismSortKey,
  direction: 'ascending' | 'descending',
): OrganismTableRow[] {
  if (key === 'all' && direction === 'descending') return [...rows]
  const sign = direction === 'ascending' ? 1 : -1
  const byName = (a: OrganismTableRow, b: OrganismTableRow) => a.name.localeCompare(b.name, 'en-GB')
  return [...rows].sort((a, b) =>
    key === 'name' ? sign * byName(a, b) : sign * (a[key] - b[key]) || byName(a, b),
  )
}

/**
 * The line above the table, every figure from the answer's `total` (never from the rows):
 * "1,234 first isolates of 18 organisms across all specimens; blood 300, urine 700, other
 * specimens 234." "18 organisms" counts the organisms with an all-specimens count. What the
 * figures count is said once under the table (ORGANISM_COUNTS_NOTE).
 */
export function organismCountsLine(result: AmrOrganismsResult): string {
  const { all, blood, urine, other } = result.total
  const organisms = result.organisms.filter((organism) => organism.total.all > 0).length
  return (
    `${firstIsolates(all)} of ${formatNumber(organisms)} ` +
    `${organisms === 1 ? 'organism' : 'organisms'} across all specimens; ` +
    `blood ${formatNumber(blood)}, urine ${formatNumber(urine)}, ` +
    `other specimens ${formatNumber(other)}.`
  )
}

/** A listed row shows 0 under "All specimens" (possible only with a facility chosen). */
export function hasZeroUnderAll(rows: readonly OrganismTableRow[]): boolean {
  return rows.some((row) => row.all === 0)
}

/**
 * The table's text when it lists no row: as before when there is nothing under other specimens
 * either; otherwise it says how many first isolates other specimens hold (one facility only).
 */
export function organismTableEmptyText(result: AmrOrganismsResult, dateRange: string): string {
  const other = result.total.other
  if (other === 0) {
    return `No organisms isolated ${inPeriod(dateRange)}. ${emptyHint(result.facility != null)}`
  }
  return `No first isolates across all specimens, from blood or from urine ${inPeriod(dateRange)}; other specimens: ${firstIsolates(other)}. Choose another time range or facility.`
}

/** The organisms the chart draws for the specimen: the API's top five, in its order. */
export function trendOrganisms(
  result: AmrOrganismsResult,
  specimen: SpecimenValue,
): AmrOrganismCounts[] {
  return result.topFive[specimen].flatMap((code) => {
    const organism = result.organisms.find((entry) => entry.code === code)
    return organism ? [organism] : []
  })
}

/** The chart is drawn: three calendar months or more, and an organism to draw. */
export function canDrawTrend(result: AmrOrganismsResult, specimen: SpecimenValue): boolean {
  return result.months.length >= MIN_TREND_MONTHS && result.topFive[specimen].length > 0
}

/**
 * What the panel says instead of the chart: the three-month text for a short range; otherwise,
 * with no organism to draw (`topFive` for the tab empty, never decided from the month totals),
 * the tab's own text.
 */
export function organismTrendEmptyText(
  result: AmrOrganismsResult,
  specimen: SpecimenValue,
  dateRange: string,
): string {
  if (result.months.length < MIN_TREND_MONTHS) return NEEDS_THREE_MONTHS
  if (specimen !== 'all') {
    return `No first isolates from ${specimen} ${inPeriod(dateRange)}. ${emptyHint(result.facility != null)}`
  }
  if (organismTableRows(result).length === 0) return organismTableEmptyText(result, dateRange)
  return `No organism’s first isolate across all specimens was at this facility ${inPeriod(dateRange)}. Choose the Blood or Urine tab.`
}

/** "Only 3 organisms were isolated from blood in the period."; null with five (or none). */
export function fewOrganismsNote(count: number, specimen: SpecimenValue): string | null {
  if (count === 0 || count >= 5) return null
  const were = count === 1 ? 'organism was' : 'organisms were'
  return `Only ${formatNumber(count)} ${were} isolated ${ISOLATED_FROM[specimen]} in the period.`
}

/** The hollow form of a marker shape: `emptyCircle`, `emptyRect`, … */
export const hollow = (symbol: string) => `empty${symbol.charAt(0).toUpperCase()}${symbol.slice(1)}`

/**
 * Organisms by month (plan S3b.15): one line per organism of the specimen's top five, by the
 * per-month counts, zero months as 0. Part months (cut at the range's start or end) have hollow
 * markers and dashed segments. ECharts cannot dash part of a series, so each organism is up to
 * three series of the same name: the solid one first (complete months only, filled markers, so
 * the legend's icon is solid), then a leading dashed one (the first month and the one after it)
 * and a trailing dashed one (the month before the last and the last). In a dashed series the
 * complete neighbour has no marker of its own, so it keeps the solid series' filled one, and no
 * dashed segment lies over a solid one. The tooltip and the table come from the month index,
 * so each organism is listed once.
 */
export function organismTrendSpec(result: AmrOrganismsResult, specimen: SpecimenValue): ChartSpec {
  const months = result.months
  const labels = months.map(monthLabel)
  const organisms = trendOrganisms(result, specimen)
  const count = (organism: AmrOrganismCounts, index: number) =>
    organism.byMonth[index]?.[specimen] ?? 0
  const last = months.length - 1
  const firstPartial = months.length > 1 && (labels[0]?.partial ?? false)
  const lastPartial = months.length > 1 && (labels[last]?.partial ?? false)

  const series: LineSeriesOption[] = organisms.flatMap((organism, rank) => {
    const colour = CHART_PALETTE[rank]!
    const symbol = ORGANISM_SYMBOLS[rank]!
    const rotation = ORGANISM_SYMBOL_ROTATIONS[rank]
    const base = {
      name: organism.name,
      type: 'line' as const,
      color: colour,
      itemStyle: { color: colour },
      symbol,
      ...(rotation === undefined ? {} : { symbolRotate: rotation }),
      symbolSize: 8,
      showSymbol: true,
      smooth: false,
      connectNulls: false,
    }
    const solid: LineSeriesOption = {
      ...base,
      id: `${organism.code}:solid`,
      data: months.map((_, index) => (labels[index]!.partial ? null : count(organism, index))),
      lineStyle: { color: colour, width: 2, type: 'solid' },
      z: 3,
    }
    const dashed = (part: 'leading' | 'trailing', from: number): LineSeriesOption => ({
      ...base,
      id: `${organism.code}:${part}`,
      data: months.map((_, index) => {
        if (index !== from && index !== from + 1) return null
        const value = count(organism, index)
        return labels[index]!.partial
          ? { value, symbol: hollow(symbol) }
          : { value, symbol: 'none' }
      }),
      lineStyle: { color: colour, width: 2, type: 'dashed' },
      z: 2,
    })
    const list = [solid]
    if (firstPartial) list.push(dashed('leading', 0))
    if (lastPartial) list.push(dashed('trailing', last - 1))
    return list
  })

  const few = fewOrganismsNote(organisms.length, specimen)
  return {
    option: {
      legend: { ...LEGEND, data: organisms.map((organism) => organism.name) },
      grid: { ...GRID },
      tooltip: {
        trigger: 'axis',
        formatter: (params: unknown) => {
          const index = hoveredIndex(params)
          const label = labels[index]
          if (!label) return ''
          return tooltipHtml(
            label.long,
            organisms.map(
              (organism) => `${organism.name}: ${firstIsolates(count(organism, index))}`,
            ),
          )
        },
      },
      xAxis: {
        ...categoryAxis(
          'category',
          labels.map((label) => label.tick),
          { name: 'Month' },
        ),
        // Room for the two-line month labels; every month named.
        nameGap: 48,
        axisLabel: { interval: 0, hideOverlap: false },
      },
      yAxis: valueAxis(axisTitle('First isolates', 'count'), { min: 0, minInterval: 1 }),
      series,
    },
    table: {
      // Headers wrap: five long organism names beside the month must fit 1366×768 without
      // scrolling sideways (S3b.15 UI review).
      columns: [
        { label: 'Month', wrapHeader: true },
        ...organisms.map((organism) => ({
          label: organism.name,
          numeric: true,
          wrapHeader: true,
        })),
      ],
      rows: months.map((_, index) => [
        labels[index]!.long,
        ...organisms.map((organism) => formatValue(count(organism, index), 'count')),
      ]),
    },
    notes: few ? [few] : [],
    reservedNoteLines: ORGANISM_NOTE_LINES,
    footnotes: [PART_MONTH_NOTE],
  }
}

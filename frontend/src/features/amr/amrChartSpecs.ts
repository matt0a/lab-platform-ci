import type { BarSeriesOption } from 'echarts/charts'
import type { XAXisComponentOption, YAXisComponentOption } from 'echarts'

import type { AmrMetricResult, AmrPhenotypeShare, AmrPoint } from '@/api/amr'
import {
  axisTitle,
  barLegendItem,
  categoryAxis,
  formatValue,
  GRID,
  hoveredIndex,
  LEGEND,
  NO_VALUE,
  tickLabel,
  tooltipHtml,
  valueAxis,
  type ChartSpec,
} from '@/components/charts/chartSpec'
import { CHART_PALETTE, CHART_TOKENS } from '@/components/charts/chartTokens'
import { rateBarChart, type RateBar } from '@/components/charts/rateBarChart'
import { formatNumber, formatPercent } from '@/lib/format'
import { MAX_CUSTOM_DAYS } from '@/lib/timeRange'

import { TOO_FEW_ISOLATES } from './amrView'

/*
 * The charts of the Microbiology dashboard (plan S3b.9c, D65), as pure
 * functions of the API's answers (S3b.9a), so every case is tested without
 * drawing:
 * - priority resistance (ESBL, CRE, MRSA) by month and by facility: the
 *   counts behind each share (screened isolates and those with the
 *   phenotype) are always drawn; a share is printed only where the API gives
 *   one (30 or more screened), and the others say "Too few isolates" in the
 *   tooltip and the table, never 0% and never a gap. Part months (cut at the
 *   range's edges) are named as such on the axis, in the tooltip and the table;
 * - culture positivity by specimen group, with the API's Wilson intervals;
 * - the top organisms (first isolates), for a table.
 * Nothing here works out a share or a rate: every percentage is the API's.
 * Figures only: no antibiotic is named, ranked or recommended (D51).
 */

export type Phenotype = AmrPhenotypeShare['phenotype']

/** The priority phenotypes, in the order of the tiles. */
export const PHENOTYPES: readonly Phenotype[] = ['ESBL', 'CRE', 'MRSA']

/** A resistance chart's grouping (the API's `groupBy`). */
export type ResistanceGrouping = 'month' | 'facility'

const MONTHS = [
  'Jan',
  'Feb',
  'Mar',
  'Apr',
  'May',
  'Jun',
  'Jul',
  'Aug',
  'Sep',
  'Oct',
  'Nov',
  'Dec',
] as const

/** A month bucket as the chart names it. */
export interface MonthLabel {
  /**
   * Axis label, on two lines with the year under the month: "Oct" over
   * "2026", "1–8 Dec" over "2026" (browser review, round 3).
   */
  tick: string
  /** Tooltip and table: "Oct 2026", "1–8 Dec 2026 (part month)". */
  long: string
  /** The month is cut at an edge of the range. */
  partial: boolean
}

/** Days in a calendar month (month 1–12). */
const daysInMonth = (year: number, month: number) => new Date(Date.UTC(year, month, 0)).getUTCDate()

/**
 * A month of the series by the days the API says it covers (`firstDay`,
 * `lastDay`): a whole month is "Oct 2026"; a month cut at the range's start
 * or end is named by its days, "1–8 Dec 2026 (part month)" in the tooltip and
 * table, so its lower counts never read as a fall. On the axis the label is
 * two short lines, the month (or its days) over the year: "Oct" / "2026",
 * "1–22 Nov" / "2026" (browser review, round 3: the widest line, "21–30 Sep",
 * stays narrower than a month's room on a 13-month range at 1366 px, so no
 * labels touch; the key line says part months cover fewer days). The year is
 * always there, so the same month at both ends of a long range never reads
 * alike.
 */
export function monthLabel(point: Pick<AmrPoint, 'key' | 'firstDay' | 'lastDay'>): MonthLabel {
  const [year, month] = (point.firstDay ?? point.key).split('-').map(Number) as [number, number]
  const length = daysInMonth(year, month)
  const first = point.firstDay ? Number(point.firstDay.slice(8, 10)) : 1
  const last = point.lastDay ? Number(point.lastDay.slice(8, 10)) : length
  const name = MONTHS[month - 1]
  if (first === 1 && last === length) {
    return { tick: `${name}\n${year}`, long: `${name} ${year}`, partial: false }
  }
  const days = first === last ? `${first}` : `${first}–${last}`
  return {
    tick: `${days} ${name}\n${year}`,
    long: `${days} ${name} ${year} (part month)`,
    partial: true,
  }
}

/** One month or facility of a resistance chart, for one phenotype. */
export interface ResistanceCell {
  key: string
  /** Axis label. */
  tick: string
  /** Tooltip and table label. */
  label: string
  /** A part month. */
  partial: boolean
  resistant: number
  screened: number
  notScreened: number
  /** The API's share (0–1); null with too few isolates (never one worked out here). */
  share: number | null
  lower: number | null
  upper: number | null
}

/** The API's figure for one phenotype in a value, if it lists it. */
export function phenotypeOf(
  phenotypes: readonly AmrPhenotypeShare[] | null | undefined,
  phenotype: Phenotype,
): AmrPhenotypeShare | undefined {
  return phenotypes?.find((entry) => entry.phenotype === phenotype)
}

/** The share only when the API gives one: "Too few isolates" otherwise (as on the tiles). */
const givenShare = (entry: AmrPhenotypeShare | undefined): number | null =>
  entry && !entry.tooFewIsolates && entry.share != null ? entry.share : null

/** The API gives a share for the phenotype over the whole period (the tile shows it). */
export function wholeShareGiven(result: AmrMetricResult, phenotype: Phenotype): boolean {
  return givenShare(phenotypeOf(result.value.phenotypes, phenotype)) != null
}

/** The cells of `amr.priority_resistance` grouped by month or facility, for one phenotype. */
export function resistanceCells(result: AmrMetricResult, phenotype: Phenotype): ResistanceCell[] {
  const monthly = result.groupBy === 'month'
  return result.series.map((point) => {
    const entry = phenotypeOf(point.value.phenotypes, phenotype)
    const name = monthly
      ? monthLabel(point)
      : { tick: point.label ?? point.key, long: point.label ?? point.key, partial: false }
    const share = givenShare(entry)
    return {
      key: point.key,
      tick: name.tick,
      label: name.long,
      partial: name.partial,
      resistant: entry?.resistant ?? 0,
      screened: entry?.screened ?? 0,
      notScreened: entry?.notScreened ?? 0,
      share,
      lower: share == null ? null : (entry?.lower ?? null),
      upper: share == null ? null : (entry?.upper ?? null),
    }
  })
}

/** There is something to draw: some first isolate the phenotype applies to, screened or not. */
export function hasResistanceData(result: AmrMetricResult, phenotype: Phenotype): boolean {
  const whole = phenotypeOf(result.value.phenotypes, phenotype)
  if (whole && whole.screened + whole.notScreened > 0) return true
  return resistanceCells(result, phenotype).some((cell) => cell.screened + cell.notScreened > 0)
}

const percentText = (proportion: number) => formatPercent(proportion)

const intervalText = (lower: number | null, upper: number | null) =>
  lower != null && upper != null ? `${percentText(lower)} to ${percentText(upper)}` : NO_VALUE

const isolates = (count: number) => (count === 1 ? 'isolate' : 'isolates')

/**
 * The whole period in words, from the API's value: "Whole period: ESBL
 * detected in 11 of 35 screened isolates (31.4%; 95% confidence interval
 * 20.1% to 45.0%); 4 not screened."
 */
export function resistanceSummary(
  phenotype: Phenotype,
  whole: AmrPhenotypeShare | undefined,
): string {
  const screened = whole?.screened ?? 0
  const notScreened = whole?.notScreened ?? 0
  if (screened === 0) {
    return notScreened === 0
      ? `Whole period: no isolates to screen for ${phenotype}.`
      : `Whole period: no screened isolates; ${formatNumber(notScreened)} not screened.`
  }
  const share = givenShare(whole)
  const shareText =
    share == null
      ? `${TOO_FEW_ISOLATES.toLowerCase()} for a share`
      : `${percentText(share)}; 95% confidence interval ${intervalText(whole!.lower, whole!.upper)}`
  return `Whole period: ${phenotype} detected in ${formatNumber(whole!.resistant)} of ${formatNumber(screened)} screened ${isolates(screened)} (${shareText}); ${formatNumber(notScreened)} not screened.`
}

/**
 * What the shares on a resistance chart mean, in one line, with a word on
 * part months: "Percentages on the ESBL detected bars: share of screened
 * isolates (given from 30); other months: counts only. Part months cover
 * fewer days." With no share at all: "Counts only: no month has 30 screened
 * isolates for a share (“Too few isolates” in the table)."
 */
export function resistanceKey(
  phenotype: Phenotype,
  horizontal: boolean,
  cells: readonly Pick<ResistanceCell, 'share' | 'partial'>[],
): string {
  const noun = horizontal ? 'facility' : 'month'
  const anyShare = cells.some((cell) => cell.share != null)
  const anyWithout = cells.some((cell) => cell.share == null)
  // The share sits on the "detected" bar (browser review, S3b.9c): the note names that bar.
  const on = `Percentages on the ${detectedName(phenotype)} bars: share of screened isolates`
  const shares = !anyShare
    ? `Counts only: no ${noun} has 30 screened isolates for a share (“${TOO_FEW_ISOLATES}” in the table).`
    : anyWithout
      ? `${on} (given from 30); other ${noun === 'month' ? 'months' : 'facilities'}: counts only.`
      : `${on}.`
  return cells.some((cell) => cell.partial) ? `${shares} Part months cover fewer days.` : shares
}

/**
 * Note lines a resistance chart takes: always two (the whole period, then the
 * key), each one line at 1366×768, so its frame reserves two before its
 * figures arrive and nothing below moves (browser review, S3b.9c).
 */
export const RESISTANCE_NOTE_LINES = 2

/**
 * Note lines the positivity chart may take, in its worst case: the
 * whole-period line (two lines in the half-width card at 1366×768) and the
 * three notes of the rate bars (the interval, hollow bars below 30, a
 * specimen with none performed), one line each. Reserved before its figures
 * arrive and kept while drawn, so it never grows (browser review, S3b.9c).
 */
export const POSITIVITY_NOTE_LINES = 5

/*
 * The top organisms card (browser review, S3b.9c, round 3), the same in
 * every state. From 1280 px (two columns) it is a stretched grid item with
 * `position: relative` and its content `absolute inset-0`: content out of
 * flow adds nothing to the row's height, so the positivity card beside it
 * sets the row and the organisms card takes exactly that height; at least
 * 18rem, should the positivity card be short (a failure message). Below
 * 1280 px (one column) the content is in flow and the table at most 24rem.
 * The table area takes what is left of the card (`flex-1 min-h-0`) and
 * scrolls under its sticky header. While the positivity card's data table is
 * open, the organisms card sits alone in the next row and takes the
 * one-column layout from 1280 px too (AmrCharts' LOWER_ROW, S3.6).
 */
export const ORGANISMS_CARD =
  'relative m-0 min-w-0 overflow-hidden rounded-md border border-border bg-surface xl:min-h-72'
export const ORGANISMS_CONTENT = 'flex flex-col gap-3 p-4 xl:absolute xl:inset-0'
export const TOP_ORGANISMS_TABLE_AREA = 'min-h-0 flex-1 overflow-auto max-xl:max-h-96'

export const SCREENED_NAME = 'Screened isolates'

/** The series of isolates with the phenotype: "ESBL detected". */
export const detectedName = (phenotype: Phenotype) => `${phenotype} detected`

const BAR_MAX_WIDTH = 32

/**
 * The gap between a cell's two bars, as a share of a bar's width: wide
 * enough that a share label on the "detected" bar never reaches the
 * screened bar beside it (browser review, S3b.9c). Its label is at most
 * "100.0%" (about 40 px wide and LABEL_LINE_HEIGHT high with its padding):
 * vertical bars of at least 20 px (13 months at 1366 px give about 22) and
 * horizontal bars of at least 6 px (13 facilities give about 6) keep it
 * clear of the neighbour, with half the label beyond each side of its bar.
 */
export const BAR_GAP = '60%'

/** The share label's line height (px): no taller than it must be, so it stays clear of the neighbour. */
export const LABEL_LINE_HEIGHT = 14

export interface ResistanceChartInput {
  phenotype: Phenotype
  grouping: ResistanceGrouping
  cells: readonly ResistanceCell[]
  /** The API's value over the whole period, for the summary line. */
  whole: AmrPhenotypeShare | undefined
}

/**
 * Priority resistance by month (vertical bars) or by facility (horizontal
 * bars, facility names in the API's order): per cell, the screened isolates
 * (palette 1) and those with the phenotype (palette 2) side by side, both
 * always drawn, zeros included. The API's share is printed at the end of the
 * "detected" bar where it gives one, clear of the screened bar; elsewhere the
 * tooltip and the table say "Too few isolates". Isolates not screened are in
 * the tooltip and table.
 */
export function resistanceChart(input: ResistanceChartInput): ChartSpec {
  const { phenotype, grouping, cells, whole } = input
  const horizontal = grouping === 'facility'
  const detected = detectedName(phenotype)
  const shareName = `Share with ${phenotype}`

  const screenedSeries: BarSeriesOption = {
    name: SCREENED_NAME,
    type: 'bar',
    data: cells.map((cell) => cell.screened),
    color: CHART_PALETTE[0],
    itemStyle: { color: CHART_PALETTE[0], borderRadius: 0 },
    barMaxWidth: BAR_MAX_WIDTH,
    barGap: BAR_GAP,
  }
  // The share is printed at the end of the "detected" bar, the count it is the share of
  // (browser review, S3b.9c), on the surface colour; the bar gap keeps it clear of the
  // screened bar beside it (round 2: a label box must never notch another bar).
  const detectedSeries: BarSeriesOption = {
    name: detected,
    type: 'bar',
    data: cells.map((cell) =>
      cell.share == null
        ? cell.resistant
        : {
            value: cell.resistant,
            label: {
              show: true,
              position: horizontal ? 'right' : 'top',
              formatter: percentText(cell.share),
              color: CHART_TOKENS.text,
              backgroundColor: CHART_TOKENS.surface,
              padding: [0, 2],
              lineHeight: LABEL_LINE_HEIGHT,
            },
          },
    ),
    color: CHART_PALETTE[1],
    itemStyle: { color: CHART_PALETTE[1], borderRadius: 0 },
    barMaxWidth: BAR_MAX_WIDTH,
    barGap: BAR_GAP,
  }

  const shareLine = (cell: ResistanceCell) =>
    cell.share == null
      ? `${shareName}: ${TOO_FEW_ISOLATES.toLowerCase()} (fewer than 30 screened)`
      : `${shareName}: ${percentText(cell.share)} (95% confidence interval ${intervalText(cell.lower, cell.upper)})`

  // Two short lines at most, so the drawing stays in view at 1366×768 (review round 1).
  const notes = [resistanceSummary(phenotype, whole), resistanceKey(phenotype, horizontal, cells)]

  const ticks = cells.map((cell) => cell.tick)
  const countAxisName = axisTitle('Isolates', 'count')
  let xAxis: XAXisComponentOption
  let yAxis: YAXisComponentOption
  if (horizontal) {
    xAxis = {
      type: 'value',
      name: countAxisName,
      nameLocation: 'middle',
      nameGap: 32,
      min: 0,
      minInterval: 1,
      axisLabel: { formatter: (value: number) => tickLabel(value) },
    }
    // Facilities top to bottom in the API's order; every name shown.
    yAxis = { type: 'category', data: ticks, inverse: true, axisLabel: { interval: 0 } }
  } else {
    xAxis = {
      ...categoryAxis('category', ticks, { name: 'Month' }),
      // Every month named, part months on two lines.
      // Room for the two-line month labels.
      nameGap: 48,
      axisLabel: { interval: 0, hideOverlap: false },
    }
    yAxis = valueAxis(countAxisName, { min: 0, minInterval: 1 })
  }

  return {
    option: {
      legend: {
        ...LEGEND,
        data: [barLegendItem(SCREENED_NAME), barLegendItem(detected)],
      },
      // Room for the share printed beside the longest bar.
      grid: horizontal ? { ...GRID, top: 40, right: 64 } : { ...GRID },
      tooltip: {
        trigger: 'axis',
        formatter: (params: unknown) => {
          const cell = cells[hoveredIndex(params)]
          if (!cell) return ''
          return tooltipHtml(cell.label, [
            `${SCREENED_NAME}: ${formatValue(cell.screened, 'count')}`,
            `${detected}: ${formatValue(cell.resistant, 'count')}`,
            `Not screened: ${formatValue(cell.notScreened, 'count')}`,
            shareLine(cell),
          ])
        },
      },
      xAxis,
      yAxis,
      series: [screenedSeries, detectedSeries],
    },
    table: {
      // The figures' headers may wrap before their unit, so the table fits 1366×768 without
      // scrolling sideways (S3.6 browser review).
      columns: [
        { label: horizontal ? 'Facility' : 'Month' },
        { label: axisTitle(SCREENED_NAME, 'count'), numeric: true, wrapHeader: true },
        { label: axisTitle(detected, 'count'), numeric: true, wrapHeader: true },
        { label: axisTitle('Not screened', 'count'), numeric: true, wrapHeader: true },
        { label: axisTitle(shareName, '%'), numeric: true, wrapHeader: true },
        { label: '95% confidence interval (%)', numeric: true, wrapHeader: true },
      ],
      rows: cells.map((cell) => [
        cell.label,
        formatValue(cell.screened, 'count'),
        formatValue(cell.resistant, 'count'),
        formatValue(cell.notScreened, 'count'),
        cell.share == null ? TOO_FEW_ISOLATES : percentText(cell.share),
        intervalText(cell.lower, cell.upper),
      ]),
    },
    notes,
    reservedNoteLines: RESISTANCE_NOTE_LINES,
  }
}

/** A resistance chart from the API's answer. */
export function resistanceSpec(result: AmrMetricResult, phenotype: Phenotype): ChartSpec {
  return resistanceChart({
    phenotype,
    grouping: result.groupBy === 'facility' ? 'facility' : 'month',
    cells: resistanceCells(result, phenotype),
    whole: phenotypeOf(result.value.phenotypes, phenotype),
  })
}

/**
 * Within this many days of the longest custom range, a longer one is not
 * suggested: it would add too little (review round 1).
 */
export const NEAR_LONGEST_DAYS = 7

/** A month or facility of the hint: its counts and the API's share. */
export type HintCell = Pick<ResistanceCell, 'share' | 'screened' | 'notScreened'>

export interface ShareHintInput {
  /** The month chart's cells for the phenotype shown, in order. */
  months: readonly HintCell[]
  /** The facility chart's cells (one when a facility is chosen). */
  facilities: readonly HintCell[]
  /** The range's length (the API's). */
  rangeDays: number
  /** The API gives a share for the whole period (shown on the tile). */
  wholeShareGiven: boolean
  /** One facility is chosen (not all facilities). */
  facilityChosen: boolean
}

const hasIsolates = (cell: HintCell) => cell.screened + cell.notScreened > 0

/** More than half of the cells with isolates have no share; false with none at all. */
function mostlyWithoutShare(cells: readonly HintCell[]): boolean {
  const withIsolates = cells.filter(hasIsolates)
  const without = withIsolates.filter((cell) => cell.share == null).length
  return withIsolates.length > 0 && without * 2 > withIsolates.length
}

/**
 * Shown above the resistance charts (in a slot of its own, kept whether or
 * not it shows) when more than half of the months and facilities with
 * isolates on screen have no share (D65; review round 1: a facility with no
 * isolates is not counted, the API lists every active one). With one
 * facility chosen only its months count (its own whole-period share is on
 * the tile). It says only what is true for the tab on screen (browser
 * review, S3b.9c):
 * - the first sentence names what mostly lacks a share: "most months and
 *   facilities", "most facilities" or "most months";
 * - a longer range can give shares for more facilities (all facilities
 *   shown, one with isolates has none) and for the whole period (the API
 *   gives none), never for a month (a month holds the same days whatever the
 *   range). The page cannot know where the data starts (the AMR API gives no
 *   first day, and no request is added for one), so the advice is
 *   conditional: "If there are earlier figures, a longer range can give …";
 *   it is left out when the data visibly starts inside the range (the first
 *   month shown has no isolates and a later one has), within a week of the
 *   longest range, and never suggests a range shorter than the current one
 *   (90 days below 90, else a longer custom range up to 366 days);
 * - with one facility chosen and no share for its whole period: "All
 *   facilities together may give a share: show all facilities."
 * Null when no hint is due, or there are no isolates at all (the charts say so).
 */
export function shareHint(input: ShareHintInput): string | null {
  const { months, facilities, rangeDays, wholeShareGiven, facilityChosen } = input
  const counted = facilityChosen ? months : [...months, ...facilities]
  if (!mostlyWithoutShare(counted)) return null
  const monthsMostly = mostlyWithoutShare(months)
  const facilitiesMostly = !facilityChosen && mostlyWithoutShare(facilities)
  // At least one of the two is "mostly without": more than half of the whole can't come from two halves.
  const subject =
    monthsMostly && facilitiesMostly
      ? 'most months and facilities'
      : facilitiesMostly
        ? 'most facilities'
        : 'most months'
  const parts = [`Shares need 30 screened isolates, so ${subject} here show counts only.`]

  const moreFacilities =
    !facilityChosen && facilities.some((cell) => hasIsolates(cell) && cell.share == null)
  const gains =
    moreFacilities && !wholeShareGiven
      ? 'shares for more facilities and for the whole period'
      : moreFacilities
        ? 'shares for more facilities'
        : !wholeShareGiven
          ? 'a share for the whole period'
          : null
  const startsInside = months.findIndex(hasIsolates) > 0
  if (gains != null && !startsInside && rangeDays < MAX_CUSTOM_DAYS - NEAR_LONGEST_DAYS) {
    const choose =
      rangeDays < 90
        ? 'choose 90 days or a longer custom range'
        : `choose a longer custom range (up to ${MAX_CUSTOM_DAYS} days)`
    parts.push(`If there are earlier figures, a longer range can give ${gains}: ${choose}.`)
  }
  if (facilityChosen && !wholeShareGiven) {
    parts.push('All facilities together may give a share: show all facilities.')
  }
  return parts.join(' ')
}

/**
 * The hint's slot: two lines of its text, reserved from the tab panel's
 * first frame whether a hint shows or not, so its arrival never moves the
 * charts (browser review, S3b.9c). Every hint fits two lines at 1366×768.
 */
export const HINT_SLOT = 'min-h-[2lh] text-sm'

/** "Whole period: 36 of 120 performed cultures grew an organism (30.0%; 95% confidence interval …)." */
export function positivitySummary(result: AmrMetricResult): string {
  const rate = result.value.rate
  if (!rate || rate.denominator === 0 || rate.rate == null) {
    return 'Whole period: no performed cultures.'
  }
  const n = rate.denominator
  return `Whole period: ${formatNumber(rate.numerator)} of ${formatNumber(n)} performed ${n === 1 ? 'culture' : 'cultures'} grew an organism (${percentText(rate.rate)}; 95% confidence interval ${intervalText(rate.lower, rate.upper)}).`
}

/** There is something to draw: some culture was performed. */
export function hasPositivityData(result: AmrMetricResult): boolean {
  return (
    (result.value.rate?.denominator ?? 0) > 0 ||
    result.series.some((point) => (point.value.rate?.denominator ?? 0) > 0)
  )
}

/**
 * Culture positivity by specimen group (`amr.positivity` grouped by
 * specimen): one bar per group with the API's rate and Wilson interval;
 * no bar where none was performed; hollow below 30 (low confidence, D64).
 */
export function specimenPositivitySpec(result: AmrMetricResult): ChartSpec {
  const bars: RateBar[] = result.series.map((point) => ({
    category: point.label ?? point.key,
    denominator: point.value.rate?.denominator ?? 0,
    numerator: point.value.rate?.numerator ?? 0,
    rate: point.value.rate?.rate ?? null,
    lower: point.value.rate?.lower ?? null,
    upper: point.value.rate?.upper ?? null,
  }))
  const spec = rateBarChart({
    seriesName: 'Positivity',
    numeratorLabel: 'Grew an organism',
    denominatorLabel: 'Performed cultures',
    categoryTitle: 'Specimen',
    ci: true,
    bars,
  })
  return {
    ...spec,
    notes: [positivitySummary(result), ...spec.notes],
    reservedNoteLines: POSITIVITY_NOTE_LINES,
  }
}

/** One organism of the top-organisms table. */
export interface OrganismRow {
  code: string
  name: string
  /** First isolates. */
  count: number
}

/** The organisms with first isolates, in the API's order (most first). */
export function topOrganismRows(result: AmrMetricResult): OrganismRow[] {
  return result.series.map((point) => ({
    code: point.key,
    name: point.label ?? point.key,
    count: point.value.count ?? 0,
  }))
}

/** A piece of an organism's name, set in italics or not. */
export interface NamePart {
  text: string
  italic: boolean
}

/**
 * An organism's name with its scientific part in italics (taxonomic
 * convention, as on the tiles): "Klebsiella pneumoniae", "Enterobacter
 * cloacae" + " complex", "Salmonella" + " species"; common names
 * ("Coagulase-negative staphylococci", "Other organism …") stay upright.
 */
export function organismParts(name: string): NamePart[] {
  const match = /^([A-Z][a-z]+)(?= |$)(?: ([a-z]+))?(.*)$/.exec(name)
  if (!match || match[1] === 'Other') return [{ text: name, italic: false }]
  const [, genus, epithet, rest = ''] = match
  if (epithet == null || epithet === 'species') {
    const after = `${epithet == null ? '' : ` ${epithet}`}${rest}`
    return after
      ? [
          { text: genus!, italic: true },
          { text: after, italic: false },
        ]
      : [{ text: genus!, italic: true }]
  }
  const parts: NamePart[] = [{ text: `${genus} ${epithet}`, italic: true }]
  if (rest) parts.push({ text: rest, italic: false })
  return parts
}

/** The chart titles: what, how grouped, and for which facilities. */
export const resistanceTitle = (
  phenotype: Phenotype,
  grouping: ResistanceGrouping,
  facility: string,
) => `${phenotype} by ${grouping}, ${facility}`

export const positivityTitle = (facility: string) => `Culture positivity by specimen, ${facility}`

export const topOrganismsTitle = (facility: string) => `Top organisms, ${facility}`

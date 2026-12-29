import { readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

import { render, screen, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'

import type { AmrAntibiogramCell, AmrAntibiogramLabelPart, AmrAntibiogramResult } from '@/api/amr'
import type { DashboardChart, DashboardKpi, MetricRange, MetricResult } from '@/api/dashboard'
import {
  bucketAxisTitle,
  NEEDS_WHOLE_WEEK,
  NO_DATA_NOTE,
  NO_VALUE,
  type ChartSpec,
} from '@/components/charts/chartSpec'
import { formatKpiValue, noDataToCompare, TOO_FEW_TO_COMPARE } from '@/components/charts/kpiText'
import {
  BEFORE_DATA,
  COMPARISON_WEEK_HOLLOW_NOTE,
  DAILY_MAX_DAYS,
  mondayOf,
  WEEK_HOLLOW_NOTE,
} from '@/components/charts/volumeChart'
import { AmrKpi } from '@/features/amr/AmrKpi'
import {
  ANTIBIOGRAM_DESCRIPTION,
  ANTIBIOGRAM_HEADING,
  ANTIBIOGRAM_NOTE,
  antibiogramCellText,
  antibiogramEmptyText,
  antibiogramNote,
  antibiogramNoteSentences,
  antibiogramTables,
  AWARE_WORDS,
  FIRST_ISOLATES_HEADER,
  groupEmptyText,
  ILLUSTRATIVE_PANEL_LINE,
  ORGANISM_HEADER,
  shortRangeLine,
  sourcesLine,
} from '@/features/amr/antibiogramView'
import { URINE_ONLY_TEXT } from '@/features/forms/groupText'
import { organismParts } from '@/features/amr/amrChartSpecs'
import { amrKpiTiles, NO_ISOLATES, TOO_FEW_ISOLATES } from '@/features/amr/amrView'
import { formatDate, formatNumber, formatPercent, NBSP, periodPreposition } from '@/lib/format'
import { addCalendarDays, inclusiveDays } from '@/lib/timeRange'

import { KpiTileView } from './DashboardPage'
import {
  comparisonLabel,
  dataStartsText,
  kpiTile,
  noFullEarlierPeriodText,
  rangeLabel,
  type KpiTile,
} from './dashboardView'
import { QC_NOT_PERMITTED_TEXT, QC_PREPARING_TEXT } from './QcKpi'
import { hasRateData, positivitySpec, rateEmptyText, WEEK_NOT_OVER } from './rateSpec'
import { hasTurnaroundData, turnaroundEmptyText, turnaroundSpec } from './turnaroundSpec'
import { volumeSpec } from './volumeSpec'

/*
 * S3.10 PDF summary, the parity task (plan decision 5, row U1-8): the shared
 * case file `backend/src/test/resources/pdf/summary-cases.json`, read here and
 * by the Java tests (KpiStatesTest, NumberTextTest, VolumeTableTest,
 * TrendTableTest). The frontend is the reference: every case's expected block
 * is what the dashboard produces, read from the real components and builders:
 * - KPI and QC tiles: `kpiTile`, rendered through the page's own `KpiTileView`
 *   with the labels the page passes (`comparisonLabel`, `rangeLabel`); the
 *   states are read from the rendered lines with the components' own texts;
 * - AMR tiles: `amrKpiTiles`, each rendered through `AmrKpi`;
 * - numbers: `formatNumber`, `formatPercent`, and the weekly tables' share
 *   (`chartPercent`: since S3.6 also `formatPercent`, as `positivityChart` and
 *   `positivityLine` write it, so a table and its tile round alike);
 * - volume: `volumeSpec` for a day-grouped chart, which feeds `dailyCounts`
 *   into `volumeChart` (no comparison); of the notes only four kinds are kept,
 *   the comparison notes are ignored and any other note fails; from U2's
 *   parity part (row U2-3), also the plotted points, read from the ECharts
 *   option `volumeChart` returns (the x-axis categories and the one drawn
 *   series: its values, hollow markers and gaps), which the Java
 *   `ChartLayoutTest` reads from the case file and must equal;
 * - trend: `hasRateData` / `hasTurnaroundData`, then `positivitySpec` /
 *   `turnaroundSpec`, read from `textOnly` and the table rows;
 * - antibiogram (S3b.13 U6a, the PDF's page 3): `antibiogramView.ts`'s
 *   `antibiogramCellText`, `antibiogramNoteSentences`, `shortRangeLine`,
 *   `antibiogramTables` (the split captions), `sourcesLine`,
 *   `antibiogramEmptyText`, `groupEmptyText` and, for a row's organism
 *   name, `organismParts` (as `OrganismName` sets it), which the Java
 *   `AntibiogramCellsTest` reads from the case file and must equal.
 * Nothing here depends on the machine's clock, time zone or locale: every
 * "today" comes from the case (and the clock is fixed to it as the dashboard
 * tests fix it), and dates are calendar strings.
 */

const CASE_FILE = join(
  dirname(fileURLToPath(import.meta.url)),
  '../../../../backend/src/test/resources/pdf/summary-cases.json',
)

const KINDS = ['kpi', 'qc', 'amr', 'number', 'volume', 'trend', 'antibiogram'] as const

interface Case<I, E> {
  id: string
  description: string
  input: I
  expected: E
}

interface TileInput {
  today: string
  range: MetricRange
  previousRange: MetricRange
  kpi: DashboardKpi
}

type ChangeState =
  | 'COMPARED'
  | 'NO_DATA_TO_COMPARE'
  | 'TOO_FEW_TO_COMPARE'
  | 'DATA_STARTS'
  | 'NO_FULL_EARLIER_PERIOD'
  | 'NONE'

interface Interval {
  lower: string
  upper: string
}

interface KpiExpected {
  value: 'SHOWN' | 'SUPPRESSED' | 'NO_DATA'
  valueText: string
  lowConfidence: boolean
  lowConfidenceNote: string | null
  interval: Interval | null
  change: ChangeState
  changeText: string | null
  previousKnown: boolean
  previousText: string | null
}

interface QcExpected {
  qc: 'RUNS' | 'NO_RUNS' | 'PREPARING' | 'NOT_PERMITTED'
  badge: 'Pass' | 'Warning' | 'Reject' | null
  headline: string
  lines: string[]
}

interface AmrTileExpected {
  label: string
  state: 'SHOWN' | 'EMPTY' | 'NO_ISOLATES' | 'TOO_FEW_ISOLATES'
  headline: string
  lines: string[]
  interval: Interval | null
  lowConfidence: boolean
  lowConfidenceNote: string | null
}

interface NumberInput {
  fn: 'formatNumber' | 'formatPercent' | 'chartPercent'
  value: string
  decimals?: number
}

interface VolumeInput {
  from: string
  to: string
  today: string
  dataFrom: string | null
  dailyCounts: { count: number; days: number }[]
}

type VolumeKind =
  'DAY' | 'DAY_SO_FAR' | 'WHOLE' | 'HOLLOW' | 'PART' | 'THIS_WEEK_SO_FAR' | 'BEFORE_DATA'

interface VolumeRow {
  first: string
  last: string
  kind: VolumeKind
  knownDays: number
  count: number | null
}

type VolumeNoteKind = 'HOLLOW' | 'TODAY' | 'DATA_STARTS' | 'NO_DATA'

/** How a plotted point is drawn: a solid marker, a hollow marker, or a gap (no value, no line through it). */
type VolumeMarker = 'SOLID' | 'HOLLOW' | 'GAP'

/** One plotted point of the volume chart: its day (daily) or Monday (weekly), its count (null for a gap). */
interface VolumePoint {
  date: string
  count: number | null
  marker: VolumeMarker
}

/** The volume chart as drawn (U2-3): daily or weekly, and every plotted point in x-axis order. */
interface VolumeChartExpected {
  bucket: 'DAY' | 'WEEK'
  points: VolumePoint[]
}

interface VolumeExpected {
  rows: VolumeRow[]
  notes: { kind: VolumeNoteKind; text: string }[]
  chart: VolumeChartExpected
}

interface TrendInput {
  kind: 'POSITIVITY' | 'TURNAROUND'
  today: string
  chart: DashboardChart
  seriesName: string
  testName: string
  result: MetricResult
  p90: MetricResult | null
}

type WeekKind = 'WHOLE' | 'PART' | 'THIS_WEEK_SO_FAR'

interface PositivityRow {
  monday: string
  kind: WeekKind
  days: number
  n: number
  positive: number | null
  rate: string | null
  interval: string | null
  lowConfidence: boolean
}

interface TurnaroundRow {
  monday: string
  kind: WeekKind
  days: number
  n: number
  median: string | null
  p90: string | null
}

interface TrendExpected {
  state: 'NO_DATA' | 'TEXT_ONLY' | 'WEEKS'
  reason: 'NEEDS_WHOLE_WEEK' | 'WEEK_NOT_OVER' | null
  emptyText: string | null
  periodLine: string | null
  rows: (PositivityRow | TurnaroundRow)[]
}

/** An antibiogram case's input: the text it names (`fn`) and that text's inputs (S3b.13 U6a). */
type AntibiogramInput =
  | { fn: 'cellText'; cell: AmrAntibiogramCell }
  | { fn: 'noteSentences'; unpanelledFirstIsolates: number; excludedNonUrine: number }
  | { fn: 'shortRangeLine'; days: number; cells: AmrAntibiogramCell[] }
  | { fn: 'captionSuffixes'; antibiotics: number }
  | { fn: 'sourcesLine'; breakpoints: string | null; awareEdition: string }
  | { fn: 'emptyText'; range: MetricRange; facility: string | null }
  | { fn: 'groupEmptyText'; labelParts: AmrAntibiogramLabelPart[]; range: MetricRange }
  | { fn: 'organismRuns'; name: string }
  | { fn: 'fixedText'; name: keyof typeof SHARED_FIXED_TEXTS }
  | { fn: 'awareWord'; group: string }
  | { fn: 'note'; unpanelledFirstIsolates: number; excludedNonUrine: number }

type AntibiogramExpected =
  | { lines: string[]; muted: boolean }
  | { sentences: string[] }
  | { text: string | null }
  | { suffixes: (string | null)[] }
  | { runs: AmrAntibiogramLabelPart[] }

interface CaseFile {
  about: string[]
  kpi: Case<TileInput, KpiExpected>[]
  qc: Case<TileInput, QcExpected>[]
  amr: Case<TileInput, { tiles: AmrTileExpected[] }>[]
  number: Case<NumberInput, { text: string }>[]
  volume: Case<VolumeInput, VolumeExpected>[]
  trend: Case<TrendInput, TrendExpected>[]
  antibiogram: Case<AntibiogramInput, AntibiogramExpected>[]
}

const RAW = readFileSync(CASE_FILE, 'utf8')

/*
 * Characters the case file must not hold, built from code points so this
 * source stays plain ASCII: the no-break space, zero-width characters and
 * direction marks, the word joiner (U+2060), the bidi embeddings and isolates,
 * and the byte-order mark.
 */
const INVISIBLE_CODE_POINTS = [
  0xa0, 0x200b, 0x200c, 0x200d, 0x200e, 0x200f, 0x2060, 0x202a, 0x202b, 0x202c, 0x202d, 0x202e,
  0x2066, 0x2067, 0x2068, 0x2069, 0xfeff,
]
const INVISIBLE = new RegExp(
  `[${INVISIBLE_CODE_POINTS.map((point) => `\\u{${point.toString(16)}}`).join('')}]`,
  'u',
)
const CASES = JSON.parse(RAW) as CaseFile

/** No-break spaces (dates on screen) read as ordinary spaces, as the case file writes them. */
const plain = (text: string | null | undefined) => (text ?? '').replaceAll(NBSP, ' ').trim()

/** Every `<p>` line of a tile, in order, after its label. */
function tileLines(group: HTMLElement): HTMLElement[] {
  return Array.from(group.querySelectorAll('p')).slice(1)
}

const INTERVAL_LINE = /^95% confidence interval (.+) to (.+)\.$/

/** Fixes the clock to midday in Guyana on the case's today, as the dashboard tests fix it. */
function fixToday(today: string) {
  vi.useFakeTimers({ toFake: ['Date'] })
  vi.setSystemTime(new Date(`${today}T16:00:00Z`))
}

afterEach(() => {
  vi.useRealTimers()
})

function renderTile(input: TileInput, id: string): { tile: KpiTile; group: HTMLElement } {
  const tile = kpiTile(input.kpi)
  if (tile == null) throw new Error(`${id}: kpiTile gives no tile for this KPI`)
  const vs = comparisonLabel(input.previousRange, input.range, input.today)
  render(<KpiTileView tile={tile} vs={vs} range={rangeLabel(input.range)} />)
  return { tile, group: screen.getByRole('group', { name: input.kpi.label }) }
}

/** The states of a figure tile, read from what it renders. */
function readFigureTile(id: string, input: TileInput): KpiExpected {
  const { tile, group } = renderTile(input, id)
  if (tile.type !== 'figure') throw new Error(`${id}: not a figure tile (${tile.type})`)
  const vs = plain(comparisonLabel(input.previousRange, input.range, input.today))
  const dataFrom = input.kpi.result?.dataFrom ?? null
  const [headline, ...rest] = tileLines(group).map((line) => plain(line.textContent))
  const value: KpiExpected['value'] = /^\d/.test(headline)
    ? 'SHOWN'
    : headline === 'No data'
      ? 'NO_DATA'
      : 'SUPPRESSED'

  const previousKnown = typeof tile.previous === 'number'
  const previousText =
    typeof tile.previous === 'number'
      ? `${formatKpiValue(tile.kind, tile.previous)}${tile.unit && tile.kind !== 'rate' ? ` ${tile.unit}` : ''}`
      : null

  let interval: Interval | null = null
  let lowConfidenceNote: string | null = null
  const changes: { state: ChangeState; text: string | null }[] = []
  for (const line of rest) {
    const intervalMatch = INTERVAL_LINE.exec(line)
    if (intervalMatch) {
      interval = { lower: intervalMatch[1], upper: intervalMatch[2] }
    } else if (line.startsWith('Low confidence:')) {
      lowConfidenceNote = line
    } else if (line === 'Choose another time range.' && value !== 'SHOWN') {
      // The empty tile's hint: no previous value to show.
    } else if (value !== 'SHOWN' && line.endsWith(` ${periodPreposition(vs)} ${vs}`)) {
      // The empty tile's previous-period line: it states the formatted previous value.
      expect(line, `${id}: previous-period line`).toBe(
        `${previousText} ${periodPreposition(vs)} ${vs}`,
      )
    } else if (line === TOO_FEW_TO_COMPARE) {
      changes.push({ state: 'TOO_FEW_TO_COMPARE', text: null })
    } else if (line === plain(noDataToCompare(vs))) {
      changes.push({ state: 'NO_DATA_TO_COMPARE', text: null })
    } else if (dataFrom != null && line === plain(dataStartsText(dataFrom))) {
      changes.push({ state: 'DATA_STARTS', text: null })
    } else if (dataFrom != null && line === plain(noFullEarlierPeriodText(dataFrom))) {
      changes.push({ state: 'NO_FULL_EARLIER_PERIOD', text: null })
    } else if (value === 'SHOWN' && line.endsWith(` vs ${vs}`)) {
      changes.push({ state: 'COMPARED', text: line.slice(0, -` vs ${vs}`.length) })
    } else {
      throw new Error(`${id}: a tile line this test does not know: "${line}"`)
    }
  }
  expect(changes.length, `${id}: at most one change line`).toBeLessThanOrEqual(1)
  const change = changes[0] ?? { state: 'NONE' as const, text: null }
  return {
    value,
    valueText: headline,
    lowConfidence: lowConfidenceNote != null,
    lowConfidenceNote,
    interval,
    change: change.state,
    changeText: change.text,
    previousKnown,
    previousText,
  }
}

/** The states of a QC tile, read from what it renders. */
function readQcTile(id: string, input: TileInput): QcExpected {
  const { group } = renderTile(input, id)
  const badgeElement = within(group).queryByText(/^(Pass|Warning|Reject)$/)
  const badge = (badgeElement?.textContent ?? null) as QcExpected['badge']
  const [first, ...rest] = tileLines(group)
  const headline = plain(
    badge && first.textContent?.endsWith(badge)
      ? first.textContent.slice(0, -badge.length)
      : first.textContent,
  )
  const lines = rest.map((line) => plain(line.textContent))
  let qc: QcExpected['qc']
  if (headline === QC_PREPARING_TEXT) qc = 'PREPARING'
  else if (headline === QC_NOT_PERMITTED_TEXT) qc = 'NOT_PERMITTED'
  else if (headline === 'No QC runs') qc = 'NO_RUNS'
  else if (badge) qc = 'RUNS'
  else throw new Error(`${id}: a QC tile this test does not know: "${headline}"`)
  return { qc, badge, headline, lines }
}

/** One AMR tile's states, read from what `AmrKpi` renders. */
function readAmrTiles(id: string, input: TileInput): AmrTileExpected[] {
  return amrKpiTiles(input.kpi).map((tile) => {
    const { unmount } = render(<AmrKpi tile={tile} />)
    const group = screen.getByRole('group', { name: tile.label })
    const [headline, ...rest] = tileLines(group).map((line) => plain(line.textContent))
    let interval: Interval | null = null
    let lowConfidenceNote: string | null = null
    const lines: string[] = []
    for (const line of rest) {
      const intervalMatch = INTERVAL_LINE.exec(line)
      if (intervalMatch) interval = { lower: intervalMatch[1], upper: intervalMatch[2] }
      else if (line.startsWith('Low confidence:')) lowConfidenceNote = line
      else lines.push(line)
    }
    let state: AmrTileExpected['state']
    if (headline === NO_ISOLATES) state = 'NO_ISOLATES'
    else if (headline === TOO_FEW_ISOLATES) state = 'TOO_FEW_ISOLATES'
    else if (/^\d/.test(headline)) state = 'SHOWN'
    else if (headline.startsWith('No ')) state = 'EMPTY'
    else throw new Error(`${id}: an AMR headline this test does not know: "${headline}"`)
    const label = plain(group.querySelector('p')?.textContent)
    unmount()
    return {
      label,
      state,
      headline,
      lines,
      interval,
      lowConfidence: lowConfidenceNote != null,
      lowConfidenceNote,
    }
  })
}

function formatCase(input: NumberInput): string {
  const value = Number(input.value)
  if (input.fn === 'formatNumber') return formatNumber(value, input.decimals ?? 0)
  if (input.fn === 'formatPercent') return formatPercent(value)
  // A share in the weekly tables and period lines (positivityChart's rateText, positivityLine):
  // since S3.6 the tiles' rule, so `chartPercent` cases read as `formatPercent` ones.
  return formatPercent(value)
}

/** The day-grouped `results.volume` answer the short form stands for. */
function volumeResult(input: VolumeInput): MetricResult {
  const days: string[] = []
  const counts: number[] = []
  let day = input.from
  for (const run of input.dailyCounts) {
    for (let index = 0; index < run.days; index++) {
      days.push(day)
      counts.push(run.count)
      day = addCalendarDays(day, 1)
    }
  }
  const total = inclusiveDays(input.from, input.to)
  if (days.length !== total || days[days.length - 1] !== input.to) {
    throw new Error(`dailyCounts cover ${days.length} days, the range has ${total}`)
  }
  const empty = {
    count: null,
    duration: null,
    qcPrecision: null,
    qcStatus: null,
    qcViolations: null,
    rate: null,
  }
  const range: MetricRange = {
    firstDay: input.from,
    lastDay: input.to,
    days: total,
    from: `${input.from}T04:00:00Z`,
    to: `${addCalendarDays(input.to, 1)}T04:00:00Z`,
    preset: null,
  }
  return {
    change: null,
    dataFrom: input.dataFrom,
    department: 'haem-chem',
    groupBy: 'day',
    metric: 'results.volume',
    previous: null,
    previousRange: null,
    range,
    series: days.map((key, index) => ({
      key,
      firstDay: key,
      lastDay: key,
      label: null,
      value: { ...empty, count: counts[index] },
    })),
    test: null,
    value: { ...empty, count: counts.reduce((sum, count) => sum + count, 0) },
  }
}

const VOLUME_CHART: DashboardChart = {
  type: 'line',
  metric: 'results.volume',
  title: 'Tests completed per day',
  test: null,
  groupBy: 'day',
  ci: false,
  qc: null,
  result: null,
}

/** The notes the comparison line adds, which the PDF has no use for (no comparison is drawn). */
const IGNORED_NOTES = [
  /^No data for .+ to compare\.$/,
  new RegExp(`^${COMPARISON_WEEK_HOLLOW_NOTE.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}$`),
  /^Gaps in the dashed line show comparison (days|weeks) with no data\.$/,
]

/** The table, the four kept note kinds and the plotted points of one volume case, from `volumeSpec`. */
function readVolume(id: string, input: VolumeInput): VolumeExpected {
  const result = volumeResult(input)
  const spec = volumeSpec({
    chart: VOLUME_CHART,
    result,
    seriesName: 'Tests completed',
    today: input.today,
  })
  const daily = inclusiveDays(input.from, input.to) <= DAILY_MAX_DAYS
  const firstMonday = mondayOf(input.from)
  const rows = spec.table.rows.map((row, index): VolumeRow => {
    const start = daily
      ? addCalendarDays(input.from, index)
      : addCalendarDays(firstMonday, 7 * index)
    const first = start < input.from ? input.from : start
    const end = daily ? start : addCalendarDays(start, 6)
    const last = end > input.to ? input.to : end
    const label = plain(row[0])
    const date = plain(formatDate(start))
    if (!label.startsWith(date)) throw new Error(`${id}: row ${index} is "${label}", not ${date}`)
    const bracket = label
      .slice(date.length)
      .trim()
      .replace(/^\((.*)\)$/, '$1')
    const count = row[1] === NO_VALUE ? null : Number(plain(row[1]).replaceAll(',', ''))
    let kind: VolumeKind
    let knownDays: number
    let match: RegExpExecArray | null
    if (bracket === BEFORE_DATA) {
      kind = 'BEFORE_DATA'
      knownDays = 0
    } else if (daily && bracket === '') {
      kind = 'DAY'
      knownDays = 1
    } else if (daily && bracket === 'so far') {
      kind = 'DAY_SO_FAR'
      knownDays = 1
    } else if (!daily && bracket === '') {
      kind = 'WHOLE'
      knownDays = 7
    } else if (!daily && (match = /^(\d) of 7 days$/.exec(bracket))) {
      kind = 'HOLLOW'
      knownDays = Number(match[1])
    } else if (!daily && (match = /^part week, (\d) of 7 days$/.exec(bracket))) {
      kind = 'PART'
      knownDays = Number(match[1])
    } else if (!daily && (match = /^this week so far, (\d) of 7 days$/.exec(bracket))) {
      kind = 'THIS_WEEK_SO_FAR'
      knownDays = Number(match[1])
    } else {
      throw new Error(`${id}: a volume row this test does not know: "${label}"`)
    }
    return { first, last, kind, knownDays, count }
  })
  const notes: VolumeExpected['notes'] = []
  for (const raw of spec.notes) {
    const text = plain(raw)
    if (text === WEEK_HOLLOW_NOTE) notes.push({ kind: 'HOLLOW', text })
    else if (/^.+ is today, so its count is not final \(hollow marker\)\.$/.test(text)) {
      notes.push({ kind: 'TODAY', text })
    } else if (input.dataFrom != null && text === plain(dataStartsText(input.dataFrom))) {
      notes.push({ kind: 'DATA_STARTS', text })
    } else if (text === NO_DATA_NOTE) notes.push({ kind: 'NO_DATA', text })
    else if (!IGNORED_NOTES.some((pattern) => pattern.test(text))) {
      throw new Error(`${id}: a volume note this test does not know: "${text}"`)
    }
  }
  return { rows, notes, chart: readVolumeChart(id, spec) }
}

/** The one entry of an ECharts axis option, which ECharts allows as one object or a list. */
function onlyAxis<T>(axis: T | T[] | undefined, id: string, which: string): T {
  const list = axis == null ? [] : Array.isArray(axis) ? axis : [axis]
  if (list.length !== 1) throw new Error(`${id}: the chart has ${list.length} ${which} axes, not 1`)
  return list[0]
}

/**
 * The plotted points of the volume chart (row U2-3), read from the ECharts option
 * `volumeChart` returns: the x-axis categories (the days, or the Mondays of the plotted
 * weeks) and the one drawn series. A null entry is a gap; a plain number is drawn with the
 * series' own solid circle; an object entry carries its own symbol, `emptyCircle` (hollow)
 * or `circle` (a solid marker on a point with no neighbour). Any other entry or symbol fails,
 * so a change in how the dashboard draws the volume is noticed here first.
 */
function readVolumeChart(id: string, spec: ChartSpec): VolumeChartExpected {
  const { option } = spec
  const xAxis = onlyAxis(option.xAxis, id, 'x') as {
    type?: string
    name?: string
    data?: unknown[]
  }
  if (xAxis.type !== 'category') throw new Error(`${id}: the x axis is not a category axis`)
  const bucket =
    xAxis.name === bucketAxisTitle('day')
      ? ('DAY' as const)
      : xAxis.name === bucketAxisTitle('week')
        ? ('WEEK' as const)
        : null
  if (bucket == null)
    throw new Error(`${id}: an x-axis title this test does not know: "${xAxis.name}"`)
  const dates = xAxis.data ?? []
  // No comparison is asked for, so exactly one line is drawn (U2-3: no comparison line).
  const series = (Array.isArray(option.series) ? option.series : [option.series]).filter(
    (entry) => entry != null,
  )
  if (series.length !== 1) throw new Error(`${id}: the chart draws ${series.length} series, not 1`)
  const [line] = series as {
    type?: string
    symbol?: unknown
    showSymbol?: unknown
    connectNulls?: unknown
    data?: unknown[]
  }[]
  expect(
    {
      type: line.type,
      symbol: line.symbol,
      showSymbol: line.showSymbol,
      connectNulls: line.connectNulls,
    },
    `${id}: the drawn series`,
  ).toEqual({ type: 'line', symbol: 'circle', showSymbol: true, connectNulls: false })
  const data = line.data ?? []
  if (data.length !== dates.length) {
    throw new Error(`${id}: ${data.length} values for ${dates.length} x-axis categories`)
  }
  const points = data.map((entry, index): VolumePoint => {
    const date = dates[index]
    if (typeof date !== 'string' || !/^\d{4}-\d{2}-\d{2}$/.test(date)) {
      throw new Error(`${id}: x-axis category ${index} is not a calendar day: ${String(date)}`)
    }
    if (entry === null) return { date, count: null, marker: 'GAP' }
    if (typeof entry === 'number') return { date, count: entry, marker: 'SOLID' }
    if (typeof entry === 'object' && typeof (entry as { value?: unknown }).value === 'number') {
      const { value, symbol } = entry as { value: number; symbol?: unknown }
      if (symbol === 'emptyCircle') return { date, count: value, marker: 'HOLLOW' }
      if (symbol === 'circle') return { date, count: value, marker: 'SOLID' }
      throw new Error(
        `${id}: point ${date} has a marker this test does not know: ${String(symbol)}`,
      )
    }
    throw new Error(
      `${id}: point ${date} is a value this test does not know: ${JSON.stringify(entry)}`,
    )
  })
  return { bucket, points }
}

/** The kind and days of a weekly table row, from its bracket ("part week, 3 of 7 days, so far"). */
function weekOf(id: string, label: string, monday: string) {
  const date = plain(formatDate(monday))
  if (!label.startsWith(date)) throw new Error(`${id}: row "${label}" is not the week of ${date}`)
  const bracket = label.slice(date.length).trim()
  if (bracket === '') return { kind: 'WHOLE' as const, days: 7 }
  const match = /^\(part week, (\d) of 7 days(, so far)?\)$/.exec(bracket)
  if (!match) throw new Error(`${id}: a week row this test does not know: "${label}"`)
  return {
    kind: match[2] ? ('THIS_WEEK_SO_FAR' as const) : ('PART' as const),
    days: Number(match[1]),
  }
}

const columnIndex = (columns: readonly { label: string }[], label: string, id: string) => {
  const index = columns.findIndex((column) => column.label === label)
  if (index === -1) throw new Error(`${id}: the table has no "${label}" column`)
  return index
}
const countOf = (text: string) => Number(plain(text).replaceAll(',', ''))
const orNull = (text: string) => (text === NO_VALUE ? null : plain(text))

function readTrend(id: string, input: TrendInput): TrendExpected {
  const { result, chart, today } = input
  const positivity = input.kind === 'POSITIVITY'
  const hasData = positivity ? hasRateData(result) : hasTurnaroundData(result)
  if (!hasData) {
    const dateRange = rangeLabel(result.range)
    return {
      state: 'NO_DATA',
      reason: null,
      emptyText: plain(
        positivity ? rateEmptyText(chart, dateRange) : turnaroundEmptyText(dateRange),
      ),
      periodLine: null,
      rows: [],
    }
  }
  const spec = positivity
    ? positivitySpec(chart, result, input.seriesName, input.testName, today)
    : turnaroundSpec({
        chart,
        median: result,
        p90: input.p90 ?? undefined,
        p90Failed: false,
        today,
      })
  let reason: TrendExpected['reason'] = null
  let periodLine: string | null = null
  if (spec.textOnly) {
    expect(spec.textOnly.length, `${id}: the period line and one reason`).toBe(2)
    periodLine = plain(spec.textOnly[0])
    const why = spec.textOnly[1]
    if (why === WEEK_NOT_OVER) reason = 'WEEK_NOT_OVER'
    else if (why === NEEDS_WHOLE_WEEK) reason = 'NEEDS_WHOLE_WEEK'
    else throw new Error(`${id}: a week reason this test does not know: "${why}"`)
  }
  const { columns } = spec.table
  const rows = spec.table.rows.map((row, index): PositivityRow | TurnaroundRow => {
    const monday = result.series[index].key
    const week = weekOf(id, plain(row[0]), monday)
    if (positivity) {
      const note = columns.findIndex((column) => column.label === 'Note')
      return {
        monday,
        ...week,
        n: countOf(row[columnIndex(columns, 'Eligible results (count)', id)]),
        positive: ((text) => (text === NO_VALUE ? null : countOf(text)))(
          row[columnIndex(columns, 'Positive (count)', id)],
        ),
        rate: orNull(row[columnIndex(columns, 'Positivity (%)', id)]),
        interval: orNull(row[columnIndex(columns, '95% confidence interval (%)', id)]),
        lowConfidence: note !== -1 && row[note] === 'Low confidence',
      }
    }
    return {
      monday,
      ...week,
      n: countOf(row[columnIndex(columns, 'Results released (count)', id)]),
      median: orNull(row[columnIndex(columns, 'Median (hours)', id)]),
      p90: orNull(row[columnIndex(columns, '90th percentile (P90) (hours)', id)]),
    }
  })
  return {
    state: spec.textOnly ? 'TEXT_ONLY' : 'WEEKS',
    reason,
    emptyText: null,
    periodLine,
    rows,
  }
}

/** An antibiogram answer around a case's inputs: the fields the text reads, the rest fixed. */
function antibiogramResult(
  fields: Partial<AmrAntibiogramResult> & Pick<AmrAntibiogramResult, 'panels'>,
): AmrAntibiogramResult {
  return {
    metric: 'amr.antibiogram',
    department: 'micro',
    range: {
      from: '2026-10-20',
      to: '2026-11-19',
      firstDay: '2026-10-20',
      lastDay: '2026-11-18',
      days: 30,
    },
    facility: null,
    minimumTested: 30,
    breakpoints: 'CLSI M100, 36th edition',
    awareEdition: 'WHO AWaRe classification, 2025',
    illustrativePanel: true,
    unpanelledFirstIsolates: 0,
    excludedNonUrine: 0,
    ...fields,
  } as AmrAntibiogramResult
}

/** One panel of `codes` antibiotics with one organism holding `cells`, or no organism (null). */
function onePanel(codes: string[], cells: AmrAntibiogramCell[] | null) {
  return {
    group: 'ENTEROBACTERALES',
    label: 'Enterobacterales',
    labelParts: [{ text: 'Enterobacterales', italic: false }],
    antibiotics: codes.map((code) => ({
      code,
      name: code,
      awareGroup: 'WATCH' as const,
      urineOnly: false,
    })),
    organisms:
      cells == null
        ? []
        : [{ code: 'ESCHERICHIA_COLI', name: 'Escherichia coli', firstIsolates: 400, cells }],
  }
}

/**
 * The texts the screen and the PDF both write as constants, by the case file's name for each
 * (`fixedText` cases; the U6 review: separate literals on each side would not enforce parity).
 */
const SHARED_FIXED_TEXTS = {
  heading: ANTIBIOGRAM_HEADING,
  description: ANTIBIOGRAM_DESCRIPTION,
  illustrativeLine: ILLUSTRATIVE_PANEL_LINE,
  baseNote: ANTIBIOGRAM_NOTE,
  organismHeader: ORGANISM_HEADER,
  firstIsolatesHeader: FIRST_ISOLATES_HEADER,
  urineOnly: URINE_ONLY_TEXT,
} as const

/** No-break spaces read as ordinary spaces, without trimming (runs keep their edge spaces). */
const spaced = (text: string) => text.replaceAll(NBSP, ' ')

/** The antibiogram text a case names, read from `antibiogramView.ts` (the reference). */
function readAntibiogram(input: AntibiogramInput): AntibiogramExpected {
  switch (input.fn) {
    case 'cellText': {
      const text = antibiogramCellText(input.cell)
      return { lines: text.lines.map(plain), muted: text.muted }
    }
    case 'noteSentences':
      return { sentences: antibiogramNoteSentences(input).map(plain) }
    case 'shortRangeLine': {
      const line = shortRangeLine(
        antibiogramResult({
          range: { ...antibiogramResult({ panels: [] }).range, days: input.days },
          panels: [onePanel([], input.cells.length === 0 ? null : input.cells)],
        }),
      )
      return { text: line == null ? null : plain(line) }
    }
    case 'captionSuffixes': {
      const codes = Array.from({ length: input.antibiotics }, (_, index) => `A${index}`)
      const tables = antibiogramTables(antibiogramResult({ panels: [onePanel(codes, [])] }))
      return { suffixes: tables.map((table) => table.captionSuffix) }
    }
    case 'sourcesLine':
      return { text: plain(sourcesLine(input)) }
    case 'emptyText': {
      const text = antibiogramEmptyText(
        antibiogramResult({ range: input.range, facility: input.facility, panels: [] }),
      )
      return { text: text == null ? null : plain(text) }
    }
    case 'groupEmptyText':
      return {
        runs: groupEmptyText({ labelParts: input.labelParts }, input.range).map((run) => ({
          text: spaced(run.text),
          italic: run.italic,
        })),
      }
    case 'organismRuns':
      return { runs: organismParts(input.name) }
    case 'fixedText':
      return { text: plain(SHARED_FIXED_TEXTS[input.name]) }
    case 'awareWord': {
      // An unknown group has no word (null), as the PDF refuses it.
      const word = (AWARE_WORDS as Readonly<Record<string, string | undefined>>)[input.group]
      return { text: word ?? null }
    }
    case 'note':
      return { text: plain(antibiogramNote(input)) }
  }
}

describe('PDF summary parity: the case file against the dashboard (S3.10, U1-8)', () => {
  describe('KPI tiles', () => {
    for (const { id, description, input, expected } of CASES.kpi) {
      it(`${id}: ${description}`, () => {
        fixToday(input.today)
        expect(readFigureTile(id, input), `case ${id}`).toEqual(expected)
      })
    }
  })

  describe('QC tiles', () => {
    for (const { id, description, input, expected } of CASES.qc) {
      it(`${id}: ${description}`, () => {
        fixToday(input.today)
        expect(readQcTile(id, input), `case ${id}`).toEqual(expected)
      })
    }
  })

  describe('AMR tiles', () => {
    for (const { id, description, input, expected } of CASES.amr) {
      it(`${id}: ${description}`, () => {
        fixToday(input.today)
        expect(readAmrTiles(id, input), `case ${id}`).toEqual(expected.tiles)
      })
    }
  })

  describe('numbers', () => {
    for (const { id, description, input, expected } of CASES.number) {
      it(`${id}: ${description}`, () => {
        expect(formatCase(input), `case ${id}`).toBe(expected.text)
      })
    }
  })

  describe('volume table and plotted points (U1-8, U2-3)', () => {
    for (const { id, description, input, expected } of CASES.volume) {
      it(`${id}: ${description}`, () => {
        fixToday(input.today)
        expect(readVolume(id, input), `case ${id}`).toEqual(expected)
      })
    }
  })

  describe('volume plotted points follow the table rows (U2-3)', () => {
    /*
     * A check of the case file's own consistency, for the Java side's construction: the
     * points are the table rows the chart plots, in order. Daily: every day, today
     * ("so far") hollow, a day before the data a gap. Weekly: only weeks with all 7 days in
     * the range that are not this week, plotted at their Monday; the start week (some days
     * before the data) hollow, a week before the data a gap; part weeks and this week are
     * left off. The values themselves come from `volumeChart` (the test above).
     */
    const markerOf: Partial<Record<VolumeKind, VolumeMarker>> = {
      DAY: 'SOLID',
      DAY_SO_FAR: 'HOLLOW',
      WHOLE: 'SOLID',
      HOLLOW: 'HOLLOW',
      BEFORE_DATA: 'GAP',
    }
    for (const { id, input, expected } of CASES.volume) {
      it(id, () => {
        const { bucket, points } = expected.chart
        const daily = inclusiveDays(input.from, input.to) <= DAILY_MAX_DAYS
        expect(bucket, `${id}: bucket`).toBe(daily ? 'DAY' : 'WEEK')
        const plotted = expected.rows.filter(
          (row) =>
            daily ||
            row.kind === 'WHOLE' ||
            row.kind === 'HOLLOW' ||
            (row.kind === 'BEFORE_DATA' && inclusiveDays(row.first, row.last) === 7),
        )
        expect(points, `${id}: points`).toEqual(
          plotted.map((row) => ({ date: row.first, count: row.count, marker: markerOf[row.kind] })),
        )
      })
    }
  })

  describe('weekly trend table', () => {
    for (const { id, description, input, expected } of CASES.trend) {
      it(`${id}: ${description}`, () => {
        fixToday(input.today)
        expect(readTrend(id, input), `case ${id}`).toEqual(expected)
      })
    }
  })

  describe('antibiogram texts (S3b.13 U6a, row 34)', () => {
    for (const { id, description, input, expected } of CASES.antibiogram) {
      it(`${id}: ${description}`, () => {
        expect(readAntibiogram(input), `case ${id}`).toEqual(expected)
      })
    }
  })
})

describe('PDF summary parity: the case file itself', () => {
  const all = KINDS.flatMap((kind) =>
    (CASES[kind] as Case<unknown, unknown>[]).map((entry) => ({ kind, entry })),
  )

  it('has every case kind of decision 5, each with cases, and nothing else', () => {
    expect(Object.keys(CASES).sort()).toEqual(['about', ...KINDS].sort())
    for (const kind of KINDS) {
      expect(Array.isArray(CASES[kind]), kind).toBe(true)
      expect(CASES[kind].length, `cases of kind ${kind}`).toBeGreaterThan(0)
    }
  })

  it('holds the planned number of cases per kind (the Java tests hold the same counts)', () => {
    // Raised by the U1b code review: kpi 38 to 40 (the "up from 0" path and its empty
    // twin), volume 12 to 13 (a weekly range ending on a past Sunday). S3b.15 U1b: amr 8 to
    // 11 (culture positivity over every specimen: narrow, low confidence at 29, none
    // performed). 107 in all. S3b.13 U6a: antibiogram 46 (12 cell texts, 7 note sentences, 9
    // short-range lines, 5 split captions, 2 sources lines, 4 empty texts, 3 empty panel
    // texts, 4 organism names). 153 in all. The U6 review (part one): every text the PDF shares
    // with the screen is a case, 20 more (7 fixed texts, 4 AWaRe words, 9 whole notes): 173.
    const planned: Record<(typeof KINDS)[number], number> = {
      kpi: 40,
      qc: 10,
      amr: 11,
      number: 20,
      volume: 13,
      trend: 13,
      antibiogram: 66,
    }
    expect(Object.fromEntries(KINDS.map((kind) => [kind, CASES[kind].length]))).toEqual(planned)
    expect(all.length).toBe(173)
  })

  it('gives every case a unique id, a one-line description, an input and an expected block, and skips none', () => {
    const ids = all.map(({ entry }) => entry.id)
    expect(new Set(ids).size).toBe(ids.length)
    for (const { kind, entry } of all) {
      expect(Object.keys(entry).sort(), entry.id).toEqual([
        'description',
        'expected',
        'id',
        'input',
      ])
      expect(entry.id, entry.id).toMatch(/^[a-z0-9][a-z0-9.-]*$/)
      expect(entry.description.trim().length, entry.id).toBeGreaterThan(0)
      expect(entry.description, entry.id).not.toMatch(/\n/)
      expect(entry.input, entry.id).toBeTypeOf('object')
      expect(entry.expected, entry.id).toBeTypeOf('object')
      // The id names its kind, so a failure message says where to look.
      expect(entry.id, entry.id).toMatch(
        kind === 'number' ? /^(number|percent|chart-percent)-/ : new RegExp(`^${kind}-`),
      )
    }
    // No skip, only or todo marker anywhere in the file.
    expect(RAW).not.toMatch(/"(skip|skipped|only|todo|pending)"\s*:/)
  })

  it('reaches every state the PDF distinguishes, except the one the API never sends', () => {
    const seen = (values: (string | null)[]) => new Set(values.filter((v) => v != null))
    expect(seen(CASES.kpi.map((c) => c.expected.value))).toEqual(
      // NO_DATA (a tile with n > 0 and no value) is not a state the dashboard API produces.
      new Set(['SHOWN', 'SUPPRESSED']),
    )
    expect(seen(CASES.kpi.map((c) => c.expected.change))).toEqual(
      new Set([
        'COMPARED',
        'NO_DATA_TO_COMPARE',
        'TOO_FEW_TO_COMPARE',
        'DATA_STARTS',
        'NO_FULL_EARLIER_PERIOD',
        'NONE',
      ]),
    )
    expect(seen(CASES.qc.map((c) => c.expected.qc))).toEqual(
      new Set(['RUNS', 'NO_RUNS', 'PREPARING', 'NOT_PERMITTED']),
    )
    expect(seen(CASES.qc.map((c) => c.expected.badge))).toEqual(
      new Set(['Pass', 'Warning', 'Reject']),
    )
    expect(seen(CASES.amr.flatMap((c) => c.expected.tiles.map((tile) => tile.state)))).toEqual(
      new Set(['SHOWN', 'EMPTY', 'NO_ISOLATES', 'TOO_FEW_ISOLATES']),
    )
    expect(seen(CASES.number.map((c) => c.input.fn))).toEqual(
      new Set(['formatNumber', 'formatPercent', 'chartPercent']),
    )
    expect(seen(CASES.volume.flatMap((c) => c.expected.rows.map((row) => row.kind)))).toEqual(
      new Set(['DAY', 'DAY_SO_FAR', 'WHOLE', 'HOLLOW', 'PART', 'THIS_WEEK_SO_FAR', 'BEFORE_DATA']),
    )
    expect(seen(CASES.volume.flatMap((c) => c.expected.notes.map((note) => note.kind)))).toEqual(
      new Set(['HOLLOW', 'TODAY', 'DATA_STARTS', 'NO_DATA']),
    )
    // U2-3: each marker in each grouping (today hollow, the start week hollow, gaps before the data).
    expect(
      seen(
        CASES.volume.flatMap((c) =>
          c.expected.chart.points.map((point) => `${c.expected.chart.bucket} ${point.marker}`),
        ),
      ),
    ).toEqual(
      new Set(['DAY SOLID', 'DAY HOLLOW', 'DAY GAP', 'WEEK SOLID', 'WEEK HOLLOW', 'WEEK GAP']),
    )
    expect(seen(CASES.trend.map((c) => `${c.input.kind} ${c.expected.state}`))).toEqual(
      new Set([
        'POSITIVITY NO_DATA',
        'POSITIVITY TEXT_ONLY',
        'POSITIVITY WEEKS',
        'TURNAROUND NO_DATA',
        'TURNAROUND TEXT_ONLY',
        'TURNAROUND WEEKS',
      ]),
    )
    expect(seen(CASES.trend.map((c) => `${c.input.kind} ${c.expected.reason}`))).toEqual(
      new Set([
        'POSITIVITY null',
        'POSITIVITY NEEDS_WHOLE_WEEK',
        'POSITIVITY WEEK_NOT_OVER',
        'TURNAROUND null',
        'TURNAROUND NEEDS_WHOLE_WEEK',
        'TURNAROUND WEEK_NOT_OVER',
      ]),
    )
    // S3b.13 U6a: every antibiogram text, every cell state, the tested counts the plan names
    // (0, 1, 29, 30, 9,999) and excludedNonUrine 0, 1 and 2.
    expect(seen(CASES.antibiogram.map((c) => c.input.fn))).toEqual(
      new Set([
        'cellText',
        'noteSentences',
        'shortRangeLine',
        'captionSuffixes',
        'sourcesLine',
        'emptyText',
        'groupEmptyText',
        'organismRuns',
        'fixedText',
        'awareWord',
        'note',
      ]),
    )
    const cells = CASES.antibiogram.flatMap((c) =>
      c.input.fn === 'cellText' ? [c.input.cell] : [],
    )
    expect(seen(cells.map((cell) => cell.state))).toEqual(
      new Set(['PERCENT', 'TOO_FEW_ISOLATES', 'NO_RESULTS', 'NOT_ON_PANEL']),
    )
    for (const tested of [0, 1, 29, 30, 9999]) {
      expect(
        cells.some((cell) => cell.tested === tested),
        `a cell with ${tested} tested`,
      ).toBe(true)
    }
    const excluded = CASES.antibiogram.flatMap((c) =>
      c.input.fn === 'noteSentences' ? [c.input.excludedNonUrine] : [],
    )
    expect(new Set(excluded)).toEqual(new Set([0, 1, 2]))
  })

  it('gives every volume case its rows, notes and plotted points, with exactly their field names (U2-3)', () => {
    // The Java readers check the same names (SummaryCases.assertFields), so a missing field never reads as null.
    for (const { id, expected } of CASES.volume) {
      expect(Object.keys(expected).sort(), `${id}: expected`).toEqual(['chart', 'notes', 'rows'])
      expect(Object.keys(expected.chart).sort(), `${id}: chart`).toEqual(['bucket', 'points'])
      for (const point of expected.chart.points) {
        expect(Object.keys(point).sort(), `${id}: a point`).toEqual(['count', 'date', 'marker'])
        // A gap has no count, and every drawn marker has one.
        expect(point.count === null, `${id}: point ${point.date}`).toBe(point.marker === 'GAP')
      }
    }
  })

  it('limits the AMR cases to ci true on every rate, as micro.json sets it', () => {
    for (const { id, input } of CASES.amr) {
      if (input.kpi.metric !== 'amr.cultures') expect(input.kpi.ci, id).toBe(true)
    }
  })

  it('holds no invisible or direction characters (no-break space, word joiner, bidi controls)', () => {
    expect(RAW).not.toMatch(INVISIBLE)
  })
})
